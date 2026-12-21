package desktop.player

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Stereo sample-rate converter, streaming: an exact rational polyphase filter (44.1 kHz to 48 kHz is 160/147), each
 * phase a Kaiser-windowed sinc, so a pure tone stays a pure tone (images and aliasing below about -90 dB). Output
 * frame n sits at input time n * inRate / outRate exactly, with no added delay: songs at the same rate can run through
 * one converter back to back and join as one stream. Same rates pass straight through.
 */
class Resampler(val inRate: Int, val outRate: Int, halfTaps: Int = 32) {
    private val g = gcd(inRate, outRate)
    /** Output frames per [m] input frames. */
    val l = outRate / g
    val m = inRate / g
    val passthrough = l == m
    private val h = if (passthrough) 0 else ceil(halfTaps * maxOf(1.0, inRate.toDouble() / outRate)).toInt()
    private val taps = 2 * h
    /** coef[p * taps + k]: phase p's tap k, applied to input i - h + 1 + k for an output at input time i + p / l. */
    private val coef = FloatArray(if (passthrough) 0 else l * taps)

    init {
        require(l <= 8192) { "unsupported rate pair $inRate -> $outRate" }
        if (!passthrough) {
            val cutoff = 0.5 * minOf(1.0, outRate.toDouble() / inRate) * 0.91 // cycles per input sample
            val beta = 9.0
            val i0b = bessel0(beta)
            for (p in 0 until l) {
                var sum = 0.0
                val row = DoubleArray(taps)
                for (k in 0 until taps) {
                    val tau = p.toDouble() / l + h - 1 - k
                    val x = 2 * cutoff * tau
                    val sinc = if (abs(x) < 1e-12) 1.0 else sin(PI * x) / (PI * x)
                    val r = tau / h
                    val w = if (abs(r) >= 1.0) 0.0 else bessel0(beta * sqrt(1 - r * r)) / i0b
                    row[k] = 2 * cutoff * sinc * w
                    sum += row[k]
                }
                for (k in 0 until taps) coef[p * taps + k] = (row[k] / sum).toFloat() // unity gain at DC in every phase
            }
        }
    }

    // Input history (stereo interleaved), absolute input frame of buf[0]; starts with h silent frames before 0.
    private var buf = FloatArray(4096 * 2)
    private var bufStart = -h.toLong()
    private var bufLen = h
    /** Real input frames pushed. */
    var inputFrames = 0L; private set
    /** Output frames produced. */
    var outputFrames = 0L; private set

    /** Adds [frames] stereo frames and returns every output frame that can be made now (interleaved stereo). */
    fun process(input: FloatArray, frames: Int): FloatArray {
        if (passthrough) {
            inputFrames += frames; outputFrames += frames
            return if (input.size == frames * 2) input else input.copyOf(frames * 2)
        }
        append(input, frames)
        inputFrames += frames
        return produce(inputFrames - h) // an output needs input up to i + h
    }

    /** The end of the input: the outputs still owed (the input's last frames, with silence after them). */
    fun flush(): FloatArray {
        if (passthrough) return FloatArray(0)
        append(FloatArray(2 * (h + 1)), h + 1)
        return produce(inputFrames).also { }
    }

    /** Input time (in input frames) of output frame [n]. */
    fun inputTimeOf(n: Long): Double = n.toDouble() * m / l

    /** The first output frame at or after input frame [i]. */
    fun firstOutputAt(i: Long): Long = Math.floorDiv(i * l + m - 1, m.toLong())

    private fun append(input: FloatArray, frames: Int) {
        // Drop history no output needs any more: everything before the next output's first tap.
        val nextI = Math.floorDiv(outputFrames * m, l.toLong())
        val keepFrom = nextI - h + 1
        val drop = (keepFrom - bufStart).toInt().coerceIn(0, bufLen)
        if (drop > 0) {
            System.arraycopy(buf, drop * 2, buf, 0, (bufLen - drop) * 2)
            bufLen -= drop; bufStart += drop
        }
        if ((bufLen + frames) * 2 > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, (bufLen + frames) * 2 + 1024))
        System.arraycopy(input, 0, buf, bufLen * 2, frames * 2)
        bufLen += frames
    }

    /** Outputs whose input time is below [limit] input frames (and whose taps are all in the buffer). */
    private fun produce(limit: Long): FloatArray {
        var end = outputFrames
        // n * m / l < limit  <=>  n * m < limit * l
        val last = bufStart + bufLen // exclusive
        while (true) {
            val pos = end * m
            val i = Math.floorDiv(pos, l.toLong())
            if (pos >= limit * l || i + h >= last) break
            end++
        }
        val count = (end - outputFrames).toInt()
        val out = FloatArray(count * 2)
        for (o in 0 until count) {
            val pos = (outputFrames + o) * m
            val i = Math.floorDiv(pos, l.toLong())
            val p = (pos - i * l).toInt()
            var base = ((i - h + 1 - bufStart) * 2).toInt()
            var c = p * taps
            var sl = 0f; var sr = 0f
            for (k in 0 until taps) {
                val w = coef[c++]
                sl += w * buf[base]; sr += w * buf[base + 1]
                base += 2
            }
            out[2 * o] = sl; out[2 * o + 1] = sr
        }
        outputFrames = end
        return out
    }

    companion object {
        fun gcd(a: Int, b: Int): Int = if (b == 0) a else gcd(b, a % b)
        private fun bessel0(x: Double): Double {
            var sum = 1.0; var term = 1.0; var k = 1
            while (term > 1e-12 * sum) { term *= (x / (2 * k)) * (x / (2 * k)); sum += term; k++ }
            return sum
        }
    }
}
