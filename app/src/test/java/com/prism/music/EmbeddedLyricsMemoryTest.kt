package com.prism.music

import com.prism.music.data.local.EmbeddedLyrics
import com.prism.music.data.model.Song
import com.prism.music.download.inTurn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.ReadableByteChannel
import java.nio.channels.WritableByteChannel
import java.util.concurrent.atomic.AtomicInteger

/**
 * #621: Prism ran out of memory at every start on a phone with its own music files. Reading a file's lyrics read its
 * whole Vorbis comment block (or Ogg comment packet), and a cover kept in the comments (METADATA_BLOCK_PICTURE) makes
 * that megabytes; it was done for every synced song at once. The lyrics are now found with only small reads, however
 * big the cover. Made-up lyrics; the cover is filler.
 */
class EmbeddedLyricsMemoryTest {
    @get:Rule val tmp = TemporaryFolder()

    private val synced = "[00:00.50]A yellow bicycle\n[00:01.20]By the quiet river"
    /** About 8 MB, the size of the covers in the report's logs. */
    private val cover = "METADATA_BLOCK_PICTURE=" + "A".repeat(8_000_000)

    /** The biggest buffer any one read asked the file for. */
    private class Counting(private val inner: FileChannel) : FileChannel() {
        var largest = 0
        override fun read(dst: ByteBuffer, position: Long): Int { largest = maxOf(largest, dst.capacity()); return inner.read(dst, position) }
        override fun read(dst: ByteBuffer): Int { largest = maxOf(largest, dst.capacity()); return inner.read(dst) }
        override fun read(dsts: Array<out ByteBuffer>, offset: Int, length: Int): Long = inner.read(dsts, offset, length)
        override fun write(src: ByteBuffer): Int = inner.write(src)
        override fun write(srcs: Array<out ByteBuffer>, offset: Int, length: Int): Long = inner.write(srcs, offset, length)
        override fun write(src: ByteBuffer, position: Long): Int = inner.write(src, position)
        override fun position(): Long = inner.position()
        override fun position(newPosition: Long): FileChannel { inner.position(newPosition); return this }
        override fun size(): Long = inner.size()
        override fun truncate(size: Long): FileChannel { inner.truncate(size); return this }
        override fun force(metaData: Boolean) = inner.force(metaData)
        override fun transferTo(position: Long, count: Long, target: WritableByteChannel): Long = inner.transferTo(position, count, target)
        override fun transferFrom(src: ReadableByteChannel, position: Long, count: Long): Long = inner.transferFrom(src, position, count)
        override fun map(mode: MapMode, position: Long, size: Long): MappedByteBuffer = inner.map(mode, position, size)
        override fun lock(position: Long, size: Long, shared: Boolean): FileLock = inner.lock(position, size, shared)
        override fun tryLock(position: Long, size: Long, shared: Boolean): FileLock? = inner.tryLock(position, size, shared)
        override fun implCloseChannel() = inner.close()
    }

    /** What was read, the biggest single read, and the bytes this thread allocated meanwhile (the JVM's own count). */
    private fun readCounting(bytes: ByteArray): Triple<String?, Int, Long> {
        val f = tmp.newFile().also { it.writeBytes(bytes) }
        val mx = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        return RandomAccessFile(f, "r").use { raf ->
            val ch = Counting(raf.channel)
            val before = mx.currentThreadAllocatedBytes
            val got = EmbeddedLyrics.read(ch)
            Triple(got, ch.largest, mx.currentThreadAllocatedBytes - before)
        }
    }

    private fun le(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun be(v: Int) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())

    private fun comment(vararg entries: String): ByteArray = ByteArrayOutputStream().also { o ->
        val vendor = "test".toByteArray()
        o.write(le(vendor.size)); o.write(vendor); o.write(le(entries.size))
        entries.forEach { e -> e.toByteArray().let { o.write(le(it.size)); o.write(it) } }
    }.toByteArray()

