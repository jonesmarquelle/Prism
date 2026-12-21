package spike

import java.io.Closeable
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine

/** Decoded PCM: interleaved floats in [-1, 1], [frames] frames, the first one at content time [timeSec]. */
class Pcm(val data: FloatArray, val frames: Int, val timeSec: Double)

/** What every candidate has to offer the player: decoded PCM we can process ourselves (EQ, crossfade). */
interface Engine : Closeable {
    val name: String
    val sampleRate: Int
    val channels: Int
    val durationSec: Double
    /** Accurate seek: the next [next] returns audio starting at (or within a few ms after) [sec]. */
    fun seek(sec: Double)
    /** Next decoded chunk, or null at the end of the track. */
    fun next(): Pcm?
}

/**
 * Output: a javax.sound SourceDataLine on the default device. The player's own volume is applied in software before
 * the line (the spike runs it at 0.0, so only silence leaves the PC); no line or system controls are touched.
 * [nullLine] = no device at all, paced by the clock instead.
 *
 * Proof of playback without listening: the test media is a chirp whose frequency is 200 + 5*t Hz, so counting zero
 * crossings of the decoded (pre-volume) samples gives back the content time; [maxTimeError] says how far the decoded
 * audio is from the time the engine claims.
 */
class PcmOut(val rate: Int, val ch: Int, var volume: Float, private val nullLine: Boolean = false) : Closeable {
    private val line: SourceDataLine? = if (nullLine) null else
        AudioSystem.getSourceDataLine(AudioFormat(rate.toFloat(), 16, ch, true, false)).apply {
            open(format, rate * ch * 2 / 5) // 200 ms device buffer
            start()
        }
    var framesWritten = 0L; private set
    var firstWriteNanos = 0L; private set
    private var basePos = 0.0      // content time at the last flush
    private var baseFrames = 0L     // line frame position at the last flush
    private var paused = false
    private val clockStart = System.nanoTime()
    private var bytes = ByteArray(0)

    // chirp probe
    private var winStart = Double.NaN
    private var winSamples = 0
    private var winCross = 0
    private var last = 0f
    val probes = ArrayList<Pair<Double, Double>>() // (content time at window center, measured time)
    var peak = 0f; private set

    fun write(p: Pcm) {
        probe(p)
        val n = p.frames * ch
        if (bytes.size < n * 2) bytes = ByteArray(n * 2)
        val v = volume
        for (i in 0 until n) {
            val s = (p.data[i] * v * 32767f).toInt().coerceIn(-32768, 32767)
            bytes[2 * i] = s.toByte(); bytes[2 * i + 1] = (s shr 8).toByte()
        }
        if (line != null) line.write(bytes, 0, n * 2) else {
            // pace like a device would
            val due = (framesWritten + p.frames) * 1_000_000_000L / rate - 200_000_000L
            val now = System.nanoTime() - clockStart
            if (due > now) Thread.sleep((due - now) / 1_000_000)
        }
        if (firstWriteNanos == 0L) firstWriteNanos = System.nanoTime()
        framesWritten += p.frames
    }

    /** Frames the device has actually played (line position), as content time. */
    fun positionSec(): Double {
        val played = line?.longFramePosition ?: framesWritten
        return basePos + (played - baseFrames).toDouble() / rate
    }
    fun devicePlayedFrames(): Long = line?.longFramePosition ?: framesWritten

    fun pause() { paused = true; line?.stop() }
    fun resume() { paused = false; line?.start() }
    /** After a seek: drop what's queued and restart the position at [sec]. */
    fun flush(sec: Double) { line?.flush(); basePos = sec; baseFrames = line?.longFramePosition ?: framesWritten; winStart = Double.NaN }
    fun drain() { line?.drain() }

    private var firstCross = Double.NaN
    private var lastCross = -1.0
    private fun probe(p: Pcm) {
        val win = rate / 4 // 250 ms windows; frequency from the interpolated first/last zero crossing in each
        for (f in 0 until p.frames) {
            val s = p.data[f * ch]
            if (kotlin.math.abs(s) > peak) peak = kotlin.math.abs(s)
            if (winStart.isNaN()) { winStart = p.timeSec + f.toDouble() / rate; winSamples = 0; winCross = 0; last = s; firstCross = Double.NaN; continue }
            if ((last < 0f) != (s < 0f)) {
                val at = winSamples - 1 + last / (last - s).toDouble() // fractional sample index of the crossing
                if (firstCross.isNaN()) firstCross = at
                lastCross = at; winCross++
            }
            last = s
            if (++winSamples >= win) {
                if (winCross >= 4) {
                    val freq = (winCross - 1) / 2.0 / ((lastCross - firstCross) / rate)
                    val center = winStart + (firstCross + lastCross) / 2.0 / rate
                    probes += center to (freq - 200.0) / 5.0
                }
                winStart = p.timeSec + (f + 1).toDouble() / rate; winSamples = 0; winCross = 0; firstCross = Double.NaN
            }
        }
    }
    /** Largest |measured - claimed| content time over the windows, in seconds (chirp media only). */
    fun maxTimeError(): Double = probes.maxOfOrNull { kotlin.math.abs(it.first - it.second) } ?: Double.NaN

    override fun close() { line?.stop(); line?.close() }
}
