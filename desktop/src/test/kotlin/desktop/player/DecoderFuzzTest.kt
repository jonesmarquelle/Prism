package desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import kotlin.random.Random

/**
 * Hostile and damaged files (desktop/offline review, finding 4): every decoder, given truncated files, garbage after
 * real headers, random damage and hand-made bad headers, either plays or ends in an exception, within a time and a
 * memory bound: never a hang, never an Error (out of memory). The made-up test sound comes from FFmpeg; nothing plays.
 */
class DecoderFuzzTest {
    private val tone = "0.5*sin(2*PI*440*t)|0.4*sin(2*PI*(200*t+2.5*t*t))"
    private fun src(rate: Int, seconds: Int = 2) = arrayOf("-f", "lavfi", "-i", "aevalsrc='$tone':s=$rate:d=$seconds")

    private fun flac() = TestMedia.file("fuzz.flac", *src(44100), "-c:a", "flac")
    private fun wav() = TestMedia.file("fuzz.wav", *src(44100), "-c:a", "pcm_s16le")
    private fun wavFloat() = TestMedia.file("fuzz_f32.wav", *src(44100), "-c:a", "pcm_f32le")
    private fun vorbis() = TestMedia.file("fuzz.ogg", *src(44100), "-c:a", "libvorbis", "-q:a", "3")
    private fun opus() = TestMedia.file("fuzz.opus", *src(48000), "-c:a", "libopus", "-b:a", "96k")
    private fun opusLong() = TestMedia.file("fuzz_30s.opus", *src(48000, 30), "-c:a", "libopus", "-b:a", "32k")
    private fun alac() = TestMedia.file("fuzz_alac.m4a", *src(44100), "-c:a", "alac", "-sample_fmt", "s16p")
    private fun aac() = TestMedia.file("fuzz_aac.m4a", *src(44100), "-c:a", "aac", "-b:a", "96k")
    private fun aacFrag() = TestMedia.file("fuzz_frag.m4a", *src(44100), "-c:a", "aac", "-b:a", "96k",
        "-movflags", "frag_keyframe+empty_moov+default_base_moof")
    private fun mp3() = TestMedia.file("fuzz.mp3", *src(44100), "-c:a", "libmp3lame", "-b:a", "128k")

