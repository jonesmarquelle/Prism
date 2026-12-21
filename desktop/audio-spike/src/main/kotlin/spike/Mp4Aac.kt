package spike

import net.sourceforge.jaad.aac.Decoder

/**
 * Minimal MP4 demuxer for one AAC track over [RangedSource]: plain files (moov at start or end; stbl tables) and
 * fragmented/DASH files (moof/traf/trun, with sidx for seeking when present, else hops over moof headers).
 */
class Mp4Demuxer(private val src: RangedSource) {
    class Sample(val offset: Long, val size: Int, val dts: Long)
    private class Box(val type: String, val start: Long, val dataStart: Long, val end: Long)

    var timescale = 0L; private set
    var durationTicks = 0L; private set
    var asc = ByteArray(0); private set
    var editMediaTime = 0L; private set   // priming samples to drop (elst media_time)
    private var trackId = 0L
    private var trexDuration = 0L
    private var trexSize = 0L
    private var mehdDuration = 0L   // movie timescale
    private var mvhdScale = 0L
    private var sidxEnd = 0L        // sidx: end time, in its timescale
    private var sidxScale = 0L
    private var moovEnd = 0L
    private var fragmented = false
    private val samples = ArrayList<Sample>()            // plain: all; fragmented: the current fragment
    private var index = 0
    private val sidx = ArrayList<Pair<Long, Long>>()   // fragmented: (start dts, moof offset)
    private var nextFragPos = 0L                       // fragmented: where the next top-level box is

    private val c = Cursor(src)

    private fun box(): Box {
        val start = c.pos
        var size = c.u32()
        val type = String(c.bytes(4), Charsets.ISO_8859_1)
        if (size == 1L) size = c.u64() else if (size == 0L) size = src.length - start
        return Box(type, start, c.pos, start + size)
    }
    private fun children(parent: Box, f: (Box) -> Unit) { c.pos = parent.dataStart; while (c.pos + 8 <= parent.end) { val b = box(); f(b); c.pos = b.end } }

