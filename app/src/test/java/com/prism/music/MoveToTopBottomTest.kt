package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.player.InlineQueue
import com.prism.music.ui.screens.CollectionContent
import com.prism.music.ui.screens.CollectionType
import com.prism.music.ui.screens.LiveCollection
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I252 (#782): "Move to top" and "Move to bottom" in a song's ⋯ menu while rearranging a playlist, with Undo, hidden
 * where they would do nothing (first/last) and absent in read-only lists (e.g. an album). The queue keeps its own
 * "Move up next" and "Move to the end".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp-xhdpi")
class MoveToTopBottomTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val list = (0 until 6).map { Song("s$it", "Song $it", listOf(ArtistRef("Mira Vale")), durationSec = 180) }
    private val all = list.map { it.id }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.userQueued.value = emptySet()
        c.queue.autoplayStart.value = -1
        c.player.playQueue(list, 0, QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest"))
        c.player.refreshForTest()
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        c.queue.userQueued.value = emptySet()
        c.queue.autoplayStart.value = -1
        runBlocking { c.settings.editNow { it.clear() } }
    }

    private fun ids() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }

    private fun playOrderIds(): List<String> {
        val t = player.currentTimeline
        if (t.isEmpty) return emptyList()
        val out = mutableListOf<String>()
        var i = t.getFirstWindowIndex(player.shuffleModeEnabled)
        while (i != androidx.media3.common.C.INDEX_UNSET && out.size < t.windowCount) {
            out += player.getMediaItemAt(i).mediaId
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        return out
    }

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                PrismTheme(AppSettings(), artworkColor = null) { content() }
            }
        }
        compose.waitForIdle()
    }

    private fun showQueue() = show { Box(Modifier.height(1800.dp)) { InlineQueue(onRevealPlayer = {}, onHidePlayer = {}) } }

    private fun openRowMenu(title: String) {
        compose.onNodeWithContentDescription(tr(R.string.more_for, title), useUnmergedTree = true).performClick()
        compose.waitForIdle()
    }

    private fun tap(text: String) {
        compose.onNodeWithText(text, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        c.player.refreshForTest()
        compose.waitForIdle()
    }

    /** The queue already had these moves as "Move up next" and "Move to the end" (#782's queue half): they stay as they are. */
    @Test fun queueKeepsItsOwnMoves() {
        showQueue()
        openRowMenu("Song 3")
        compose.onNodeWithText(tr(R.string.move_up_next), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(tr(R.string.move_to_the_end), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(tr(R.string.move_to_top), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(tr(R.string.move_to_bottom), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test fun playlistEditMoveToTopAndBottomSavesAndUndoes() {
        val songs = list.take(4)
        val id = c.prismLibrary.create("Road trip", songs)
        val page = CollectionPage(id, CollectionKind.PLAYLIST, "Road trip", "", thumbnail = null, songs = songs, owned = true, playlistId = id)
        val live = LiveCollection(page, c.scope, null)
        show { CollectionContent(CollectionType.PRISM, live, null, bottomPadding = 120.dp) {} }

        // Open the page's top-bar More menu (the topmost "More" button) and enter "Rearrange songs".
        val mores = compose.onAllNodesWithContentDescription(tr(R.string.more))
        val topMore = (0 until mores.fetchSemanticsNodes().size).minByOrNull { mores[it].getUnclippedBoundsInRoot().top }!!
        mores[topMore].performClick()
        compose.waitForIdle()
        tap(tr(R.string.rearrange_songs))

        // First song has no Move to top, only Move to bottom.
        openRowMenu("Song 0")
        compose.onNodeWithText(tr(R.string.move_to_top), useUnmergedTree = true).assertDoesNotExist()
        tap(tr(R.string.move_to_bottom))
        assertEquals(listOf("s1", "s2", "s3", "s0"), live.songs.value.map { it.id })
        assertEquals(listOf("s1", "s2", "s3", "s0"), c.prismLibrary.list(id)!!.songs.map { it.id })

        // Undo puts it back and saves.
        compose.onNodeWithText(tr(R.string.moved, "Song 0"), useUnmergedTree = true).assertExists()
        tap(tr(R.string.undo))
        assertEquals(listOf("s0", "s1", "s2", "s3"), live.songs.value.map { it.id })
        assertEquals(listOf("s0", "s1", "s2", "s3"), c.prismLibrary.list(id)!!.songs.map { it.id })

        // Last song has no Move to bottom, only Move to top.
        openRowMenu("Song 3")
        compose.onNodeWithText(tr(R.string.move_to_bottom), useUnmergedTree = true).assertDoesNotExist()
        tap(tr(R.string.move_to_top))
        assertEquals(listOf("s3", "s0", "s1", "s2"), live.songs.value.map { it.id })
        assertEquals(listOf("s3", "s0", "s1", "s2"), c.prismLibrary.list(id)!!.songs.map { it.id })
    }

    @Test fun albumMenuDoesNotShowMoveToTopOrBottom() {
        val songs = list.take(4)
        val page = CollectionPage("MPREb_test", CollectionKind.ALBUM, "An Album", "Mira Vale", thumbnail = null, songs = songs)
        val live = LiveCollection(page, c.scope, null)
        show { CollectionContent(CollectionType.ALBUM, live, null, bottomPadding = 120.dp) {} }

        // Open a song row's More menu (below the top bar's More button).
        val mores = compose.onAllNodesWithContentDescription(tr(R.string.more))
        val sorted = (0 until mores.fetchSemanticsNodes().size).sortedBy { mores[it].getUnclippedBoundsInRoot().top }
        mores[sorted[2]].performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr(R.string.play_next), useUnmergedTree = true).assertExists()
        compose.onNodeWithText(tr(R.string.move_to_top), useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText(tr(R.string.move_to_bottom), useUnmergedTree = true).assertDoesNotExist()
    }
}
