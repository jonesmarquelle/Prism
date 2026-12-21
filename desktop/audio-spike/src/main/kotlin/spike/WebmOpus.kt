package spike

import io.github.jaredmdobson.concentus.OpusDecoder

/**
 * Minimal WebM (Matroska) demuxer for one audio track, reading over [RangedSource]: EBML header, SeekHead, Info,
 * Tracks, Cues (found through the SeekHead, wherever they are), then Clusters with SimpleBlock/BlockGroup (all lacing
 * kinds). Seeks by Cues, or by hopping cluster headers when a file has none.
 */
class WebmDemuxer(private val src: RangedSource) {
    class Frame(val timeNs: Long, val data: ByteArray)

    var codecId = ""; private set
    var codecPrivate = ByteArray(0); private set
    var codecDelayNs = 0L; private set
    var sampleRate = 0.0; private set
    var channels = 0; private set
    var durationNs = 0L; private set
    private var trackNumber = 1L
    private var timecodeScale = 1_000_000L
    private var segStart = 0L
    private var segEnd = 0L
    private var firstCluster = -1L
    private val cues = ArrayList<Pair<Long, Long>>() // (time ns, absolute cluster position)

    private val c = Cursor(src)
    private var clusterEnd = 0L
    private var clusterTc = 0L
    private val pending = ArrayDeque<Frame>()

    private fun vint(keepMarker: Boolean): Long {
        val b0 = c.u8()
        var len = 1
        var mask = 0x80
        while (len <= 8 && (b0 and mask) == 0) { len++; mask = mask shr 1 }
        require(len <= 8) { "bad vint at ${c.pos - 1}" }
        var v = (if (keepMarker) b0 else b0 and (mask - 1)).toLong()
        var allOnes = (b0 and (mask - 1)) == mask - 1
        repeat(len - 1) { val b = c.u8(); v = (v shl 8) or b.toLong(); if (b != 0xFF) allOnes = false }
        return if (!keepMarker && allOnes) -1 else v
    }
    private fun id() = vint(true)
    private fun size() = vint(false)
    private fun uint(n: Long): Long { var v = 0L; repeat(n.toInt()) { v = (v shl 8) or c.u8().toLong() }; return v }
    private fun float(n: Long): Double = if (n == 4L) java.lang.Float.intBitsToFloat(uint(4).toInt()).toDouble()
        else java.lang.Double.longBitsToDouble(uint(8))

    init {
        require(id() == 0x1A45DFA3L) { "not EBML" }
        c.skip(size())
        require(id() == 0x18538067L) { "no Segment" }
        val segSize = size()
        segStart = c.pos
        segEnd = if (segSize < 0) src.length else segStart + segSize
        var cuesPos = -1L
        while (c.pos < segEnd && firstCluster < 0) {
            val elStart = c.pos
            val eid = id(); val es = size(); val end = c.pos + es
            when (eid) {
                0x114D9B74L -> while (c.pos < end) { // SeekHead
                    val sid = id(); val ssz = size(); val send = c.pos + ssz
                    if (sid == 0x4DBBL) { var target = 0L; var p = -1L
                        while (c.pos < send) { val i = id(); val s = size()
                            when (i) { 0x53ABL -> target = uint(s); 0x53ACL -> p = uint(s); else -> c.skip(s) } }
                        if (target == 0x1C53BB6BL) cuesPos = segStart + p
                    } else c.pos = send
                }
                0x1549A966L -> while (c.pos < end) { val i = id(); val s = size() // Info
                    when (i) { 0x2AD7B1L -> timecodeScale = uint(s); 0x4489L -> durationNs = (float(s) * timecodeScale).toLong(); else -> c.skip(s) } }
                0x1654AE6BL -> parseTracks(end)
                0x1C53BB6BL -> { parseCues(end) }
                0x1F43B675L -> firstCluster = elStart
                else -> {}
            }
            if (durationNs > 0 && timecodeScale != 1_000_000L) { /* duration already scaled */ }
            if (firstCluster < 0) c.pos = end
        }
        if (cues.isEmpty() && cuesPos >= 0) { c.pos = cuesPos; require(id() == 0x1C53BB6BL); val s = size(); parseCues(c.pos + s) }
        require(codecId.isNotEmpty() && firstCluster >= 0) { "no audio track / clusters" }
        c.pos = firstCluster; clusterEnd = firstCluster
    }

