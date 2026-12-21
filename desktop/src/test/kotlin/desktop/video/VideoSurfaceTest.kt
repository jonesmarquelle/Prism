package desktop.video

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class VideoSurfaceTest {
    @get:Rule val rule = createComposeRule()

    @Test
    fun cropKeepsTheMiddleOfAWidePictureInASquare() {
        val (src, dst) = videoRects(1920, 1080, 400f, 400f, VideoFit.CROP)
        assertEquals(420f, src.left, 0.01f)
        assertEquals(1080f, src.width, 0.01f)
        assertEquals(1080f, src.height, 0.01f)
        assertEquals(400f, dst.width, 0.01f)
    }

    @Test
    fun cropOfAnUprightLoopInAWideBoxTakesABand() {
        val (src, _) = videoRects(1080, 1920, 1600f, 900f, VideoFit.CROP, focusY = 0.5f)
        assertEquals(1080f, src.width, 0.01f)
        assertEquals(607.5f, src.height, 0.01f)
        assertEquals((1920 - 607.5f) / 2, src.top, 0.01f)
    }

    @Test
    fun fitShowsItWholeInTheMiddle() {
        val (src, dst) = videoRects(1080, 1920, 1600f, 900f, VideoFit.FIT)
        assertEquals(1080f, src.width, 0.01f)
        assertEquals(900f, dst.height, 0.01f)
        assertEquals(506.25f, dst.width, 0.01f)
        assertEquals((1600 - 506.25f) / 2, dst.left, 0.01f)
    }

    @Test
    fun theClockPicksTheFrameNotTheDecoder() {
        val shown = CopyOnWriteArrayList<Long>()
        var clock = 0L
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = false).use { stream ->
            rule.mainClock.autoAdvance = false
            rule.setContent {
                VideoSurface(stream, clock = { clock }, running = true, modifier = Modifier.size(160.dp, 120.dp), onFrame = { shown += it.timeMs })
            }
            fun frames(until: () -> Boolean) {
                val end = System.currentTimeMillis() + 10_000
                while (!until() && System.currentTimeMillis() < end) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(4) }
            }
            frames { shown.isNotEmpty() }
            assertEquals("the first frame, at 0", 0L, shown.first())
            // The clock holds: no newer frame shows however long the decoder has been ready.
            repeat(60) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(4) }
            assertEquals(listOf(0L), shown.toList())
            // The clock jumps ahead (a seek in the song): the picture follows there.
            clock = 2_000
            frames { shown.last() >= 1_960 }
            assertTrue("followed to ${shown.last()}", shown.last() in 1_960..2_008)
            // It runs on: frames follow at the video's rate.
            clock = 2_400
            frames { shown.last() >= 2_400 - 40 }
            assertTrue(shown.last() in 2_360..2_408)
        }
    }
}
