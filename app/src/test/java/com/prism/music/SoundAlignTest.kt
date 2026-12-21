package com.prism.music

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.prism.music.playback.ShiftProcessor
import com.prism.music.playback.SoundAlign
import com.prism.music.playback.SoundAligner
import com.prism.music.playback.SoundProbe
import com.prism.music.playback.SoundRing
import com.prism.music.playback.SoundWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * #761 / #658 (1.8.9.5): "a short rewind ~14 s before the end of a fast song", with every crossfade type. Measured on the
 * A16: after a seek inside a playing song, the phone's Opus decoder plays 68–79 ms ahead of the place the player reports,
 * while the blend's second player (freshly started) is right. Their positions agreed, so the hand-over replayed ~70 ms.
 * The sound itself is compared now: these check that comparison finds the real gap, and says nothing when it can't tell.
 */
class SoundAlignTest {
    private val rate = 48_000

    /** Music-like sound at frame [g] of the song: a tone over noise that never repeats, coming and going in level. */
    private fun content(g: Long): Float {
        var h = g * -7046029254386353131L
        h = h xor (h ushr 29); h *= -4658895280553007687L; h = h xor (h ushr 32)
        val noise = ((h and 0xFFFF).toFloat() / 0xFFFF - 0.5f)
        val level = 0.5f + 0.4f * sin(2 * PI * g / rate * 1.7).toFloat()
        return (0.8f * noise * level + 0.02f * sin(2 * PI * 220.0 * g / rate).toFloat())
    }

    /** [seconds] of stereo 16-bit sound, frame k being [at] (k). */
    private fun pcm(seconds: Double, at: (Long) -> Float): ByteBuffer {
        val frames = (seconds * rate).toInt()
        val b = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        for (k in 0 until frames) {
            val s = (at(k.toLong()).coerceIn(-1f, 1f) * 32767).toInt().toShort()
            b.putShort(s); b.putShort(s)
        }
        b.flip()
        return b
    }

    /** A ring armed from a flush at [fromMs], fed [seconds] of sound whose frame k is the song's frame [first] + k. */
    private fun ring(fromMs: Long, seconds: Double, first: Long, armed: Boolean = true) = SoundRing().apply {
        this.armed = armed
        reset(fromMs * 1000, rate)
        add(pcm(seconds) { content(first + it) }, false, 2)
    }

    private fun frames(ms: Long) = ms * rate / 1000

