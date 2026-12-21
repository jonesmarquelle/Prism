package desktop.player

import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.SampleBuffer
import java.io.InputStream
import javazoom.jl.decoder.Decoder as JLayer

/**
 * MP3 (most podcast feeds' episodes): JLayer (LGPL-2.1, pure Java) decodes the frames; where they are and how long the
 * file is come from its own headers, read here. An ID3v2 tag at the start is stepped over. The length is the Xing/Info
 * header's frame count when there is one (VBR files), else the bytes at the first frame's bit rate (CBR).
 *
 * A seek goes to the byte the Xing table of contents (VBR), or the bytes in proportion (CBR), give for the time and
 * decodes from the next frame there: as close as an MP3 without an index allows (a few frames for CBR; the table's 1 %
 * steps for VBR, as ExoPlayer on the phone), which is what an episode needs. The encoder's priming isn't cut (no
 * gapless joins between episodes).
 */
class Mp3Decoder(private val src: ByteSource) : Decoder {
    /** Where the first MPEG frame starts (after any ID3v2 tag). */
    private val audioStart: Long
    override val sampleRate: Int
    override val channels: Int
    override val codec = "mp3"
    /** Frames (samples per channel) in one MPEG frame: 1152 for MPEG-1, 576 for MPEG-2 and 2.5 (Layer III). */
    private val perFrame: Int
    /** Bits per second of the first frame (the file's, for CBR). */
    private val bitrate: Int
    /** The Xing/Info header's 100-entry table of contents (VBR seeking), or null. */
    private val toc: IntArray?
    /** Where the sound's first frame starts (after a Xing/Info frame, if any). */
    private val soundStart: Long
    override val durationFrames: Long
    /** The Xing/Info header's frame count, or -1. */
    private val xingFrames: Long

    private var bits: Bitstream
    private var dec = JLayer()
    /** Records an I/O failure thrown by [src] inside JLayer's Bitstream, which otherwise turns read errors into EOF. */
    @Volatile private var ioError: java.io.IOException? = null
    /** Content frame of the next decoded sample. */
    private var next = 0L
    private var dropUntil = 0L

    init {
        audioStart = firstFrame(src)
        val h = src.readFully(audioStart, 4).map { it.toInt() and 0xFF }
        val head = (h[0] shl 24) or (h[1] shl 16) or (h[2] shl 8) or h[3]
        val version = (head ushr 19) and 3 // 3: MPEG-1, 2: MPEG-2, 0: MPEG-2.5
        val bitIndex = (head ushr 12) and 15
        val rateIndex = (head ushr 10) and 3
        val mode = (head ushr 6) and 3
        sampleRate = RATES[rateIndex] / when (version) { 3 -> 1; 2 -> 2; else -> 4 }
        channels = if (mode == 3) 1 else 2
        perFrame = if (version == 3) 1152 else 576
        bitrate = (if (version == 3) BITRATES_V1 else BITRATES_V2)[bitIndex] * 1000
        // The Xing/Info header sits after the side info in the first frame.
        val side = if (version == 3) (if (mode == 3) 17 else 32) else (if (mode == 3) 9 else 17)
        val xingAt = audioStart + 4 + side
        val x = runCatching { src.readFully(xingAt, 120) }.getOrNull()
        val tag = x?.let { String(it, 0, 4, Charsets.ISO_8859_1) }
        var frames = -1L
        var table: IntArray? = null
        if (tag == "Xing" || tag == "Info") {
            val flags = int32(x, 4)
            var at = 8
            if (flags and 1 != 0) { frames = int32(x, at).toLong() and 0xFFFFFFFFL; at += 4 }
            if (flags and 2 != 0) at += 4
            // Only a VBR file's (Xing) table is used: a CBR file's (Info) is the bytes in proportion, rounded to 1/256.
            if (flags and 4 != 0 && tag == "Xing") table = IntArray(100) { x[at + it].toInt() and 0xFF }
        }
        toc = table
        xingFrames = frames
        // A Xing/Info frame is silence that only describes the file: the sound starts after it (LAME's frame count
        // leaves it out too). JLayer would hand out some such frames as silence and skip others.
        if (tag == "Xing" || tag == "Info") {
            val padding = (head ushr 9) and 1
            soundStart = audioStart + (if (version == 3) 144 else 72) * bitrate / sampleRate + padding
        } else soundStart = audioStart
        val audioBytes = (src.length - soundStart).coerceAtLeast(0)
        durationFrames = when {
            frames > 0 -> frames * perFrame
            bitrate > 0 -> audioBytes * 8 * sampleRate / bitrate
            else -> 0
        }
        bits = Bitstream(stream(soundStart))
    }

    private fun stream(from: Long): InputStream = object : InputStream() {
        private var pos = from
        override fun read(): Int {
            val one = ByteArray(1)
            return if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n = try {
                src.read(pos, b, off, len)
            } catch (e: java.io.IOException) {
                ioError = e
                throw e
            }
            if (n > 0) pos += n
            return n
        }
    }

