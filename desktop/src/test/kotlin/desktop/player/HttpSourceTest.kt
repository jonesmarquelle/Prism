package desktop.player

import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** The network reader against a local server that behaves like googlevideo (bounded ranges only, refusals). */
class HttpSourceTest {
    private val file: File = File("build/test-media/random.bin").apply {
        if (!isFile || length() != 3_000_000L) { parentFile.mkdirs(); writeBytes(Random(42).nextBytes(3_000_000)) }
    }
    private val bytes = file.readBytes()
    private val server = RangeServer(mapOf("song" to file))
    private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()

    @After fun stop() = server.close()

    /** A link source like the resolver's: version 1 first, each refresh the next version. */
    private inner class Links(private val lengthAfter: Long = -1) : LinkSource {
        val refreshes = mutableListOf<Int>()
        var version = 1
        override fun current() = StreamLink(server.url("song", version))
        override fun refresh(code: Int): StreamLink {
            refreshes += code
            version++
            return StreamLink(server.url("song", version), lengthAfter)
        }
    }

    private fun readAll(src: ByteSource): ByteArray {
        val out = ByteArray(src.length.toInt())
        var pos = 0
        while (pos < out.size) { val n = src.read(pos.toLong(), out, pos, minOf(100_000, out.size - pos)); assertTrue(n > 0); pos += n }
        return out
    }

    @Test fun readsTheWholeSongInBoundedRanges() {
        HttpSource(http, Links()).use { src ->
            assertEquals(bytes.size.toLong(), src.length)
            assertArrayEquals(bytes, readAll(src))
            val sizes = server.requests.map { it.end - it.start + 1 }
            assertTrue("every range bounded and at most 1 MB: $sizes", sizes.all { it in 1..(1L shl 20) })
            assertTrue("it grows: $sizes", sizes.max() == 1L shl 20)
        }
    }

    /** After a seek the first range is two 64 KB pages, so sound starts after one quick request. */
    @Test fun aSeekStartsWithASmallRange() {
        // Read-ahead of 256 KB, so the far part isn't fetched before the jump.
        HttpSource(http, Links(), aheadBytes = 256L shl 10).use { src ->
            src.readFully(0, 1000)
            Thread.sleep(300)
            val before = server.requests.size
            val far = 2_500_000L
            src.willRead(far)
            assertArrayEquals(bytes.copyOfRange(far.toInt(), far.toInt() + 5000), src.readFully(far, 5000))
            val after = server.requests.drop(before).filter { it.start >= far - HttpSource.PAGE }
            assertTrue("requests after the seek: ${after.map { it.start to it.end }}", after.isNotEmpty())
            assertEquals("the first range after the seek", 2L * HttpSource.PAGE, after.first().end - after.first().start + 1)
        }
    }

    /** As on Android: a 403 mid-song is a refused link: a fresh one is asked for, and reading carries on at the same byte. */
    @Test fun a403MidSongGetsAFreshLinkAndCarriesOn() {
        server.answer = { _, v, start -> if (v == "1" && start >= 700_000) 403 else null }
        val links = Links()
        HttpSource(http, links).use { src ->
            assertArrayEquals(bytes, readAll(src))
            assertEquals(listOf(403), links.refreshes)
            assertTrue(server.requests.any { it.code == 403 && it.version == "1" })
            assertTrue(server.requests.filter { it.start >= 700_000 && it.code == 206 }.all { it.version == "2" })
        }
    }

    @Test fun aFreshLinkToAnotherFileSaysSo() {
        server.answer = { _, v, start -> if (v == "1" && start >= 700_000) 403 else null }
        HttpSource(http, Links(lengthAfter = 1234)).use { src ->
            src.readFully(0, 600_000)
            try { src.readFully(0, bytes.size); fail("read past the refusal") } catch (e: LinkChangedException) { /* the player reopens the song */ }
        }
    }

    /** Refused again and again: the bytes already here still read, and the missing ones fail with the refusal. */
    @Test fun refusedEveryTimeEndsInARefusal() {
        server.answer = { _, _, start -> if (start >= 700_000) 403 else null }
        val links = Links()
        HttpSource(http, links, maxRefreshes = 2).use { src ->
            assertArrayEquals(bytes.copyOfRange(0, 600_000), src.readFully(0, 600_000))
            try { src.readFully(0, bytes.size); fail("read past the refusal") } catch (e: StreamRefusedException) {
                assertEquals(403, e.code)
            }
            assertEquals(listOf(403, 403), links.refreshes)
        }
    }

    /** A 5xx after the interceptor's own quick retries: the link is asked for afresh too (the resolver's "unavailable"). */
    @Test fun aServerErrorAsksForAnotherLink() {
        server.answer = { _, v, start -> if (v == "1" && start >= 500_000) 503 else null }
        val links = Links()
        HttpSource(http, links).use { src ->
            assertArrayEquals(bytes, readAll(src))
            assertEquals(listOf(503), links.refreshes)
        }
    }

    /** A dropped connection is tried again in place, without a new link. */
    @Test fun aDroppedConnectionIsTriedAgain() {
        server.cutAfter = 100_000
        val links = Links()
        HttpSource(http, links, retryPausesMs = listOf(10, 10, 10)).use { src ->
            assertArrayEquals(bytes, readAll(src))
            assertEquals(emptyList<Int>(), links.refreshes)
        }
    }
}
