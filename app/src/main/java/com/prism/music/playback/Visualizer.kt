package com.prism.music.playback

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The visualizer's ear (1.7.4): the last end of Prism's own audio chain (after the normalizer, so it's the sound you
 * hear), tapped through Media3's [TeeAudioProcessor]. No microphone and no permission: Android's own Visualizer API
 * would need the microphone's.
 *
 * It costs nothing while no visualizer is on screen: [handleBuffer] returns at once unless one is [listen]ing, and the
 * analysis ([Spectrum]) runs on the screen's frames, only while the player that shows it is drawn.
 */
object VisualizerTap : TeeAudioProcessor.AudioBufferSink {
    private val listeners = AtomicInteger(0)
    /** Mono samples, newest at [written] - 1 (wrapping). */
    private val ring = FloatArray(RING)
    @Volatile private var written = 0L
    @Volatile private var lastAt = 0L
    /** The rate of the samples last kept, for [Spectrum]. */
    @Volatile private var rate = 44_100
    // The format Prism's chain (the Tee) last announced. The Lossless float path ([VisualizerSink]) passes its own with
    // each buffer, so neither can mislabel the other's samples while the sink switches between them.
    @Volatile private var teeRate = 44_100
    @Volatile private var teeChannels = 2
    @Volatile private var teeEncoding = C.ENCODING_PCM_16BIT

    /** A visualizer came on screen; [stop] when it goes. */
    fun listen() { listeners.incrementAndGet() }
    fun stop() { listeners.decrementAndGet() }

    /** Whether a visualizer is on screen: nothing is read from the audio otherwise. */
    val listening: Boolean get() = listeners.get() > 0

    val sampleRate: Int get() = rate

    /** How many frames it has kept so far (tests). */
    val framesHeard: Long get() = written

    override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        teeRate = sampleRateHz.takeIf { it > 0 } ?: 44_100
        teeChannels = channelCount.coerceAtLeast(1)
        teeEncoding = encoding
        // Kept current even when nobody listens (an earlier float feed left its own rate here).
        rate = teeRate
    }

    /**
     * For the in-app tests only (GaplessAppTest): every buffer as it leaves Prism's chain, with its encoding and channel
     * count. Null otherwise, which costs nothing.
     */
    @Volatile var testTap: ((ByteBuffer, Int, Int) -> Unit)? = null

    override fun handleBuffer(buffer: ByteBuffer) {
        testTap?.invoke(buffer.duplicate().order(ByteOrder.nativeOrder()), teeEncoding, teeChannels)
        if (rate != teeRate) rate = teeRate
        if (listeners.get() <= 0) return
        take(buffer, buffer.position(), buffer.limit(), teeEncoding, teeChannels, teeRate)
    }

    /**
     * I106 (#673): samples that skip Prism's chain (Lossless float output), with their own format. Reads [buffer]
     * from [from] to [to] without moving its position or limit, and only while a visualizer is on screen.
     */
    fun feed(buffer: ByteBuffer, from: Int, to: Int, encoding: Int, channelCount: Int, sampleRateHz: Int) {
        if (listeners.get() <= 0 || channelCount <= 0) return
        take(buffer, from, to, encoding, channelCount, sampleRateHz.takeIf { it > 0 } ?: 44_100)
    }

    private fun take(buffer: ByteBuffer, from: Int, to: Int, encoding: Int, ch: Int, sampleRateHz: Int) {
        val bytes = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN,
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT_BIG_ENDIAN -> 4
            C.ENCODING_PCM_DOUBLE, C.ENCODING_PCM_DOUBLE_BIG_ENDIAN -> 8
            else -> return
        }
        val big = encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN ||
            encoding == C.ENCODING_PCM_FLOAT_BIG_ENDIAN || encoding == C.ENCODING_PCM_DOUBLE_BIG_ENDIAN
        // Absolute reads only, so the caller's buffer is untouched; the duplicate just carries the byte order.
        val b = buffer.duplicate().order(if (big) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        val frames = (to - from) / (bytes * ch)
        var at = from
        var w = written
        repeat(frames) {
            var sum = 0f
            for (c in 0 until ch) {
                sum += when (encoding) {
                    C.ENCODING_PCM_16BIT -> b.getShort(at) / 32768f
                    // Media3 hands PCM to its sink little-endian; the big-endian 24-bit one reads its bytes the other way.
                    C.ENCODING_PCM_24BIT -> ((b.get(at).toInt() and 0xFF) or ((b.get(at + 1).toInt() and 0xFF) shl 8) or
                        (b.get(at + 2).toInt() shl 16)) / 8_388_608f
                    C.ENCODING_PCM_24BIT_BIG_ENDIAN -> ((b.get(at + 2).toInt() and 0xFF) or ((b.get(at + 1).toInt() and 0xFF) shl 8) or
                        (b.get(at).toInt() shl 16)) / 8_388_608f
                    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> b.getInt(at) / 2_147_483_648f
                    C.ENCODING_PCM_DOUBLE, C.ENCODING_PCM_DOUBLE_BIG_ENDIAN -> b.getDouble(at).toFloat()
                    else -> b.getFloat(at)
                }
                at += bytes
            }
            ring[(w % RING).toInt()] = sum / ch
            w++
        }
        if (frames == 0) return
        rate = sampleRateHz
        written = w
        lastAt = SystemClock.uptimeMillis()
    }

    /**
     * The [out].size samples heard about now: the audio chain runs ahead of the speaker by the output's buffer, so
     * the window ends [LATENCY_MS] before the newest sample. False when nothing has played lately (paused, stopped).
     */
    fun window(out: FloatArray): Boolean {
        if (SystemClock.uptimeMillis() - lastAt > QUIET_MS) return false
        val end = written - rate * LATENCY_MS / 1000
        if (end < out.size) return false
        val start = end - out.size
        for (i in out.indices) out[i] = ring[((start + i) % RING).toInt()]
        return true
    }

    private const val RING = 1 shl 15
    /** About how far the decoded sound runs ahead of what comes out of the speaker. */
    private const val LATENCY_MS = 120
    private const val QUIET_MS = 300L
}