    /** Bytes in memory as a source. */
    private class Mem(private val b: ByteArray) : ByteSource {
        override val length = b.size.toLong()
        override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
            if (pos < 0) throw java.io.IOException("negative position $pos")
            if (pos >= length) return -1
            val n = minOf(len.toLong(), length - pos).toInt()
            System.arraycopy(b, pos.toInt(), dst, off, n)
            return n
        }
        override fun close() {}
    }

    private class Outcome(val error: Throwable?, val allocated: Long, val chunks: Int, val frames: Long)

    private val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    /**
     * Opens [bytes], reads it through, seeks to the middle and past the end and reads again, on its own thread: done
     * within [seconds] and [maxBytes] allocated, else the test fails. An Exception is a fine ending; an Error isn't.
     */
    private fun run(name: String, bytes: ByteArray, seconds: Long = 10, maxBytes: Long = 160L shl 20, body: ((Decoder) -> Unit)? = null): Outcome {
        var result: Outcome? = null
        val t = Thread {
            val before = mx.currentThreadAllocatedBytes
            var chunks = 0; var frames = 0L
            val err = try {
                val d = Decoders.open(Mem(bytes))
                if (body != null) body(d) else {
                    var n = 0
                    while (n++ < 100_000) { val c = d.read() ?: break; chunks++; frames += c.frames }
                    d.seek(maxOf(d.durationFrames / 2, 1)); repeat(4) { d.read() }
                    d.seek(Long.MAX_VALUE / 4); repeat(4) { d.read() }
                    d.seek(0); d.read()
                }
                d.close()
                null
            } catch (e: Throwable) { e }
            result = Outcome(err, mx.currentThreadAllocatedBytes - before, chunks, frames)
        }
        t.isDaemon = true
        t.start()
        t.join(seconds * 1000)
        if (t.isAlive) {
            t.interrupt()
            fail("$name: still decoding after $seconds s (a hang)")
        }
        val r = result!!
        if (r.error is Error) throw AssertionError("$name: ${r.error}", r.error)
        assertTrue("$name: allocated ${r.allocated shr 20} MB", r.allocated <= maxBytes)
        return r
    }

    /** Truncations, garbage after the first bytes, and random damage (seeded, so a failure repeats). */
    private fun fuzz(name: String, file: File) {
        val good = file.readBytes()
        assertEquals("$name plays whole", null, run("$name whole", good).error)
        val cuts = listOf(0, 1, 2, 3, 4, 7, 8, 11, 12, 16, 20, 26, 27, 28, 33, 36, 40, 42, 44, 46, 50, 64, 100, 128, 200,
            256, 512, 1000, 2000, 4096, good.size / 4, good.size / 2, good.size - 1)
        for (n in cuts.filter { it <= good.size }) run("$name cut at $n", good.copyOf(n))
        val rnd = Random(name.hashCode())
        for (keep in listOf(4, 12, 40, 200, 1000)) {
            if (keep >= good.size) continue
            val b = good.copyOf()
            for (i in keep until b.size) b[i] = rnd.nextInt().toByte()
            run("$name garbage after $keep", b)
        }
        val special = byteArrayOf(0, -1, 0x7F, -128, 1)
        repeat(80) { k ->
            val b = good.copyOf()
            val span = if (k < 60) minOf(b.size, 8192) else b.size
            repeat(1 + rnd.nextInt(16)) {
                val i = rnd.nextInt(span)
                b[i] = if (rnd.nextBoolean()) special[rnd.nextInt(special.size)] else rnd.nextInt().toByte()
            }
            run("$name damage $k", b)
        }
    }

    @Test fun flacSurvivesDamage() = fuzz("flac", flac())
    @Test fun wavSurvivesDamage() { fuzz("wav", wav()); fuzz("wav float", wavFloat()) }
    @Test fun oggSurvivesDamage() { fuzz("vorbis", vorbis()); fuzz("opus", opus()) }
    @Test fun alacSurvivesDamage() = fuzz("alac", alac())
    @Test fun mp4SurvivesDamage() { fuzz("aac", aac()); fuzz("aac fragmented", aacFrag()) }
    @Test fun mp3SurvivesDamage() = fuzz("mp3", mp3())

    // ------------------------------------------------------------------ Hand-made bad headers

    private fun le32(v: Long) = ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(v.toInt()).array()
    private fun le64(v: Long) = ByteBuffer.allocate(8).order(java.nio.ByteOrder.LITTLE_ENDIAN).putLong(v).array()
    private fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    private fun fmt(channels: Int = 2, rate: Int = 44100, blockAlign: Int = 4, bits: Int = 16, size: Long = 16) =
        ascii("fmt ") + le32(size) + le16(1) + le16(channels) + le32(rate.toLong()) + le32(rate.toLong() * blockAlign) +
            le16(blockAlign) + le16(bits)

    private fun wavOf(vararg chunks: ByteArray, tag: String = "RIFF"): ByteArray {
        val body = chunks.fold(ascii("WAVE")) { a, b -> a + b }
        return ascii(tag) + le32(body.size.toLong()) + body
    }

    private fun data(n: Int, size: Long = n.toLong()) = ascii("data") + le32(size) + ByteArray(n) { (it * 7).toByte() }

    @Test fun badWavHeadersEndInAnError() {
        // RF64 whose ds64 gives the data a size of -8, or near a Long's top, before the fmt: stepping over it went
        // back or past a Long's end.
        for (bad in listOf(-8L, Long.MAX_VALUE - 7)) {
            val ds64 = ascii("ds64") + le32(28) + le64(1000) + le64(bad) + le64(0) + le32(0)
            assertBad(run("wav ds64 $bad", wavOf(ds64, data(0, 0xFFFFFFFFL), fmt(), data(400), tag = "RF64")))
        }
        // A data size near the top of a Long after the fmt: start + size overflowed.
        val ds64big = ascii("ds64") + le32(28) + le64(1000) + le64(Long.MAX_VALUE - 4) + le64(0) + le32(0)
        run("wav ds64 huge", wavOf(ds64big, fmt(), data(400, 0xFFFFFFFFL), tag = "RF64"))
        assertBad(run("wav fmt too short", wavOf(fmt(size = 2).copyOf(10), data(400))))
        assertBad(run("wav fmt of 4 GB", wavOf(fmt(size = 0xFFFFFFF0L), data(400))))
        assertBad(run("wav rate 0", wavOf(fmt(rate = 0), data(400))))
        assertBad(run("wav rate negative", wavOf(fmt(rate = -44100), data(400))))
        assertBad(run("wav block 0", wavOf(fmt(blockAlign = 0), data(400))))
        assertBad(run("wav block smaller than a frame", wavOf(fmt(blockAlign = 1), data(401))))
    }

    /** The file was refused (no sound decoded from it). */
    private fun assertBad(o: Outcome) = assertTrue("refused, got ${o.chunks} chunks", o.error != null)

    private fun indexOf(b: ByteArray, s: String, from: Int = 0): Int {
        val m = ascii(s)
        outer@ for (i in from..b.size - m.size) { for (k in m.indices) if (b[i + k] != m[k]) continue@outer; return i }
        return -1
    }

    private fun put32(b: ByteArray, at: Int, v: Long) { for (k in 0 until 4) b[at + k] = (v shr (24 - 8 * k)).toByte() }

    @Test fun badMp4BoxesEndInAnError() {
        val good = aac().readBytes()
        val ftyp = ((good[0].toInt() and 0xFF) shl 24) or ((good[1].toInt() and 0xFF) shl 16) or ((good[2].toInt() and 0xFF) shl 8) or (good[3].toInt() and 0xFF)
        // A 64-bit box size of 0 or below: the walk over the top-level boxes stood still (an endless loop).
        for (size in listOf(0L, -1L, 8L)) {
            val bad = good.copyOfRange(0, ftyp) + byteArrayOf(0, 0, 0, 1) + ascii("free") + ByteBuffer.allocate(8).putLong(size).array() +
                good.copyOfRange(ftyp, good.size)
            assertBad(run("mp4 box of 64-bit size $size", bad))
        }
        val tiny = good.copyOfRange(0, ftyp) + byteArrayOf(0, 0, 0, 3) + ascii("free") + good.copyOfRange(ftyp, good.size)
        assertBad(run("mp4 box of size 3", tiny))
        // A chunk said to hold 2 billion samples: the table walk spun through them all.
        val stsc = good.copyOf().also { val at = indexOf(it, "stsc"); put32(it, at + 4 + 4 + 4 + 4, 0x7FFFFFFFL) }
        run("mp4 stsc of 2 billion", stsc, seconds = 5)
        // A time table said to hold 268 million entries: 4 GB asked for at once.
        val stts = good.copyOf().also { val at = indexOf(it, "stts"); put32(it, at + 8, 0x10000000L) }
        assertBad(run("mp4 stts of 268 million", stts, maxBytes = 64L shl 20))
        // A sample of 2 GB.
        val stsz = good.copyOf().also { val at = indexOf(it, "stsz"); put32(it, at + 8, 0x7FFFFFF0L) }
        run("mp4 sample of 2 GB", stsz, maxBytes = 64L shl 20)
        // A timescale of 0.
        val mdhd = good.copyOf().also { val at = indexOf(it, "mdhd"); put32(it, at + 4 + 4 + 8, 0) }
        assertBad(run("mp4 timescale 0", mdhd))
    }

    @Test fun badAlacConfigsEndInAnError() {
        val good = alac().readBytes()
        // The second "alac" is the config box: size, type, version and flags, then the 24-byte config.
        val cfg = indexOf(good, "alac", indexOf(good, "alac") + 4) + 8
        assertTrue(cfg > 8)
        val frameLength = good.copyOf().also { put32(it, cfg, 0x7FFFFFFFL) }
        assertBad(run("alac frame length 2 billion", frameLength, maxBytes = 64L shl 20))
        val zero = good.copyOf().also { put32(it, cfg, 0) }
        assertBad(run("alac frame length 0", zero))
        val rate = good.copyOf().also { put32(it, cfg + 20, 0x80000000L) }
        run("alac rate negative", rate).also { o -> if (o.error == null) assertTrue(o.frames > 0) }
        val mdhd = good.copyOf().also { val at = indexOf(it, "mdhd"); put32(it, at + 4 + 4 + 8, 0) }
        assertBad(run("alac timescale 0", mdhd))
        // An mp4a track's two-byte config is no ALAC config: read before the codec was checked.
        assertBad(run("aac opened as alac", aac().readBytes()) { d ->
            AlacFileDecoder(Mem(aac().readBytes())).close(); d.close()
        })
    }

    // ------------------------------------------------------------------ Ogg pages

    private class OggPage(val headerType: Int, val granule: Long, val serial: Int, val seq: Int, val lacing: IntArray, val data: ByteArray) {
        fun bytes(): ByteArray {
            val h = ByteBuffer.allocate(27 + lacing.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            h.put(ascii4("OggS")).put(0.toByte()).put(headerType.toByte()).putLong(granule).putInt(serial).putInt(seq).putInt(0).put(lacing.size.toByte())
            for (l in lacing) h.put(l.toByte())
            val out = h.array() + data
            val crc = crc(out)
            out[22] = crc.toByte(); out[23] = (crc shr 8).toByte(); out[24] = (crc shr 16).toByte(); out[25] = (crc shr 24).toByte()
            return out
        }
        companion object {
            fun ascii4(s: String) = s.toByteArray(Charsets.ISO_8859_1)
            private val TABLE = IntArray(256) { i -> var r = i shl 24; repeat(8) { r = if (r and 0x80000000.toInt() != 0) (r shl 1) xor 0x04c11db7 else r shl 1 }; r }
            fun crc(b: ByteArray): Int { var c = 0; for (x in b) c = (c shl 8) xor TABLE[((c ushr 24) xor (x.toInt() and 0xFF)) and 0xFF]; return c }
        }
    }

    /** The file's pages, as they are. */
    private fun pages(b: ByteArray): List<OggPage> {
        val out = ArrayList<OggPage>()
        var p = 0
        while (p + 27 <= b.size) {
            val bb = ByteBuffer.wrap(b, p, 27).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val n = b[p + 26].toInt() and 0xFF
            val lacing = IntArray(n) { b[p + 27 + it].toInt() and 0xFF }
            val size = lacing.sum()
            val data = b.copyOfRange(p + 27 + n, p + 27 + n + size)
            out += OggPage(b[p + 5].toInt() and 0xFF, bb.getLong(p + 6), bb.getInt(p + 14), bb.getInt(p + 18), lacing, data)
            p += 27 + n + size
        }
        return out
    }

    private fun join(ps: List<OggPage>): ByteArray { val o = java.io.ByteArrayOutputStream(); for (pg in ps) o.write(pg.bytes()); return o.toByteArray() }

    @Test fun anEmptyOggPagePlaysOn() {
        val ps = pages(opus().readBytes())
        val whole = run("opus", join(ps))
        assertEquals(null, whole.error)
        // A page with no segments (allowed; some muxers write one) right after the headers.
        val withEmpty = ps.take(2) + OggPage(0, -1, ps[2].serial, 2, IntArray(0), ByteArray(0)) + ps.drop(2)
        val o = run("opus with an empty page", join(withEmpty))
        assertEquals(null, o.error)
        assertEquals(whole.frames, o.frames)
    }

    @Test fun aPacketThatNeverEndsIsRefusedEarly() {
        val ps = pages(opus().readBytes())
        val serial = ps[0].serial
        // The headers, then 1000 full pages of one packet that never ends (64 MB).
        val full = IntArray(255) { 255 }
        val chunk = ByteArray(255 * 255) { (it * 31).toByte() }
        val endless = (0 until 1000).map { OggPage(if (it == 0) 0 else 1, -1, serial, 2 + it, full, chunk) }
        val o = run("opus endless packet", join(ps.take(2) + endless), maxBytes = 120L shl 20)
        assertBad(o)
    }

    @Test fun pagesWithoutPositionsDontHoldTheWholeSong() {
        val ps = pages(opusLong().readBytes())
        val noGranules = ps.mapIndexed { i, pg -> if (i < 2) pg else OggPage(pg.headerType, -1, pg.serial, pg.seq, pg.lacing, pg.data) }
        // The first sound comes after a few seconds are decoded, not the whole song (decoding takes about 2 MB a
        // second here: the whole 30 s was 70 MB).
        val first = run("opus without granules", join(noGranules), maxBytes = 30L shl 20) { d -> d.read() }
        assertEquals(null, first.error)
        val all = run("opus without granules, all", join(noGranules), maxBytes = 400L shl 20)
        assertEquals(null, all.error)
        assertTrue("plays about 30 s: ${all.frames}", all.frames in 29L * 48000..31L * 48000)
    }
}
