package desktop.video

import desktop.player.LinkSource
import desktop.player.RangeServer
import desktop.player.StreamLink
import desktop.player.StreamRefusedException
import okhttp3.OkHttpClient
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

/** B28: a music video's picture comes through Prism's own bounded-range reader, kept small, renewed when refused. */
class VideoHttpSourceTest {
    private val client = OkHttpClient()

    private class Links(private val server: RangeServer, private val name: String) : LinkSource {
        val refreshes = AtomicInteger()
        @Volatile var version = 1
        override fun current() = StreamLink(server.url(name, version))
        override fun refresh(code: Int): StreamLink { refreshes.incrementAndGet(); version++; return current() }
    }

    private fun readAll(src: VideoHttpSource): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(20_000)
        var pos = 0L
        while (true) {
            val n = src.read(pos, buf, 0, buf.size)
            if (n < 0) break
            out.write(buf, 0, n); pos += n
        }
        return out.toByteArray()
    }

    @Test
    fun readsInBoundedRangesAndKeepsOnlyAFew() {
        val file = TestMedia.mp4
        RangeServer(mapOf("v" to file)).use { server ->
            val chunk = 16 * 1024
            VideoHttpSource(client, Links(server, "v"), chunk = chunk, ahead = 2, keep = 3).use { src ->
                assertEquals(file.length(), src.length)
                assertArrayEquals(file.readBytes(), readAll(src))
                val asked = server.requests.toList()
                assertTrue("every ask is a bounded range of one chunk", asked.all { it.code == 206 && it.end - it.start + 1 <= chunk })
                // Read again from the start: the first chunk was let go, so it is fetched again.
                val before = server.requests.size
                src.read(0, ByteArray(10), 0, 10)
                assertTrue("only the last few chunks are kept", server.requests.drop(before).any { it.start == 0L })
            }
        }
    }

    @Test
    fun aRefusedLinkIsRenewedAndTheReadCarriesOn() {
        val file = TestMedia.mp4
        RangeServer(mapOf("v" to file)).use { server ->
            // The first link stops working after the opening bytes, as googlevideo's links expire.
            server.answer = { _, version, start -> if (version == "1" && start > 0) 403 else null }
            val links = Links(server, "v")
            VideoHttpSource(client, links, chunk = 32 * 1024, ahead = 0).use { src ->
                assertArrayEquals(file.readBytes(), readAll(src))
                assertEquals(1, links.refreshes.get())
            }
        }
    }

    @Test
    fun aLinkRefusedForGoodFailsClearly() {
        RangeServer(mapOf("v" to TestMedia.mp4)).use { server ->
            server.answer = { _, _, _ -> 403 }
            val links = Links(server, "v")
            VideoHttpSource(client, links, chunk = 32 * 1024, maxRefreshes = 2).use { src ->
                try {
                    src.read(0, ByteArray(100), 0, 100)
                    fail("read a refused video")
                } catch (e: StreamRefusedException) {
                    assertEquals(403, e.code)
                }
                assertEquals(2, links.refreshes.get())
            }
        }
    }

    @Test
    fun ffmpegDecodesTheVideoThroughIt() {
        RangeServer(mapOf("v" to TestMedia.mp4)).use { server ->
            VideoStream(VideoSource.Reader("video v") { VideoHttpSource(client, Links(server, "v"), chunk = 64 * 1024) }, hardware = false).use { v ->
                val until = System.currentTimeMillis() + 15_000
                var frames = 0
                while (frames < 100 && !v.ended && System.currentTimeMillis() < until) {
                    v.failure?.let { throw AssertionError("decoder failed", it) }
                    val f = v.take(0)
                    if (f == null) { Thread.sleep(2); continue }
                    frames++
                    v.recycle(f)
                }
                assertEquals(320, v.info?.width)
                assertTrue("frames $frames", frames >= 90)
            }
        }
    }
}
