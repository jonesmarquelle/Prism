package desktop.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.data.prefs.VisualizerStyle
import desktop.player.PlayerState
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.screens.FullPlayerView
import desktop.ui.state.FullPlayerTab
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The Bars visualizer runs along the bottom of the player's columns and stops before the side panel. */
class VisualizerPlaceUiTest {
    @get:Rule val rule = createComposeRule()

    @Test fun barsStopBeforeTheSidePanel() {
        val settings = AppSettings().copy(themeMode = ThemeMode.DARK, visualizer = VisualizerStyle.BARS, reduceMotion = false)
        val state = PlayerState(queue = listOf(PlayerTestKit.songA), index = 0, playing = true, positionMs = 0, durationMs = 200_000L)
        // A playing visualizer animates without end: the test clock moves only when told, or the rule never goes idle.
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalDesktopImageLoader provides PlayerTestKit.imageLoader()) {
                PrismDesktopTheme(settings = settings, systemDark = true) {
                    FullPlayerView(
                        state = state, liked = false, activeTab = FullPlayerTab.UP_NEXT, onSelectTab = {}, onClose = {}, onToggleLike = {},
                        onToggleShuffle = {}, onPrevious = {}, onTogglePlay = {}, onNext = {}, onSeek = {}, onSkipTo = {}, onRemoveAt = {},
                        onMove = { _, _ -> },
                    )
                }
            }
        }
        rule.mainClock.advanceTimeByFrame()
        val bars = rule.onNodeWithTag("full_player_viz_bars").getUnclippedBoundsInRoot()
        val panel = rule.onNodeWithTag("full_player_panel").getUnclippedBoundsInRoot()
        assertTrue("bars end (${bars.right}) before the panel starts (${panel.left})", bars.right <= panel.left)
        assertTrue("bars still have room", bars.right - bars.left > panel.right - panel.left)
    }
}
