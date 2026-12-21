package desktop.player

import java.io.Closeable
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.SourceDataLine
import kotlin.math.abs
import kotlin.math.tanh

/**
 * Keeps the mixed sound under full scale without hard clipping: below [threshold] it passes untouched, above it bends
 * smoothly (tanh) toward full scale and never reaches it. Peaks only come above the knee when sounds add up (later:
 * crossfades, EQ boosts) or a song is mastered hot.
 */
object SoftLimiter {
    const val threshold = 0.891f // -1 dBFS

    fun apply(x: Float): Float {
        val a = abs(x)
        if (a <= threshold) return x
        val y = threshold + (1f - threshold) * tanh(((a - threshold) / (1f - threshold)).toDouble()).toFloat()
        // tanh reaches 1.0 in floats for big inputs: stay one 16-bit step under full scale.
        val capped = minOf(y, 32766f / 32768f)
        return if (x < 0) -capped else capped
    }

    fun apply(data: FloatArray, n: Int) { for (i in 0 until n) data[i] = apply(data[i]) }
}

/**
 * Where the mixed sound goes: one long-lived output at [rate] Hz, stereo. [write] blocks while the device's buffer is
 * full, which is what paces the player. All calls but [write] are safe from other threads.
 */
interface AudioOutput : Closeable {
    val rate: Int
    /** Opens (or reopens) the device. */
    fun open()
    val isOpen: Boolean
    /** Writes [frames] interleaved stereo frames in -1..1. Throws when the device has gone. */
    fun write(data: FloatArray, frames: Int)
    /** Frames the device has played since this output was made (keeps counting across [open]s and [flush]es). */
    fun framesPlayed(): Long
    /** Frames written and not played yet. */
    fun queuedFrames(): Int
    /** Drops what's queued (a seek). */
    fun flush()
    fun pause()
    fun resume()
    /** For the device check: a short name of the device. */
    val deviceName: String
}

/**
 * The default sound device through Java's own sound (javax.sound SourceDataLine), 16-bit, [bufferMs] of buffer. The
 * player's volume is already in the samples; no line, mixer or system control is touched.
 */
class JavaSoundOutput(
    override val rate: Int = 48000,
    private val bufferMs: Int = 120,
    /** A device by its mixer name; null: the system's default. */
    private val deviceNameWanted: String? = null,
    /** Makes the line (tests give a stand-in; null: Java's own for the device). */
    private val lineFactory: ((AudioFormat) -> SourceDataLine)? = null,
) : AudioOutput {
    private val format = AudioFormat(rate.toFloat(), 16, 2, true, false)
    @Volatile private var line: SourceDataLine? = null
    private var bytes = ByteArray(0)
    /** framesPlayed() of lines closed before this one, and where this line's count started. */
    private var playedBefore = 0L
    private var dropped = 0L
    @Volatile private var paused = false
    /** Guards a paused write against a flush; woken by Play, a flush and a close. */
    private val gate = Object()
    @Volatile private var flushes = 0L
    override var deviceName: String = "default"; private set

    override val isOpen get() = line?.isOpen == true

    @Synchronized
    override fun open() {
        line?.let { playedBefore = framesPlayedLocked(); runCatching { it.stop(); it.close() } }
        val mixer = deviceNameWanted?.let { n -> AudioSystem.getMixerInfo().firstOrNull { it.name == n } }
        val l = lineFactory?.invoke(format)
            ?: if (mixer != null) AudioSystem.getSourceDataLine(format, mixer) else AudioSystem.getSourceDataLine(format)
        l.open(format, rate * 4 * bufferMs / 1000)
        if (!paused) l.start()
        dropped = 0
        deviceName = mixer?.name ?: "default"
        line = l
    }

    override fun write(data: FloatArray, frames: Int) {
        val l = line ?: throw IllegalStateException("the sound output isn't open")
        val n = frames * 2
        if (bytes.size < n * 2) bytes = ByteArray(n * 2)
        for (i in 0 until n) {
            val s = Math.round(data[i] * 32767f).coerceIn(-32768, 32767)
            bytes[2 * i] = s.toByte(); bytes[2 * i + 1] = (s shr 8).toByte()
        }
        // Paused, the line is stopped and a write only puts in what fits (0 when full): wait for Play, a flush or a close
        // instead of calling it again in a loop. A flush drops the block (the engine then goes back for the new sound).
        val gen = flushes
        var off = 0
        while (off < n * 2) {
            if (!l.isOpen) throw IllegalStateException("the sound output was closed")
            val w = if (paused) synchronized(gate) {
                if (flushes != gen) return
                l.write(bytes, off, n * 2 - off)
            } else l.write(bytes, off, n * 2 - off)
            off += maxOf(0, w)
            if (off >= n * 2) break
            if (!l.isOpen) throw IllegalStateException("the sound output was closed")
            if (flushes != gen) return
            if (w <= 0) synchronized(gate) { if (flushes == gen && l.isOpen) gate.wait(if (paused) 50 else 2) }
        }
    }

    @Synchronized private fun framesPlayedLocked(): Long = playedBefore + (line?.longFramePosition ?: 0L)
    override fun framesPlayed(): Long = framesPlayedLocked()
    override fun queuedFrames(): Int = line?.let { (it.bufferSize - it.available()) / 4 } ?: 0
    override fun flush() = synchronized(gate) { flushes++; line?.flush(); gate.notifyAll() }
    override fun pause() { paused = true; line?.stop() }
    override fun resume() { paused = false; line?.start(); synchronized(gate) { gate.notifyAll() } }

    @Synchronized
    override fun close() {
        line?.let { playedBefore = framesPlayedLocked(); runCatching { it.stop(); it.close() } }
        line = null
        synchronized(gate) { gate.notifyAll() }
    }
}

