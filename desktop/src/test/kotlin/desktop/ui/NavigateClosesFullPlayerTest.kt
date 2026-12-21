package desktop.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import desktop.ui.debug.FakePlayer
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Rule
import org.junit.Test

/** A page opened from outside the window (the tray's "About Prism") must not stay hidden behind the full player. */
class NavigateClosesFullPlayerTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun navigatingFromOutsideClosesTheFullPlayerEvenToTheSamePage() {
        val navigator = DesktopNavigator()
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer.withDemoQueue(),
                    searchSource = SearchSource { SearchSections() },
                    navigator = navigator,
                    initialFullPlayerOpen = true,
                )
            }
        }
        rule.onNodeWithTag("full_player_view").assertIsDisplayed()

        rule.runOnIdle { navigator.navigate(Route.About) }
        rule.onNodeWithTag("full_player_view").assertDoesNotExist()
        rule.onNodeWithTag("screen_about").assertIsDisplayed()

        // Open the full player again over About, then ask for About again (the tray item twice).
        rule.onNodeWithTag("player_bar_cover").performClick()
        rule.onNodeWithTag("full_player_view").assertIsDisplayed()
        rule.runOnIdle { navigator.navigate(Route.About) }
        rule.onNodeWithTag("full_player_view").assertDoesNotExist()
    }
}
