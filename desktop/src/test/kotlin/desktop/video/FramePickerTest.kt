package desktop.video

import desktop.video.FramePicker.Pick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FramePickerTest {
    @Test
    fun showsTheNewestFrameDueAndDropsTheOnesPassed() {
        assertEquals(Pick(drop = 2, show = true), FramePicker.pick(listOf(0, 40, 80, 120), clockMs = 90, shownMs = null, seeking = false))
    }

    @Test
    fun waitsForAFrameNotYetDue() {
        assertEquals(Pick(), FramePicker.pick(listOf(120, 160), clockMs = 90, shownMs = 80, seeking = false))
    }

    @Test
    fun aFrameAScreenFrameEarlyCountsAsDue() {
        assertEquals(Pick(drop = 0, show = true), FramePicker.pick(listOf(95, 135), clockMs = 90, shownMs = 55, seeking = false))
    }

    @Test
    fun theClockGoingBackSeeks() {
        // A seek back in the song: everything decoded is in the future.
        assertEquals(Pick(drop = 3, seekTo = 1_000), FramePicker.pick(listOf(30_000, 30_040, 30_080), clockMs = 1_000, shownMs = 29_960, seeking = false))
    }

    @Test
    fun aDecoderFarBehindSeeksAhead() {
        assertEquals(Pick(drop = 2, seekTo = 60_000), FramePicker.pick(listOf(10_000, 10_040), clockMs = 60_000, shownMs = 9_960, seeking = false))
    }

    @Test
    fun nothingDecodedAndTheClockFarAwaySeeks() {
        assertEquals(Pick(seekTo = 5_000), FramePicker.pick(emptyList(), clockMs = 5_000, shownMs = 1_000, seeking = false))
        assertEquals(Pick(), FramePicker.pick(emptyList(), clockMs = 1_100, shownMs = 1_000, seeking = false))
    }

    @Test
    fun neverAsksTwiceWhileSeeking() {
        assertEquals(Pick(), FramePicker.pick(emptyList(), clockMs = 5_000, shownMs = 1_000, seeking = true))
        assertEquals(Pick(), FramePicker.pick(listOf(30_000), clockMs = 1_000, shownMs = null, seeking = true))
    }

    @Test
    fun loopClockOnlyRunsWhileRunning() {
        var t = 0L
        val c = LoopClock { t }
        assertEquals(0, c.timeMs())
        c.run(); t += 500_000_000
        assertEquals(500, c.timeMs())
        c.hold(); t += 2_000_000_000
        assertEquals("held while hidden", 500, c.timeMs())
        assertFalse(c.running)
        c.run(); t += 250_000_000
        assertEquals(750, c.timeMs())
        c.reset()
        assertEquals(0, c.timeMs())
        assertTrue(c.running)
    }
}
