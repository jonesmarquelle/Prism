package com.prism.music.playback.karaoke

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.util.Log
import com.prism.music.playback.sing.Resampler

/**
 * 1.9.0 Karaoke: the phone's microphone at 16 kHz mono. Where the phone has an echo canceller, the voice-processing input
 * ([MediaRecorder.AudioSource.VOICE_COMMUNICATION]) with the canceller on, so less of the song playing from the phone
 * leaks in (the trial's one real risk); elsewhere the plain recognition input (no automatic gain). Other rates are
 * brought to 16 kHz. Closed, everything is released at once.
 */
class AndroidKaraokeMic private constructor(
    private val rec: AudioRecord,
    private val rate: Int,
    private val aec: AcousticEchoCanceler?,
) : KaraokeMic {
    private val shorts = ShortArray(rate / 50)
    private val floats = FloatArray(rate / 50)
    private val down = if (rate == KaraokePitch.RATE) null else Resampler(1, rate, KaraokePitch.RATE)
    private var pending = FloatArray(0)
    private var pendingAt = 0
    private var captured = 0L
    private var pendingNanos = 0L
    private val stamp = AudioTimestamp()
    override var nanosAt = 0L
        private set

    override fun read(out: FloatArray): Int {
        if (pendingAt < pending.size) return drain(out)
        val n = rec.read(shorts, 0, shorts.size)
        if (n < 0) return n
        if (n == 0) return 0
        // When the first of these samples was captured: the platform's timestamp where it gives one, else now less them.
        val now = System.nanoTime()
        val first = captured
        captured += n
        pendingNanos = if (Build.VERSION.SDK_INT >= 24 && rec.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS)
            stamp.nanoTime + (first - stamp.framePosition) * 1_000_000_000L / rate
        else now - n * 1_000_000_000L / rate
        for (i in 0 until n) floats[i] = shorts[i] / 32768f
        pending = down?.push(floats.copyOf(n)) ?: floats.copyOf(n)
        pendingAt = 0
        return drain(out)
    }

    private fun drain(out: FloatArray): Int {
        nanosAt = pendingNanos + pendingAt * 1_000_000_000L / KaraokePitch.RATE
        val m = minOf(out.size, pending.size - pendingAt)
        System.arraycopy(pending, pendingAt, out, 0, m)
        pendingAt += m
        return m
    }

    override fun close() {
        runCatching { rec.stop() }
        runCatching { aec?.release() }
        rec.release()
    }

    companion object {
        private const val TAG = "PrismKaraoke"

        /** Opens and starts the microphone, or null if it isn't available (busy, or not allowed). Needs RECORD_AUDIO. */
        @SuppressLint("MissingPermission")
        fun open(): AndroidKaraokeMic? {
            val voice = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
            val source = if (voice) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            for (rate in intArrayOf(16_000, 48_000, 44_100)) {
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (min <= 0) continue
                val rec = runCatching {
                    AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, rate / 5))
                }.getOrNull() ?: continue
                if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); continue }
                val aec = if (voice) runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull() else null
                try {
                    rec.startRecording()
                } catch (t: Throwable) {
                    runCatching { aec?.release() }; rec.release(); continue
                }
                if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { runCatching { aec?.release() }; rec.release(); continue }
                Log.i(TAG, "microphone at $rate Hz, ${if (aec != null) "echo canceller on" else "no echo canceller"}")
                return AndroidKaraokeMic(rec, rate, aec)
            }
            return null
        }
    }
}
