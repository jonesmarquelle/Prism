package com.prism.music.playback.karaoke

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin

/**
 * 1.9.0 Karaoke: the pitch tracker on made tones (the trial's parity test's cases), the reference's clean-up and cache,
 * the score's cases (the trial's: good, an octave down, monotone, silence, late), the switch and its permission, the
 * gate, and that the microphone is let go in each case it should stop.
 */
class KaraokeTest {
    private val rate = KaraokePitch.RATE

    private fun tone(hz: Double, seconds: Double, amp: Double = 0.3, phase0: Double = 0.0): FloatArray =
        FloatArray((seconds * rate).toInt()) { (amp * sin(2 * PI * hz * it / rate + phase0)).toFloat() }

    private fun hzOf(midi: Float) = 440.0 * 2.0.pow((midi - 69) / 12.0)

    // ------------------------------------------------------------------ pitch

    @Test fun sinePitchAtEveryFrame() {
        for (hz in doubleArrayOf(110.0, 220.0, 440.0, 880.0)) {
            val p = KaraokePitch()
            val out = ArrayList<Float>()
            p.feed(tone(hz, 1.0)) { out += it }
            assertEquals((rate - KaraokePitch.LEN) / KaraokePitch.HOP + 1, out.size)
            // Within 5 cents everywhere.
            out.forEach { assertEquals("at $hz Hz", 0.0, 1200 * ln(it / hz) / ln(2.0), 5.0) }
        }
    }

    @Test fun silenceAndQuietAreUnvoiced() {
        val p = KaraokePitch()
        var voiced = 0
        p.feed(FloatArray(rate)) { if (it > 0) voiced++ }
        p.feed(tone(220.0, 1.0, amp = 0.0005)) { if (it > 0) voiced++ } // under -50 dBFS
        assertEquals(0, voiced)
    }

    @Test fun noiseIsMostlyUnvoiced() {
        val r = java.util.Random(3)
        val p = KaraokePitch()
        var voiced = 0; var all = 0
        p.feed(FloatArray(rate) { (r.nextGaussian() * 0.2).toFloat() }) { all++; if (it > 0) voiced++ }
        assertTrue("$voiced of $all", voiced * 10 < all)
    }

    @Test fun midiOfA4() {
        assertEquals(69f, KaraokePitch.midi(440f), 1e-4f)
        assertTrue(KaraokePitch.midi(0f).isNaN())
    }

    // ------------------------------------------------------------------ reference

    @Test fun cleanUpSmoothsGlitchesAndDropsShortRuns() {
        val nan = Float.NaN
        // A steady note with one wild frame, then a 3-frame blip.
        val raw = floatArrayOf(60f, 60f, 60f, 72f, 60f, 60f, 60f, nan, nan, 64f, 64f, 64f, nan, nan)
        val clean = KaraokeReference.clean(raw)
        for (i in 0..6) assertEquals(60f, clean[i], 0f)
        for (i in 7 until raw.size) assertTrue("frame $i", clean[i].isNaN())
    }

    @Test fun relativeGateDropsTheQuietParts() {
        val hz = FloatArray(100) { 200f }
        val db = FloatArray(100) { if (it < 50) -10f else -45f } // 35 dB under the loud part
        KaraokeReference.gateRelative(hz, db)
        assertEquals(50, hz.count { it > 0 })
        // Never below the -60 dB floor's own gate: a quiet track keeps what's over -60.
        val hz2 = FloatArray(10) { 200f }; val db2 = FloatArray(10) { if (it < 5) -70f else -55f }
        KaraokeReference.gateRelative(hz2, db2)
        assertEquals(5, hz2.count { it > 0 })
    }

