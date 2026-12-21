package desktop.player

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class ResamplerLimiterTest {
    private fun tone(freq: Double, rate: Int, frames: Int, amp: Double = 0.5) = FloatArray(frames * 2) {
        (amp * sin(2 * PI * freq * (it / 2) / rate)).toFloat()
    }

    /** Through the resampler in uneven pieces, then flushed: everything that comes out. */
    private fun resample(input: FloatArray, from: Int, to: Int, piece: Int = 1013): FloatArray {
        val r = Resampler(from, to)
        val out = FloatArrayBuilder()
        var i = 0
        val frames = input.size / 2
        while (i < frames) {
            val n = minOf(piece, frames - i)
            val o = r.process(input.copyOfRange(i * 2, (i + n) * 2), n)
            out.add(o, o.size)
            i += n
        }
        val tail = r.flush()
        out.add(tail, tail.size)
        return out.toArray()
    }

    /** Signal-to-everything-else in dB: a least-squares fit of a sine at [freq] (any amplitude and phase), the rest is error. */
    private fun purityDb(x: FloatArray, rate: Int, freq: Double, from: Int, to: Int): Double {
        var ss = 0.0; var cc = 0.0; var sc = 0.0; var xs = 0.0; var xc = 0.0
        for (i in from until to) {
            val w = 2 * PI * freq * i / rate
            val s = sin(w); val c = cos(w); val v = x[2 * i].toDouble()
            ss += s * s; cc += c * c; sc += s * c; xs += v * s; xc += v * c
        }
        val det = ss * cc - sc * sc
        val a = (xs * cc - xc * sc) / det
        val b = (xc * ss - xs * sc) / det
        var sig = 0.0; var err = 0.0
        for (i in from until to) {
            val w = 2 * PI * freq * i / rate
            val fit = a * sin(w) + b * cos(w)
            sig += fit * fit; err += (x[2 * i] - fit) * (x[2 * i] - fit)
        }
        return 10 * log10(sig / err)
    }

    @Test fun aPureToneStaysAPureTone44To48() {
        for (freq in listOf(1000.0, 5000.0, 15000.0)) {
            val out = resample(tone(freq, 44100, 88200), 44100, 48000)
            assertEquals("frames out for 2 s", 96000, out.size / 2)
            val db = purityDb(out, 48000, freq, 200, 96000 - 200)
            println("44.1 -> 48 kHz, $freq Hz: ${"%.1f".format(db)} dB")
            assertTrue("$freq Hz came out at only ${"%.1f".format(db)} dB pure", db > 85)
            // No delay: the tone is where it was in time (phase within a few degrees... of the input's).
            val err = Signal.maxSineError(out, 48000, freq, 0.0, 200, 96000 - 200)
            assertTrue("$freq Hz is off its time by up to $err", err < 0.005)
        }
    }

    @Test fun otherRatesToo() {
        for (from in listOf(22050, 24000, 32000, 96000)) {
            val out = resample(tone(1000.0, from, from), from, 48000)
            assertEquals("$from: frames out for 1 s", 48000, out.size / 2)
            val db = purityDb(out, 48000, 1000.0, 300, 48000 - 300)
            assertTrue("$from -> 48 kHz: ${"%.1f".format(db)} dB", db > 80)
        }
    }

    @Test fun piecesDontMatter() {
        val input = tone(3000.0, 44100, 20000)
        val a = resample(input, 44100, 48000, piece = 20000)
        val b = resample(input, 44100, 48000, piece = 7)
        assertArrayEquals(a, b, 1e-6f)
    }

    @Test fun sameRatePassesStraightThrough() {
        val input = tone(440.0, 48000, 1000)
        assertArrayEquals(input, Resampler(48000, 48000).process(input, 1000), 0f)
    }

    @Test fun theLimiterNeverReachesFullScaleAndLeavesQuietSoundAlone() {
        var last = -2f
        var x = -8f
        while (x <= 8f) {
            val y = SoftLimiter.apply(x)
            assertTrue("$x -> $y", abs(y) < 1f && Math.round(y * 32767f) in -32766..32766)
            assertTrue("monotonic at $x", y >= last)
            if (abs(x) <= SoftLimiter.threshold) assertEquals(x, y, 0f)
            last = y
            x += 0.001f
        }
    }

    /**
     * Two decks mix (a future crossfade's worst case: both at full level), and the player's volume 0 leaves only
     * silence for the output. Volume stays 0 here as in every test; the limiter's own curve is checked above.
     */
    @Test fun twoDecksMixAndVolumeZeroIsSilence() {
        val out = NullOutput()
        val engine = AudioEngine(out)
        var mixPeak = 0f
        try {
            engine.volume = 0f
            // A blend from the first frame that keeps both at full: a crossfade's worst case.
            engine.armBlend(BlendPlan(1, 2, atUs = -1.0, lengthFrames = 48000L * 10, law = BlendLaw { _, _, _, o -> o[0] = 1f; o[1] = 1f }))
            engine.taps += SoundTap { d, n, _ -> mixPeak = maxOf(mixPeak, Signal.peak(d, 0, n)) }
            val a = TestMedia.sine("lim_a", 48000, 0.0, 1.0, "opus")
            engine.decks[0].load(Track(1, TestMedia.open(a)))
            engine.decks[1].load(Track(2, TestMedia.open(a)))
            // Both ready before the mix starts, so the two tones line up sample for sample.
            val ready = System.currentTimeMillis() + 5_000
            while (engine.decks.any { it.readyFrames < 24000 } && System.currentTimeMillis() < ready) Thread.sleep(5)
            engine.play()
            val until = System.currentTimeMillis() + 10_000
            while (engine.framesRendered < 40000 && System.currentTimeMillis() < until) Thread.sleep(10)
            assertTrue("rendered ${engine.framesRendered}", engine.framesRendered >= 40000)
            println("two decks at 0.5 each: mix peak $mixPeak, output peak ${out.peak}")
            assertEquals("both decks are in the mix", 1.0, mixPeak.toDouble(), 0.05)
            assertEquals("volume 0 is silence", 0f, out.peak, 0f)
        } finally { engine.close() }
    }
}
