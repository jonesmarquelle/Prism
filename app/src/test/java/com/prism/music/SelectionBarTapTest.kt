package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.media3.exoplayer.ExoPlayer
import com.prism.music.data.model.Song
import com.prism.music.playback.toMediaItem
import com.prism.music.ui.components.LocalRowMarks
import com.prism.music.ui.components.LocalSongSelection
import com.prism.music.ui.components.LookUndoBar
import com.prism.music.ui.components.RowMarks
import com.prism.music.ui.components.SelectableSongs
import com.prism.music.ui.components.SelectionBar
import com.prism.music.ui.components.SelectionTags
import com.prism.music.ui.components.SongRow
import com.prism.music.ui.components.SongSelection
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9 (I148, #702): the Select many bar's Play next, Add to queue and ⋯ did nothing. The bar, keeping touches off the
 * list under it, took every pointer change, and a button gives up a tap whose movement something else has taken. A
 * finger nearly always moves a little; a test's click never does, so every test here moves as a finger would.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class SelectionBarTapTest {
    @get:Rule val compose = createComposeRule()
    private val app = RuntimeEnvironment.getApplication()
    private val made = lazy { AppContainer(app) }
    private val container by made
    private var player: ExoPlayer? = null

    @After fun clear() {
        if (made.isInitialized()) container.player.testPlayer = null
        player?.release()
        runCatching { container.db.clearAllTables() }
        made.closeAfterTest()
    }

    private val liked = (0 until 20).map { Song("liked$it", "Liked $it") }
    private val marks = RowMarks(mutableStateOf(emptySet()), mutableStateOf(emptyMap()), mutableStateOf(emptyMap()), mutableStateOf(emptyMap()))
    private val list = LazyListState()
    private var played = 0
    private val selection = SongSelection()

    /** Liked songs as the app lays it out: the list, the bar lying over its end, two songs picked, one song playing. */
    private fun show(): ExoPlayer {
        val p = ExoPlayer.Builder(app).build().also { player = it }
        p.setMediaItems(listOf(Song("now", "Now").toMediaItem()))
        container.player.testPlayer = p
        compose.setContent {
            val s by container.settings.stored.collectAsState()
            CompositionLocalProvider(LocalContainer provides container, LocalSongSelection provides selection, LocalRowMarks provides marks) {
                PrismTheme(s, artworkColor = null) {
                    CompositionLocalProvider(LocalAppSettings provides s) {
                        Box(Modifier.fillMaxSize()) {
                            SelectableSongs(liked) {
                                LazyColumn(Modifier.fillMaxSize(), state = list) { items(liked) { song -> SongRow(song) { played++ } } }
                            }
                            if (selection.selecting) SelectionBar(selection, Modifier.align(Alignment.BottomCenter))
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle {
            selection.start(liked[0], com.prism.music.ui.components.SelectScope().apply { songs = liked })
            selection.toggle(liked[1])
        }
        compose.waitForIdle()
        return p
    }

    /** A tap as a finger makes it: down, a pixel or two of movement, up. */
    private fun SemanticsNodeInteraction.fingerTap() {
        performTouchInput {
            down(center)
            advanceEventTime(30)
            moveBy(Offset(1f, 1f))
            advanceEventTime(30)
            up()
        }
        compose.waitForIdle()
    }

    private fun onBar(label: String) = compose.onNode(hasText(label) and hasClickAction() and hasAnyAncestor(hasTestTag("selectionBar")))

    private fun ExoPlayer.ids() = (0 until mediaItemCount).map { getMediaItemAt(it).mediaId }

    @Test fun playNextRunsOnAFingersTap() {
        val p = show()
        onBar(tr(R.string.play_next)).fingerTap()
        assertEquals(listOf("now", "liked0", "liked1"), p.ids())
        assertNull("done, so the picking ends", selection.picked)
    }

    @Test fun addToQueueRunsOnAFingersTap() {
        val p = show()
        onBar(tr(R.string.add_to_queue)).fingerTap()
        assertEquals(listOf("now", "liked0", "liked1"), p.ids())
        assertNull(selection.picked)
    }

    @Test fun theMoreButtonAndAllAndCloseTakeAFingersTap() {
        show()
        compose.onNode(hasTestTag(SelectionTags.MORE)).fingerTap()
        compose.onNode(hasTestTag(SelectionTags.MORE_MENU)).assertExists()
        onBar(tr(R.string.all)).fingerTap()
        assertEquals(liked.size, selection.picked!!.size)
        compose.onNode(hasContentDescription(tr(R.string.close)) and hasClickAction()).fingerTap()
        assertNull(selection.picked)
    }

    /** The Undo bar after a change to the look held its touches the same way. */
    @Test fun theUndoBarTakesAFingersTap() {
        var undone = 0
        compose.setContent {
            val s by container.settings.stored.collectAsState()
            CompositionLocalProvider(LocalContainer provides container) {
                PrismTheme(s, artworkColor = null) { CompositionLocalProvider(LocalAppSettings provides s) { LookUndoBar() } }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { container.looks.offerUndo("Corners") { undone++ } }
        // The bar leaves by itself after a few seconds: the clock stays short of that.
        compose.waitUntil(5_000) { compose.onAllNodes(hasText(tr(R.string.undo))).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText(tr(R.string.undo)) and hasClickAction()).fingerTap()
        assertEquals(1, undone)
    }

    /** What the bar took the changes for: nothing under it gets a touch that lands on it. */
    @Test fun aTouchOnTheBarStaysOffTheListUnderIt() {
        show()
        val count = compose.onNode(hasText(trp(R.plurals.n_songs_picked, 2)))
        count.fingerTap()
        count.performTouchInput { swipeUp(startY = center.y, endY = center.y - 600f) }
        compose.waitForIdle()
        assertEquals(setOf("liked0", "liked1"), selection.picked!!.keys)
        assertEquals(0, played)
        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(0, list.firstVisibleItemScrollOffset)
    }
}