    @Test fun cacheRoundTripsInAFewKb() {
        val ref = FloatArray(12_000) { if (it % 100 < 60) 60f + (it / 100) % 12 + 0.37f else Float.NaN }
        val bytes = KaraokeReference.encode(ref)
        assertTrue("${bytes.size} bytes", bytes.size < 12_000)
        val back = KaraokeReference.decode(bytes)!!
        assertEquals(ref.size, back.size)
        for (i in ref.indices) if (ref[i].isNaN()) assertTrue(back[i].isNaN()) else assertEquals(ref[i], back[i], 1f / 64)
        assertNull(KaraokeReference.decode(byteArrayOf(1, 2, 3)))
    }

    @Test fun referenceFromSeparatedVocals() {
        // A sung line, 44.1 kHz stereo as Sing keeps its vocals: four notes of 0.5 s with a rest after each.
        val notes = floatArrayOf(60f, 64f, 67f, 72f)
        val sr = 44_100
        val stereo = ArrayList<Float>()
        for (m in notes) {
            val hz = hzOf(m)
            for (i in 0 until sr / 2) { val v = (0.3 * sin(2 * PI * hz * i / sr)).toFloat(); stereo += v; stereo += v }
            repeat(sr / 4 * 2) { stereo += 0f }
        }
        val all = stereo.toFloatArray()
        var at = 0
        val ref = KaraokeReference.fromVocals(sr, read = { out ->
            val n = minOf(out.size, all.size - at)
            System.arraycopy(all, at, out, 0, n); at += n; n / 2
        })!!
        val found = KaraokeReference.notes(ref).map { it.midi }
        assertEquals(4, found.size)
        for (k in notes.indices) assertEquals(notes[k], found[k], 0.1f)
        // Stopped part way: nothing comes back.
        at = 0
        assertNull(KaraokeReference.fromVocals(sr, read = { 0 }, stop = { true }))
    }

    @Test fun spokenSongsAreNotScored() {
        // A tune that moves: about 60 steps a minute. A monotone: none.
        val tune = melody()
        assertTrue(KaraokeReference.stepsPerMinute(tune) > KaraokeReference.MIN_STEPS_PER_MINUTE)
        val flat = FloatArray(tune.size) { if (tune[it].isNaN()) Float.NaN else 50f }
        assertTrue(KaraokeReference.stepsPerMinute(flat) < KaraokeReference.MIN_STEPS_PER_MINUTE)
    }

    // ------------------------------------------------------------------ score

    /** 60 s of a made-up tune: notes of 300 ms with a 100 ms rest, stepping round a scale. */
    private fun melody(seconds: Int = 60): FloatArray {
        val scale = intArrayOf(0, 2, 4, 5, 7, 9, 7, 5, 4, 2, 0, -3, 0, 4)
        val n = seconds * 50
        return FloatArray(n) { i -> val note = i / 20; if (i % 20 < 15) 60f + scale[note % scale.size] else Float.NaN }
    }

    private fun run(ref: FloatArray, key: Float = 0f, sung: (Int) -> Float): Double {
        val s = KaraokeScore(ref)
        s.key = key
        for (i in ref.indices) s.add(i, sung(i))
        return s.finish()
    }

    @Test fun scoreCases() {
        val ref = melody()
        val good = run(ref) { ref[it] + 0.1f * sin(it / 3.0).toFloat() }
        assertEquals(100.0, good, 1.0)
        assertEquals(100.0, run(ref) { ref[it] - 12 }, 1.0) // an octave down
        assertEquals(100.0, run(ref) { if (it >= 3) ref[it - 3] else Float.NaN }, 1.0) // 60 ms late
        assertEquals(0.0, run(ref) { Float.NaN }, 1e-9) // silence
        val monotone = run(ref) { 62f }
        assertTrue("monotone $monotone", monotone < 25)
        val late = run(ref) { if (it >= 15) ref[it - 15] else Float.NaN } // 300 ms late
        assertTrue("late $late", late < 60 && late > 0)
        val bad = run(ref) { if (ref[it].isNaN()) Float.NaN else ref[it] + 2f } // a tone off
        assertTrue("bad $bad", bad < 20)
        // Sing's key moved up two: singing the moved tune is right, the original isn't.
        assertEquals(100.0, run(ref, key = 2f) { ref[it] + 2 }, 1.0)
        assertTrue(run(ref, key = 2f) { ref[it] } < 20)
    }

