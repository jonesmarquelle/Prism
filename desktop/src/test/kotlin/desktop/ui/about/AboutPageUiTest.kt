package desktop.ui.about

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import desktop.app.BuildInfo
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class AboutPageUiTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun opensAboutFromTheSidebarAndExpandsALibrarysLicense() {
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = FakePlayer.withDemoQueue(), searchSource = SearchSource { SearchSections() })
            }
        }

        rule.onNodeWithTag("nav_about").performClick()
        rule.onNodeWithTag("screen_about").assertIsDisplayed()
        rule.onNodeWithText(desktop.ui.about.versionLine(BuildInfo.VERSION, BuildInfo.PREVIEW)).assertIsDisplayed()
        rule.onNodeWithText(AboutStrings.BUILT_WITH).performScrollTo().assertIsDisplayed()

        // Concentus's text starts with its own words ("Skype Limited, Xiph.Org Foundation, ..."), so seeing them proves
        // that row's own license file was loaded, not just that something opened.
        val name = "Concentus (Opus decoder)"
        rule.onNodeWithTag("license_row_$name").performScrollTo().performClick()
        rule.waitUntilAtLeastOneExists(hasTestTag("license_text_$name") and hasText("Skype Limited", substring = true), 5_000)
        rule.onNodeWithTag("license_text_$name").performScrollTo().assertIsDisplayed()
    }
}