    init {
        var moov: Box? = null
        c.pos = 0
        while (c.pos + 8 <= src.length) {
            val b = box()
            when (b.type) {
                "moov" -> { moov = b; moovEnd = b.end }
                "sidx" -> parseSidx(b)
                "moof" -> { fragmented = true; if (nextFragPos == 0L) nextFragPos = b.start }
            }
            if (moov != null && (fragmented || sidx.isNotEmpty() || b.type == "mdat")) break
            c.pos = b.end
        }
        requireNotNull(moov) { "no moov" }
        parseMoov(moov)
        if (durationTicks == 0L) durationTicks = when {
            sidxScale > 0 -> sidxEnd * timescale / sidxScale
            mehdDuration > 0 && mvhdScale > 0 -> mehdDuration * timescale / mvhdScale
            else -> 0
        }
        if (samples.isEmpty()) {
            fragmented = true
            if (nextFragPos == 0L) nextFragPos = moovEnd
        }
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
            sidx += t to off
            off += ref and 0x7FFFFFFF; t += dur
        }
        sidxEnd = t; sidxScale = ts
        if (timescale == 0L) timescale = ts
    }

    private fun parseMoov(moov: Box) {
        children(moov) { b ->
            when (b.type) {
                "mvhd" -> { c.pos = b.dataStart; val v = c.u8(); c.skip(3); c.skip(if (v == 1) 16 else 8); mvhdScale = c.u32() }
                "trak" -> parseTrak(b)
                "mvex" -> children(b) { t -> if (t.type == "mehd") { c.pos = t.dataStart; val v = c.u8(); c.skip(3); mehdDuration = if (v == 1) c.u64() else c.u32() }
                    if (t.type == "trex") { c.skip(4); c.skip(4); c.skip(4); trexDuration = c.u32(); trexSize = c.u32() } }
            }
        }
    }

    private fun parseTrak(trak: Box) {
        var isSound = false; var tkhdId = 0L
        var stts = LongArray(0); var stsc = LongArray(0); var stsz = LongArray(0); var fixedSize = 0L; var count = 0; var stco = LongArray(0)
        var mdhdScale = 0L; var mdhdDur = 0L; var edit = 0L; var localAsc = ByteArray(0)
        fun walk(b: Box) {
            when (b.type) {
                "mdia", "minf", "stbl", "edts" -> { val save = c.pos; children(b) { walk(it) }; c.pos = save }
                "tkhd" -> { c.pos = b.dataStart; val v = c.u8(); c.skip(3); c.skip(if (v == 1) 16 else 8); tkhdId = c.u32() }
                "mdhd" -> { c.pos = b.dataStart; val v = c.u8(); c.skip(3)
                    if (v == 1) { c.skip(16); mdhdScale = c.u32(); mdhdDur = c.u64() } else { c.skip(8); mdhdScale = c.u32(); mdhdDur = c.u32() } }
                "hdlr" -> { c.pos = b.dataStart + 8; isSound = String(c.bytes(4)) == "soun" }
                "elst" -> { c.pos = b.dataStart; val v = c.u8(); c.skip(3); val n = c.u32()
                    if (n > 0) { if (v == 1) { c.skip(8); edit = c.u64() } else { c.skip(4); edit = c.u32().toInt().toLong() } } }
                "stsd" -> { c.pos = b.dataStart + 8; val entry = box(); localAsc = findAsc(entry) }
                "stts" -> { c.pos = b.dataStart + 4; val n = c.u32().toInt(); stts = LongArray(n * 2) { c.u32() } }
                "stsc" -> { c.pos = b.dataStart + 4; val n = c.u32().toInt(); stsc = LongArray(n * 3) { c.u32() } }
                "stsz" -> { c.pos = b.dataStart + 4; fixedSize = c.u32(); count = c.u32().toInt(); if (fixedSize == 0L) stsz = LongArray(count) { c.u32() } }
                "stco" -> { c.pos = b.dataStart + 4; val n = c.u32().toInt(); stco = LongArray(n) { c.u32() } }
                "co64" -> { c.pos = b.dataStart + 4; val n = c.u32().toInt(); stco = LongArray(n) { c.u64() } }
            }
        }
        children(trak) { walk(it) }
        if (!isSound || asc.isNotEmpty()) return
        trackId = tkhdId; timescale = mdhdScale; durationTicks = mdhdDur; asc = localAsc; editMediaTime = maxOf(edit, 0)
        if (count == 0) return
        // Build the plain sample table.
        var dts = 0L; var sttsI = 0; var sttsLeft = if (stts.isNotEmpty()) stts[0] else 0L
        var s = 0
        for (chunk in stco.indices) {
            var e = 0; while (e + 3 < stsc.size && stsc[e + 3] <= chunk + 1) e += 3
            var off = stco[chunk]
            repeat(stsc[e + 1].toInt()) {
                if (s >= count) return@repeat
                val size = (if (fixedSize != 0L) fixedSize else stsz[s]).toInt()
                samples += Sample(off, size, dts)
                off += size; s++
                dts += stts[sttsI * 2 + 1]
                if (--sttsLeft == 0L && sttsI * 2 + 2 < stts.size) { sttsI++; sttsLeft = stts[sttsI * 2] }
            }
        }
    }

    /** Walks mp4a -> esds -> DecoderSpecificInfo (tag 5) and returns the AudioSpecificConfig. */
    private fun findAsc(entry: Box): ByteArray {
        c.pos = entry.dataStart + 28 // SampleEntry(8) + AudioSampleEntry(20)
        while (c.pos + 8 <= entry.end) {
            val b = box()
            if (b.type == "esds") {
                val d = src.readFully(b.dataStart + 4, (b.end - b.dataStart - 4).toInt())
                var i = 0
                fun len(): Int { var l = 0; repeat(4) { val x = d[i++].toInt() and 0xFF; l = (l shl 7) or (x and 0x7F); if (x and 0x80 == 0) return l }; return l }
                while (i < d.size) {
                    val tag = d[i++].toInt() and 0xFF; val l = len()
                    when (tag) {
                        3 -> { i += 2; val fl = d[i++].toInt(); if (fl and 0x80 != 0) i += 2; if (fl and 0x40 != 0) i += 1 + (d[i].toInt() and 0xFF); if (fl and 0x20 != 0) i += 2 }
                        4 -> i += 13
                        5 -> return d.copyOfRange(i, i + l)
                        else -> i += l
                    }
                }
            }
            c.pos = b.end
        }
        error("no AudioSpecificConfig")
    }

    /** Loads the samples of the moof at [pos]; returns the position after its mdat (next top-level box). */
    private fun loadFragment(pos: Long): Boolean {
        samples.clear(); index = 0
        var p = pos
        while (p + 8 <= src.length) {
            c.pos = p
            val b = box()
            if (b.type != "moof") { p = b.end; continue }
            children(b) { traf -> if (traf.type == "traf") parseTraf(traf, b.start) }
            nextFragPos = b.end
            return true
        }
        return false
    }

    private fun parseTraf(traf: Box, moofStart: Long) {
        var base = moofStart; var defDur = trexDuration; var defSize = trexSize; var dts = -1L; var tid = 0L
        children(traf) { b ->
            c.pos = b.dataStart
            when (b.type) {
                "tfhd" -> { val fl = c.u32() and 0xFFFFFF; tid = c.u32()
                    if (fl and 0x1 != 0L) base = c.u64(); if (fl and 0x2 != 0L) c.skip(4)
                    if (fl and 0x8 != 0L) defDur = c.u32(); if (fl and 0x10 != 0L) defSize = c.u32() }
                "tfdt" -> { val v = c.u8(); c.skip(3); dts = if (v == 1) c.u64() else c.u32() }
                "trun" -> {
                    if (tid != trackId && trackId != 0L) return@children
                    val fl = c.u32() and 0xFFFFFF; val n = c.u32().toInt()
                    var off = base + if (fl and 0x1 != 0L) c.u32().toInt().toLong() else 0L
                    if (fl and 0x4 != 0L) c.skip(4)
                    if (dts < 0) dts = samples.lastOrNull()?.let { it.dts } ?: 0L
                    repeat(n) {
                        val d = if (fl and 0x100 != 0L) c.u32() else defDur
                        val s = if (fl and 0x200 != 0L) c.u32() else defSize
                        if (fl and 0x400 != 0L) c.skip(4); if (fl and 0x800 != 0L) c.skip(4)
                        samples += Sample(off, s.toInt(), dts); off += s; dts += d
                    }
                }
            }
        }
    }

    fun seek(ticks: Long) {
        if (!fragmented) { index = samples.indexOfLast { it.dts <= ticks }.coerceAtLeast(0); return }
        if (sidx.isNotEmpty()) {
            val e = sidx.lastOrNull { it.first <= ticks } ?: sidx.first()
            loadFragment(e.second)
        } else {
            var p = moovEnd
            loadFragment(p)
            while (true) {
                val save = nextFragPos
                if (samples.isNotEmpty() && samples.last().dts >= ticks) break
                if (!loadFragment(save)) break
            }
        }
        index = samples.indexOfLast { it.dts <= ticks }.coerceAtLeast(0)
    }

    fun nextSample(): Pair<Sample, ByteArray>? {
        while (index >= samples.size) {
            if (!fragmented) return null
            if (!loadFragment(nextFragPos)) return null
        }
        val s = samples[index++]
        return s to src.readFully(s.offset, s.size)
    }

    fun start() { if (fragmented) loadFragment(nextFragPos) else index = 0 }
}

