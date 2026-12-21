package desktop.player

import com.beatofthedrum.alacdecoder.AlacDecodeUtils
import com.beatofthedrum.alacdecoder.AlacFile
import java.io.IOException

/**
 * Apple Lossless in an MP4 (.m4a) file (B26): [Mp4Demuxer] reads the frames, and the phone's own ALAC decoder (Peter
 * McQuillan's Java port of David Hammerton's, BSD-3, vendored in `com.beatofthedrum.alacdecoder` and shared as it is)
 * decodes them, 16- and 24-bit, mono or stereo, as the phone's AlacFallback does. Lossless: no priming, no padding.
 */
class AlacFileDecoder(private val src: ByteSource) : Decoder, HiResInfo {
    private val dmx = Mp4Demuxer(src)
    private val config = dmx.asc

    init {
        // Before any of the config is read: it is ALAC's own 24 bytes, and the track has a timescale.
        if (dmx.codec != "alac" || config.size < 24) throw IOException("not an Apple Lossless file")
        if (dmx.timescale <= 0) throw IOException("ALAC without a timescale")
    }

    override val bitsPerSample: Int = config[5].toInt() and 0xFF
    private val streamChannels: Int = config[9].toInt() and 0xFF
    private val frameLength: Int = be32(config, 0)
    override val sampleRate: Int = DecoderLimits.rate(be32(config, 20).takeIf { it > 0 } ?: dmx.sampleRate, "ALAC")
    override val channels = streamChannels.coerceIn(1, 2)
    override val codec = "alac"
    private val ratio = sampleRate.toDouble() / dmx.timescale
    override val durationFrames: Long = Math.round(dmx.durationTicks * ratio)

    private val alac: AlacFile
    private val samples: IntArray
    private var frame = ByteArray(16 * 1024)
    private var dropUntil = 0L

    init {
        // The decoder's own buffers hold 16384 samples a frame (real files: 4096).
        if (frameLength !in 1..16384) throw IOException("ALAC frames of $frameLength samples")
        if (bitsPerSample != 16 && bitsPerSample != 24) throw IOException("$bitsPerSample-bit ALAC")
        if (streamChannels !in 1..2) throw IOException("ALAC with $streamChannels channels")
        alac = AlacDecodeUtils.create_alac(bitsPerSample, streamChannels)
        // Its reader skips the 24 bytes of atom headers that came before the config in a whole `alac` atom.
        AlacDecodeUtils.alac_set_info(alac, IntArray(24) + IntArray(24) { i -> config[i].toInt() and 0xff })
        samples = IntArray(frameLength * streamChannels * (bitsPerSample / 8) + 8)
        dmx.start()
    }

    override fun seek(frame: Long) {
        val target = frame.coerceAtLeast(0)
        dmx.seek((target / ratio).toLong())
        dropUntil = target
    }

    override fun read(): PcmChunk? {
        while (true) {
            val (s, data) = dmx.nextSample() ?: return null
            val start = Math.round(s.dts * ratio)
            if (durationFrames > 0 && start >= durationFrames) return null
            // The bit reader looks a few bytes ahead: room past the frame's end, zeroed.
            if (frame.size < data.size + 8) frame = ByteArray(data.size + 8)
            System.arraycopy(data, 0, frame, 0, data.size)
            frame.fill(0, data.size, data.size + 8)
            val element = (frame[0].toInt() and 0xff) ushr 5
            if (element > 1 || element + 1 > streamChannels) throw IOException("ALAC element $element for $streamChannels channels")
            val bytes = try { AlacDecodeUtils.decode_frame(alac, frame, samples, 0) } catch (e: RuntimeException) {
                throw IOException("couldn't decode an ALAC frame", e)
            }
            val bytesPerSample = bitsPerSample / 8
            val n = bytes / (bytesPerSample * streamChannels)
            if (n <= 0) continue
            var keepTo = n
            if (durationFrames > 0 && start + keepTo > durationFrames) keepTo = (durationFrames - start).toInt()
            val keepFrom = DecoderLimits.dropped(dropUntil, start, keepTo)
            if (keepTo <= keepFrom) continue
            dropUntil = 0
            val frames = keepTo - keepFrom
            val out = FloatArray(frames * 2)
            for (i in 0 until frames) {
                val k = keepFrom + i
                val l = sampleAt(k, 0)
                out[2 * i] = l
                out[2 * i + 1] = if (streamChannels == 2) sampleAt(k, 1) else l
            }
            return PcmChunk(out, frames, start + keepFrom)
        }
    }

    /** 16-bit output is one sample per entry; 24-bit is one byte per entry, little-endian (the decoder's own layout). */
    private fun sampleAt(i: Int, ch: Int): Float {
        val idx = i * streamChannels + ch
        return if (bitsPerSample == 16) samples[idx].toShort() / 32768f else {
            val b = idx * 3
            ((samples[b] and 0xFF) or ((samples[b + 1] and 0xFF) shl 8) or ((samples[b + 2] shl 24) shr 8)) / 8388608f
        }
    }

    override fun close() = src.close()

    private companion object {
        fun be32(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or
            ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
    }
}
