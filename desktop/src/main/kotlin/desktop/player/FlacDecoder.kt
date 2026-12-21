package desktop.player

import java.io.EOFException
import java.io.IOException

/**
 * FLAC, Prism's own pure-Kotlin decoder (B26), written from the format's specification (RFC 9639): every bit depth from
 * 4 to 32, any sample rate (hi-res 88.2 to 384 kHz included), one to eight channels (the first two are played; mono
 * goes to both sides), fixed and variable block sizes, every subframe kind (constant, verbatim, fixed, LPC) and stereo
 * decorrelation. Seeks are exact: through the file's seek table when it has one, else by a binary search over frame
 * headers (each one's CRC-8 checked, so a stray sync in the audio is never taken for a frame), then decoding forward.
 * Lossless, so no priming or padding: the song is exactly STREAMINFO's sample count.
 */
class FlacDecoder(private val src: ByteSource) : Decoder, HiResInfo {
    override val sampleRate: Int
    override val channels: Int
    override val bitsPerSample: Int
    override val durationFrames: Long
    override val codec = "flac"
    private val streamChannels: Int
    private val minBlock: Int
    private val maxBlock: Int
    /** Where the first frame starts (after the metadata blocks). */
    private val firstFrame: Long
    /** The seek table's points: (sample, byte offset from [firstFrame]). */
    private val seekPoints: List<Pair<Long, Long>>

    private var pos: Long
    private var dropUntil = 0L
    private var ended = false

    init {
        var p = 0L
        var head = src.readFully(0, 4)
        // An ID3v2 tag before the stream (some taggers write one): stepped over.
        if (head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte()) {
            val h = src.readFully(0, 10)
            val size = ((h[6].toInt() and 0x7F) shl 21) or ((h[7].toInt() and 0x7F) shl 14) or ((h[8].toInt() and 0x7F) shl 7) or (h[9].toInt() and 0x7F)
            p = 10L + size + if (h[5].toInt() and 0x10 != 0) 10 else 0
            head = src.readFully(p, 4)
        }
        if (String(head, Charsets.ISO_8859_1) != "fLaC") throw IOException("not a FLAC file")
        p += 4
        var rate = 0; var ch = 0; var bits = 0; var total = 0L; var minB = 0; var maxB = 0
        val points = ArrayList<Pair<Long, Long>>()
        while (true) {
            val b = src.readFully(p, 4)
            val last = b[0].toInt() and 0x80 != 0
            val type = b[0].toInt() and 0x7F
            val len = ((b[1].toInt() and 0xFF) shl 16) or ((b[2].toInt() and 0xFF) shl 8) or (b[3].toInt() and 0xFF)
            p += 4
            if (len > src.length - p) throw IOException("a FLAC metadata block past the file's end")
            when (type) {
                0 -> {
                    val s = src.readFully(p, 34)
                    minB = u16(s, 0); maxB = u16(s, 2)
                    rate = ((s[10].toInt() and 0xFF) shl 12) or ((s[11].toInt() and 0xFF) shl 4) or ((s[12].toInt() and 0xF0) ushr 4)
                    ch = ((s[12].toInt() and 0x0E) ushr 1) + 1
                    bits = (((s[12].toInt() and 0x01) shl 4) or ((s[13].toInt() and 0xF0) ushr 4)) + 1
                    total = ((s[13].toLong() and 0x0F) shl 32) or ((s[14].toLong() and 0xFF) shl 24) or ((s[15].toLong() and 0xFF) shl 16) or
                        ((s[16].toLong() and 0xFF) shl 8) or (s[17].toLong() and 0xFF)
                }
                3 -> {
                    val t = src.readFully(p, len)
                    for (k in 0 until len / 18) {
                        val sample = be64(t, k * 18)
                        if (sample == -1L) continue // a placeholder point
                        points += sample to be64(t, k * 18 + 8)
                    }
                }
            }
            p += len
            if (last) break
        }
        if (rate == 0 || ch == 0) throw IOException("FLAC without STREAMINFO")
        if (bits < 4) throw IOException("$bits-bit FLAC")
        sampleRate = DecoderLimits.rate(rate, "FLAC"); streamChannels = ch; channels = minOf(ch, 2); bitsPerSample = bits
        durationFrames = total; minBlock = minB; maxBlock = maxB
        firstFrame = p; pos = p
        // Points before the start or past the file's end are damage, never a place to go.
        seekPoints = points.filter { it.first >= 0 && it.second >= 0 && it.second < src.length - p }.sortedBy { it.first }
    }

    // ------------------------------------------------------------------ Frames