    private fun flac(vararg entries: String): ByteArray = ByteArrayOutputStream().also { o ->
        o.write("fLaC".toByteArray())
        o.write(0); o.write(0); o.write(0); o.write(34); o.write(ByteArray(34) { 1 })
        val vc = comment(*entries)
        o.write(0x80 or 4); o.write(vc.size shr 16); o.write(vc.size shr 8); o.write(vc.size); o.write(vc)
        o.write(ByteArray(4000) { (it * 7 + 3).toByte() })
    }.toByteArray()

    /** [packet] as Ogg pages of stream [serial] from page [seq] on, laced the way the format says. */
    private fun oggPages(serial: Int, seq: Int, packet: ByteArray, firstFlags: Int = 0): ByteArray = ByteArrayOutputStream().also { o ->
        val perPage = 255 * 255
        var at = 0
        var n = seq
        while (true) {
            val left = packet.size - at
            val full = left >= perPage
            val chunk = if (full) perPage else left
            val lacing = if (full) ByteArray(255) { 255.toByte() } else ByteArray(chunk / 255 + 1) { i -> if (i < chunk / 255) 255.toByte() else (chunk % 255).toByte() }
            val flags = if (n == seq) firstFlags else 1
            o.write("OggS".toByteArray()); o.write(0); o.write(flags); o.write(ByteArray(8)); o.write(be(serial)); o.write(le(n)); o.write(ByteArray(4))
            o.write(lacing.size); o.write(lacing); o.write(packet, at, chunk)
            at += chunk; n++
            if (!full) break
        }
    }.toByteArray()

    @Test fun flacWithABigCoverInItsCommentsIsReadInSmallPieces() {
        val (lyrics, largest, allocated) = readCounting(flac("TITLE=Song", cover, "LYRICS=$synced"))
        assertEquals(synced, lyrics)
        assertTrue("largest single read was $largest bytes", largest < 64 * 1024)
        assertTrue("reading took $allocated bytes", allocated < 1_000_000)
    }

    @Test fun oggOpusWithABigCoverInItsTagsIsReadInSmallPieces() {
        val head = "OpusHead".toByteArray() + ByteArray(11)
        val tags = "OpusTags".toByteArray() + comment("TITLE=Song", cover, "SYNCEDLYRICS=$synced")
        // Not a multiple of a page's most, so the lacing ends as the format wants.
        assertTrue(tags.size % (255 * 255) != 0)
        val file = oggPages(5, 0, head, 2) + oggPages(5, 1, tags) + oggPages(5, 200, ByteArray(100))
        val (lyrics, largest, allocated) = readCounting(file)
        assertEquals(synced, lyrics)
        // A page's worth at most (Ogg pages are under 64 KB), and nothing near the cover's size in all.
        assertTrue("largest single read was $largest bytes", largest <= 255 * 255)
        assertTrue("reading took $allocated bytes", allocated < 1_000_000)
    }

    @Test fun aCoverAloneStillMeansNoLyrics() {
        assertNull(readCounting(flac("TITLE=Song", cover)).first)
    }

    /** A comment block that says it runs past the end of the file has nothing in it, as before. */
    @Test fun aCutShortBlockGivesNothing() {
        val whole = flac("TITLE=Song", "LYRICS=$synced")
        val vcEnd = 4 + 4 + 34 + 4 + comment("TITLE=Song", "LYRICS=$synced").size
        assertNull(readCounting(whole.copyOf(vcEnd - 10)).first)
    }

    @Test fun syncedSongsGetTheirLyricsOneAtATime() = runBlocking {
        val songs = (1..20).map { Song(id = "s$it", title = "Song $it", artists = emptyList()) }
        val running = AtomicInteger(0)
        var most = 0
        val done = ArrayList<String>()
        withContext(Dispatchers.Default) {
            launch {
                inTurn(songs) { s ->
                    most = maxOf(most, running.incrementAndGet())
                    delay(2)
                    synchronized(done) { done += s.id }
                    running.decrementAndGet()
                }
            }
        }
        assertEquals(1, most)
        assertEquals(songs.map { it.id }, done)
    }
}