    /**
     * The main player seeked to 183 s plays the song from 70 ms further on than it says (the A16's decoder); the second
     * player, made at 189 s, is right. The sound shows the main one 70 ms ahead: the tail is that much further behind.
     */
    @Test
    fun aMainPlayer70MsAheadOfItsPlaceIsFound() {
        val main = ring(183_000, 12.0, frames(183_070))
        val tail = ring(189_000, 5.0, frames(189_000))
        val lag = SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!)
        assertNotNull(lag)
        assertEquals(-70.0, lag!!, 0.5)
    }

    @Test
    fun aTailAheadOfItsPlaceIsFoundTheOtherWay() {
        val main = ring(183_000, 12.0, frames(183_000))
        val tail = ring(189_000, 5.0, frames(189_040))
        assertEquals(40.0, SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!)!!, 0.5)
    }

    /** In step: nothing (a blend in step goes on exactly as before, as Mix leaves anything under 8 ms out). */
    @Test
    fun twoInStepAreFoundInStep() {
        val main = ring(183_000, 12.0, frames(183_000))
        val tail = ring(189_000, 5.0, frames(189_000))
        assertEquals(0.0, SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!)!!, 0.5)
    }

    @Test
    fun silenceSaysNothing() {
        val main = SoundRing().apply { armed = true; reset(183_000_000, rate); add(pcm(12.0) { 0f }, false, 2) }
        val tail = SoundRing().apply { armed = true; reset(189_000_000, rate); add(pcm(5.0) { 0f }, false, 2) }
        assertNull(SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!))
    }

    /** A steady tone matches itself every few ms: no one place stands out, so nothing is said. */
    @Test
    fun aSoundThatRepeatsSaysNothing() {
        val tone = { g: Long -> 0.3f * sin(2 * PI * 50.0 * g / rate).toFloat() }
        val main = SoundRing().apply { armed = true; reset(183_000_000, rate); add(pcm(12.0) { tone(frames(183_070) + it) }, false, 2) }
        val tail = SoundRing().apply { armed = true; reset(189_000_000, rate); add(pcm(5.0) { tone(frames(189_000) + it) }, false, 2) }
        assertNull(SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!))
    }

    /** Two different songs: no match. */
    @Test
    fun differentSoundSaysNothing() {
        val main = ring(183_000, 12.0, frames(183_000))
        val tail = SoundRing().apply { armed = true; reset(189_000_000, rate); add(pcm(5.0) { content(frames(20_000) + it * 3) }, false, 2) }
        assertNull(SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!))
    }

    /** Not armed, nothing is kept (the main player's probe is idle outside blends), but the places still count on. */
    @Test
    fun aRingKeepsOnlyWhileArmedAndCountsPlacesThroughout() {
        val r = SoundRing()
        r.reset(10_000_000, rate)
        r.add(pcm(2.0) { content(it) }, false, 2)
        assertNull(r.snapshot())
        r.armed = true
        r.add(pcm(2.0) { content(frames(2_000) + it) }, false, 2)
        val s = r.snapshot()!!
        assertEquals(12_000_000.0, s.firstUs, s.stepUs)
        assertEquals(2.0 * SoundRing.RATE_HZ, s.samples.size.toDouble(), 1.0)
        r.armed = false
        assertNull(r.snapshot())
    }

    /** It keeps the last few seconds only. */
    @Test
    fun aRingKeepsTheLastSecondsOnly() {
        val r = ring(0, 10.0, 0)
        val s = r.snapshot()!!
        assertEquals(SoundRing.SECONDS * SoundRing.RATE_HZ, s.samples.size.toDouble(), 1.0)
        assertEquals(4_000_000.0, s.firstUs, s.stepUs)
    }

    private fun processor(p: AudioProcessor, fromUs: Long) {
        p.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        p.flush(AudioProcessor.StreamMetadata.Builder().setPositionOffsetUs(fromUs).build())
    }

    /** The second player's sound is kept as it came, before the shift moves it (its places are the player's own). */
    @Test
    fun theSecondPlayersSoundIsKeptBeforeItsShift() {
        val shift = ShiftProcessor()
        processor(shift, 189_000_000)
        shift.heard.armed = true
        shift.shift(100)
        shift.queueInput(pcm(2.0) { content(frames(189_000) + it) })
        shift.getOutput()
        assertEquals(100L, shift.shiftedMs)
        val s = shift.heard.snapshot()!!
        assertEquals(189_000_000.0, s.firstUs, 0.0)
        assertEquals(2.0 * SoundRing.RATE_HZ, s.samples.size.toDouble(), 1.0)
        // A seek starts it afresh, at the place sought to.
        processor(shift, 50_000_000)
        assertNull(shift.heard.snapshot())
    }

    /** The main player's probe passes the sound through untouched. */
    @Test
    fun theProbeChangesNothing() {
        val probe = SoundProbe()
        processor(probe, 0)
        probe.ring.armed = true
        val input = pcm(0.5) { content(it) }
        val copy = ByteBuffer.allocate(input.remaining()).put(input.duplicate()).flip()
        probe.queueInput(input)
        val out = probe.getOutput()
        assertEquals(copy, out)
    }

    /**
     * What Mix is told: only once two comparisons in a row agree, and only while neither player's sound has been flushed
     * since (a seek makes it stale).
     */
    @Test
    fun theAlignerAnswersOnceTwoAgreeAndForgetsOnAFlush() {
        var clock = 0L
        val main = ring(183_000, 12.0, frames(183_070))
        val tail = ring(189_000, 5.0, frames(189_000))
        val aligner = SoundAligner(main, CoroutineScope(SupervisorJob()), Dispatchers.Unconfined, clock = { clock })
        assertNull(aligner.apart(tail))
        // Not again so soon: still the one comparison.
        clock += 100
        assertNull(aligner.apart(tail))
        clock += SoundAligner.EVERY_MS
        assertEquals(-70L, aligner.apart(tail))
        main.reset(190_000_000, rate)
        assertNull(aligner.apart(tail))
    }

    // --- 1.8.9.5 review of #761 ---

    /** [seconds] of stereo float sound, frame k being [at] (k). */
    private fun pcmFloat(seconds: Double, at: (Long) -> Float): ByteBuffer {
        val frames = (seconds * rate).toInt()
        val b = ByteBuffer.allocateDirect(frames * 8).order(ByteOrder.nativeOrder())
        for (k in 0 until frames) { val s = at(k.toLong()); b.putFloat(s); b.putFloat(s) }
        b.flip()
        return b
    }

    private fun aligner(main: SoundRing, clock: () -> Long, compare: (com.prism.music.playback.Sound, com.prism.music.playback.Sound) -> Double? = SoundAlign::lagMs) =
        SoundAligner(main, CoroutineScope(SupervisorJob()), Dispatchers.Unconfined, clock, compare)

    /**
     * Once two reads agree, the lag is held: a quiet stretch after it (a fade-out) can't take it back, and nothing more is
     * compared. Fails without the hold: the quiet read came back null, Mix took it as in step and shifted the tail back.
     */
    @Test
    fun aConfirmedLagIsHeldThroughAQuietStretch() {
        var clock = 0L
        var compared = 0
        val main = ring(183_000, 12.0, frames(183_070))
        val tail = ring(189_000, 5.0, frames(189_000))
        val a = aligner(main, { clock }) { m, t -> compared++; SoundAlign.lagMs(m, t) }
        assertNull(a.apart(tail))
        clock += SoundAligner.EVERY_MS
        assertEquals(-70L, a.apart(tail))
        // Both go quiet for longer than the stretch compared: a read now says nothing.
        main.add(pcm(2.0) { 0f }, false, 2)
        tail.add(pcm(2.0) { 0f }, false, 2)
        assertNull(SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!))
        repeat(8) {
            clock += SoundAligner.EVERY_MS
            assertEquals(-70L, a.apart(tail))
        }
        assertEquals("compared after it was confirmed", 2, compared)
        // A seek (a flush) and it's gone.
        tail.reset(150_000_000, rate)
        assertNull(a.apart(tail))
    }

    /** Two reads in a row that disagree: nothing is said. */
    @Test
    fun twoReadsThatDisagreeSayNothing() {
        var clock = 0L
        val main = ring(183_000, 12.0, frames(183_070))
        val tail = ring(189_000, 5.0, frames(189_000))
        val a = aligner(main, { clock })
        assertNull(a.apart(tail))
        // From here on the main player is 30 ms ahead, not 70.
        main.add(pcm(2.0) { content(frames(195_030) + it) }, false, 2)
        tail.add(pcm(2.0) { content(frames(194_000) + it) }, false, 2)
        assertEquals(-30.0, SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!)!!, 1.0)
        clock += SoundAligner.EVERY_MS
        assertNull(a.apart(tail))
        // Two that agree again, and it's said.
        clock += SoundAligner.EVERY_MS
        assertEquals(-30L, a.apart(tail))
    }

    /**
     * A beat that repeats exactly, every 200 ms (inside the ±250 ms looked through: two places match as well) or every
     * 500 ms (outside it): never a wrong lag, only the right one or nothing.
     */
    @Test
    fun aRepeatingBeatNeverGivesAWrongLag() {
        for (periodMs in listOf(200L, 500L)) {
            val period = frames(periodMs)
            val beat = { g: Long -> content(Math.floorMod(g, period)) }
            val main = SoundRing().apply { armed = true; reset(183_000_000, rate); add(pcm(12.0) { beat(frames(183_070) + it) }, false, 2) }
            val tail = SoundRing().apply { armed = true; reset(189_000_000, rate); add(pcm(5.0) { beat(frames(189_000) + it) }, false, 2) }
            val lag = SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!)
            assertTrue("$periodMs ms beat: $lag", lag == null || abs(lag + 70) < 1)
            if (periodMs == 200L) assertNull("two places match as well", lag)
        }
    }

    /** About -60 dBFS: too quiet to line up by. */
    @Test
    fun nearSilenceSaysNothing() {
        val quiet = { g: Long -> content(g) * 0.003f }
        val main = SoundRing().apply { armed = true; reset(183_000_000, rate); add(pcm(12.0) { quiet(frames(183_070) + it) }, false, 2) }
        val tail = SoundRing().apply { armed = true; reset(189_000_000, rate); add(pcm(5.0) { quiet(frames(189_000) + it) }, false, 2) }
        assertNull(SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!))
    }

    /** The two at different sample rates: their samples aren't the same length of time, so nothing is said. */
    @Test
    fun differentSampleRatesSayNothing() {
        val main = SoundRing().apply { armed = true; reset(183_000_000, 44_100); add(pcm(12.0) { content(frames(183_070) + it) }, false, 2) }
        val tail = ring(189_000, 5.0, frames(189_000))
        assertNull(SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!))
    }

    /** Float sound (lossless, or float output) is read as well as 16-bit. */
    @Test
    fun floatSoundIsReadToo() {
        val main = SoundRing().apply { armed = true; reset(183_000_000, rate); add(pcmFloat(12.0) { content(frames(183_070) + it) }, true, 2) }
        val tail = SoundRing().apply { armed = true; reset(189_000_000, rate); add(pcmFloat(5.0) { content(frames(189_000) + it) }, true, 2) }
        assertEquals(-70.0, SoundAlign.lagMs(main.snapshot()!!, tail.snapshot()!!)!!, 0.5)
    }

    private fun allocatedBytes(): Long =
        (java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean).getThreadAllocatedBytes(Thread.currentThread().id)

    /**
     * On the playback thread nothing is made: the room is made when it's armed (on the main thread), and each buffer is
     * read where it is. Fails on the first version: a view of every buffer, and the room made at the first buffer.
     */
    @Test
    fun keepingSoundMakesNothingOnThePlaybackThread() {
        val r = SoundRing()
        r.reset(0, rate)
        val buffer = pcm(0.01) { content(it) }
        r.add(buffer, false, 2)
        r.armed = true
        allocatedBytes()
        val before = allocatedBytes()
        repeat(500) { r.add(buffer, false, 2) }
        val made = allocatedBytes() - before
        assertTrue("$made bytes made", made < 1_000)
        assertEquals("the buffer is left where it was", 0, buffer.position())
        assertNotNull(r.snapshot())
    }

    private fun room(r: SoundRing) = (SoundRing::class.java.getDeclaredField("data").apply { isAccessible = true }.get(r) as FloatArray).size

    /** Disarmed, its room goes (and a flush while disarmed doesn't bring it back). */
    @Test
    fun disarmedTheRoomGoes() {
        val r = ring(0, 2.0, 0)
        assertEquals(SoundRing.CAPACITY, room(r))
        r.armed = false
        assertEquals(0, room(r))
        r.reset(5_000_000, rate)
        r.add(pcm(1.0) { content(it) }, false, 2)
        assertEquals(0, room(r))
        assertNull(r.snapshot())
    }

    /** Past its room it wraps round: what it gives is still the last seconds, in order. */
    @Test
    fun aWrappedRingGivesTheLastSecondsInOrder() {
        val r = ring(0, 10.0, 0)
        val s = r.snapshot()!!
        val from = (s.firstUs / s.stepUs).toLong()
        for (k in listOf(0, 1, 7_999, 16_000, 31_999, 32_000, 47_999)) {
            var sum = 0f
            for (j in 0 until 6) sum += (content((from + k) * 6 + j).coerceIn(-1f, 1f) * 32767).toInt().toShort() / 32768f
            assertEquals("sample $k", sum / 6, s.samples[k], 1e-6f)
        }
    }

    /**
     * The rings are armed only while a blend's second player is around, and let go (room and all, and the aligner's last
     * read of it) when it's released; released twice, nothing goes wrong.
     */
    @Test
    fun theWatchArmsWhileASecondPlayerIsAroundAndLetsGoAfter() {
        var clock = 0L
        val probe = SoundRing()
        val a = aligner(probe, { clock })
        val watch = SoundWatch(probe, a)
        val shift = ShiftProcessor()
        watch.made(shift)
        assertTrue(probe.armed); assertTrue(shift.heard.armed)
        probe.reset(183_000_000, rate); probe.add(pcm(12.0) { content(frames(183_070) + it) }, false, 2)
        processor(shift, 189_000_000)
        shift.queueInput(pcm(5.0) { content(frames(189_000) + it) }); shift.getOutput()
        a.apart(shift.heard); clock += SoundAligner.EVERY_MS
        assertEquals(-70L, a.apart(shift.heard))
        watch.released(shift)
        watch.released(shift)
        assertTrue(!probe.armed && !shift.heard.armed)
        assertEquals(0, room(probe)); assertEquals(0, room(shift.heard))
        assertNull(SoundAligner::class.java.getDeclaredField("last").apply { isAccessible = true }.get(a))
        // Another blend: armed again.
        val next = ShiftProcessor()
        watch.made(next)
        assertTrue(probe.armed)
        watch.released(next)
        assertTrue(!probe.armed)
    }
}
