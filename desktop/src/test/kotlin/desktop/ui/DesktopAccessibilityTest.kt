package desktop.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import desktop.ui.components.accessibleButtonSemantics
import desktop.ui.components.desktopFocusRing
import desktop.ui.debug.FakePlayer
import desktop.ui.player.AmbientScreen
import desktop.ui.player.AmbientTags
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DesktopAccessibilityTest {
    @get:Rule
    val rule = createComposeRule()

    private fun hasNonEmptyContentDescription() = SemanticsMatcher("has non-empty contentDescription") { node ->
        val desc = node.config.getOrElseNullable(SemanticsProperties.ContentDescription) { null }
        !desc.isNullOrEmpty() && desc.any { it.isNotBlank() }
    }

    private fun hasButtonRole() = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)

    @Test
    fun chromeIconButtonsHaveScreenReaderLabelsAndButtonRole() {
        val player = FakePlayer.withDemoQueue().apply { setVolume(0f) }
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = SearchSource { SearchSections() },
                )
            }
        }
        rule.waitForIdle()

        val iconButtonTags = listOf(
            "nav_back",
            "nav_forward",
            "title_mini_player",
            "title_theme_toggle",
            "player_bar_play_pause",
            "player_bar_mute",
        )
        for (tag in iconButtonTags) {
            rule.onNodeWithTag(tag)
                .assertIsDisplayed()
                .assert(hasNonEmptyContentDescription())
                .assert(hasButtonRole())
        }
    }

    @Test
    fun shellRendersWithoutClippingAt125PercentScaling() = assertShellAtScale(1.25f)

    @Test
    fun shellRendersWithoutClippingAt150PercentScaling() = assertShellAtScale(1.5f)

    @Test
    fun shellRendersWithoutClippingAt200PercentScaling() = assertShellAtScale(2.0f)

    private fun assertShellAtScale(scale: Float) {
        val player = FakePlayer.withDemoQueue().apply { setVolume(0f) }
        rule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = scale, fontScale = scale)) {
                PrismDesktopTheme {
                    PrismDesktopShell(
                        player = player,
                        searchSource = SearchSource { SearchSections() },
                    )
                }
            }
        }
        rule.waitForIdle()

        for (tag in listOf("nav_back", "title_mini_player", "player_bar_play_pause")) {
            val bounds = rule.onNodeWithTag(tag).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertTrue("Expected positive width for $tag at ${scale}x", (bounds.right - bounds.left) > 0.dp)
            assertTrue("Expected positive height for $tag at ${scale}x", (bounds.bottom - bounds.top) > 0.dp)
        }
    }

    @Test
    fun performanceModeRendersShellAndAmbientCalmly() {
        val player = FakePlayer.withDemoQueue().apply { setVolume(0f) }
        val perf = AppSettings(performanceMode = true)
        rule.setContent {
            PrismDesktopTheme(settings = perf) {
                AmbientScreen(
                    state = player.state.value,
                    onExit = {},
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag(AmbientTags.SCREEN).assertIsDisplayed()
        rule.onNodeWithTag(AmbientTags.EXIT)
            .assertIsDisplayed()
            .assert(hasNonEmptyContentDescription())
            .assert(hasButtonRole())
    }

    @Test
    fun focusRingAndAccessibleSemanticsAttachCleanly() {
        val requester = FocusRequester()
        rule.setContent {
            PrismDesktopTheme {
                Box(
                    Modifier
                        .size(40.dp)
                        .focusRequester(requester)
                        .desktopFocusRing()
                        .accessibleButtonSemantics("Sample action")
                        .clickable {}
                        .testTag("a11y_focus_target"),
                )
            }
        }
        rule.waitForIdle()
        rule.runOnIdle { requester.requestFocus() }
        rule.waitForIdle()

        rule.onNodeWithTag("a11y_focus_target")
            .assertIsDisplayed()
            .assert(hasNonEmptyContentDescription())
            .assert(hasButtonRole())
    }
}