    private class Header(val blockSize: Int, val rate: Int, val assignment: Int, val bits: Int, val firstSample: Long, val length: Int)

    /** The frame header at [at] if one is there and its CRC-8 holds, else null. */
    private fun header(at: Long): Header? {
        val n = minOf(16L, src.length - at).toInt()
        if (n < 6) return null
        val h = src.readFully(at, n)
        if ((h[0].toInt() and 0xFF) != 0xFF || (h[1].toInt() and 0xFE) != 0xF8) return null
        val variable = h[1].toInt() and 1 == 1
        val bsCode = (h[2].toInt() and 0xF0) ushr 4
        val srCode = h[2].toInt() and 0x0F
        val assignment = (h[3].toInt() and 0xF0) ushr 4
        val ssCode = (h[3].toInt() and 0x0E) ushr 1
        if (bsCode == 0 || srCode == 15 || assignment > 10 || ssCode == 3 || h[3].toInt() and 1 != 0) return null
        // The frame or sample number, UTF-8 style.
        var i = 4
        val first = h[i++].toInt() and 0xFF
        var extra = when {
            first and 0x80 == 0 -> 0
            first and 0xE0 == 0xC0 -> 1
            first and 0xF0 == 0xE0 -> 2
            first and 0xF8 == 0xF0 -> 3
            first and 0xFC == 0xF8 -> 4
            first and 0xFE == 0xFC -> 5
            first == 0xFE -> 6
            else -> return null
        }
        var num = (if (extra == 0) first else first and (0x3F ushr extra)).toLong()
        while (extra-- > 0) {
            if (i >= n) return null
            val c = h[i++].toInt() and 0xFF
            if (c and 0xC0 != 0x80) return null
            num = (num shl 6) or (c and 0x3F).toLong()
        }
        val blockSize = when (bsCode) {
            1 -> 192
            in 2..5 -> 576 shl (bsCode - 2)
            6 -> { if (i >= n) return null; (h[i++].toInt() and 0xFF) + 1 }
            7 -> { if (i + 1 >= n) return null; (u16(h, i) + 1).also { i += 2 } }
            else -> 256 shl (bsCode - 8)
        }
        val rate = when (srCode) {
            0 -> sampleRate
            1 -> 88200; 2 -> 176400; 3 -> 192000; 4 -> 8000; 5 -> 16000; 6 -> 22050; 7 -> 24000
            8 -> 32000; 9 -> 44100; 10 -> 48000; 11 -> 96000
            12 -> { if (i >= n) return null; (h[i++].toInt() and 0xFF) * 1000 }
            13 -> { if (i + 1 >= n) return null; u16(h, i).also { i += 2 } }
            else -> { if (i + 1 >= n) return null; (u16(h, i) * 10).also { i += 2 } }
        }
        val bits = when (ssCode) { 0 -> bitsPerSample; 1 -> 8; 2 -> 12; 4 -> 16; 5 -> 20; 6 -> 24; else -> 32 }
        if (i >= n) return null
        if (crc8(h, i) != (h[i].toInt() and 0xFF)) return null
        // A header for another channel count isn't one of this stream's frames.
        if ((if (assignment < 8) assignment + 1 else 2) != streamChannels) return null
        val firstSample = if (variable) num else num * (if (minBlock == maxBlock && minBlock > 0) minBlock else blockSize)
        return Header(blockSize, rate, assignment, bits, firstSample, i + 1)
    }

    private var chanBufs = Array(streamChannels) { IntArray(maxOf(maxBlock, 4096)) }

    /** Decodes the frame at [pos]; returns its first sample and block size, leaving [pos] after it. Null at the end. */
    private fun decodeFrame(): Pair<Long, Int>? {
        if (pos >= src.length) return null
        val h = header(pos) ?: return resync()
        val r = BitReader(src, pos + h.length)
        val n = h.blockSize
        if (chanBufs[0].size < n) chanBufs = Array(streamChannels) { IntArray(n) }
        val chans = if (h.assignment < 8) h.assignment + 1 else 2
        for (c in 0 until minOf(chans, streamChannels)) {
            val extraBit = when (h.assignment) { 8 -> if (c == 1) 1 else 0; 9 -> if (c == 0) 1 else 0; 10 -> if (c == 1) 1 else 0; else -> 0 }
            subframe(r, chanBufs[c], n, h.bits + extraBit)
        }
        val a = chanBufs[0]; val b = if (streamChannels > 1) chanBufs[1] else chanBufs[0]
        when (h.assignment) {
            8 -> for (i in 0 until n) b[i] = a[i] - b[i]
            9 -> for (i in 0 until n) a[i] = a[i] + b[i]
            10 -> for (i in 0 until n) {
                val side = b[i]
                val mid = (a[i] shl 1) or (side and 1)
                a[i] = (mid + side) shr 1
                b[i] = (mid - side) shr 1
            }
        }
        r.alignToByte()
        pos = r.bytePos() + 2 // the frame's CRC-16
        frameBits = h.bits
        return h.firstSample to n
    }