/**
 * Turns [VisualizerTap]'s window into [BANDS] bands (log-spaced 50 Hz … 14 kHz, 0–1, rising fast and falling slowly,
 * so they read as movement rather than flicker) and a [level] that leans on the bass (the beat), for Pulse and Glow.
 * Plain arithmetic, one 1024-point FFT a frame (well under a millisecond).
 */
class Spectrum {
    val bands = FloatArray(BANDS)
    var level = 0f
        private set
    private val samples = FloatArray(N)
    private val re = FloatArray(N)
    private val im = FloatArray(N)
    private val window = FloatArray(N) { i -> (0.5 - 0.5 * cos(2 * PI * i / (N - 1))).toFloat() }
    private var loud = 0.05f

    /** One frame's worth; [dtMs] since the last, for the fall rate. */
    fun update(dtMs: Float) {
        val fall = (dtMs / 1000f) * 1.6f
        if (!VisualizerTap.window(samples)) {
            for (i in bands.indices) bands[i] = max(0f, bands[i] - fall)
            level = max(0f, level - fall)
            return
        }
        for (i in 0 until N) { re[i] = samples[i] * window[i]; im[i] = 0f }
        fft(re, im)
        val rate = VisualizerTap.sampleRate.toFloat()
        val binHz = rate / N
        var bass = 0f
        for (b in 0 until BANDS) {
            val lo = EDGES[b] / binHz
            val hi = max(EDGES[b + 1] / binHz, lo + 1f)
            var sum = 0f
            var n = 0
            var k = lo.toInt().coerceAtLeast(1)
            while (k < hi.toInt().coerceAtMost(N / 2)) { sum += sqrt(re[k] * re[k] + im[k] * im[k]); n++; k++ }
            val mag = if (n == 0) 0f else sum / n
            // dB-ish, with the treble lifted (music's spectrum falls ~3 dB an octave).
            val v = (ln(1f + mag * (1f + b * 0.35f)) / 3.2f).coerceIn(0f, 1.5f)
            if (b < 4) bass += v
            bands[b] = if (v > bands[b]) bands[b] + (v - bands[b]) * 0.65f else max(v, bands[b] - fall)
        }
        // Each song is evened out against its own recent peak, so quiet and loud masters both fill the room.
        val peak = bands.max()
        loud = max(peak, loud * 0.995f).coerceAtLeast(0.05f)
        for (b in 0 until BANDS) bands[b] = min(1f, bands[b] / loud)
        val beat = min(1f, bass / 4f / loud)
        level = if (beat > level) level + (beat - level) * 0.6f else max(beat, level - fall)
    }

    companion object {
        const val BANDS = 28
        private const val N = 1024
        private val EDGES = FloatArray(BANDS + 1) { i -> (50.0 * Math.pow(14_000.0 / 50.0, i / BANDS.toDouble())).toFloat() }

        /** In-place radix-2 FFT. */
        private fun fft(re: FloatArray, im: FloatArray) {
            val n = re.size
            var j = 0
            for (i in 1 until n) {
                var bit = n shr 1
                while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
                j = j xor bit
                if (i < j) { var t = re[i]; re[i] = re[j]; re[j] = t; t = im[i]; im[i] = im[j]; im[j] = t }
            }
            var len = 2
            while (len <= n) {
                val ang = -2 * PI / len
                val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
                var i = 0
                while (i < n) {
                    var cr = 1f; var ci = 0f
                    for (k in 0 until len / 2) {
                        val a = i + k; val b = a + len / 2
                        val tr = re[b] * cr - im[b] * ci
                        val ti = re[b] * ci + im[b] * cr
                        re[b] = re[a] - tr; im[b] = im[a] - ti
                        re[a] += tr; im[a] += ti
                        val ncr = cr * wr - ci * wi
                        ci = cr * wi + ci * wr; cr = ncr
                    }
                    i += len
                }
                len = len shl 1
            }
        }
    }
}
