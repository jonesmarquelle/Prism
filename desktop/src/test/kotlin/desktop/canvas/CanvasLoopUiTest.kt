package desktop.canvas

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.ui.components.LocalHiddenByPlayer
import desktop.video.TestMedia
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

/** B29: a canvas loops from a made-up clip (no network), in the cover's place and behind a wide window. */
class CanvasLoopUiTest {
    @get:Rule val rule = createComposeRule()

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!what() && System.currentTimeMillis() < end) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(5) }
    }

    @Test
    fun aSquareLoopShowsWholeBesideABlurredCopyInAWideWindow() {
        val ready = AtomicReference<Boolean?>(null)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CanvasLoop(
                CanvasArtwork(url = TestMedia.square.absolutePath), isPlaying = true,
                Modifier.size(640.dp, 360.dp), place = CanvasPlace.WINDOW, panelX = 0.5f, onReady = { ready.set(it) },
            )
        }
        waitFor { ready.get() != null }
        assertEquals(true, ready.get())
        rule.mainClock.advanceTimeBy(600)
        assertEquals(1, rule.onAllNodesWithTag("canvas_panel").fetchSemanticsNodes().size)
        assertEquals(1, rule.onAllNodesWithTag("canvas_surround").fetchSemanticsNodes().size)
    }

    @Test
    fun aWideLoopFillsTheWindow() {
        val ready = AtomicReference<Boolean?>(null)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CanvasLoop(
                CanvasArtwork(url = TestMedia.mp4.absolutePath), isPlaying = true,
                Modifier.size(480.dp, 360.dp), place = CanvasPlace.WINDOW, onReady = { ready.set(it) },
            )
        }
        waitFor { ready.get() != null }
        assertEquals(true, ready.get())
        assertTrue(rule.onAllNodesWithTag("canvas_panel").fetchSemanticsNodes().isEmpty())
        assertEquals(1, rule.onAllNodesWithTag("canvas_loop_window").fetchSemanticsNodes().size)
    }

    @Test
    fun aGoneLinkFallsBackThenLeavesTheStillCover() {
        val ready = AtomicReference<Boolean?>(null)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CanvasLoop(
                CanvasArtwork(url = "C:/no/such/loop.mp4", fallbackUrl = TestMedia.upright.absolutePath), isPlaying = true,
                Modifier.size(200.dp, 200.dp), onReady = { ready.set(it) },
            )
        }
        waitFor { ready.get() != null }
        assertEquals("the upright fallback played", true, ready.get())

        val none = AtomicReference<Boolean?>(null)
        rule.setContent {
            CanvasLoop(CanvasArtwork(url = "C:/no/such/loop.mp4"), isPlaying = true, Modifier.size(200.dp, 200.dp), onReady = { none.set(it) })
        }
        waitFor { none.get() != null }
        assertEquals(false, none.get())
        // Its picture goes at the next frame drawn: the still cover under it stays.
        waitFor { rule.onAllNodesWithTag("canvas_loop_cover").fetchSemanticsNodes().isEmpty() }
        assertTrue(rule.onAllNodesWithTag("canvas_loop_cover").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun aHiddenWindowShowsAFrameButDoesNotMove() {
        val ready = AtomicReference<Boolean?>(null)
        rule.mainClock.autoAdvance = false
        rule.setContent {
            CompositionLocalProvider(LocalHiddenByPlayer provides { true }) {
                CanvasLoop(CanvasArtwork(url = TestMedia.mp4.absolutePath), isPlaying = true, Modifier.size(200.dp, 200.dp), onReady = { ready.set(it) })
            }
        }
        waitFor { ready.get() != null }
        assertEquals("a first frame still shows (${CanvasLoopStats.lastError})", true, ready.get())
        assertFalse(canvasMoves(shown = false, hold = false, reduceMotion = false, pausedLong = false))
    }
}