    @Test fun onlyWhatWasHeardCounts() {
        // Listened to only the second half (switched to Sing part way, or the score off screen for the first): a perfect
        // singer of that half scores full marks, not half.
        val ref = melody()
        val s = KaraokeScore(ref)
        for (i in ref.size / 2 until ref.size) s.add(i, ref[i])
        assertEquals(100.0, s.finish(), 1.0)
        // A seek forward settles what was in hand: those frames count once, and nothing in between.
        val t = KaraokeScore(ref)
        for (i in 0 until 500) t.add(i, ref[i])
        for (i in 2000 until 2500) t.add(i, ref[i])
        assertEquals(100.0, t.finish(), 1.0)
        val voiced = (0 until 500).count { !ref[it].isNaN() } + (2000 until 2500).count { !ref[it].isNaN() }
        assertEquals(voiced, t.countedFrames)
    }

    @Test fun grades() {
        assertEquals(KaraokeScore.Grade.SUPERSTAR, KaraokeScore.grade(83.0))
        assertEquals(KaraokeScore.Grade.GREAT, KaraokeScore.grade(60.0))
        assertEquals(KaraokeScore.Grade.GOOD, KaraokeScore.grade(45.0))
        assertEquals(KaraokeScore.Grade.KEEP_GOING, KaraokeScore.grade(14.0))
    }

    // ------------------------------------------------------------------ the switch, the permission, the gate

    @Test fun switchAsksForTheMicrophoneFirst() {
        assertEquals(KaraokeSwitch.Step.ON, KaraokeSwitch.toggle(want = true, granted = true))
        assertEquals(KaraokeSwitch.Step.ASK, KaraokeSwitch.toggle(want = true, granted = false))
        assertEquals(KaraokeSwitch.Step.OFF, KaraokeSwitch.toggle(want = false, granted = true))
        assertEquals(KaraokeSwitch.Step.OFF, KaraokeSwitch.toggle(want = false, granted = false))
        assertEquals(KaraokeSwitch.Step.ON, KaraokeSwitch.answered(true))
        assertEquals(KaraokeSwitch.Step.REFUSED, KaraokeSwitch.answered(false))
    }

    private val all = KaraokeGate.Inputs(
        scoreOn = true, singOn = true, voice = 0f, playing = true, songId = "a", visible = true, granted = true, scored = true,
    )

    @Test fun listensOnlyWhenEverythingHolds() {
        assertTrue(KaraokeGate.listens(all))
        for (off in stopCases()) assertFalse(off.toString(), KaraokeGate.listens(off))
        assertFalse(KaraokeGate.listens(all.copy(granted = false)))
        assertFalse(KaraokeGate.listens(all.copy(scored = false)))
        assertFalse(KaraokeGate.listens(all.copy(songId = null)))
    }

    /** Switch off, Sing off, the voice back in, paused, the song ended (nothing playing), in the background. */
    private fun stopCases() = listOf(
        all.copy(scoreOn = false), all.copy(singOn = false), all.copy(voice = 0.3f), all.copy(playing = false), all.copy(visible = false),
    )

    // ------------------------------------------------------------------ the session and the microphone

    /** A microphone singing [hz] from song time 0, in real 20 ms pieces of virtual time; counts its closing. */
    private class FakeMic(private val hz: Double, private val t0: Long) : KaraokeMic {
        val closed = AtomicInteger(0)
        val reads = AtomicInteger(0)
        private var n = 0L
        override var nanosAt = t0
            private set

