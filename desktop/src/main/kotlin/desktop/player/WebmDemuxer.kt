package desktop.player

import java.io.EOFException

/**
 * WebM (Matroska) reader for one audio track, as YouTube and FFmpeg write it: EBML header, SeekHead, Info, Tracks, Cues
 * (found through the SeekHead wherever they are), then Clusters with SimpleBlocks or BlockGroups (all lacing kinds).
 * Seeks by Cues, or by hopping cluster headers when a file has none. From the audio spike, with a BlockGroup's
 * DiscardPadding read (the samples to drop at the end of the last block, for gapless joins).
 */
class WebmDemuxer(private val src: ByteSource) {
    /** One frame; [timeNs] is the block's time (-1 for the second and later frames of a laced block). */
    class Frame(val timeNs: Long, val data: ByteArray, val discardPaddingNs: Long = 0)

    var codecId = ""; private set
    var codecPrivate = ByteArray(0); private set
    var codecDelayNs = 0L; private set
    var seekPreRollNs = 0L; private set
    var sampleRate = 0.0; private set
    var channels = 0; private set
    var durationNs = 0L; private set
    private var trackNumber = 1L
    private var timecodeScale = 1_000_000L
    private var segStart = 0L
    private var segEnd = 0L
    private var firstCluster = -1L
    private val cues = ArrayList<LongArray>() // (time ns, absolute cluster position)

    private val c = Cursor(src)
    private var clusterEnd = 0L
    private var clusterTc = 0L
    private val pending = ArrayDeque<Frame>()

    private fun vint(keepMarker: Boolean): Long {
        val b0 = c.u8()
        var len = 1
        var mask = 0x80
        while (len <= 8 && (b0 and mask) == 0) { len++; mask = mask shr 1 }
        require(len <= 8) { "bad EBML number at ${c.pos - 1}" }
        var v = (if (keepMarker) b0 else b0 and (mask - 1)).toLong()
        var allOnes = (b0 and (mask - 1)) == mask - 1
        repeat(len - 1) { val b = c.u8(); v = (v shl 8) or b.toLong(); if (b != 0xFF) allOnes = false }
        return if (!keepMarker && allOnes) -1 else v
    }
    private fun id() = vint(true)
    private fun size() = vint(false)
    private fun uint(n: Long): Long { var v = 0L; repeat(n.toInt()) { v = (v shl 8) or c.u8().toLong() }; return v }
    private fun sint(n: Long): Long { if (n == 0L) return 0; val v = uint(n); val shift = 64 - 8 * n.toInt(); return (v shl shift) shr shift }
    private fun float(n: Long): Double = if (n == 4L) java.lang.Float.intBitsToFloat(uint(4).toInt()).toDouble()
        else java.lang.Double.longBitsToDouble(uint(8))

    init {
        require(id() == 0x1A45DFA3L) { "not a WebM file" }
        c.skip(size())
        require(id() == 0x18538067L) { "no Segment" }
        val segSize = size()
        segStart = c.pos
        segEnd = if (segSize < 0) src.length else minOf(src.length, segStart + segSize)
        var cuesPos = -1L
        var durationRaw = 0.0
        while (c.pos < segEnd && firstCluster < 0) {
            val elStart = c.pos
            val eid = id(); val es = size(); val end = c.pos + es
            when (eid) {
                0x114D9B74L -> while (c.pos < end) { // SeekHead
                    val sid = id(); val ssz = size(); val send = c.pos + ssz
                    if (sid == 0x4DBBL) {
                        var target = 0L; var p = -1L
                        while (c.pos < send) {
                            val i = id(); val s = size()
                            when (i) { 0x53ABL -> target = uint(s); 0x53ACL -> p = uint(s); else -> c.skip(s) }
                        }
                        if (target == 0x1C53BB6BL) cuesPos = segStart + p
                    } else c.pos = send
                }
                0x1549A966L -> while (c.pos < end) { // Info
                    val i = id(); val s = size()
                    when (i) { 0x2AD7B1L -> timecodeScale = uint(s); 0x4489L -> durationRaw = float(s); else -> c.skip(s) }
                }
                0x1654AE6BL -> parseTracks(end)
                0x1C53BB6BL -> parseCues(end)
                0x1F43B675L -> firstCluster = elStart
                else -> {}
            }
            if (firstCluster < 0) c.pos = end
        }
        durationNs = (durationRaw * timecodeScale).toLong()
        if (cues.isEmpty() && cuesPos >= 0) runCatching {
            c.pos = cuesPos
            if (id() == 0x1C53BB6BL) { val s = size(); parseCues(c.pos + s) }
        }
        require(codecId.isNotEmpty() && firstCluster >= 0) { "no audio track or no clusters" }
        c.pos = firstCluster; clusterEnd = firstCluster
    }

