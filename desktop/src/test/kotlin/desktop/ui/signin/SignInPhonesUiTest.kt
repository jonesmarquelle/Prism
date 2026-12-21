package desktop.ui.signin

import desktop.test.TestSettings
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.data.prefs.SettingsRepository
import desktop.signin.FakeSignIn
import desktop.signin.SignInController
import desktop.signin.SignInResult
import desktop.signin.SignInStore
import desktop.signin.SignInStrings
import desktop.signin.connect.PairingStore
import desktop.signin.connect.ProposedPhone
import desktop.ui.theme.PrismDesktopTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** The sign-in page's paired phones (Forget, Sign out and forget), a failed sign-out, and "Switch account?". */
@OptIn(ExperimentalTestApi::class)
class SignInPhonesUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var dir: File
    private lateinit var settings: SettingsRepository
    private lateinit var pairings: PairingStore
    private lateinit var controller: SignInController

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        dir = tmp.newFolder("data")
        settings = TestSettings.fresh()
        pairings = PairingStore(dir)
        controller = SignInController(
            SignInStore(settings, dir), pairings,
            bind = InetAddress.getLoopbackAddress(), port = 0, address = { "192.168.1.20" }, name = "Prism on TEST-PC",
            pickBackup = { null }, allowLoopback = true,
        )
    }

    @After fun tearDown() { if (::controller.isInitialized) controller.close() }

    private fun show() = rule.setContent { PrismDesktopTheme { SignInScreen(controller) } }

    @Test fun pairedPhonesAreListedAndCanBeForgotten() {
        pairings.save("phone-a", "Test Pixel", "aa".repeat(32))
        pairings.save("phone-b", "Test Galaxy", "bb".repeat(32))
        show()
        // Below the two ways in: scrolled to.
        rule.onNodeWithTag("signin_paired").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText(SignInStrings.PAIRED_PHONES).assertIsDisplayed()
        rule.onNodeWithText("Test Pixel").assertIsDisplayed()
        rule.onNodeWithText("Test Galaxy").assertIsDisplayed()
        assertEquals(2, rule.onAllNodesWithTag("signin_paired_phone").fetchSemanticsNodes().size)

        rule.onNodeWithTag("signin_forget_phone-a").performClick()
        rule.waitUntilDoesNotExist(hasText("Test Pixel"), 5_000)
        assertEquals(setOf("phone-b"), pairings.paired().keys)
        // Kept: a fresh start doesn't know the forgotten phone either.
        assertEquals(setOf("phone-b"), PairingStore(dir).paired().keys)

        rule.onNodeWithTag("signin_forget_phone-b").performClick()
        rule.waitUntilDoesNotExist(hasTestTag("signin_paired"), 5_000)
    }

    @Test fun signOutCanForgetThePairedPhonesToo() {
        assertTrue(controller.store.signInFrom(FakeSignIn.plain) is SignInResult.Done)
        pairings.save("phone-a", "Test Pixel", "aa".repeat(32))
        show()
        rule.onNodeWithTag("signin_paired").performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("signin_sign_out_forget").performScrollTo().assertIsDisplayed().performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_phone"), 5_000)
        assertFalse(controller.store.signedIn)
        assertTrue(pairings.paired().isEmpty())
        rule.waitUntilDoesNotExist(hasTestTag("signin_paired"), 5_000)
    }

    @Test fun plainSignOutKeepsThePhonesAndWithoutPhonesThereIsNoForgetButton() {
        assertTrue(controller.store.signInFrom(FakeSignIn.plain) is SignInResult.Done)
        show()
        rule.onNodeWithTag("signin_sign_out").assertIsDisplayed()
        assertTrue(rule.onAllNodesWithTag("signin_sign_out_forget").fetchSemanticsNodes().isEmpty())
        pairings.save("phone-a", "Test Pixel", "aa".repeat(32))
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_sign_out_forget"), 5_000)
        rule.onNodeWithTag("signin_sign_out").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_phone"), 5_000)
        assertEquals(setOf("phone-a"), pairings.paired().keys)
    }

    @Test fun aSignOutThatLeavesTheFileBehindSaysSo() {
        assertTrue(controller.store.signInFrom(FakeSignIn.plain) is SignInResult.Done)
        // Something in the way of the side file (a folder with a file in it): sign out can't clear it.
        File(dir, SignInStore.FILE + ".tmp").apply { mkdirs(); resolve("in-the-way").writeText("x") }
        show()
        rule.onNodeWithTag("signin_sign_out").performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_sign_out_problem") and hasText(SignInStrings.SIGN_OUT_FAILED), 5_000)
        assertEquals(SignInStrings.SIGN_OUT_FAILED, controller.signOutProblem.value)
    }

    @Test fun aPhoneSigningInToAnotherAccountIsAskedAboutFirst() {
        assertTrue(controller.store.signInFrom(FakeSignIn.plain) is SignInResult.Done)
        show()
        rule.onNodeWithTag("signin_account").assertIsDisplayed()
        // The page signed in doesn't listen; here the link is opened by hand, as a page that did would.
        val port = controller.receiver.start(InetAddress.getLoopbackAddress(), 0)!!
        val phone = ProposedPhone()
        assertTrue(phone.ask(port, ProposedPhone.Ask.Pair) { controller.code.value } is ProposedPhone.Result.Done)
        val other = FakeSignIn.tagged + ("account_email" to "s:other@example.com") + ("account_name" to "s:Other Listener") +
            ("data_sync_id" to "s:999||")
        val result = AtomicReference<ProposedPhone.Result>()
        val t = thread { result.set(phone.ask(port, ProposedPhone.Ask.SignIn(other)) { null }) }

        rule.waitUntilAtLeastOneExists(hasTestTag("signin_switch"), 5_000)
        rule.onNodeWithText(SignInStrings.SWITCH_ASK.format("Test Pixel", "other@example.com", "listener@example.com")).assertIsDisplayed()
        assertEquals("listener@example.com", controller.account.value?.email)
        rule.onNodeWithTag("signin_switch_yes").performClick()
        t.join(5_000)
        assertTrue(result.get() is ProposedPhone.Result.Done)
        rule.waitUntilDoesNotExist(hasTestTag("signin_switch"), 5_000)
        rule.waitUntilAtLeastOneExists(hasTestTag("signin_account_email") and hasText("other@example.com"), 5_000)
    }
}
