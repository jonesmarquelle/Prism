package desktop.player

import com.jcraft.jogg.Packet
import com.jcraft.jorbis.Block
import com.jcraft.jorbis.Comment
import com.jcraft.jorbis.DspState
import com.jcraft.jorbis.Info
import io.github.jaredmdobson.concentus.OpusDecoder as Concentus
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * Ogg files (B26): Vorbis through JOrbis (LGPL) and Opus through Concentus (BSD-3, the streams' decoder), both pure
 * Java. The first audio stream in the file is played (others are stepped over).
 *
 * Where each decoded sample belongs is taken from the pages' granule positions, never guessed: what is decoded before
 * the first page with a granule waits, and that granule says where it all sits. So the song starts at its first real
 * sample (Opus' pre-skip and Vorbis' start dropped), ends at its last (the end page's granule cuts the padding), and a
 * seek (a binary search over pages, from a little before the target so the decoder settles) lands exactly.
 */
class OggDecoder(private val src: ByteSource) : Decoder {
    private interface Codec {
        val rate: Int
        val channels: Int
        /** Samples at the start that aren't the song (Opus pre-skip). */
        val preSkip: Long
        /** How far before a seek target decoding starts, so the decoder has settled. */
        val preRoll: Long
        val name: String
        /** A header packet (in order); false once the headers are done and [packet] is audio. */
        fun header(packet: ByteArray, index: Int): Boolean
        fun start()
        /** Stereo interleaved floats for one audio packet (may be empty). */
        fun decode(packet: ByteArray): FloatArray
    }

    private class Page(val pos: Long, val headerType: Int, val granule: Long, val serial: Int, val lacing: IntArray, val dataStart: Long, val end: Long)

    private val impl: Codec
    private val serial: Int
    /** The first page holding audio (after the headers). */
    private val audioStart: Long
    override val sampleRate: Int
    override val channels: Int
    override val durationFrames: Long
    override val codec: String get() = impl.name

    // The packet reader's place.
    private var pagePos = 0L
    private var page: Page? = null
    private var segment = 0
    private var segPos = 0L
    private val partial = ByteArrayOutputStream()
    /** After a seek: the rest of a packet that began before the first page read is dropped. */
    private var skipContinued = false
    private var skipping = false
    /** Reading started at the first audio page, so sound with no granule yet can be placed from 0. */
    private var fromStart = true

    // Where decoded samples belong.
    private var known = Long.MIN_VALUE
    private val pending = ArrayList<FloatArray>()
    private var pendingFrames = 0L
    private val ready = ArrayDeque<PcmChunk>()
    private var dropUntil = 0L
    private var ended = false

    init {
        // The first stream's headers.
        pagePos = 0
        val first = pageAt(0) ?: throw IOException("not an Ogg file")
        serial = first.serial
        val firstPacket = readPacketBytes(first.dataStart, first.lacing)
        impl = when {
            firstPacket.size >= 7 && firstPacket[0].toInt() == 1 && String(firstPacket, 1, 6, Charsets.ISO_8859_1) == "vorbis" -> VorbisCodec()
            firstPacket.size >= 19 && String(firstPacket, 0, 8, Charsets.ISO_8859_1) == "OpusHead" -> OpusCodec()
            else -> throw IOException("an Ogg stream that isn't Vorbis or Opus")
        }
        // Headers, packet by packet; audio starts on the page after the last header's (both formats start audio on a
        // fresh page).
        pagePos = 0
        var index = 0
        var afterHeaders = -1L
        while (afterHeaders < 0) {
            val p = nextPacket() ?: throw IOException("the Ogg stream ends in its headers")
            if (impl.header(p, index++)) { if (index > 64) throw IOException("too many Ogg headers") }
            else afterHeaders = page!!.pos
        }
        audioStart = afterHeaders
        sampleRate = DecoderLimits.rate(impl.rate, "Ogg")
        if (impl.channels < 1) throw IOException("an Ogg stream of no channels")
        channels = impl.channels
        durationFrames = (lastGranule() - impl.preSkip).coerceAtLeast(0)
        restartAt(audioStart, fromStart = true)
    }

    // ------------------------------------------------------------------ Pages and packets

    private fun pageAt(pos: Long): Page? {
        if (pos + 27 > src.length) return null
        val h = src.readFully(pos, 27)
        if (h[0] != 'O'.code.toByte() || h[1] != 'g'.code.toByte() || h[2] != 'g'.code.toByte() || h[3] != 'S'.code.toByte() || h[4].toInt() != 0) return null
        val nseg = h[26].toInt() and 0xFF
        if (pos + 27 + nseg > src.length) return null
        val lace = src.readFully(pos + 27, nseg)
        val lacing = IntArray(nseg) { lace[it].toInt() and 0xFF }
        val size = lacing.sum()
        val dataStart = pos + 27 + nseg
        if (dataStart + size > src.length) return null
        var granule = 0L
        for (k in 7 downTo 0) granule = (granule shl 8) or (h[6 + k].toLong() and 0xFF)
        val ser = (h[14].toInt() and 0xFF) or ((h[15].toInt() and 0xFF) shl 8) or ((h[16].toInt() and 0xFF) shl 16) or ((h[17].toInt() and 0xFF) shl 24)
        return Page(pos, h[5].toInt() and 0xFF, granule, ser, lacing, dataStart, dataStart + size)
    }

    /** The CRC check of a page found by searching (a stray "OggS" in the audio is not a page). */
    private fun checked(p: Page): Boolean {
        val bytes = src.readFully(p.pos, (p.end - p.pos).toInt())
        val stored = (bytes[22].toLong() and 0xFF) or ((bytes[23].toLong() and 0xFF) shl 8) or ((bytes[24].toLong() and 0xFF) shl 16) or ((bytes[25].toLong() and 0xFF) shl 24)
        for (i in 22..25) bytes[i] = 0
        var crc = 0L
        for (b in bytes) crc = ((crc shl 8) xor CRC[(((crc ushr 24) xor (b.toLong() and 0xFF)) and 0xFF).toInt()].toLong()) and 0xFFFFFFFFL
        return crc == stored
    }

    /** The first real page of this stream at or after [from], or null. */
    private fun findPage(from: Long, to: Long = src.length): Page? {
        var p = from
        val buf = ByteArray(64 * 1024)
        while (p < to - 4) {
            val n = src.read(p, buf, 0, minOf(buf.size.toLong(), to - p).toInt())
            if (n < 4) return null
            for (i in 0 until n - 3) {
                if (buf[i] == 'O'.code.toByte() && buf[i + 1] == 'g'.code.toByte() && buf[i + 2] == 'g'.code.toByte() && buf[i + 3] == 'S'.code.toByte()) {
                    val pg = pageAt(p + i) ?: continue
                    if (pg.serial == serial && checked(pg)) return pg
                }
            }
            p += n - 3
        }
        return null
    }

    private fun readPacketBytes(dataStart: Long, lacing: IntArray): ByteArray {
        var n = 0
        for (l in lacing) { n += l; if (l < 255) break }
        return src.readFully(dataStart, n)
    }

    /** The next whole packet of this stream; null at the end. [page] is then the page it ended on. */
    private fun nextPacket(): ByteArray? {
        while (true) {
            var pg = page
            if (pg == null || segment >= pg.lacing.size) {
                val n = pageAt(pagePos) ?: findPage(pagePos) ?: return null
                pagePos = n.end
                if (n.serial != serial) { page = null; continue }
                page = n; segment = 0; segPos = n.dataStart
                // A page with no segments (allowed) carries nothing: on to the next.
                if (n.lacing.isEmpty()) continue
                if (n.headerType and 1 == 0) { partial.reset(); skipping = false } else if (skipContinued) skipping = true
                skipContinued = false
                pg = n
            }
            val l = pg.lacing[segment++]
            if (!skipping) {
                // A packet that never ends (a damaged file) would be held whole: refused past 16 MB.
                if (partial.size() + l > DecoderLimits.MAX_PACKET) throw IOException("an Ogg packet over 16 MB")
                partial.write(src.readFully(segPos, l), 0, l)
            }
            segPos += l
            if (l < 255) {
                if (skipping) { skipping = false; partial.reset(); continue }
                val out = partial.toByteArray()
                partial.reset()
                return out
            }
        }
    }

    // ------------------------------------------------------------------ Decoding

    private fun restartAt(pos: Long, fromStart: Boolean) {
        pagePos = pos; page = null; segment = 0
        partial.reset()
        skipContinued = !fromStart
        this.fromStart = fromStart
        skipping = false
        known = Long.MIN_VALUE
        pending.clear(); pendingFrames = 0
        ready.clear()
        ended = false
        impl.start()
    }

    private fun emit(data: FloatArray, at: Long) {
        var frames = data.size / 2
        var from = 0
        var pos = at
        if (pos < dropUntil) {
            val skip = minOf(frames.toLong(), dropUntil - pos).toInt()
            from = skip; frames -= skip; pos += skip
        }
        if (durationFrames > 0 && pos + frames > durationFrames) frames = (durationFrames - pos).coerceAtLeast(0).toInt()
        if (frames <= 0) return
        ready.addLast(PcmChunk(if (from == 0 && frames * 2 == data.size) data else data.copyOfRange(from * 2, (from + frames) * 2), frames, pos))
    }

    override fun read(): PcmChunk? {
        while (ready.isEmpty() && !ended) {
            val packet = nextPacket() ?: run {
                // The end: what waited without a granule plays on from where it is known to be (or from 0).
                if (known == Long.MIN_VALUE && pending.isNotEmpty()) { known = 0; pending.forEach { emit(it, known); known += it.size / 2 } ; pending.clear() }
                ended = true
                null
            } ?: break
            val pcm = impl.decode(packet)
            val pg = page
            val lastOnPage = pg != null && segment >= pg.lacing.size
            if (known != Long.MIN_VALUE) {
                if (pcm.isNotEmpty()) { emit(pcm, known); known += pcm.size / 2 }
            } else {
                if (pcm.isNotEmpty()) { pending += pcm; pendingFrames += pcm.size / 2 }
                // Pages without granules (damaged): 5 s waiting is far past any real page. From the start it plays on
                // from 0, as at the end; elsewhere there's no telling where it belongs.
                if (pendingFrames > sampleRate * 5L) {
                    if (!fromStart) throw IOException("Ogg pages without positions")
                    known = 0; pending.forEach { emit(it, known); known += it.size / 2 }; pending.clear(); pendingFrames = 0
                    continue
                }
                if (lastOnPage && pg!!.granule >= 0 && pg.granule != -1L) {
                    var at = pg.granule - impl.preSkip - pendingFrames
                    for (c in pending) { emit(c, at); at += c.size / 2 }
                    known = pg.granule - impl.preSkip
                    pending.clear(); pendingFrames = 0
                }
            }
            if (durationFrames > 0 && known != Long.MIN_VALUE && known >= durationFrames && ready.isEmpty()) ended = true
        }
        return ready.removeFirstOrNull()
    }

    override fun seek(frame: Long) {
        val target = frame.coerceAtLeast(0)
        dropUntil = target
        val goal = target + impl.preSkip - impl.preRoll
        if (goal <= 0) { restartAt(audioStart, fromStart = true); return }
        // The last page of this stream whose granule is at or before the goal: decoding starts there.
        var lo = audioStart; var hi = src.length; var best = audioStart
        repeat(40) {
            if (hi - lo < 8192) return@repeat
            val mid = lo + (hi - lo) / 2
            var pg = findPage(mid, hi)
            while (pg != null && pg.granule == -1L) pg = findPage(pg.end, hi)
            if (pg == null) hi = mid
            else if (pg.granule <= goal) { best = pg.pos; lo = pg.end } else hi = mid
        }
        // Linear from there to the last page before the goal (the search stops within a few pages).
        var p = pageAt(best)
        while (p != null) {
            val next = findPage(p.end) ?: break
            if (next.granule != -1L && next.granule > goal) break
            if (next.granule != -1L) best = next.pos
            p = next
        }
        restartAt(best, fromStart = best == audioStart)
        src.willRead(best)
    }

    /** The last page's granule (the stream's end), from the file's last 256 KB. */
    private fun lastGranule(): Long {
        val len = src.length
        var from = maxOf(audioStart, len - (256 shl 10))
        var last = -1L
        while (true) {
            val pg = findPage(from) ?: break
            if (pg.granule != -1L) last = pg.granule
            from = pg.end
        }
        return if (last < 0) 0 else last
    }

    override fun close() = src.close()

    // ------------------------------------------------------------------ The two codecs

    private class VorbisCodec : Codec {
        private val info = Info().apply { init() }
        private val comment = Comment().apply { init() }
        private var dsp: DspState? = null
        private var block: Block? = null
        private val pcmOut = arrayOfNulls<Array<FloatArray>>(1)
        private var index = IntArray(0)
        override val rate get() = info.rate
        override val channels get() = minOf(info.channels, 2)
        override val preSkip = 0L
        override val preRoll = 4096L
        override val name = "vorbis"

        private fun packet(b: ByteArray, first: Boolean) = Packet().apply {
            packet_base = b; packet = 0; bytes = b.size; b_o_s = if (first) 1 else 0; e_o_s = 0; granulepos = -1
        }

        override fun header(packet: ByteArray, index: Int): Boolean {
            if (index >= 3) return false
            // The comments aren't used, and JOrbis takes their lengths on trust (a damaged one asked for gigabytes):
            // it is given an empty comment header instead, once the packet is seen to be one.
            val p = if (index == 1 && packet.size >= 7 && packet[0].toInt() == 3) EMPTY_COMMENTS else packet
            if (info.synthesis_headerin(comment, packet(p, index == 0)) < 0) throw IOException("bad Vorbis header $index")
            return true
        }

        private companion object {
            /** Type 3, "vorbis", a vendor of 0 bytes, 0 comments, the framing bit. */
            val EMPTY_COMMENTS = byteArrayOf(3) + "vorbis".toByteArray(Charsets.ISO_8859_1) + ByteArray(8) + byteArrayOf(1)
        }

        override fun start() {
            val d = DspState()
            d.synthesis_init(info)
            dsp = d
            block = Block(d)
            index = IntArray(info.channels)
        }

        override fun decode(packet: ByteArray): FloatArray {
            val d = dsp ?: return FloatArray(0)
            val b = block ?: return FloatArray(0)
            if (b.synthesis(packet(packet, false)) != 0) return FloatArray(0)
            d.synthesis_blockin(b)
            var out = FloatArray(0)
            while (true) {
                @Suppress("UNCHECKED_CAST")
                val n = d.synthesis_pcmout(pcmOut as Array<Array<FloatArray>>, index)
                if (n <= 0) break
                val pcm = pcmOut[0]!!
                val add = FloatArray(n * 2)
                val l = pcm[0]; val r = if (info.channels > 1) pcm[1] else pcm[0]
                val il = index[0]; val ir = if (info.channels > 1) index[1] else index[0]
                for (i in 0 until n) { add[2 * i] = l[il + i]; add[2 * i + 1] = r[ir + i] }
                out = if (out.isEmpty()) add else out + add
                d.synthesis_read(n)
            }
            return out
        }
    }

    private class OpusCodec : Codec {
        override val rate = 48000
        override var channels = 2; private set
        private var streamChannels = 2
        override var preSkip = 0L; private set
        override val preRoll = 3840L
        override val name = "opus"
        private var dec: Concentus? = null
        private val pcm = ShortArray(5760 * 2)

        override fun header(packet: ByteArray, index: Int): Boolean = when (index) {
            0 -> {
                if (packet.size < 19) throw IOException("a short OpusHead")
                streamChannels = packet[9].toInt() and 0xFF
                if (streamChannels !in 1..2 || (packet.size > 18 && packet[18].toInt() != 0)) throw IOException("Opus with $streamChannels channels")
                channels = streamChannels
                preSkip = ((packet[10].toInt() and 0xFF) or ((packet[11].toInt() and 0xFF) shl 8)).toLong()
                true
            }
            1 -> true // OpusTags
            else -> false
        }

        override fun start() { dec = Concentus(48000, streamChannels) }

        override fun decode(packet: ByteArray): FloatArray {
            val d = dec ?: return FloatArray(0)
            val n = d.decode(packet, 0, packet.size, pcm, 0, 5760, false)
            val out = FloatArray(n * 2)
            for (i in 0 until n) {
                val l = pcm[i * streamChannels] / 32768f
                out[2 * i] = l
                out[2 * i + 1] = if (streamChannels == 2) pcm[i * 2 + 1] / 32768f else l
            }
            return out
        }
    }

    private companion object {
        val CRC = IntArray(256) { i ->
            var r = i shl 24
            repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04c11db7 else r shl 1 }
            r
        }
    }
}
