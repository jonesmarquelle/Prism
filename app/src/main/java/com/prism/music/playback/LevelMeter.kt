package com.prism.music.playback

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import kotlin.math.exp
import kotlin.math.log10

/**
 * 1.8.8.5 (the owner's listen of a skip-blend: "the sound level is too different between the two songs"): how loud a
 * player's sound is right now, after its normalization and before its volume, so "Blend when I skip" can bring the chosen
 * song in at the level of the song it leaves. Passes the sound through untouched; a sum of squares per buffer, nothing
 * more (light: no filters, no allocation).
 */
@UnstableApi
class LevelMeter : BaseAudioProcessor() {
    private val level = Level()
    private var float = false
    private var channels = 2
    private var rate = 48_000

    /** The level now (dBFS, RMS over about [Level.TAU_S]); NaN until enough has been heard since the last flush. Any thread. */
    val db: Float get() = level.db

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val enc = inputAudioFormat.encoding
        if (enc != C.ENCODING_PCM_16BIT && enc != C.ENCODING_PCM_FLOAT) return AudioProcessor.AudioFormat.NOT_SET
        float = enc == C.ENCODING_PCM_FLOAT
        channels = inputAudioFormat.channelCount.coerceAtLeast(1)
        rate = inputAudioFormat.sampleRate.coerceAtLeast(1)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        val src = inputBuffer.duplicate().order(inputBuffer.order())
        val n = bytes / (if (float) 4 else 2)
        var sum = 0.0
        for (i in 0 until n) {
            val x = if (float) src.float.toDouble() else src.short / 32768.0
            sum += x * x
        }
        level.add(sum, n, n.toDouble() / channels / rate)
        replaceOutputBuffer(bytes).put(inputBuffer).flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) = level.clear()

    override fun onReset() = level.clear()

    /** The arithmetic, apart from Media3 (unit-tested): an exponentially weighted mean of the squares. */
    class Level {
        private var power = 0.0
        private var heardS = 0.0
        @Volatile var db = Float.NaN
            private set

        /** [sumSquares] of [samples] samples lasting [seconds]. */
        fun add(sumSquares: Double, samples: Int, seconds: Double) {
            if (samples <= 0 || seconds <= 0.0) return
            val mean = sumSquares / samples
            val keep = exp(-seconds / TAU_S)
            power = if (heardS == 0.0) mean else power * keep + mean * (1 - keep)
            heardS += seconds
            db = if (heardS < READY_S) Float.NaN else (10 * log10(power + 1e-12)).toFloat()
        }

        fun clear() { power = 0.0; heardS = 0.0; db = Float.NaN }

        companion object {
            /** How far back the level reaches (s). */
            const val TAU_S = 0.4
            /** Heard this long before it's given. */
            const val READY_S = 0.15
        }
    }
}