/** Candidate A, AAC half: MP4 demuxer above + JAAD (pure-Java AAC decoder). */
class Mp4AacEngine(url: String) : Engine {
    override val name = "jvm (MP4 demux + JAAD)"
    val src = RangedSource(url)
    private val dmx = Mp4Demuxer(src)
    private var dec = Decoder.create(dmx.asc)
    override val sampleRate = dec.config.outputFrequency.frequency
    override val channels = 2
    override val durationSec = dmx.durationTicks.toDouble() / dmx.timescale
    private var dropUntil = 0.0
    private var got: List<FloatArray> = emptyList()
    private var gotLen = 0
    private val rx = net.sourceforge.jaad.aac.Receiver { chans, len, _ -> got = chans; gotLen = len }
    private var scale = 0f

    init { dmx.start() }

    override fun seek(sec: Double) {
        dmx.seek(((sec - 0.05).coerceAtLeast(0.0) * dmx.timescale).toLong() + dmx.editMediaTime)
        dec = Decoder.create(dmx.asc); dropUntil = sec
    }

    override fun next(): Pcm? {
        while (true) {
            val (s, data) = dmx.nextSample() ?: return null
            dec.decodeFrame(data, rx)
            val n = gotLen
            if (n == 0) continue
            val t = (s.dts - dmx.editMediaTime).toDouble() / dmx.timescale
            if (t + n.toDouble() / sampleRate <= maxOf(dropUntil, 0.0)) continue
            val skip = ((maxOf(dropUntil, 0.0) - t) * sampleRate).toInt().coerceIn(0, n)
            if (scale == 0f) scale = if (got[0].any { kotlin.math.abs(it) > 2f }) 1f / 32768f else 1f
            val frames = n - skip
            val l = got[0]; val r = if (got.size > 1) got[1] else got[0]
            val out = FloatArray(frames * 2)
            for (i in 0 until frames) { out[2 * i] = l[skip + i] * scale; out[2 * i + 1] = r[skip + i] * scale }
            dropUntil = Double.NEGATIVE_INFINITY
            return Pcm(out, frames, t + skip.toDouble() / sampleRate)
        }
    }

    override fun close() = src.close()
}