    override fun seek(frame: Long) {
        val asked = frame.coerceIn(0, if (durationFrames > 0) durationFrames else Long.MAX_VALUE)
        // A Layer III frame's data can start in the frames before it (the bit reservoir): decoding starts two frames
        // early and those are dropped, so the first sound after a seek is whole.
        val target = (asked - 2L * perFrame).coerceAtLeast(0)
        val audioBytes = (src.length - soundStart).coerceAtLeast(0)
        val byte = when {
            target == 0L -> 0L
            toc != null && durationFrames > 0 -> {
                // The table: for each whole percent of the time, the byte offset as a 256th of the audio.
                val pct = (target * 100.0 / durationFrames).coerceIn(0.0, 99.999)
                val i = pct.toInt()
                val a = toc[i].toDouble()
                val b = if (i < 99) toc[i + 1].toDouble() else 256.0
                ((a + (b - a) * (pct - i)) / 256.0 * audioBytes).toLong()
            }
            // The frames' count known: the bytes in proportion (a CBR file's first frame can say another bit rate).
            durationFrames > 0 && xingFrames > 0 -> (target.toDouble() / durationFrames * audioBytes).toLong()
            bitrate > 0 -> target * bitrate / 8 / sampleRate
            else -> 0L
        }.coerceIn(0, audioBytes)
        src.willRead(soundStart + byte)
        runCatching { bits.close() }
        ioError = null
        bits = Bitstream(stream(soundStart + byte))
        dec = JLayer()
        // Where it landed, as near as the file says: the frame the byte stands for (CBR exact to the frame).
        next = if (byte == 0L) 0L else target
        dropUntil = asked
    }

    override fun read(): PcmChunk? {
        while (true) {
            val h = try {
                bits.readFrame()
            } catch (e: javazoom.jl.decoder.BitstreamException) {
                ioError?.let { throw it }
                val ex = e.exception ?: e.cause
                if (ex is java.io.IOException) throw ex
                null
            } catch (e: java.io.IOException) {
                throw e
            } catch (_: Exception) {
                ioError?.let { throw it }
                null
            }
            ioError?.let { throw it }
            if (h == null) return null
            val out = try { dec.decodeFrame(h, bits) as SampleBuffer } catch (e: Exception) { bits.closeFrame(); continue }
            bits.closeFrame()
            val ch = out.channelCount.coerceIn(1, 2)
            val n = out.bufferLength / ch
            if (n <= 0) continue
            val start = next
            next += n
            if (durationFrames > 0 && start >= durationFrames) return null
            val keepFrom = DecoderLimits.dropped(dropUntil, start, n)
            var keepTo = n
            if (durationFrames > 0 && start + keepTo > durationFrames) keepTo = (durationFrames - start).toInt()
            if (keepTo <= keepFrom) continue
            val frames = keepTo - keepFrom
            val pcm = out.buffer
            val data = FloatArray(frames * 2)
            for (i in 0 until frames) {
                val k = keepFrom + i
                val l = pcm[k * ch] / 32768f
                data[2 * i] = l
                data[2 * i + 1] = if (ch == 2) pcm[k * 2 + 1] / 32768f else l
            }
            dropUntil = 0
            return PcmChunk(data, frames, start + keepFrom)
        }
    }

    override fun close() {
        runCatching { bits.close() }
        src.close()
    }

    companion object {
        private val RATES = intArrayOf(44100, 48000, 32000, 0)
        private val BITRATES_V1 = intArrayOf(0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0)
        private val BITRATES_V2 = intArrayOf(0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160, 0)

        private fun int32(b: ByteArray, at: Int) =
            ((b[at].toInt() and 0xFF) shl 24) or ((b[at + 1].toInt() and 0xFF) shl 16) or ((b[at + 2].toInt() and 0xFF) shl 8) or (b[at + 3].toInt() and 0xFF)

        /** Whether [head] (a file's first bytes) starts an MP3: an ID3v2 tag, or a Layer III frame's sync word. */
        fun looksLikeMp3(head: ByteArray): Boolean {
            if (head.size >= 3 && head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) return true
            return head.size >= 2 && isLayer3Sync(head[0].toInt() and 0xFF, head[1].toInt() and 0xFF)
        }

        /** An MPEG audio frame's sync with Layer III (ADTS AAC shares the sync but says layer 0). */
        private fun isLayer3Sync(b0: Int, b1: Int) = b0 == 0xFF && (b1 and 0xE0) == 0xE0 && ((b1 ushr 1) and 3) == 1 && ((b1 ushr 3) and 3) != 1

        /** The first frame's byte: after an ID3v2 tag (and its footer), at the next Layer III sync with a usable header. */
        internal fun firstFrame(src: ByteSource): Long {
            var pos = 0L
            val id3 = src.readFully(0, 10)
            if (id3[0] == 'I'.code.toByte() && id3[1] == 'D'.code.toByte() && id3[2] == '3'.code.toByte()) {
                val size = ((id3[6].toInt() and 0x7F) shl 21) or ((id3[7].toInt() and 0x7F) shl 14) or ((id3[8].toInt() and 0x7F) shl 7) or (id3[9].toInt() and 0x7F)
                pos = 10L + size + (if (id3[5].toInt() and 0x10 != 0) 10 else 0)
            }
            // Some files pad between the tag and the audio: look a little way on for the sync.
            val look = src.readFully(pos, minOf(64 * 1024L, src.length - pos).toInt().coerceAtLeast(4))
            for (i in 0 until look.size - 3) {
                val b1 = look[i + 1].toInt() and 0xFF
                val b2 = look[i + 2].toInt() and 0xFF
                if (isLayer3Sync(look[i].toInt() and 0xFF, b1) && (b2 ushr 4) in 1..14 && ((b2 ushr 2) and 3) != 3) return pos + i
            }
            throw java.io.IOException("no MP3 frame found")
        }
    }
}