    private fun parseTracks(end: Long) {
        while (c.pos < end) {
            val i = id(); val s = size(); val tEnd = c.pos + s
            if (i != 0xAEL) { c.pos = tEnd; continue }
            var num = 0L; var codec = ""; var priv = ByteArray(0); var delay = 0L; var rate = 0.0; var chans = 0; var type = 0L
            while (c.pos < tEnd) { val e = id(); val es = size()
                when (e) {
                    0xD7L -> num = uint(es); 0x83L -> type = uint(es)
                    0x86L -> codec = String(c.bytes(es.toInt()))
                    0x63A2L -> priv = c.bytes(es.toInt())
                    0x56AAL -> delay = uint(es)
                    0xE1L -> { val aEnd = c.pos + es; while (c.pos < aEnd) { val a = id(); val asz = size()
                        when (a) { 0xB5L -> rate = float(asz); 0x9FL -> chans = uint(asz).toInt(); else -> c.skip(asz) } } }
                    else -> c.skip(es)
                }
            }
            if (type == 2L && codecId.isEmpty()) { trackNumber = num; codecId = codec; codecPrivate = priv; codecDelayNs = delay; sampleRate = rate; channels = chans }
        }
    }

    private fun parseCues(end: Long) {
        while (c.pos < end) {
            val i = id(); val s = size(); val pEnd = c.pos + s
            if (i != 0xBBL) { c.pos = pEnd; continue }
            var t = 0L; var pos = -1L
            while (c.pos < pEnd) { val e = id(); val es = size()
                when (e) {
                    0xB3L -> t = uint(es)
                    0xB7L -> { val tpEnd = c.pos + es; while (c.pos < tpEnd) { val f = id(); val fs = size()
                        if (f == 0xF1L) pos = uint(fs) else c.skip(fs) } }
                    else -> c.skip(es)
                }
            }
            if (pos >= 0) cues += t * timecodeScale to segStart + pos
        }
    }

    /** Positions on the cluster holding [timeNs] (the one starting at or before it). */
    fun seek(timeNs: Long) {
        pending.clear()
        if (cues.isNotEmpty()) {
            val cue = cues.lastOrNull { it.first <= timeNs } ?: cues.first()
            c.pos = cue.second; clusterEnd = cue.second; return
        }
        // No cues: hop cluster headers (reads ~12 bytes per cluster through the chunk cache).
        var p = firstCluster; var best = firstCluster
        while (p < segEnd) {
            c.pos = p
            val i = id(); val s = size(); val body = c.pos
            if (i == 0x1F43B675L) {
                if (id() == 0xE7L) { val tc = uint(size()) * timecodeScale; if (tc > timeNs) break; best = p }
            }
            if (s < 0) break
            p = body + s
        }
        c.pos = best; clusterEnd = best
    }

    fun nextFrame(): Frame? {
        while (pending.isEmpty()) {
            if (c.pos >= segEnd) return null
            if (c.pos >= clusterEnd) { // top level
                val i = try { id() } catch (_: java.io.EOFException) { return null }
                val s = size()
                if (i == 0x1F43B675L) { clusterEnd = if (s < 0) segEnd else c.pos + s; continue }
                if (s < 0) return null
                c.skip(s); continue
            }
            val i = id(); val s = size(); val end = c.pos + s
            when (i) {
                0xE7L -> clusterTc = uint(s)
                0xA3L -> block(s)
                0xA0L -> while (c.pos < end) { val b = id(); val bs = size(); if (b == 0xA1L) block(bs) else c.skip(bs) }
                else -> c.skip(s)
            }
            c.pos = end
        }
        return pending.removeFirst()
    }

