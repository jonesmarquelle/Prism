package desktop.player

import java.io.IOException

/**
 * MP4 reader for one AAC track: plain files (moov at the start or the end; stbl tables) and fragmented/DASH files
 * (moof/traf/trun; sidx for seeking when present, else hopping moof headers), as YouTube (itag 140/141) and FFmpeg
 * write them. From the audio spike, with the whole edit list read (priming to drop at the start, the real length to
 * stop at) and a duration for every shape (sidx, mehd, or the fragments' own times).
 */
class Mp4Demuxer(private val src: ByteSource) {
    class Sample(val offset: Long, val size: Int, val dts: Long, val duration: Long)
    private class Box(val type: String, val start: Long, val dataStart: Long, val end: Long)

    /** The track's timescale (ticks per second); sample times and the edit's media time are in it. */
    var timescale = 0L; private set
    /** The whole track's length in [timescale] ticks, before the edit list. */
    var durationTicks = 0L; private set
    var asc = ByteArray(0); private set
    /** Ticks at the start that aren't part of the song (the encoder's priming): the edit's media time. */
    var editMediaTime = 0L; private set
    /** The song's real length in [timescale] ticks from the edit list (the end padding cut off), or -1. */
    var editDurationTicks = -1L; private set
    var channelCount = 0; private set
    var sampleRate = 0; private set
    /** The sample entry's type: "mp4a" (AAC), or "alac" (Apple Lossless, whose [asc] is then its 24-byte config). */
    var codec = ""; private set

    private var trackId = 0L
    private var trexDuration = 0L
    private var trexSize = 0L
    private var mehdDuration = 0L   // movie timescale
    private var mvhdScale = 0L
    private var editSegmentMovie = -1L
    private var sidxEnd = 0L        // in sidx's timescale
    private var sidxScale = 0L
    private var moovEnd = 0L
    private var fragmented = false
    private val samples = ArrayList<Sample>()          // plain: all; fragmented: the current fragment's
    private var index = 0
    private val sidx = ArrayList<LongArray>()          // fragmented: (start dts in sidx ticks, moof offset)
    private var nextFragPos = 0L                       // fragmented: where the next top-level box is
    private var nextFragDts = 0L                       // fragmented: where the next fragment starts without a tfdt

    private val c = Cursor(src)

    private fun box(): Box {
        val start = c.pos
        var size = c.u32()
        val type = String(c.bytes(4), Charsets.ISO_8859_1)
        if (size == 1L) size = c.u64() else if (size == 0L) size = src.length - start
        // Smaller than its own header, or below 0 (64 bits): the walk would stand still or go back (an endless loop).
        if (size < c.pos - start || start + size < start) throw IOException("a damaged MP4 box ($type, $size bytes)")
        return Box(type, start, c.pos, start + size)
    }

    /** A table's entry count, which its box must have room for ([entry] bytes each): else damage, never an allocation. */
    private fun entries(b: Box, entry: Int): Int {
        val n = c.u32()
        if (n > (b.end - c.pos) / entry || n > DecoderLimits.MAX_SAMPLES) throw IOException("an MP4 table of $n entries in ${b.end - b.start} bytes")
        return n.toInt()
    }
    private fun children(parent: Box, f: (Box) -> Unit) {
        c.pos = parent.dataStart
        while (c.pos + 8 <= parent.end) { val b = box(); f(b); c.pos = b.end }
    }

    init {
        var moov: Box? = null
        c.pos = 0
        while (c.pos + 8 <= src.length) {
            val b = box()
            when (b.type) {
                "moov" -> { moov = b; moovEnd = b.end }
                "sidx" -> if (sidx.isEmpty()) parseSidx(b)
                "moof" -> { fragmented = true; if (nextFragPos == 0L) nextFragPos = b.start }
            }
            if (moov != null && (fragmented || sidx.isNotEmpty() || b.type == "mdat")) break
            c.pos = b.end
        }
        if (moov == null) throw IOException("no moov box")
        parseMoov(moov)
        if (asc.isEmpty()) throw IOException("no AAC track")
        if (timescale <= 0) throw IOException("a track without a timescale")
        if (samples.isEmpty()) {
            fragmented = true
            if (nextFragPos == 0L) nextFragPos = moovEnd
        }
        if (durationTicks == 0L) durationTicks = when {
            sidxScale > 0 -> sidxEnd * timescale / sidxScale
            mehdDuration > 0 && mvhdScale > 0 -> mehdDuration * timescale / mvhdScale
            else -> scanFragments()
        }
        if (editSegmentMovie > 0 && mvhdScale > 0) editDurationTicks = editSegmentMovie * timescale / mvhdScale
    }

