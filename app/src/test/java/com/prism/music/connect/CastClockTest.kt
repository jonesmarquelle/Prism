package com.prism.music.connect

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 1.8.9.5 I250: the lyrics' time while a Prism TV plays ([CastClock]), on its own: smooth between the TV's reports, small
 * differences taken up without a step or a step back, big ones jumped to, held while the TV is paused or loading.
 */
class CastClockTest {
    private val song = "aaaaaaaaaaa"

    /** Reads the clock every 10 ms from [from] to [to]: the largest step forward, and the largest step back (0 if none). */
    private fun steps(clock: CastClock, from: Long, to: Long, report: (Long) -> Unit = {}): Pair<Long, Long> {
        var last = clock.read(song, from)!!.ms
        var fwd = 0L
        var back = 0L
        var t = from
        while (t < to) {
            t += 10
            report(t)
            val now = clock.read(song, t)!!.ms
            fwd = maxOf(fwd, now - last)
            back = maxOf(back, last - now)
            last = now
        }
        return fwd to back
    }

    @Test fun betweenReportsItRunsOnWithTheClock() {
        val c = CastClock()
        c.report(song, 10_000, moving = true, now = 1_000)
        assertEquals(10_000L, c.read(song, 1_000)!!.ms)
        assertEquals(12_500L, c.read(song, 3_500)!!.ms)
        val (fwd, back) = steps(c, 1_000, 4_000)
        assertTrue("no step over 100 ms: $fwd", fwd <= 15)
        assertEquals(0L, back)
    }

    @Test fun smallCorrectionsEitherWayAreTakenUpWithoutAStepOrAStepBack() {
        val c = CastClock()
        c.report(song, 0, moving = true, now = 0)
        // The TV says where it is every 3 s, a little behind or ahead each time (its report's own delay, the phone's).
        val offsets = listOf(-120L, 90L, -60L, 200L, -250L, 40L)
        var i = 0
        val (fwd, back) = steps(c, 0, 18_000) { t ->
            if (t % 3_000 == 0L) c.report(song, t + offsets[i++ % offsets.size], moving = true, now = t)
        }
        assertEquals("never a step back on a small correction", 0L, back)
        assertTrue("no step over 100 ms (in 10 ms): $fwd", fwd <= 20)
        // And it does come round to the TV's place: a report 290 ms behind it (at most a quarter slower: 1.16 s), then on
        // with it.
        assertEquals(20_040L, c.read(song, 20_000)!!.ms)
        c.report(song, 20_000 - 250, moving = true, now = 20_000)
        assertTrue(c.read(song, 20_500)!!.rate == 0.75f)
        assertTrue(abs(c.read(song, 21_500)!!.ms - (21_500 - 250)) <= 2)
    }

    @Test fun aBigDifferenceIsJumpedTo() {
        val c = CastClock()
        c.report(song, 30_000, moving = true, now = 0)
        // A seek on the TV's remote, forward and back.
        c.report(song, 90_000, moving = true, now = 1_000)
        assertEquals(90_000L, c.read(song, 1_000)!!.ms)
        c.report(song, 5_000, moving = true, now = 2_000)
        assertEquals(5_000L, c.read(song, 2_000)!!.ms)
        assertEquals(5_500L, c.read(song, 2_500)!!.ms)
    }

    @Test fun pausedOrLoadingOnTheTvItWaitsAndPicksUpWithoutAStepBack() {
        val c = CastClock()
        c.report(song, 40_000, moving = true, now = 0)
        // The TV loading again 150 ms behind the clock: held where the lyrics are, not taken back.
        c.report(song, 40_850, moving = false, now = 1_000)
        val held = c.read(song, 1_000)!!
        assertFalse(held.moving)
        assertEquals(41_000L, held.ms)
        assertEquals(41_000L, c.read(song, 2_000)!!.ms)
        // On again: the lyrics move on from where they are, a little slower till the TV's place is reached.
        c.report(song, 40_850, moving = true, now = 2_000)
        val on = c.read(song, 2_000)!!
        assertTrue(on.moving)
        assertEquals(41_000L, on.ms)
        assertTrue("slower for a moment: ${on.rate}", on.rate < 1f)
        val (_, back) = steps(c, 2_000, 4_000)
        assertEquals(0L, back)
        assertTrue(abs(c.read(song, 4_000)!!.ms - 42_850) <= 10)
        // Paused on the phone: held; played again: on from there.
        c.setMoving(false, 5_000)
        assertEquals(c.read(song, 5_000)!!.ms, c.read(song, 6_000)!!.ms)
        c.setMoving(true, 6_000)
        assertEquals(c.read(song, 6_000)!!.ms + 500, c.read(song, 6_500)!!.ms)
    }

    @Test fun anotherSongOrALongSilenceIsNotTrusted() {
        val c = CastClock()
        c.report(song, 1_000, moving = true, now = 0)
        assertNull(c.read("bbbbbbbbbbb", 100))
        assertNull(c.read(null, 100))
        assertNotNull(c.read(song, CastClock.STALE_MS))
        assertNull("not heard of for a while: the phone's own playhead then", c.read(song, CastClock.STALE_MS + 1))
        // A new song set by the phone (picked here), waiting for the TV.
        c.set("bbbbbbbbbbb", 0, moving = false, now = 10_000)
        assertNull(c.read(song, 10_000))
        assertEquals(0L, c.read("bbbbbbbbbbb", 11_000)!!.ms)
        c.clear()
        assertNull(c.read("bbbbbbbbbbb", 11_000))
    }

    @Test fun playOrPauseOnThePhoneDoesNotBringBackAClockTheTvWentQuietOn() {
        val c = CastClock()
        c.report(song, 1_000, moving = true, now = 0)
        assertNull(c.read(song, CastClock.STALE_MS + 1))
        c.setMoving(false, CastClock.STALE_MS + 1_000)
        assertNull("still the phone's own playhead after a pause", c.read(song, CastClock.STALE_MS + 1_000))
        c.setMoving(true, CastClock.STALE_MS + 2_000)
        assertNull("and after play", c.read(song, CastClock.STALE_MS + 2_000))
        // The TV heard from again: its place.
        c.report(song, 9_000, moving = true, now = CastClock.STALE_MS + 3_000)
        assertEquals(9_000L, c.read(song, CastClock.STALE_MS + 3_000)!!.ms)
    }
}
