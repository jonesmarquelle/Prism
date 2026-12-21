package desktop.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Related
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.screens.FullPlayerView
import desktop.ui.state.FullPlayerTab
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** The full player's Related tab: YouTube Music's Related for the song playing, songs to play and artists to open. */
class RelatedTabUiTest {
    @get:Rule val rule = createComposeRule()

    private val songC = Song("kit-c", "Lantern Field", listOf(ArtistRef("Third Made-up Artist")), durationSec = 190)
    private val songD = Song("kit-d", "Copper Tide", listOf(ArtistRef("Fourth Made-up Artist")), durationSec = 210)
    private val artist = ArtistItem("UC-made-up", "Made-up Neighbor", "1M listeners", null)
    private val state = PlayerState(queue = listOf(PlayerTestKit.songA), index = 0, playing = false, positionMs = 0, durationMs = 200_000L)

    private fun show(loader: (suspend (Song) -> Related)?, played: MutableList<Pair<List<Song>, Int>> = mutableListOf(), opened: MutableList<ArtistItem> = mutableListOf()) {
        rule.setContent {
            CompositionLocalProvider(LocalDesktopImageLoader provides PlayerTestKit.imageLoader()) {
                PrismDesktopTheme(darkTheme = true) {
                    FullPlayerView(
                        state = state, liked = false, activeTab = FullPlayerTab.RELATED, onSelectTab = {}, onClose = {}, onToggleLike = {},
                        onToggleShuffle = {}, onPrevious = {}, onTogglePlay = {}, onNext = {}, onSeek = {}, onSkipTo = {}, onRemoveAt = {},
                        onMove = { _, _ -> }, relatedLoader = loader,
                        onPlaySongs = { s, i -> played += s to i }, onOpenArtist = { opened += it },
                    )
                }
            }
        }
    }

    @Test fun songsPlayFromTheOneClickedAndArtistsOpen() {
        val played = mutableListOf<Pair<List<Song>, Int>>()
        val opened = mutableListOf<ArtistItem>()
        // The song playing comes back in YouTube's list too: it is left out.
        show({ Related(listOf(PlayerTestKit.songA, songC, songD), listOf(artist)) }, played, opened)
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("related_list").fetchSemanticsNodes().isNotEmpty() }
        rule.onAllNodesWithTag("related_song_2").assertCountEquals(0)
        rule.onNodeWithTag("related_song_1").performClick()
        assertEquals(listOf(listOf(songC, songD) to 1), played)
        rule.onNodeWithTag("related_artist_0").performScrollTo().performClick()
        assertEquals(listOf(artist), opened)
    }

    @Test fun nothingRelatedSaysSo() {
        show({ Related(emptyList(), emptyList()) })
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("related_none").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun aFailedAskSaysNothingRelatedRatherThanSpinning() {
        show({ error("offline") })
        rule.waitUntil(5_000) { rule.onAllNodesWithTag("related_none").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun withNoSourceTheTabIsHidden() {
        show(null)
        rule.onAllNodesWithTag("queue_tab_related").assertCountEquals(0)
        rule.onAllNodesWithTag("queue_tab_up_next").assertCountEquals(1)
    }
}