        override fun read(out: FloatArray): Int {
            Thread.sleep(1)
            nanosAt = t0 + n * 1_000_000_000L / KaraokePitch.RATE
            for (i in out.indices) out[i] = (0.3 * sin(2 * PI * hz * (n + i) / KaraokePitch.RATE)).toFloat()
            n += out.size
            reads.incrementAndGet()
            return out.size
        }

        override fun close() { closed.incrementAndGet() }
    }

    private fun waitFor(what: String, check: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!check()) { assertTrue(what, System.currentTimeMillis() < until); Thread.sleep(5) }
    }

    @Test fun micIsLetGoInEachStopCase() {
        for (case in stopCases().map { "gate $it" to it } + listOf("other song" to all.copy(songId = "b"))) {
            val inputs = java.util.concurrent.atomic.AtomicReference(all)
            val t0 = System.nanoTime()
            val mic = FakeMic(220.0, t0)
            val ref = FloatArray(5000) { 57f }
            val s = KaraokeSession("a", KaraokeScore(ref), { mic }, { PlayClock("a", 0, t0, true) },
                wanted = { KaraokeGate.listens(inputs.get()) && inputs.get().songId == "a" })
            s.start()
            waitFor("${case.first}: listening") { mic.reads.get() > 3 }
            assertEquals(0, mic.closed.get())
            inputs.set(case.second)
            waitFor("${case.first}: microphone closed") { mic.closed.get() == 1 }
            val reads = mic.reads.get()
            Thread.sleep(30)
            assertEquals("${case.first}: no reads after closing", reads, mic.reads.get())
            assertFalse(s.running)
        }
    }

    @Test fun stopLetsGoAtOnce() {
        // The score off screen, or Prism in the background: the screen stops the session.
        val t0 = System.nanoTime()
        val mic = FakeMic(220.0, t0)
        val s = KaraokeSession("a", KaraokeScore(FloatArray(5000) { 57f }), { mic }, { PlayClock("a", 0, t0, true) }, wanted = { true })
        s.start()
        waitFor("listening") { mic.reads.get() > 3 }
        s.stop()
        assertEquals(1, mic.closed.get())
        assertFalse(s.running)
    }

    @Test fun noMicrophoneIsSaid() {
        val failed = CountDownLatch(1)
        val s = KaraokeSession("a", KaraokeScore(FloatArray(10)), { null }, { PlayClock("a", 0, 0, true) }, wanted = { true }, onMicFailed = { failed.countDown() })
        s.start()
        assertTrue(failed.await(2, TimeUnit.SECONDS))
    }

    @Test fun liveSingingScoresHigh() {
        // The reference holds A3 (57, 220 Hz); the microphone sings it, placed in the song by the player's clock.
        val t0 = System.nanoTime()
        val mic = FakeMic(220.0, t0)
        val ref = FloatArray(5000) { if (it % 40 < 30) 57f else Float.NaN }
        val score = KaraokeScore(ref)
        var last = Double.NaN
        val s = KaraokeSession("a", score, { mic }, { PlayClock("a", 0, t0, true) }, wanted = { true }, onUpdate = { v, _, _ -> last = v })
        s.start()
        waitFor("a second sung") { score.lastIndex > 50 }
        s.stop()
        assertTrue("score $last", last > 95)
        // The singer's frames land where the song is: the first frame's centre, 23 ms in, is frame 0.
        assertTrue(abs(score.lastIndex - mic.reads.get()) <= 3)
    }

    @Test fun pausedOrAnotherSongIsNotScored() {
        val t0 = System.nanoTime()
        val mic = FakeMic(220.0, t0)
        val score = KaraokeScore(FloatArray(5000) { 57f })
        val s = KaraokeSession("a", score, { mic }, { PlayClock("b", 0, t0, true) }, wanted = { true })
        s.start()
        waitFor("listening") { mic.reads.get() > 20 }
        s.stop()
        assertEquals(-1, score.lastIndex)
    }
}