    private fun parseTracks(end: Long) {
        while (c.pos < end) {
            val i = id(); val s = size(); val tEnd = c.pos + s
            if (i != 0xAEL) { c.pos = tEnd; continue }
            var num = 0L; var codec = ""; var priv = ByteArray(0); var delay = 0L; var preRoll = 0L
            var rate = 0.0; var chans = 0; var type = 0L
            while (c.pos < tEnd) {
                val e = id(); val es = size()
                when (e) {
                    0xD7L -> num = uint(es)
                    0x83L -> type = uint(es)
                    0x86L -> codec = String(c.bytes(es.toInt()))
                    0x63A2L -> priv = c.bytes(es.toInt())
                    0x56AAL -> delay = uint(es)
                    0x56BBL -> preRoll = uint(es)
                    0xE1L -> {
                        val aEnd = c.pos + es
                        while (c.pos < aEnd) {
                            val a = id(); val asz = size()
                            when (a) { 0xB5L -> rate = float(asz); 0x9FL -> chans = uint(asz).toInt(); else -> c.skip(asz) }
                        }
                    }
                    else -> c.skip(es)
                }
            }
            if (type == 2L && codecId.isEmpty()) {
                trackNumber = num; codecId = codec; codecPrivate = priv; codecDelayNs = delay; seekPreRollNs = preRoll
                sampleRate = rate; channels = chans
            }
        }
    }

    private fun parseCues(end: Long) {
        while (c.pos < end) {
            val i = id(); val s = size(); val pEnd = c.pos + s
            if (i != 0xBBL) { c.pos = pEnd; continue }
            var t = 0L; var pos = -1L
            while (c.pos < pEnd) {
                val e = id(); val es = size()
                when (e) {
                    0xB3L -> t = uint(es)
                    0xB7L -> {
                        val tpEnd = c.pos + es
                        while (c.pos < tpEnd) { val f = id(); val fs = size(); if (f == 0xF1L) pos = uint(fs) else c.skip(fs) }
                    }
                    else -> c.skip(es)
                }
            }
            if (pos >= 0) cues += longArrayOf(t * timecodeScale, segStart + pos)
        }
    }

    /** Positions on the cluster holding [timeNs] (the one starting at or before it). */
    fun seek(timeNs: Long) {
        pending.clear()
        if (cues.isNotEmpty()) {
            val cue = cues.lastOrNull { it[0] <= timeNs } ?: cues.first()
            c.pos = cue[1]; clusterEnd = cue[1]
            src.willRead(c.pos)
            return
        }
        // No cues: hop cluster headers (a few bytes per cluster).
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
        src.willRead(c.pos)
    }

    fun nextFrame(): Frame? {
        while (pending.isEmpty()) {
            if (c.pos >= segEnd) return null
            if (c.pos >= clusterEnd) { // top level
                val i = try { id() } catch (_: EOFException) { return null }
                val s = size()
                if (i == 0x1F43B675L) { clusterEnd = if (s < 0) segEnd else c.pos + s; continue }
                if (s < 0) return null
                c.skip(s); continue
            }
            val i = id(); val s = size(); val end = c.pos + s
            when (i) {
                0xE7L -> clusterTc = uint(s)
                0xA3L -> block(s, 0)
                0xA0L -> { // BlockGroup: the Block, and DiscardPadding (signed ns) wherever it sits in the group
                    var blockAt = -1L; var blockSize = 0L; var discard = 0L
                    while (c.pos < end) {
                        val b = id(); val bs = size()
                        when (b) {
                            0xA1L -> { blockAt = c.pos; blockSize = bs; c.skip(bs) }
                            0x75A2L -> discard = sint(bs)
                            else -> c.skip(bs)
                        }
                    }
                    if (blockAt >= 0) { c.pos = blockAt; block(blockSize, discard) }
                }
                else -> c.skip(s)
            }
            c.pos = end
        }
        return pending.removeFirst()
    }

    private fun block(size: Long, discardNs: Long) {
        val start = c.pos
        val track = vint(false)
        val rel = c.u16().toShort().toInt()
        val flags = c.u8()
        if (track != trackNumber) { c.pos = start + size; return }
        val t = (clusterTc + rel) * timecodeScale
        val lacing = (flags shr 1) and 3
        if (lacing == 0) { pending += Frame(t, c.bytes((start + size - c.pos).toInt()), discardNs); return }
        val count = c.u8() + 1
        val sizes = LongArray(count)
        when (lacing) {
            1 -> for (k in 0 until count - 1) { var v = 0L; do { val b = c.u8(); v += b } while (b == 255); sizes[k] = v } // Xiph
            3 -> { // EBML
                sizes[0] = vint(false)
                for (k in 1 until count - 1) {
                    val p0 = c.pos; val raw = vint(false); val len = (c.pos - p0).toInt()
                    sizes[k] = sizes[k - 1] + raw - ((1L shl (7 * len - 1)) - 1)
                }
            }
        }
        val dataLeft = start + size - c.pos
        if (lacing == 2) { for (k in 0 until count) sizes[k] = dataLeft / count } else sizes[count - 1] = dataLeft - sizes.take(count - 1).sum()
        // Laced frames share the block's time; Opus frames carry their own length, so time advances by what decodes.
        // A block's DiscardPadding belongs to its last frame.
        for (k in 0 until count) pending += Frame(if (k == 0) t else -1, c.bytes(sizes[k].toInt()), if (k == count - 1) discardNs else 0)
    }

    val opusHeadPreSkip: Int
        get() = if (codecPrivate.size >= 12) (codecPrivate[10].toInt() and 0xFF) or ((codecPrivate[11].toInt() and 0xFF) shl 8) else 0
}
