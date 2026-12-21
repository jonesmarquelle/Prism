package com.prism.music.data

import android.content.Context
import com.prism.music.playback.SongShape
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import kotlin.math.sqrt

/**
 * Songs' loudness outlines for the waveform progress bar (Settings → Player → Progress bar → Waveform, 1.7.4): [POINTS]
 * values a song, 0–1, made by the song scan ([com.prism.music.playback.MixTempo]) from the audio it already decodes, so
 * nothing extra is downloaded. Kept on the phone in files/waves (one byte a point; a few thousand songs is well under a
 * megabyte). A song not scanned yet has none, and its bar is a plain line until it is.
 */
class SongWaves(context: Context) {
    private val dir = File(context.filesDir, "waves").apply { mkdirs() }
    private val memory = object : LinkedHashMap<String, FloatArray>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>?) = size > 64
    }
    private val _stamp = MutableStateFlow(0L)
    /** Bumped when an outline is saved, so a bar waiting for its song's can look again. */
    val stamp: StateFlow<Long> = _stamp

    private fun file(id: String) = File(dir, id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".wav1")

    /** The outline of song [id], or null if it hasn't been scanned since waveforms came in. Reads a file: off the main thread. */
    fun get(id: String): FloatArray? {
        synchronized(memory) { memory[id] }?.let { return it }
        val bytes = runCatching { file(id).takeIf { it.isFile }?.readBytes() }.getOrNull() ?: return null
        if (bytes.size != POINTS) return null
        val wave = FloatArray(POINTS) { (bytes[it].toInt() and 0xFF) / 255f }
        synchronized(memory) { memory[id] = wave }
        return wave
    }

    fun has(id: String): Boolean = synchronized(memory) { id in memory } || file(id).isFile

    /** Forgets song [id]'s outline and shape (another version of it plays now). */
    fun forget(id: String) {
        synchronized(memory) { memory.remove(id) }
        runCatching { file(id).delete() }
        runCatching { shapeFile(id).delete() }
    }

    private fun shapeFile(id: String) = File(dir, id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".shape${SongShape.VERSION}")

    /**
     * Song [id]'s shape for Automix (1.8.8: energy and bass a second at a time, [SongShape]), or null if it hasn't been
     * scanned since shapes came in. Reads a file: off the main thread.
     */
    fun shape(id: String): SongShape? =
        runCatching { shapeFile(id).takeIf { it.isFile }?.readBytes() }.getOrNull()?.let(SongShape::decode)

    fun hasShape(id: String): Boolean = shapeFile(id).isFile

    fun putShape(id: String, shape: SongShape) {
        if (shape.seconds == 0) return
        runCatching { shapeFile(id).writeBytes(shape.encode()) }
    }

    fun put(id: String, wave: FloatArray) {
        if (wave.size != POINTS) return
        runCatching { file(id).writeBytes(ByteArray(POINTS) { (wave[it].coerceIn(0f, 1f) * 255).toInt().toByte() }) }
        synchronized(memory) { memory[id] = wave }
        _stamp.value = System.nanoTime()
    }

    /**
     * Streaming equivalent of [outline]: accumulates squared-sample energy in ~10 ms buckets (in fixed 16 KB segments)
     * as PCM arrives and rebins them into [POINTS] equal slices at [finish], without holding the whole song's samples.
     */
    class OutlineStream(rate: Int) {
        private val bucketSize = (rate / 100).coerceAtLeast(1)
        private val chunks = ArrayList<FloatArray>()
        private var buckets = 0
        private var curSum = 0.0
        private var curCount = 0
        private var total = 0L

        fun add(pcm: FloatArray, length: Int = pcm.size) {
            for (i in 0 until length) {
                val v = pcm[i].toDouble()
                curSum += v * v
                total++
                if (++curCount == bucketSize) {
                    push(curSum.toFloat())
                    curSum = 0.0; curCount = 0
                }
            }
        }

        private fun push(sum: Float) {
            val cIdx = buckets / CHUNK
            if (cIdx == chunks.size) chunks.add(FloatArray(CHUNK))
            chunks[cIdx][buckets % CHUNK] = sum
            buckets++
        }

        fun finish(): FloatArray {
            val out = FloatArray(POINTS)
            if (total <= 0L) return out
            val tailLen = curCount
            if (curCount > 0) { push(curSum.toFloat()); curSum = 0.0; curCount = 0 }
            for (i in 0 until POINTS) {
                val from = total * i / POINTS
                val to = (total * (i + 1) / POINTS).coerceAtLeast(from + 1).coerceAtMost(total)
                val firstB = (from / bucketSize).toInt().coerceAtMost(buckets - 1)
                val lastB = ((to - 1) / bucketSize).toInt().coerceAtMost(buckets - 1)
                var sum = 0.0
                for (b in firstB..lastB) {
                    val bStart = b.toLong() * bucketSize
                    val bLen = if (b == buckets - 1 && tailLen > 0) tailLen.toLong() else bucketSize.toLong()
                    val bEnd = bStart + bLen
                    val overlap = minOf(to, bEnd) - maxOf(from, bStart)
                    if (overlap > 0 && bLen > 0) sum += chunks[b / CHUNK][b % CHUNK].toDouble() * (overlap.toDouble() / bLen)
                }
                out[i] = sqrt(sqrt(sum / (to - from))).toFloat()
            }
            chunks.clear()
            val top = out.max().takeIf { it > 0f } ?: return out
            for (i in out.indices) out[i] = out[i] / top
            return out
        }

        private companion object { const val CHUNK = 4096 }
    }

    companion object {
        const val POINTS = 100

        /**
         * Calm placeholder outline shown while a song hasn't been scanned yet (#635): keeps the waveform bar's height
         * and shape from the first moment instead of jumping from a plain line when the scan finishes.
         */
        val CALM: FloatArray = FloatArray(POINTS) { i ->
            val t = i.toFloat() / (POINTS - 1)
            val swell = kotlin.math.sin(t * kotlin.math.PI).toFloat()
            val ripple = 0.5f + 0.5f * kotlin.math.sin(i * 0.45).toFloat()
            (0.16f + 0.16f * swell + 0.08f * ripple * swell).coerceIn(0.12f, 0.42f)
        }

        /**
         * [pcm]'s outline: the loudness (RMS) of each of [POINTS] equal slices, on a gentle curve (square root) so quiet
         * passages still show, scaled so the loudest slice is 1.
         */
        fun outline(pcm: FloatArray, count: Int = pcm.size): FloatArray {
            val out = FloatArray(POINTS)
            if (count <= 0) return out
            for (i in 0 until POINTS) {
                val from = (count.toLong() * i / POINTS).toInt()
                val to = (count.toLong() * (i + 1) / POINTS).toInt().coerceAtLeast(from + 1).coerceAtMost(count)
                var sum = 0.0
                for (j in from until to) sum += pcm[j] * pcm[j]
                out[i] = sqrt(sqrt(sum / (to - from))).toFloat()
            }
            val top = out.max().takeIf { it > 0f } ?: return out
            for (i in out.indices) out[i] = out[i] / top
            return out
        }
    }
}
