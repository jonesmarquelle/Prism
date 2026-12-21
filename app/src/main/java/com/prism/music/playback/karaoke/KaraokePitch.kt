package com.prism.music.playback.karaoke

import kotlin.math.ln
import kotlin.math.log10

/**
 * 1.9.0 Karaoke: pitch, YIN (de Cheveigné & Kawahara, 2002), on 16 kHz mono fed in any size of piece. One pitch every
 * [HOP] samples (20 ms), from a [WIN] + [TAU_MAX] sample stretch (46 ms), 70 to 1000 Hz, with parabolic interpolation.
 * The trial's code (13 Dec 2026, `.claude/trials-1.9.0/karaoke.md`): its output matched the trial's numpy copy on 10
 * songs (0 voicing mismatches, at most 0.0005 cents apart over 123,415 frames), so the trial's measurements hold for it.
 *
 * Plain Kotlin, no allocations per frame; about [WIN] × [TAU_MAX] multiply-adds a frame (0.55 % of a core on the A16).
 */
class KaraokePitch(
    /** The dip under which a lag counts as the period: 0.15 for a singer, 0.20 for Sing's separated vocals. */
    private val threshold: Float = SINGER_THRESHOLD,
    /** Frames quieter than this (dBFS RMS) are unvoiced. */
    private val gateDb: Float = SINGER_GATE_DB,
) {
    companion object {
        const val RATE = 16_000
        const val HOP = 320
        const val WIN = 512
        const val FMIN = 70.0
        const val FMAX = 1000.0
        val TAU_MAX = kotlin.math.ceil(RATE / FMIN).toInt()
        val TAU_MIN = kotlin.math.floor(RATE / FMAX).toInt()
        val LEN = WIN + TAU_MAX
        /** A frame's length in ms. */
        const val FRAME_MS = HOP * 1000 / RATE

        const val SINGER_THRESHOLD = 0.15f
        const val SINGER_GATE_DB = -50f
        const val REFERENCE_THRESHOLD = 0.20f

        /** Hz to MIDI note number (69 = A4); NaN for 0 (unvoiced). */
        fun midi(hz: Float): Float = if (hz <= 0f) Float.NaN else (69.0 + 12.0 * ln(hz / 440.0) / ln(2.0)).toFloat()
    }

    /** Samples in hand; the next frame starts at [start]. Compacted only when full (not on every sample). */
    private val buf = FloatArray(LEN + 8 * HOP)
    private var end = 0
    private var start = 0
    private val frame = DoubleArray(LEN)
    private val d = DoubleArray(TAU_MAX + 1)
    private val cum = DoubleArray(LEN + 1)

    /** Feeds [samples]; calls [out] with each new frame's pitch in Hz (0 = unvoiced). */
    inline fun feed(samples: FloatArray, n: Int = samples.size, out: (Float) -> Unit) {
        for (i in 0 until n) if (push(samples[i])) out(analyse())
    }

    /** Adds one sample; true when a frame is due (then call [analyse] before the next push). */
    fun push(s: Float): Boolean {
        if (end == buf.size) {
            System.arraycopy(buf, start, buf, 0, end - start)
            end -= start
            start = 0
        }
        buf[end++] = s
        return end - start == LEN
    }

    /** Forgets the samples in hand (after a gap in what's heard, so a frame never spans it). */
    fun reset() { end = 0; start = 0 }

    /** The pitch of the frame in hand, Hz (0 = unvoiced); moves on by [HOP]. */
    fun analyse(): Float {
        val ring = buf
        val o = start
        start += HOP
        var mean = 0.0
        for (i in 0 until LEN) mean += ring[o + i]
        mean /= LEN
        for (i in 0 until LEN) frame[i] = ring[o + i] - mean
        cum[0] = 0.0
        for (i in 0 until LEN) cum[i + 1] = cum[i] + frame[i] * frame[i]
        val e0 = cum[WIN]
        lastDb = (10 * log10(e0 / WIN + 1e-12)).toFloat()
        // Difference function: d(τ) = e(0) + e(τ) − 2 Σ x[j] x[j+τ]
        for (tau in 1..TAU_MAX) {
            var cross = 0.0
            for (j in 0 until WIN) cross += frame[j] * frame[j + tau]
            d[tau] = e0 + (cum[tau + WIN] - cum[tau]) - 2 * cross
        }
        // Cumulative mean normalised difference, in place.
        d[0] = 1.0
        var running = 0.0
        for (tau in 1..TAU_MAX) {
            running += d[tau]
            d[tau] = if (running > 1e-12) d[tau] * tau / running else 1.0
        }
        var tau = -1
        var t = TAU_MIN
        while (t < TAU_MAX) {
            if (d[t] < threshold) {
                while (t + 1 < TAU_MAX && d[t + 1] < d[t]) t++
                tau = t
                break
            }
            t++
        }
        if (tau < 0) return 0f
        val s0 = d[tau - 1]; val s1 = d[tau]; val s2 = d[tau + 1]
        val den = s0 + s2 - 2 * s1
        val shift = if (kotlin.math.abs(den) > 1e-12) 0.5 * (s0 - s2) / den else 0.0
        return if (lastDb >= gateDb) (RATE / (tau + shift)).toFloat() else 0f
    }

    /** The last frame's level, dBFS RMS. */
    var lastDb = -120f
        private set
}
