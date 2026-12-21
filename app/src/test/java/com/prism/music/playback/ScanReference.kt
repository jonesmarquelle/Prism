package com.prism.music.playback

import com.prism.music.playback.sing.Fft
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The whole-song versions of 1.8.9's scan, kept verbatim as the references the streaming scan is held to
 * (C38: the streaming key detector keeps the old math, SongShape the old shape, the scan the old figures).
 */
internal object ScanReference {
    private const val LOW_HZ = 55.0
    private const val BASS_TOP_HZ = 220.0
    private const val HIGH_HZ = 2_000.0
    private const val BASS_WEIGHT = 0.6

    /** Main's `KeyDetector.detect`, character for character apart from the constants. */
    fun detect(pcm: FloatArray, rate: Int, count: Int = pcm.size): MusicKey? {
        val chroma = chroma(pcm, rate, count) ?: return null
        return KeyDetector.best(chroma)
    }

    /** Main's `KeyDetector.chroma` (ce5ccd58), verbatim. */
    fun chroma(pcm: FloatArray, rate: Int, count: Int = pcm.size): DoubleArray? {
        var n = 1
        while (n * 2 <= rate * 0.75) n *= 2
        n *= 2
        val hop = n / 2
        if (count < n * 8) return null
        val fft = Fft(n)
        val window = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / n) }
        val df = rate.toDouble() / n
        val lo = (LOW_HZ / df).toInt().coerceAtLeast(1)
        val hi = minOf((HIGH_HZ / df).toInt(), n / 2 - 2)
        val re = DoubleArray(n); val im = DoubleArray(n)
        val frames = (count - n) / hop + 1
        val width = hi + 2
        val spectra = DoubleArray(frames * width)
        val energies = DoubleArray(frames)
        for (f in 0 until frames) {
            val at = f * hop
            for (i in 0 until n) { re[i] = pcm[at + i] * window[i]; im[i] = 0.0 }
            fft.transform(re, im)
            val row = f * width
            var e = 0.0
            for (k in 0 until width) { val m = sqrt(re[k] * re[k] + im[k] * im[k]); spectra[row + k] = m; e += m * m }
            energies[f] = e
        }
        val loud = energies.sortedArray()[frames / 2] * 0.05
        val prefix = DoubleArray(width + 1)
        for (f in 0 until frames) {
            if (energies[f] < loud) continue
            val row = f * width
            for (k in 0 until width) prefix[k + 1] = prefix[k] + spectra[row + k]
            for (k in 0 until width) {
                if (k < lo || k > hi) { spectra[row + k] = 0.0; continue }
                val half = maxOf(2, (k * 0.12).roundToInt())
                val a = maxOf(0, k - half); val b = minOf(width - 1, k + half)
                val mean = (prefix[b + 1] - prefix[a]) / (b - a + 1)
                spectra[row + k] = (spectra[row + k] - mean).coerceAtLeast(0.0)
            }
        }
        val tuning = tuningCents(spectra, energies, loud, width, df, lo, hi)
        val pcOf = IntArray(hi + 1) { -1 }
        val wOf = DoubleArray(hi + 1)
        val coverB = DoubleArray(12); val coverT = DoubleArray(12)
        for (k in lo..hi) {
            val midi = 69 + 12 * ln(k * df / 440.0) / ln(2.0) - tuning / 100
            val nearest = midi.roundToInt()
            val weight = 1 - 2 * abs(midi - nearest)
            if (weight <= 0) continue
            pcOf[k] = Math.floorMod(nearest, 12); wOf[k] = weight
            if (k * df < BASS_TOP_HZ) coverB[pcOf[k]] += weight else coverT[pcOf[k]] += weight
        }
        val bass = DoubleArray(12); val treble = DoubleArray(12)
        val fb = DoubleArray(12); val ft = DoubleArray(12)
        for (f in 0 until frames) {
            if (energies[f] < loud) continue
            val row = f * width
            fb.fill(0.0); ft.fill(0.0)
            for (k in lo..hi) {
                val v = spectra[row + k]
                val pc = pcOf[k]
                if (v <= 0 || pc < 0) continue
                if (k * df < BASS_TOP_HZ) fb[pc] += v * wOf[k] / coverB[pc] else ft[pc] += v * wOf[k] / coverT[pc]
            }
            val sb = fb.sum(); val st = ft.sum()
            if (sb > 0) for (i in 0 until 12) bass[i] += fb[i] / sb
            if (st > 0) for (i in 0 until 12) treble[i] += ft[i] / st
        }
        val sb = bass.sum(); val st = treble.sum()
        if (st <= 0) return null
        return DoubleArray(12) { treble[it] / st + if (sb > 0) BASS_WEIGHT * bass[it] / sb else 0.0 }
    }

    private fun tuningCents(white: DoubleArray, energies: DoubleArray, loud: Double, width: Int, df: Double, lo: Int, hi: Int): Double {
        var x = 0.0; var y = 0.0
        for (f in energies.indices) {
            if (energies[f] < loud) continue
            val row = f * width
            for (k in maxOf(lo, 2)..hi - 1) {
                val v = white[row + k]
                if (v <= 0 || v < white[row + k - 1] || v < white[row + k + 1]) continue
                val a = white[row + k - 1]; val c = white[row + k + 1]
                val denom = a - 2 * v + c
                val shift = if (denom != 0.0) 0.5 * (a - c) / denom else 0.0
                val freq = (k + shift) * df
                if (freq < 100) continue
                val cents = 1200 * ln(freq / 440.0) / ln(2.0)
                val angle = 2 * PI * cents / 100
                x += v * cos(angle); y += v * sin(angle)
            }
        }
        if (x == 0.0 && y == 0.0) return 0.0
        return atan2(y, x) / (2 * PI) * 100
    }

    /** Main's `SongShape.of` body (ce5ccd58), verbatim. */
    fun shapeOf(pcm: FloatArray, count: Int, rate: Int): SongShape {
        val whole = count / rate
        val n = whole + if (count - whole * rate >= rate / 2) 1 else 0
        val e = FloatArray(n); val b = FloatArray(n)
        val lp = Biquad.of(EqFilter(EqFilter.Type.LOW_PASS, SongShape.BASS_HZ, 0.0, 0.707), rate)
        val z = DoubleArray(4)
        for (s in 0 until n) {
            val from = s * rate; val to = minOf(count, from + rate)
            var sumE = 0.0; var sumB = 0.0
            for (i in from until to) {
                val x = pcm[i].toDouble()
                sumE += x * x
                var y = x
                if (lp != null) {
                    val y1 = lp.b0 * y + z[0]; z[0] = lp.b1 * y - lp.a1 * y1 + z[1]; z[1] = lp.b2 * y - lp.a2 * y1; y = y1
                    val y2 = lp.b0 * y + z[2]; z[2] = lp.b1 * y - lp.a1 * y2 + z[3]; z[3] = lp.b2 * y - lp.a2 * y2; y = y2
                }
                sumB += y * y
            }
            val len = (to - from).coerceAtLeast(1)
            e[s] = sqrt(sumE / len).toFloat(); b[s] = sqrt(sumB / len).toFloat()
        }
        val top = e.maxOrNull()?.takeIf { it > 0f } ?: 1f
        for (s in 0 until n) { e[s] /= top; b[s] = (b[s] / top).coerceAtMost(1f) }
        return SongShape.decode(SongShape(e, b).encode()) ?: SongShape(e, b)
    }

    /** The whole-song scan as 1.8.9 made it (the old `MixTempo.analyse`): every figure read straight from the samples. */
    fun scan(pcm: FloatArray, count: Int, rate: Int, peak: Float): MixTempo.Scan {
        val lufs = MixTempo.integratedLoudness(pcm, rate, count)?.let { it + 3.0f }
        val bands = VideoSync.bandFeatures(pcm, rate, count)
        val frameMs = (rate / 100) * 1000.0 / rate
        val key = runCatching { detect(pcm, rate, count) }.getOrNull()
        val peakDb = peak.takeIf { it > 0f }?.let { (20 * kotlin.math.log10(it.toDouble())).toFloat() }
        val shape = runCatching { shapeOf(pcm, count, rate) }.getOrNull()
        val brightness = runCatching { Energy.brightness(bands) }.getOrNull()
        return MixTempo.Scan(Tempo.analyze(bands, frameMs, offsetMs = VideoSync.WINDOW / 2 * 1000.0 / rate), lufs, key, peakDb, brightness, shape)
    }

    /** The streaming scan over [pcm] fed in [chunk]-sized pieces. */
    fun streamScan(pcm: FloatArray, count: Int, rate: Int, peak: Float, chunk: Int = MixTempo.STREAM_CHUNK): MixTempo.Scan {
        val buf = FloatArray(chunk)
        return MixTempo.analyseStream(
            feed = { onChunk ->
                var at = 0
                while (at < count) {
                    val len = minOf(chunk, count - at)
                    System.arraycopy(pcm, at, buf, 0, len)
                    onChunk(buf, len, rate)
                    at += len
                }
                peak
            },
            step = {},
        )!!
    }
}