    private var frameBits = 16

    /** A frame that doesn't start where the last one ended (a damaged file): the next real one. */
    private fun resync(): Pair<Long, Int>? {
        val next = findFrame(pos + 1, src.length) ?: return null
        pos = next.first
        return decodeFrame()
    }

    private fun subframe(r: BitReader, out: IntArray, n: Int, bps0: Int) {
        if (r.bits(1) != 0) throw IOException("bad subframe")
        val type = r.bits(6)
        var wasted = 0
        if (r.bits(1) == 1) wasted = r.unary() + 1
        val bps = bps0 - wasted
        if (bps !in 1..33) throw IOException("a FLAC subframe of $bps bits")
        when {
            type == 0 -> { val v = r.signed(bps); for (i in 0 until n) out[i] = v }
            type == 1 -> for (i in 0 until n) out[i] = r.signed(bps)
            type in 8..12 -> {
                val order = type - 8
                if (order > n) throw IOException("FLAC order $order over a block of $n")
                for (i in 0 until order) out[i] = r.signed(bps)
                residual(r, out, n, order)
                when (order) {
                    1 -> for (i in 1 until n) out[i] += out[i - 1]
                    2 -> for (i in 2 until n) out[i] += 2 * out[i - 1] - out[i - 2]
                    3 -> for (i in 3 until n) out[i] += 3 * out[i - 1] - 3 * out[i - 2] + out[i - 3]
                    4 -> for (i in 4 until n) out[i] += 4 * out[i - 1] - 6 * out[i - 2] + 4 * out[i - 3] - out[i - 4]
                }
            }
            type >= 32 -> {
                val order = type - 31
                if (order > n) throw IOException("FLAC order $order over a block of $n")
                for (i in 0 until order) out[i] = r.signed(bps)
                val precision = r.bits(4) + 1
                if (precision == 16) throw IOException("bad LPC precision")
                val shift = r.signed(5)
                if (shift < 0) throw IOException("a negative LPC shift")
                val coefs = IntArray(order) { r.signed(precision) }
                residual(r, out, n, order)
                for (i in order until n) {
                    var sum = 0L
                    for (j in 0 until order) sum += coefs[j].toLong() * out[i - j - 1]
                    out[i] += (sum shr shift).toInt()
                }
            }
            else -> throw IOException("reserved subframe type $type")
        }
        if (wasted > 0) for (i in 0 until n) out[i] = out[i] shl wasted
    }

    private fun residual(r: BitReader, out: IntArray, n: Int, order: Int) {
        val method = r.bits(2)
        if (method > 1) throw IOException("reserved residual coding")
        val paramBits = if (method == 0) 4 else 5
        val escape = (1 shl paramBits) - 1
        val partOrder = r.bits(4)
        val parts = 1 shl partOrder
        // Every partition the same size, the first one big enough for the warm-up samples: else writes past the block.
        if ((n shr partOrder) shl partOrder != n || (n shr partOrder) < order) throw IOException("FLAC partitions don't fit the block")
        var i = order
        for (p in 0 until parts) {
            val count = (n shr partOrder) - if (p == 0) order else 0
            val param = r.bits(paramBits)
            if (param == escape) {
                val raw = r.bits(5)
                for (k in 0 until count) out[i++] = if (raw == 0) 0 else r.signed(raw)
            } else {
                for (k in 0 until count) out[i++] = r.rice(param)
            }
        }
    }

    // ------------------------------------------------------------------ Seeking

    /** The first frame at or after [from] (before [to]) whose header checks out: its offset and header. */
    private fun findFrame(from: Long, to: Long): Pair<Long, Header>? {
        var p = maxOf(from, firstFrame)
        val buf = ByteArray(64 * 1024)
        while (p < to - 1) {
            val n = src.read(p, buf, 0, minOf(buf.size.toLong(), to - p).toInt())
            if (n <= 1) return null
            for (i in 0 until n - 1) {
                if ((buf[i].toInt() and 0xFF) == 0xFF && (buf[i + 1].toInt() and 0xFE) == 0xF8) {
                    header(p + i)?.let { return (p + i) to it }
                }
            }
            p += n - 1
        }
        return null
    }

