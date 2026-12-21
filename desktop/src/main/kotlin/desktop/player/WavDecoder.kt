package desktop.player

import java.io.IOException

/**
 * WAV (B26): RIFF/WAVE with PCM (8, 16, 24 or 32-bit integers) or 32/64-bit floats, plain or WAVE_FORMAT_EXTENSIBLE,
 * at any rate and channel count (the first two channels are played). Uncompressed, so a seek is a byte offset.
 */
class WavDecoder(private val src: ByteSource) : Decoder, HiResInfo {
    override val sampleRate: Int
    override val channels: Int
    override val bitsPerSample: Int
    override val durationFrames: Long
    override val codec: String
    private val streamChannels: Int
    private val float: Boolean
    private val dataStart: Long
    private val dataEnd: Long
    private val blockAlign: Int
    private var frame = 0L

    init {
        val riff = src.readFully(0, 12)
        val tag = String(riff, 0, 4, Charsets.ISO_8859_1)
        if ((tag != "RIFF" && tag != "RF64") || String(riff, 8, 4, Charsets.ISO_8859_1) != "WAVE") throw IOException("not a WAV file")
        var p = 12L
        var fmt: ByteArray? = null
        var start = -1L; var end = -1L
        var ds64Data = -1L
        while (p + 8 <= src.length) {
            val h = src.readFully(p, 8)
            val id = String(h, 0, 4, Charsets.ISO_8859_1)
            var size = le32(h, 4).toLong() and 0xFFFFFFFFL
            when (id) {
                "ds64" -> {
                    if (size < 16) throw IOException("a WAV ds64 of $size bytes")
                    ds64Data = le64(src.readFully(p + 8, 16), 8)
                }
                "fmt " -> {
                    if (size < 16) throw IOException("a WAV fmt of $size bytes")
                    fmt = src.readFully(p + 8, minOf(size, 64L).toInt())
                }
                "data" -> {
                    if (size == 0xFFFFFFFFL && ds64Data >= 0) size = ds64Data
                    start = p + 8; end = if (size > src.length - start) src.length else start + size
                }
            }
            if (start >= 0 && fmt != null) break
            // A size below 0 (RF64's 64 bits) or past the file: the next chunk would be behind or beyond (an endless loop).
            if (size < 0 || size > src.length - p) break
            p += 8 + size + (size and 1)
        }
        val f = fmt ?: throw IOException("WAV without fmt")
        if (start < 0) throw IOException("WAV without data")
        var format = le16(f, 0)
        streamChannels = le16(f, 2).coerceAtLeast(1)
        sampleRate = DecoderLimits.rate(le32(f, 4), "WAV")
        blockAlign = le16(f, 12)
        bitsPerSample = le16(f, 14)
        if (format == 0xFFFE && f.size >= 26) format = le16(f, 24) // the extensible header's sub-format
        float = format == 3
        if (format != 1 && format != 3) throw IOException("WAV format $format isn't PCM")
        if (float && bitsPerSample != 32 && bitsPerSample != 64) throw IOException("float WAV of $bitsPerSample bits")
        if (!float && bitsPerSample !in listOf(8, 16, 24, 32)) throw IOException("$bitsPerSample-bit WAV")
        // Each frame holds the samples read from it (the first two channels).
        if (blockAlign < (bitsPerSample / 8) * minOf(streamChannels, 2)) throw IOException("WAV frames of $blockAlign bytes")
        channels = minOf(streamChannels, 2)
        codec = if (float) "pcm-float" else "pcm"
        dataStart = start; dataEnd = end
        durationFrames = (dataEnd - dataStart) / blockAlign
    }

    override fun seek(frame: Long) {
        this.frame = frame.coerceIn(0, durationFrames)
        src.willRead(dataStart + this.frame * blockAlign)
    }

    override fun read(): PcmChunk? {
        if (frame >= durationFrames) return null
        // At most 1 MB at a time, however wide a frame (65535 bytes in a damaged header).
        val n = minOf(maxOf(1, (1 shl 20) / blockAlign).toLong(), 4096L, durationFrames - frame).toInt()
        val bytes = src.readFully(dataStart + frame * blockAlign, n * blockAlign)
        val out = FloatArray(n * 2)
        val bps = bitsPerSample / 8
        for (i in 0 until n) {
            val base = i * blockAlign
            val l = sample(bytes, base)
            out[2 * i] = l
            out[2 * i + 1] = if (streamChannels > 1) sample(bytes, base + bps) else l
        }
        val start = frame
        frame += n
        return PcmChunk(out, n, start)
    }

    private fun sample(b: ByteArray, i: Int): Float = when {
        float && bitsPerSample == 32 -> java.lang.Float.intBitsToFloat(le32(b, i))
        float -> java.lang.Double.longBitsToDouble(le64(b, i)).toFloat()
        bitsPerSample == 8 -> ((b[i].toInt() and 0xFF) - 128) / 128f
        bitsPerSample == 16 -> (((b[i].toInt() and 0xFF) or (b[i + 1].toInt() shl 8)).toShort()) / 32768f
        bitsPerSample == 24 -> ((b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8) or (b[i + 2].toInt() shl 16)) / 8388608f
        else -> le32(b, i) / 2147483648f
    }

    override fun close() = src.close()

    private companion object {
        fun le16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
        fun le32(b: ByteArray, i: Int) = le16(b, i) or (le16(b, i + 2) shl 16)
        fun le64(b: ByteArray, i: Int) = (le32(b, i).toLong() and 0xFFFFFFFFL) or (le32(b, i + 4).toLong() shl 32)
    }
}
