package desktop.ui.signin

import desktop.test.TestSettings
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import desktop.signin.SignInController
import desktop.signin.SignInStore
import desktop.signin.connect.PairingStore
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import java.net.InetAddress
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Library's "Sign in" goes to the sign-in page, and Library shows signed out while no account is kept. */
@OptIn(ExperimentalTestApi::class)
class LibrarySignInUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    @Test
    fun librarysSignInButtonOpensTheSignInPage() {
        val dir = tmp.newFolder("data")
        val controller = SignInController(
            SignInStore(TestSettings.fresh(), dir), PairingStore(dir),
            bind = InetAddress.getLoopbackAddress(), port = 0, address = { "192.168.1.20" }, name = "Prism on TEST-PC",
            pickBackup = { null },
        )
        rule.setContent {
            PrismDesktopTheme {
                // isLoggedIn true on purpose: with a sign-in controller the kept account decides, and there is none.
                PrismDesktopShell(
                    player = FakePlayer.withDemoQueue(), searchSource = SearchSource { SearchSections() },
                    isLoggedIn = true, signIn = controller,
                )
            }
        }
        rule.onNodeWithTag("nav_library").performClick()
        rule.onNode(hasText("Sign in to see your library")).assertIsDisplayed()
        rule.onNode(hasText("Sign in") and hasAnyAncestor(hasTestTag("screen_library"))).performClick()
        rule.onNodeWithTag("screen_signin").assertIsDisplayed()
        controller.closePhone()
    }
}
