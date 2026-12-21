package desktop.ui.signin

import desktop.test.TestSettings
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import desktop.data.DesktopDatabase
import desktop.data.backup.BringLibraryStrings
import desktop.data.backup.LibraryImporter
import desktop.data.backup.TestBackups
import desktop.signin.SignInController
import desktop.signin.SignInStore
import desktop.signin.connect.PairingStore
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress

/** The account page brings a phone backup's library over; a library from a newer Prism is said at the top. */
@OptIn(ExperimentalTestApi::class)
class BringLibraryUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private fun controller(dir: File, pick: () -> File?) = SignInController(
        SignInStore(TestSettings.fresh(), dir), PairingStore(dir),
        bind = InetAddress.getLoopbackAddress(), port = 0, address = { "192.168.1.20" }, name = "Prism on TEST-PC",
        pickBackup = pick,
    )

    @Test
    fun theAccountPageBringsAPhonesLibraryOver() {
        val backup = TestBackups.backup(tmp, TestBackups.phoneDb(tmp))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        DesktopDatabase.open(File(tmp.newFolder("desktop"), "prism.db")).use { db ->
            val importer = LibraryImporter(db, scope, workRoot = File(tmp.root, "work"), keepIn = File(tmp.root, "kept"))
            val c = controller(tmp.newFolder("data")) { backup }
            rule.setContent {
                PrismDesktopTheme {
                    PrismDesktopShell(
                        player = FakePlayer.withDemoQueue(), searchSource = SearchSource { SearchSections() },
                        signIn = c, libraryImporter = importer,
                    )
                }
            }
            rule.onNodeWithTag("nav_signin").performClick()
            rule.onNodeWithTag("bring_library").performScrollTo().assertIsDisplayed()
            rule.onNodeWithTag("bring_library_choose").performScrollTo().performClick()
            rule.waitUntil(30_000) { rule.onAllNodes(hasText(BringLibraryStrings.done(1, 2))).fetchSemanticsNodes().isNotEmpty() }
            assertEquals("Made-up phone song", runBlocking { db.db.songs().get("p1") }?.title)
            c.closePhone()
        }
        scope.cancel()
    }

    @Test
    fun aLibraryFromANewerPrismIsSaidAtTheTopAndCanBeDismissed() {
        val c = controller(tmp.newFolder("data")) { null }
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer.withDemoQueue(), searchSource = SearchSource { SearchSections() },
                    signIn = c, startupNotice = BringLibraryStrings.TOO_NEW,
                )
            }
        }
        rule.onNode(hasText(BringLibraryStrings.TOO_NEW)).assertIsDisplayed()
        // The account page says there's nowhere to bring a library this run.
        rule.onNodeWithTag("nav_signin").performClick()
        rule.onNode(hasText(BringLibraryStrings.NO_DATABASE)).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("startup_notice_dismiss").performClick()
        rule.onNodeWithTag("startup_notice").assertDoesNotExist()
        c.closePhone()
    }
}