    private fun parseSidx(b: Box) {
        c.pos = b.dataStart
        val version = c.u8(); c.skip(3); c.skip(4) // reference_ID
        val ts = c.u32()
        val ept = if (version == 0) c.u32() else c.u64()
        val first = if (version == 0) c.u32() else c.u64()
        c.skip(2); val count = c.u16()
        var off = b.end + first; var t = ept
        repeat(count) {
            val ref = c.u32(); val dur = c.u32(); c.skip(4)
            sidx += longArrayOf(t, off)
            off += ref and 0x7FFFFFFF; t += dur
        }
        sidxEnd = t; sidxScale = ts
    }

    private fun parseMoov(moov: Box) {
        children(moov) { b ->
            when (b.type) {
                "mvhd" -> { c.pos = b.dataStart; val v = c.u8(); c.skip(3); c.skip(if (v == 1) 16 else 8); mvhdScale = c.u32() }
                "trak" -> { val save = c.pos; parseTrak(b); c.pos = save }
                "mvex" -> { val save = c.pos
                    children(b) { t ->
                        if (t.type == "mehd") { c.pos = t.dataStart; val v = c.u8(); c.skip(3); mehdDuration = if (v == 1) c.u64() else c.u32() }
                        if (t.type == "trex") { c.pos = t.dataStart; c.skip(12); trexDuration = c.u32(); trexSize = c.u32() }
                    }
                    c.pos = save }
            }
        }
    }

    private fun parseTrak(trak: Box) {
        var isSound = false; var tkhdId = 0L
        var stts = LongArray(0); var stsc = LongArray(0); var stsz = LongArray(0); var fixedSize = 0L; var count = 0; var stco = LongArray(0)
        var mdhdScale = 0L; var mdhdDur = 0L; var editTime = 0L; var editSeg = -1L; var localAsc = ByteArray(0)
        var chans = 0; var rate = 0; var entryType = ""
        fun walk(b: Box) {
            when (b.type) {
                "mdia", "minf", "stbl", "edts" -> { val save = c.pos; children(b) { walk(it) }; c.pos = save }
                "tkhd" -> { c.pos = b.dataStart; val v = c.u8(); c.skip(3); c.skip(if (v == 1) 16 else 8); tkhdId = c.u32() }
                "mdhd" -> {
                    c.pos = b.dataStart; val v = c.u8(); c.skip(3)
                    if (v == 1) { c.skip(16); mdhdScale = c.u32(); mdhdDur = c.u64() } else { c.skip(8); mdhdScale = c.u32(); mdhdDur = c.u32() }
                }
                "hdlr" -> { c.pos = b.dataStart + 8; isSound = String(c.bytes(4)) == "soun" }
                "elst" -> {
                    // The first edit that plays media: its media time is the priming to drop, its length the real end.
                    // Empty edits (media time -1) before it would delay the start; YouTube and FFmpeg don't write them.
                    c.pos = b.dataStart; val v = c.u8(); c.skip(3); val n = entries(b, if (v == 1) 20 else 12)
                    for (k in 0 until n) {
                        val seg = if (v == 1) c.u64() else c.u32()
                        val mt = if (v == 1) c.u64() else c.u32().toInt().toLong()
                        c.skip(4)
                        if (mt >= 0) { editTime = mt; editSeg = seg; break }
                    }
                }
                "stsd" -> { c.pos = b.dataStart + 8; val entry = box(); entryType = entry.type; val (a, ch, r) = readEntry(entry); localAsc = a; chans = ch; rate = r }
                "stts" -> { c.pos = b.dataStart + 4; val n = entries(b, 8); stts = LongArray(n * 2) { c.u32() } }
                "stsc" -> { c.pos = b.dataStart + 4; val n = entries(b, 12); stsc = LongArray(n * 3) { c.u32() } }
                "stsz" -> {
                    c.pos = b.dataStart + 4; fixedSize = c.u32()
                    count = if (fixedSize == 0L) entries(b, 4) else c.u32().also { if (it > DecoderLimits.MAX_SAMPLES) throw IOException("$it MP4 samples") }.toInt()
                    if (fixedSize == 0L) stsz = LongArray(count) { c.u32() }
                }
                "stco" -> { c.pos = b.dataStart + 4; val n = entries(b, 4); stco = LongArray(n) { c.u32() } }
                "co64" -> { c.pos = b.dataStart + 4; val n = entries(b, 8); stco = LongArray(n) { c.u64() } }
            }
        }
        children(trak) { walk(it) }
        if (!isSound || asc.isNotEmpty() || localAsc.isEmpty()) return
        trackId = tkhdId; timescale = mdhdScale; durationTicks = mdhdDur; asc = localAsc; channelCount = chans; sampleRate = rate
        codec = entryType
        editMediaTime = maxOf(editTime, 0); editSegmentMovie = editSeg
        if (count == 0) return
        if (stsc.size < 3) throw IOException("an MP4 track without chunks")
        // The plain sample table.
        var dts = 0L; var sttsI = 0; var sttsLeft = if (stts.isNotEmpty()) stts[0] else 0L
        var s = 0
        for (chunk in stco.indices) {
            var e = 0
            while (e + 3 < stsc.size && stsc[e + 3] <= chunk + 1) e += 3
            var off = stco[chunk]
            // Up to the chunk's own sample count, and never past the table (a damaged count of billions spun through).
            var k = 0L
            while (k++ < stsc[e + 1] && s < count) {
                val size = (if (fixedSize != 0L) fixedSize else stsz[s]).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val d = if (stts.isNotEmpty()) stts[sttsI * 2 + 1] else 1024
                samples += Sample(off, size, dts, d)
                off += size; s++
                dts += d
                if (--sttsLeft == 0L && sttsI * 2 + 2 < stts.size) { sttsI++; sttsLeft = stts[sttsI * 2] }
            }
        }
    }

