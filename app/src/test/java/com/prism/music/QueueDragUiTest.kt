package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.player.InlineQueue
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The queue itself with a finger on a drag handle:
 * - I116 (#678): held at the bottom, the list scrolls and the song goes on to the end; held at the top, back up. It used
 *   to stop at the screen's edge (and dragging upward ended short).
 * - I113 (#677): a queued song dragged below a playlist song leaves "Next in queue".
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class QueueDragUiTest {
    @get:Rule val compose = createComposeRule()
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val list = (0 until 30).map { Song("s$it", "Song $it") }

    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        settled { it.behavior.addToQueue == AddToQueue.AT_THE_END }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.userQueued.value = emptySet()
        c.player.playQueue(list, 0, QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest"))
        c.player.refreshForTest()
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        c.queue.userQueued.value = emptySet()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    private fun show() {
        compose.setContent {
            CompositionLocalProvider(LocalContainer provides c) {
                PrismTheme(AppSettings(), artworkColor = null) {
                    Box(Modifier.height(600.dp)) { InlineQueue(onRevealPlayer = {}, onHidePlayer = {}) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun ids() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }

    /** The drag handles on screen, top to bottom. */
    private fun handles() = compose.onAllNodesWithContentDescription(tr(R.string.drag_to_reorder), useUnmergedTree = true)

    /** Takes handle [n], carries it to [toY] (root px), holds it there for [frames], then lets go. */
    private fun dragHandle(n: Int, toY: (Float) -> Float, frames: Int) {
        val node = handles()[n].fetchSemanticsNode()
        val from = node.boundsInRoot.center
        val height = compose.onRoot().fetchSemanticsNode().size.height.toFloat()
        val to = toY(height)
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(from) }
        val steps = 20
        for (i in 1..steps) {
            compose.onRoot().performTouchInput { moveTo(androidx.compose.ui.geometry.Offset(from.x, from.y + (to - from.y) * i / steps)) }
            compose.mainClock.advanceTimeByFrame()
        }
        repeat(frames) { compose.mainClock.advanceTimeByFrame() }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        c.player.refreshForTest()
        compose.waitForIdle()
    }

    @Test fun i116HeldAtTheBottomTheSongReachesTheEndAndHeldAtTheTopItComesBack() {
        show()
        assertTrue("the end isn't on screen to begin with", compose.onAllNodesWithText("Song 29").isEmpty())
        dragHandle(0, toY = { it - 4f }, frames = 400)
        assertEquals("carried to the last place", "s1", ids().last())
        // Now from the bottom of the list back to the top.
        // Let go with the finger at the foot, the song sits in its last place just below the screen: scroll to it.
        repeat(2) { compose.onRoot().performTouchInput { swipeUp(startY = height * 0.7f, endY = height * 0.2f) } }
        compose.waitForIdle()
        val shown = compose.onRoot().fetchSemanticsNode().size.height
        val last = handles().fetchSemanticsNodes().indexOfLast { it.boundsInRoot.center.y in 1f..(shown - 20f) }
        dragHandle(last, toY = { 60f }, frames = 400)
        assertEquals("s1", ids()[1])
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithText(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes()

    @Test fun i113AQueuedSongDraggedBelowAPlaylistSongLeavesTheQueue() {
        c.player.addToQueue(Song("x", "X"))
        // At the end as it comes: bring it up next, as Play next would.
        c.player.moveNext(listOf(player.mediaItemCount - 1))
        c.player.refreshForTest()
        show()
        compose.onNodeWithText(tr(R.string.next_in_queue)).assertExists()
        assertEquals(listOf("s0", "x", "s1"), ids().take(3))
        val first = handles()[0].fetchSemanticsNode().boundsInRoot.center.y
        val second = handles()[1].fetchSemanticsNode().boundsInRoot.center.y
        // Past the heading and the first playlist song.
        dragHandle(0, toY = { second + (second - first) * 0.2f }, frames = 5)
        assertEquals(listOf("s0", "s1", "x"), ids().take(3))
        assertTrue("x is no longer queued", "x" !in c.queue.userQueued.value)
    }

    /**
     * I199 (#734): the dragged row follows the finger. At every frame of a slow drag down (rows trade places on the way),
     * the grabbed song (the fourth handle: Song 4) keeps the offset to the pointer it had at the start, within 4 dp.
     */
    @Test fun i199TheDraggedRowFollowsTheFingerWithin4dp() {
        show()
        val density = compose.density.density
        val grab = handles()[3].fetchSemanticsNode().boundsInRoot.center
        val rowPx = handles()[4].fetchSemanticsNode().boundsInRoot.center.y - grab.y
        fun songY() = compose.onNode(androidx.compose.ui.test.hasText("Song 4")).fetchSemanticsNode().boundsInRoot.center.y
        val held = songY() - grab.y
        val strays = ArrayList<Float>()
        compose.mainClock.autoAdvance = false
        compose.onRoot().performTouchInput { down(grab) }
        var y = grab.y
        while (y < grab.y + rowPx * 2.4f) {
            y += 3f
            val at = y
            compose.onRoot().performTouchInput { moveTo(androidx.compose.ui.geometry.Offset(grab.x, at)) }
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            strays.add(kotlin.math.abs(songY() - at - held))
        }
        compose.onRoot().performTouchInput { up() }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        val worst = strays.max() / density
        assertTrue("the row strayed $worst dp from the finger; per step (dp): " + strays.map { (it / density).toInt() }, worst <= 4f)
    }
}