/**
 * No device: a clock-paced (or, with [paced] false, as-fast-as-possible) stand-in for tests and checks, which keeps the
 * written samples' count and peak, and can keep the samples themselves.
 */
class NullOutput(
    override val rate: Int = 48000,
    private val paced: Boolean = false,
    private val bufferFrames: Int = 4800,
    private val keep: Boolean = false,
    /** Paced at this many times real time (tests run songs faster). */
    private val speed: Double = 1.0,
) : AudioOutput {
    @Volatile var written = 0L; private set
    @Volatile private var played = 0L
    @Volatile var peak = 0f; private set
    @Volatile override var isOpen = false; private set
    @Volatile private var paused = false
    @Volatile var failNextWrite: Exception? = null
    var opens = 0; private set
    val kept: FloatArrayBuilder = FloatArrayBuilder()
    private val t0 = System.nanoTime()
    private var clockBase = 0L
    private var clockFramesBase = 0L
    override val deviceName = "null"

    override fun open() { isOpen = true; opens++ }

    override fun write(data: FloatArray, frames: Int) {
        failNextWrite?.let { failNextWrite = null; isOpen = false; throw it }
        check(isOpen) { "not open" }
        for (i in 0 until frames * 2) { val a = abs(data[i]); if (a > peak) peak = a }
        if (keep) synchronized(kept) { kept.add(data, frames * 2) }
        synchronized(this) {
            written += frames
            if (!paced) { played = written; return }
        }
        // Paced: like a device, a write waits until the buffer has room; "played" follows the clock.
        while (true) {
            val p = clockPlayed()
            if (written - p <= bufferFrames) break
            Thread.sleep(2)
        }
    }

    private fun clockPlayed(): Long = synchronized(this) {
        if (paused) return played
        val now = (System.nanoTime() - t0) / 1000
        val byClock = clockFramesBase + ((now - clockBase) * rate * speed / 1_000_000).toLong()
        played = minOf(written, maxOf(played, byClock))
        if (played == written) { clockBase = now; clockFramesBase = played }
        played
    }

    override fun framesPlayed(): Long = if (paced) clockPlayed() else played
    override fun queuedFrames(): Int = (written - framesPlayed()).toInt()
    override fun flush() = synchronized(this) {
        written = framesPlayed(); played = written
        clockBase = (System.nanoTime() - t0) / 1000; clockFramesBase = played
    }
    override fun pause() = synchronized(this) { clockPlayed(); paused = true }
    override fun resume() = synchronized(this) { paused = false; clockBase = (System.nanoTime() - t0) / 1000; clockFramesBase = played }
    override fun close() { isOpen = false }
}

/** A growable float array (tests keep what was played in one). */
class FloatArrayBuilder {
    var data = FloatArray(1 shl 16); private set
    var size = 0; private set
    fun add(src: FloatArray, n: Int) {
        if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n))
        System.arraycopy(src, 0, data, size, n); size += n
    }
    fun toArray(): FloatArray = data.copyOf(size)
}