    /** mp4a's channel count and rate, and its esds' DecoderSpecificInfo (the AudioSpecificConfig). */
    private fun readEntry(entry: Box): Triple<ByteArray, Int, Int> {
        c.pos = entry.dataStart + 8 // SampleEntry: reserved(6) + data_reference_index(2)
        val version = c.u16(); c.skip(6)
        val chans = c.u16(); c.skip(6)
        val rate = (c.u32() shr 16).toInt()
        c.pos = entry.dataStart + 28 + when (version) { 1 -> 16; 2 -> 36; else -> 0 }
        while (c.pos + 8 <= entry.end) {
            val b = box()
            // Apple Lossless (desktop/offline, B26): its config, after the box's version and flags.
            if (b.type == "alac" && b.end - b.dataStart >= 28) return Triple(src.readFully(b.dataStart + 4, 24), chans, rate)
            if (b.type == "esds") {
                if (b.end - b.dataStart - 4 !in 0..(1 shl 20)) throw IOException("an esds of ${b.end - b.dataStart} bytes")
                val d = src.readFully(b.dataStart + 4, (b.end - b.dataStart - 4).toInt())
                var i = 0
                fun len(): Int { var l = 0; repeat(4) { val x = d[i++].toInt() and 0xFF; l = (l shl 7) or (x and 0x7F); if (x and 0x80 == 0) return l }; return l }
                while (i < d.size) {
                    val tag = d[i++].toInt() and 0xFF; val l = len()
                    when (tag) {
                        3 -> { i += 2; val fl = d[i++].toInt(); if (fl and 0x80 != 0) i += 2; if (fl and 0x40 != 0) i += 1 + (d[i].toInt() and 0xFF); if (fl and 0x20 != 0) i += 2 }
                        4 -> i += 13
                        5 -> return Triple(d.copyOfRange(i, i + l), chans, rate)
                        else -> i += l
                    }
                }
            }
            c.pos = b.end
        }
        return Triple(ByteArray(0), chans, rate)
    }

    /** Loads the samples of the first moof at or after [pos]; false at the end. */
    private fun loadFragment(pos: Long): Boolean {
        samples.clear(); index = 0
        var p = pos
        while (p + 8 <= src.length) {
            c.pos = p
            val b = box()
            if (b.type != "moof") { p = b.end; continue }
            children(b) { traf -> if (traf.type == "traf") { val save = c.pos; parseTraf(traf, b.start); c.pos = save } }
            nextFragPos = b.end
            samples.lastOrNull()?.let { nextFragDts = it.dts + it.duration }
            return true
        }
        return false
    }

