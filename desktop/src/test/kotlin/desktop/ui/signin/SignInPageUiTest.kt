package desktop.ui.signin

import desktop.test.TestSettings
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import desktop.signin.FakeSignIn
import desktop.signin.SignInController
import desktop.signin.SignInStore
import desktop.signin.SignInStrings
import desktop.signin.connect.PairingStore
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@OptIn(ExperimentalTestApi::class)
class SignInPageUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private fun backup(name: String, parts: List<String>, values: Map<String, String>): File = tmp.root.resolve(name).also { f ->
        ZipOutputStream(f.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("prism-backup.json"))
            zip.write("""{"format":2,"app":"com.prism.music","parts":[${parts.joinToString(",") { "\"$it\"" }}]}""".toByteArray())
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("settings.json"))
            zip.write(Json.encodeToString(MapSerializer(String.serializer(), String.serializer()), values).toByteArray())
            zip.closeEntry()
        }
    }

    @Test
    fun signsInFromABackupFromTheSidebarAndSignsOut() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        val dir = tmp.newFolder("data")
        val settings = TestSettings.fresh()
        val picks = ArrayDeque(listOf(
            backup("settings-only.zip", listOf("SETTINGS"), mapOf("dark_theme" to "b:true")),
            backup("with-accounts.zip", listOf("SETTINGS", "ACCOUNTS"), FakeSignIn.tagged),
        ))
        val controller = SignInController(
            SignInStore(settings, dir), PairingStore(dir),
            bind = InetAddress.getLoopbackAddress(), port = 0, address = { "192.168.1.20" }, name = "Prism on TEST-PC",
            pickBackup = { picks.removeFirstOrNull() }, allowLoopback = true,
        )

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = FakePlayer.withDemoQueue(), searchSource = SearchSource { SearchSections() }, signIn = controller)
            }
        }

        // The sidebar's account area says Sign in, and opens the page with both ways.
        rule.onNodeWithTag("nav_signin").assertIsDisplayed().assert(hasText(SignInStrings.SIGN_IN))
        rule.onNodeWithTag("nav_signin").performClick()
        rule.onNodeWithTag("screen_signin").assertIsDisplayed()
        rule.onNodeWithText(SignInStrings.FROM_PHONE).assertIsDisplayed()
        rule.onNodeWithText(SignInStrings.FROM_BACKUP).assertIsDisplayed()
        // The how-to line (1.9.0: what the scan pairs and signs in) can push it below the fold: the page scrolls.
        rule.onNodeWithTag("signin_phone_version").performScrollTo().assertIsDisplayed()

        // The phone panel listens (on 127.0.0.1 here) and shows the QR, the code and the link.
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_qr"), 5_000)
        val code = controller.code.value
        assertNotNull(code)
        rule.onNodeWithTag("signin_code").assertIsDisplayed()
        rule.onNodeWithText(SignInStrings.OR_ENTER.format(code!!.chunked(3).joinToString(" "))).assertIsDisplayed()
        rule.onNodeWithTag("signin_link").assertIsDisplayed()
        assertTrue(controller.link()!!.startsWith("prism://pair?h=192.168.1.20&p="))
        assertNotNull(controller.receiver.port)

        // A backup without the Accounts part says so.
        rule.onNodeWithTag("signin_choose_file").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_backup_message") and hasText(SignInStrings.NO_SIGN_IN), 5_000)
        assertFalse(controller.store.signedIn)

        // One with it signs in: the page shows the account, the sidebar its name, and the phone link closes.
        rule.onNodeWithTag("signin_choose_file").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_account"), 5_000)
        rule.onNodeWithTag("signin_account_name").assertIsDisplayed().assert(hasText("Test Listener"))
        rule.onNodeWithTag("signin_account_email").assertIsDisplayed().assert(hasText("listener@example.com"))
        rule.onNodeWithTag("nav_signin").assert(hasText("Test Listener"))
        assertEquals(FakeSignIn.COOKIE, settings.current.cookie)
        rule.waitForIdle()
        assertNull(controller.receiver.port)

        // Sign out: back to the two ways, nothing left on disk.
        rule.onNodeWithTag("signin_sign_out").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_phone"), 5_000)
        assertFalse(controller.store.signedIn)
        assertFalse(controller.store.file.exists())
        assertEquals("", settings.current.cookie)
        rule.onNodeWithTag("nav_signin").assert(hasText(SignInStrings.SIGN_IN))
    }
}
