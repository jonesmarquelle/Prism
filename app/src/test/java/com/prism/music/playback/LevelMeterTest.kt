package com.prism.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** 1.8.8.5: the level a skip-blend matches the chosen song to ([LevelMeter]). */
class LevelMeterTest {
    private val rate = 48_000

    /** [ms] of a sine at [amp], fed in 10 ms buffers (stereo). */
    private fun feed(l: LevelMeter.Level, amp: Double, ms: Int) {
        val n = rate / 100
        repeat(ms / 10) {
            var sum = 0.0
            for (i in 0 until n) { val x = amp * sin(2 * PI * 440 * i / rate); sum += 2 * x * x }
            l.add(sum, 2 * n, 0.01)
        }
    }

    @Test fun notGivenUntilIt_sHeardAMoment() {
        val l = LevelMeter.Level()
        assertTrue(l.db.isNaN())
        feed(l, 0.5, 100)
        assertTrue(l.db.isNaN())
        feed(l, 0.5, 100)
        assertTrue(!l.db.isNaN())
    }

    @Test fun aSineIsItsRmsLevel() {
        val l = LevelMeter.Level()
        feed(l, 0.5, 2_000)
        // A sine's RMS is amp / sqrt 2: 0.354, -9.03 dBFS.
        assertEquals(-9.03f, l.db, 0.1f)
    }

    @Test fun itFollowsAChangeWithinAFewTenthsOfASecond() {
        val l = LevelMeter.Level()
        feed(l, 0.05, 2_000) // -29 dBFS
        feed(l, 0.5, 1_200)  // to -9
        assertEquals(-9.03f, l.db, 0.5f)
    }

    /** [ms] of buffers whose loudest sample is [top] (10 ms each, [amp]'s RMS). */
    private fun feedPeaks(l: LevelMeter.Level, amp: Double, top: Double, ms: Int) {
        val n = rate / 100
        repeat(ms / 10) { l.add(2 * n * amp * amp / 2, 2 * n, 0.01, top) }
    }

    @Test fun itHoldsThePeakAndLetsGoSlowly() {
        // C14 (1.8.9.5 check): the skip-blend keeps two players' peaks under full scale together.
        val l = LevelMeter.Level()
        assertTrue(l.peak.isNaN())
        feedPeaks(l, 0.3, 0.98, 500)
        assertEquals(0.98f, l.peak, 1e-4f)
        // A quiet stretch: the peak is held whole a second later (it covers the sound waiting in the player) ...
        feedPeaks(l, 0.05, 0.1, 1_000)
        assertEquals(0.98f, l.peak, 1e-4f)
        // ... let go slowly once the hold is over, never a step down ...
        var last = l.peak
        repeat(150) {
            feedPeaks(l, 0.05, 0.1, 10)
            assertTrue("went up: ${l.peak} after $last", l.peak <= last + 1e-6f)
            assertTrue("a step down: ${l.peak} after $last", last - l.peak < 0.02f)
            last = l.peak
        }
        assertTrue("not let go: $last", last < 0.9f)
        // ... and a louder one is taken at once.
        feedPeaks(l, 0.3, 1.0, 10)
        assertEquals(1f, l.peak, 1e-4f)
        l.clear()
        assertTrue(l.peak.isNaN())
    }

    @Test fun aPeakStillWaitingInTheAudioTracksBufferCountsWhole() {
        // 1.9.0 check, C14 evening: the meter sees each buffer as it goes into the audio track, about 0.25 s before it's
        // heard on the A16 (Media3 keeps 0.25 to 0.75 s there). A peak that decayed meanwhile was taken at 85 % of its size
        // the moment it was heard, so the skip-blend let two loud masters sum to 1.175 (+1.4 dBFS on Pendulum).
        for (leadMs in listOf(250, 500, 750)) {
            val l = LevelMeter.Level()
            feedPeaks(l, 0.3, 0.6, 500)
            feedPeaks(l, 0.3, 1.0, 10)
            // What went in after the peak, still in the buffer when the peak is heard.
            feedPeaks(l, 0.3, 0.6, leadMs)
            assertEquals("$leadMs ms behind", 1f, l.peak, 1e-4f)
        }
        // At twice the speed the same buffer holds twice the music: still covered.
        val l = LevelMeter.Level()
        feedPeaks(l, 0.3, 1.0, 200)
        feedPeaks(l, 0.3, 0.6, 1_490)
        assertEquals(1f, l.peak, 1e-4f)
    }

    @Test fun aFlushStartsAfresh() {
        val l = LevelMeter.Level()
        feed(l, 0.5, 1_000)
        l.clear()
        assertTrue(l.db.isNaN())
    }
}