    override fun seek(frame: Long) {
        val target = frame.coerceAtLeast(0)
        ended = false
        dropUntil = target
        // The seek table's last point at or before the target, else a binary search over the file's frames.
        val point = seekPoints.lastOrNull { it.first <= target }
        if (point != null && target - point.first < sampleRate * 10L) { pos = firstFrame + point.second; src.willRead(pos); return }
        var lo = firstFrame; var hi = src.length; var best = firstFrame
        repeat(40) {
            if (hi - lo < 4096) return@repeat
            val mid = lo + (hi - lo) / 2
            val f = findFrame(mid, hi)
            if (f == null) hi = mid
            else if (f.second.firstSample <= target) { best = f.first; lo = f.first + 1 } else hi = mid
        }
        pos = best
        src.willRead(pos)
    }

    override fun read(): PcmChunk? {
        while (!ended) {
            val (start, n) = try { decodeFrame() } catch (e: EOFException) { null } ?: run { ended = true; return null }
            var keepTo = n
            if (durationFrames > 0 && start >= durationFrames) { ended = true; return null }
            if (durationFrames > 0 && start + keepTo > durationFrames) keepTo = (durationFrames - start).toInt()
            val keepFrom = DecoderLimits.dropped(dropUntil, start, keepTo)
            if (keepTo <= keepFrom) continue
            dropUntil = 0
            val frames = keepTo - keepFrom
            val scale = 1f / (1L shl (frameBits - 1)).toFloat()
            val l = chanBufs[0]; val rr = if (streamChannels > 1) chanBufs[1] else l
            val out = FloatArray(frames * 2)
            for (i in 0 until frames) { out[2 * i] = l[keepFrom + i] * scale; out[2 * i + 1] = rr[keepFrom + i] * scale }
            return PcmChunk(out, frames, start + keepFrom)
        }
        return null
    }

    override fun close() = src.close()

    private companion object {
        fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        fun be64(b: ByteArray, i: Int): Long { var v = 0L; for (k in 0 until 8) v = (v shl 8) or (b[i + k].toLong() and 0xFF); return v }

        private val CRC8 = IntArray(256) { i ->
            var c = i
            repeat(8) { c = if (c and 0x80 != 0) ((c shl 1) xor 0x07) and 0xFF else (c shl 1) and 0xFF }
            c
        }
        fun crc8(b: ByteArray, n: Int): Int { var c = 0; for (i in 0 until n) c = CRC8[c xor (b[i].toInt() and 0xFF)]; return c }
    }
}

/** A lossless decoder's bit depth, for Stats for nerds and the quality line ("FLAC 24-bit 96 kHz"). */
interface HiResInfo {
    val bitsPerSample: Int
}

/** Big-endian bit reading over a [ByteSource] from [start], with a buffer of its own. */
internal class BitReader(private val src: ByteSource, start: Long) {
    private val buf = ByteArray(32 * 1024)
    private var bufStart = start
    private var bufLen = 0
    private var bufPos = 0
    private var acc = 0L
    private var accBits = 0

    private fun byte(): Int {
        if (bufPos >= bufLen) {
            bufStart += bufLen
            bufLen = src.read(bufStart, buf, 0, buf.size)
            bufPos = 0
            if (bufLen <= 0) { bufLen = 0; throw EOFException("end of the FLAC stream") }
        }
        return buf[bufPos++].toInt() and 0xFF
    }

    /** [n] bits (0..32) as an unsigned number. */
    fun bits(n: Int): Int {
        if (n == 0) return 0
        while (accBits < n) { acc = (acc shl 8) or byte().toLong(); accBits += 8 }
        accBits -= n
        return ((acc ushr accBits) and ((1L shl n) - 1)).toInt()
    }

    /** [n] bits as a two's-complement number. */
    fun signed(n: Int): Int {
        if (n == 0) return 0
        val v = bits(n)
        return if (n == 32) v else (v shl (32 - n)) shr (32 - n)
    }

    /** Zeros before the next 1 (the 1 is read too). */
    fun unary(): Int {
        var count = 0
        while (true) {
            if (accBits == 0) { acc = byte().toLong(); accBits = 8 }
            val v = acc and ((1L shl accBits) - 1)
            if (v == 0L) { count += accBits; accBits = 0; continue }
            val lead = java.lang.Long.numberOfLeadingZeros(v) - (64 - accBits)
            count += lead
            accBits -= lead + 1
            return count
        }
    }

    fun rice(param: Int): Int {
        val q = unary()
        val u = (q shl param) or bits(param)
        return (u ushr 1) xor -(u and 1)
    }

    fun alignToByte() { accBits -= accBits % 8 }

    /** The byte the reader is at (after [alignToByte]). */
    fun bytePos(): Long = bufStart + bufPos - accBits / 8
}
