package com.prism.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I310 (GitHub #825): a crackle a few seconds after a slower-to-faster (tempo-matched) blend. The next song eased back to
 * its own speed with a new speed every 100 ms for 4 s; Media3 drains and restarts its time-stretch at every change, so
 * ~40 joins came in a row. Now it eases back in a few even steps.
 */
class MixSettleTest {
    /** The speeds the settle sets, read every 100 ms as the engine's loop does (a new one only when it changes). */
    private fun speedsSet(from: Float): List<Float> {
        val set = ArrayList<Float>()
        var now = from
        for (t in 0L..4_000L step 100) {
            val s = MixEngine.settleSpeed(from, t)
            if (s != now) { set += s; now = s }
        }
        return set
    }

    @Test fun easesBackInAFewStepsNotForty() {
        for (from in listOf(1.06f, 0.94f, 1.03f)) {
            val set = speedsSet(from)
            // The old glide, a new speed every 100 ms: 40 changes. Now one per step.
            assertEquals("from $from: $set", MixEngine.SETTLE_STEPS, set.size)
            assertEquals("ends at its own speed", 1f, set.last())
        }
    }

    @Test fun eachStepIsEvenAndHeadsOneWay() {
        val set = listOf(1.06f) + speedsSet(1.06f)
        for (i in 1 until set.size) {
            val d = set[i - 1] - set[i]
            assertTrue("steps down only: $set", d > 0f)
            assertEquals("even steps: $set", 0.06f / MixEngine.SETTLE_STEPS, d, 1e-4f)
        }
    }

    @Test fun holdsTheBlendSpeedForTheFirstStepAndIsDoneBySettleEnd() {
        assertEquals(1.06f, MixEngine.settleSpeed(1.06f, 0), 0f)
        assertEquals(1.06f, MixEngine.settleSpeed(1.06f, 999), 0f)
        assertEquals(1f, MixEngine.settleSpeed(1.06f, 4_000), 0f)
        assertEquals(1f, MixEngine.settleSpeed(1.06f, 9_000), 0f)
        assertEquals(1.06f, MixEngine.settleSpeed(1.06f, -5), 0f)
    }

    @Test fun leadInReadingsAreWordedForDiagnostics() {
        assertEquals("tail -199 ms off (shifted 40 ms), 2650 ms to the blend", MixEngine.leadInReading(-199, 40, 2650))
        assertEquals("tail 3 ms off (shifted ? ms), 900 ms to the blend", MixEngine.leadInReading(3, null, 900))
    }

    @Test fun anOutputChangeSaysItsRouteAndTheTracksBuffer() {
        // 96000 bytes of 16-bit stereo at 48 kHz (the reporter's track): 500 ms.
        assertEquals(500L, AudioDiagnostics.bufferMs(96_000, 48_000, 4))
        assertEquals(null, AudioDiagnostics.bufferMs(96_000, 48_000, 0))
        assertEquals(
            "now Bluetooth A2DP 'ROAR 3' out #3111; route A2DP; AudioTrack buffer 500 ms (output latency not readable)",
            AudioDiagnostics.routeLine("Bluetooth A2DP 'ROAR 3' out #3111", a2dp = true, bufferMs = 500),
        )
        assertTrue(AudioDiagnostics.routeLine("speaker 'X' out #3", a2dp = false, bufferMs = null).contains("route not A2DP; AudioTrack buffer unknown"))
    }
}