    private fun block(size: Long) {
        val start = c.pos
        val track = vint(false)
        val rel = c.u16().toShort().toInt()
        val flags = c.u8()
        if (track != trackNumber) { c.pos = start + size; return }
        val t = (clusterTc + rel) * timecodeScale
        val lacing = (flags shr 1) and 3
        if (lacing == 0) { pending += Frame(t, c.bytes((start + size - c.pos).toInt())); return }
        val count = c.u8() + 1
        val sizes = LongArray(count)
        when (lacing) {
            1 -> for (k in 0 until count - 1) { var v = 0L; do { val b = c.u8(); v += b } while (b == 255); sizes[k] = v } // Xiph
            3 -> { sizes[0] = vint(false) // EBML
                for (k in 1 until count - 1) { val p0 = c.pos; val raw = vint(false); val len = (c.pos - p0).toInt()
                    sizes[k] = sizes[k - 1] + raw - ((1L shl (7 * len - 1)) - 1) } }
        }
        val dataLeft = start + size - c.pos
        if (lacing == 2) { for (k in 0 until count) sizes[k] = dataLeft / count } else sizes[count - 1] = dataLeft - sizes.take(count - 1).sum()
        // Laced frames share the block timestamp; Opus frames carry their own length, callers advance time by decode.
        for (k in 0 until count) pending += Frame(if (k == 0) t else -1, c.bytes(sizes[k].toInt()))
    }

    val opusHeadPreSkip: Int get() = if (codecPrivate.size >= 12) (codecPrivate[10].toInt() and 0xFF) or ((codecPrivate[11].toInt() and 0xFF) shl 8) else 0
}

/** Candidate A, Opus half: WebM demuxer above + Concentus (pure-Java libopus port). */
class WebmOpusEngine(url: String) : Engine {
    override val name = "jvm (WebM demux + Concentus)"
    val src = RangedSource(url)
    private val dmx = WebmDemuxer(src)
    override val sampleRate = 48000
    override val channels = 2
    override val durationSec = dmx.durationNs / 1e9
    private val outChannels = dmx.channels.coerceIn(1, 2)
    private var dec = OpusDecoder(48000, outChannels)
    private val pcm = ShortArray(5760 * 2)
    private val delaySec = if (dmx.codecDelayNs > 0) dmx.codecDelayNs / 1e9 else dmx.opusHeadPreSkip / 48000.0
    private var nextTime = 0.0
    private var dropUntil = 0.0

    init { require(dmx.codecId == "A_OPUS") { "codec ${dmx.codecId}" } }

    override fun seek(sec: Double) {
        dmx.seek(((sec - 0.08).coerceAtLeast(0.0) * 1e9).toLong()) // 80 ms Opus pre-roll
        dec.resetState(); dropUntil = sec
    }

    override fun next(): Pcm? {
        while (true) {
            val f = dmx.nextFrame() ?: return null
            if (f.timeNs >= 0) nextTime = f.timeNs / 1e9 - delaySec
            val n = dec.decode(f.data, 0, f.data.size, pcm, 0, 5760, false)
            val t = nextTime
            nextTime += n / 48000.0
            if (t + n / 48000.0 <= maxOf(dropUntil, 0.0)) continue
            val skip = ((maxOf(dropUntil, 0.0) - t) * 48000).toInt().coerceIn(0, n)
            val frames = n - skip
            val out = FloatArray(frames * 2)
            for (i in 0 until frames) {
                val l = pcm[(skip + i) * outChannels] / 32768f
                val r = if (outChannels == 2) pcm[(skip + i) * 2 + 1] / 32768f else l
                out[2 * i] = l; out[2 * i + 1] = r
            }
            dropUntil = Double.NEGATIVE_INFINITY
            return Pcm(out, frames, t + skip / 48000.0)
        }
    }

    override fun close() = src.close()
}