    private fun parseTraf(traf: Box, moofStart: Long) {
        var base = moofStart; var defDur = trexDuration; var defSize = trexSize; var dts = -1L; var tid = 0L
        children(traf) { b ->
            c.pos = b.dataStart
            when (b.type) {
                "tfhd" -> {
                    val fl = c.u32() and 0xFFFFFF; tid = c.u32()
                    if (fl and 0x1 != 0L) base = c.u64()
                    if (fl and 0x2 != 0L) c.skip(4)
                    if (fl and 0x8 != 0L) defDur = c.u32()
                    if (fl and 0x10 != 0L) defSize = c.u32()
                }
                "tfdt" -> { val v = c.u8(); c.skip(3); dts = if (v == 1) c.u64() else c.u32() }
                "trun" -> {
                    if (tid != trackId && trackId != 0L) return@children
                    val fl = c.u32() and 0xFFFFFF; val n0 = c.u32()
                    if (n0 > DecoderLimits.MAX_SAMPLES - samples.size) throw IOException("an MP4 fragment of $n0 samples")
                    val n = n0.toInt()
                    var off = base + if (fl and 0x1 != 0L) c.u32().toInt().toLong() else 0L
                    if (fl and 0x4 != 0L) c.skip(4)
                    if (dts < 0) dts = samples.lastOrNull()?.let { it.dts + it.duration } ?: nextFragDts
                    repeat(n) {
                        val d = if (fl and 0x100 != 0L) c.u32() else defDur
                        val s = if (fl and 0x200 != 0L) c.u32() else defSize
                        if (fl and 0x400 != 0L) c.skip(4)
                        if (fl and 0x800 != 0L) c.skip(4)
                        samples += Sample(off, s.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), dts, d); off += s; dts += d
                    }
                }
            }
        }
    }

    /** A fragmented file with neither sidx nor mehd: its length is where its last fragment ends (headers only). */
    private fun scanFragments(): Long {
        var p = moovEnd
        var end = 0L
        while (loadFragment(p)) { samples.lastOrNull()?.let { end = it.dts + it.duration }; p = nextFragPos }
        samples.clear(); index = 0; nextFragPos = moovEnd; nextFragDts = 0
        return end
    }

    /** Positions on the sample at or before [ticks]. */
    fun seek(ticks: Long) {
        if (!fragmented) {
            var lo = 0; var hi = samples.size - 1; var best = 0
            while (lo <= hi) { val m = (lo + hi) ushr 1; if (samples[m].dts <= ticks) { best = m; lo = m + 1 } else hi = m - 1 }
            index = best
            samples.getOrNull(index)?.let { src.willRead(it.offset) }
            return
        }
        if (sidx.isNotEmpty()) {
            val t = if (sidxScale > 0) ticks * sidxScale / timescale else ticks
            val e = sidx.lastOrNull { it[0] <= t } ?: sidx.first()
            src.willRead(e[1])
            nextFragDts = e[0] * timescale / maxOf(1, sidxScale)
            loadFragment(e[1])
        } else {
            nextFragDts = 0
            loadFragment(moovEnd)
            while (samples.isNotEmpty() && samples.last().dts + samples.last().duration <= ticks) {
                if (!loadFragment(nextFragPos)) break
            }
        }
        index = samples.indexOfLast { it.dts <= ticks }.coerceAtLeast(0)
        samples.getOrNull(index)?.let { src.willRead(it.offset) }
    }

    fun nextSample(): Pair<Sample, ByteArray>? {
        while (index >= samples.size) {
            if (!fragmented) return null
            if (!loadFragment(nextFragPos)) return null
        }
        val s = samples[index++]
        // A sample that isn't in the file, or bigger than any real frame, is damage: never read or allocated.
        if (s.offset < 0 || s.size !in 0..DecoderLimits.MAX_PACKET || s.offset > src.length - s.size) throw IOException("an MP4 sample of ${s.size} bytes at ${s.offset}")
        return s to src.readFully(s.offset, s.size)
    }

    fun start() {
        if (fragmented) { nextFragDts = 0; loadFragment(nextFragPos.takeIf { it > 0 } ?: moovEnd) } else index = 0
    }
}
