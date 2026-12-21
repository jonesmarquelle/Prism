package com.prism.music.playback

import android.view.KeyEvent
import androidx.media3.common.C
import com.prism.music.playback.CarHoldSeek.Companion.holdSeekDelta
import com.prism.music.playback.CarHoldSeek.Companion.isCarHold
import com.prism.music.playback.CarHoldSeek.Companion.target
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I297 (1.8.9.6, #812): holding the car's next / previous skipped song after song. The rules that tell a hold from a
 * press, and where a hold's seek lands ([CarHoldSeek]); the service's use of them is in [CarHoldSeekServiceTest].
 */
class CarHoldSeekTest {
    private val next = KeyEvent.KEYCODE_MEDIA_NEXT
    private val previous = KeyEvent.KEYCODE_MEDIA_PREVIOUS
    private val bt = "com.android.bluetooth/1002"

    /**
     * Fix after review: a source that sends presses alone, with no release (Media3's notification buttons send each tap
     * as a lone ACTION_DOWN), was "still down" at its next tap up to 2 s later, so a second tap seeked. Only a source
     * that has sent a release can be still down; taps a second apart always skip.
     */
    @Test fun pressesWithNoReleasesAreNeverStillDown() {
        val h = CarHoldSeek()
        val app = "com.example.remote/10123"
        assertNull(h.key(app, next, true, 0, 1_000, true, 10)!!.seekMs)
        assertNull("1 s later: a skip", h.key(app, next, true, 0, 2_000, true, 10)!!.seekMs)
        assertNull("600 ms later: still a skip", h.key(app, next, true, 0, 2_600, true, 10)!!.seekMs)
        assertNull(h.key(app, previous, true, 0, 3_600, true, 10)!!.seekMs)
        assertNull(h.key(app, previous, true, 0, 4_500, true, 10)!!.seekMs)
        // A source's releases are its own: another's don't make this one "still down".
        h.key(bt, next, true, 0, 5_000, true, 10)
        h.key(bt, next, false, 0, 5_100, true, 10)
        assertNull(h.key(app, next, true, 0, 5_200, true, 10)!!.seekMs)
        assertNull(h.key(app, next, true, 0, 5_900, true, 10)!!.seekMs)
        // Bluetooth, once it has sent a release, is still down until its next release (within the limit).
        h.key(bt, next, true, 0, 9_000, true, 10)
        assertEquals(10_000L, h.key(bt, next, true, 0, 9_800, true, 10)!!.seekMs)
        assertTrue(CarHoldSeek.STILL_DOWN_MS < 2_000)
    }

    @Test fun anotherKeyStartsOver() {
        val h = CarHoldSeek()
        h.key(bt, next, true, 0, 1_000, true, 10)
        assertNull("play / pause is left alone", h.key(bt, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, true, 0, 1_100, true, 10))
        assertNull("and ends the run: the next press is a press", h.key(bt, next, true, 0, 1_200, true, 10)!!.seekMs)
    }

    @Test fun aSongStillLoadingUsesItsOwnLengthAndWithNoneAForwardHoldStays() {
        assertEquals(200_000L, CarHoldSeek.lengthMs(C.TIME_UNSET, 200_000))
        assertEquals(180_000L, CarHoldSeek.lengthMs(180_000, 200_000))
        assertEquals(0L, CarHoldSeek.lengthMs(C.TIME_UNSET, 0))
        assertEquals(44_000L, target(40_000, 10_000, CarHoldSeek.lengthMs(C.TIME_UNSET, 45_000)))
        assertEquals("length unknown: a forward hold stays", 30_000L, target(30_000, 10_000, 0))
        assertEquals("and a backward one still goes back", 20_000L, target(30_000, -10_000, 0))
    }

    @Test fun aKeysRepeatSeeksByTheHoldStepAndAFirstPressDoesNot() {
        assertEquals(10_000L, holdSeekDelta(next, repeatCount = 1, on = true, stepSeconds = 10))
        assertEquals(10_000L, holdSeekDelta(next, repeatCount = 7, on = true, stepSeconds = 10))
        assertNull("a single press still skips", holdSeekDelta(next, repeatCount = 0, on = true, stepSeconds = 10))
        assertEquals(-10_000L, holdSeekDelta(previous, repeatCount = 1, on = true, stepSeconds = 10))
        assertEquals(5_000L, holdSeekDelta(KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, 2, true, 5))
        assertEquals(-5_000L, holdSeekDelta(KeyEvent.KEYCODE_MEDIA_REWIND, 2, true, 5))
        assertEquals(20_000L, holdSeekDelta(KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, 1, true, 20))
        assertNull("play/pause is no hold", holdSeekDelta(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 3, true, 10))
        // Prism's own hold step set to Off: the car's hold still seeks, by the default step.
        assertEquals(10_000L, holdSeekDelta(next, 1, on = true, stepSeconds = 0))
    }

    @Test fun switchOffNothingSeeks() {
        assertNull(holdSeekDelta(next, repeatCount = 1, on = false, stepSeconds = 10))
        val h = CarHoldSeek()
        assertNull(h.command("car/1", true, 1_000, on = false, stepSeconds = 10).seekMs)
        val second = h.command("car/1", true, 1_300, on = false, stepSeconds = 10)
        assertTrue("still seen as a hold, for the log", second.hold)
        assertNull("but it skips, as before", second.seekMs)
        assertNull(h.key(bt, next, down = true, repeatCount = 0, nowMs = 5_000, on = false, stepSeconds = 10)!!.seekMs)
        assertNull(h.key(bt, next, down = true, repeatCount = 1, nowMs = 5_100, on = false, stepSeconds = 10)!!.seekMs)
    }

    @Test fun theTimingRule() {
        assertTrue(isCarHold(1_000, 1_300))
        assertTrue(isCarHold(1_000, 1_400))
        assertFalse(isCarHold(1_000, 1_401))
        assertFalse(isCarHold(1_000, 1_600))
        assertFalse("a clock gone back is no hold", isCarHold(1_000, 900))
        assertFalse("nothing before", isCarHold(Long.MIN_VALUE, 1_000))
    }

    @Test fun aCarsNextsCloseTogetherAreAHoldFromTheSecondOn() {
        val h = CarHoldSeek()
        val first = h.command("gearhead/1", forward = true, nowMs = 10_000, on = true, stepSeconds = 10)
        assertFalse(first.hold); assertNull("the first skips", first.seekMs)
        assertEquals(10_000L, h.command("gearhead/1", true, 10_300, true, 10).seekMs)
        // And on while they keep coming that fast (each counts from the one before).
        assertEquals(10_000L, h.command("gearhead/1", true, 10_650, true, 10).seekMs)
        assertEquals(10_000L, h.command("gearhead/1", true, 11_000, true, 10).seekMs)
        // Let go: the next press, later, skips again.
        assertNull(h.command("gearhead/1", true, 11_600, true, 10).seekMs)
        // Previous goes back by the step.
        h.command("gearhead/1", false, 20_000, true, 10)
        assertEquals(-10_000L, h.command("gearhead/1", false, 20_250, true, 10).seekMs)
    }

    @Test fun pressesFarApartOrDifferentAreNoHold() {
        val h = CarHoldSeek()
        h.command("gearhead/1", true, 10_000, true, 10)
        val late = h.command("gearhead/1", true, 10_600, true, 10)
        assertFalse(late.hold); assertNull(late.seekMs); assertEquals(600L, late.gapMs)
        // Next then previous: two presses, not a hold.
        assertNull(h.command("gearhead/1", false, 10_800, true, 10).seekMs)
        // The same from another car controller: not a hold of this one.
        assertNull(h.command("other/2", false, 10_900, true, 10).seekMs)
    }

    @Test fun bluetoothKeysAHoldIsARepeatAPressWhileStillDownOrAQuickPressAgain() {
        val h = CarHoldSeek()
        // Android's own key repeat.
        assertNull(h.key(bt, next, true, 0, 1_000, true, 10)!!.seekMs)
        assertEquals(10_000L, h.key(bt, next, true, 1, 1_050, true, 10)!!.seekMs)
        assertNull("a release only ends it", h.key(bt, next, false, 0, 1_500, true, 10))
        // AVRCP: "pressed" again and again (repeat count 0, no release between), even slower than the window.
        assertNull(h.key(bt, next, true, 0, 5_000, true, 10)!!.seekMs)
        val again = h.key(bt, next, true, 0, 5_900, true, 10)!!
        assertEquals(10_000L, again.seekMs)
        assertEquals("pressed again while still down", again.why)
        // AVRCP as press-release pairs, quick.
        h.key(bt, next, false, 0, 6_000, true, 10)
        assertEquals(10_000L, h.key(bt, next, true, 0, 6_200, true, 10)!!.seekMs)
        h.key(bt, next, false, 0, 6_250, true, 10)
        // A press after a release, later: a skip.
        assertNull(h.key(bt, next, true, 0, 7_000, true, 10)!!.seekMs)
        // A lost release: no hold after the still-down limit.
        assertNull(h.key(bt, next, true, 0, 7_000 + CarHoldSeek.STILL_DOWN_MS + 1, true, 10)!!.seekMs)
        // Another key in between starts over.
        h.key(bt, previous, true, 0, 20_000, true, 10)
        assertNull(h.key(bt, next, true, 0, 20_100, true, 10)!!.seekMs)
        // Previous held goes back.
        h.key(bt, previous, true, 0, 30_000, true, 10)
        assertEquals(-10_000L, h.key(bt, previous, true, 1, 30_400, true, 10)!!.seekMs)
        // Keys that aren't next / previous are left alone.
        assertNull(h.key(bt, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, true, 1, 31_000, true, 10))
    }

    @Test fun aSeekStaysInsideTheSong() {
        assertEquals(40_000L, target(30_000, 10_000, 200_000))
        assertEquals("never before the start", 0L, target(4_000, -10_000, 200_000))
        assertEquals("never past a second before the end", 199_000L, target(195_000, 10_000, 200_000))
        assertEquals("a forward hold never moves back", 199_500L, target(199_500, 10_000, 200_000))
        assertEquals("length unknown: a forward hold stays", 30_000L, target(30_000, 10_000, C.TIME_UNSET))
        assertEquals(0L, target(3_000, -10_000, C.TIME_UNSET))
    }
}
