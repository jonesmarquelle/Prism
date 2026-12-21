package desktop.ui.screens

import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/**
 * The full player settles once it is open, with the mouse resting over it (desktop/sound, B20). Each mouse move above it
 * recomposes the view (to hide the controls when the mouse rests), and the window answers any new layout with another
 * move; when the Up next panel laid itself out again on each recomposition (DJ mode's row built anew each time) the two
 * fed each other on every frame, forever. The frames here are stepped by hand, so no clock has to run out.
 */
class FullPlayerSettlesTest {
    @get:Rule val rule = createComposeRule()

    @Test fun theFullPlayerSettlesWithTheMouseOverIt() {
        val song = com.prism.music.data.model.Song("settle-1", "A made-up song", listOf(com.prism.music.data.model.ArtistRef("A made-up band")), durationSec = 60)
        val player = FakePlayer().apply { playQueue(listOf(song), 0) }
        rule.mainClock.autoAdvance = false
        rule.setContent { PrismDesktopTheme { PrismDesktopShell(player = player, searchSource = SearchSource { SearchSections() }) } }
        repeat(60) { rule.mainClock.advanceTimeByFrame() }
        // The click leaves the mouse where the player bar was: over the full player once it's open.
        rule.onNodeWithTag("player_bar_cover", useUnmergedTree = true).performClick()
        repeat(240) { rule.mainClock.advanceTimeByFrame() }
        rule.onNodeWithTag("full_player_panel", useUnmergedTree = true).assertExists()

        val changes = AtomicInteger()
        val watch = Snapshot.registerApplyObserver { changed, _ -> changes.addAndGet(changed.size) }
        try {
            repeat(120) { rule.mainClock.advanceTimeByFrame() }
        } finally {
            watch.dispose()
        }
        assertTrue("the open full player still changes on its own: ${changes.get()} changes over 120 frames", changes.get() < 10)
    }
}
