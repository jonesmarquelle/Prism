package desktop.video

import desktop.player.ByteSource
import desktop.player.FfmpegAudioDecoder
import desktop.player.FileSource
import desktop.player.LiveHls
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * The review of desktop/picture (14 Dec): a stalled network, a closed stream, a seek past the end, a crafted playlist
 * and a failing loop must neither freeze Prism nor reach files. Loopback servers and made-up media only.
 */
class HardeningTest {
    /** Sends the first [sendBytes] of [file] as one long answer, then stalls: the connection stays open, silent. */
    private class StallServer(private val file: File, private val sendBytes: Int) : AutoCloseable {
        private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
        private val clients = CopyOnWriteArrayList<Socket>()
        val url = "http://127.0.0.1:${server.localPort}/${file.name}"

        init {
            thread(isDaemon = true, name = "stall-server") {
                while (!server.isClosed) {
                    val s = runCatching { server.accept() }.getOrNull() ?: break
                    clients += s
                    runCatching {
                        val input = s.getInputStream().bufferedReader()
                        while (input.readLine()?.isNotEmpty() == true) { /* the request's headers */ }
                        val out = s.getOutputStream()
                        out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${file.length()}\r\n\r\n".toByteArray())
                        out.write(file.readBytes(), 0, minOf(sendBytes, file.length().toInt()))
                        out.flush()
                    }
                }
            }
        }

        override fun close() { runCatching { server.close() }; clients.forEach { runCatching { it.close() } } }
    }

    private fun until(ms: Long, what: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (!what() && System.currentTimeMillis() < end) Thread.sleep(10)
        return what()
    }

    @Test
    fun closeReturnsAtOnceWhileReadIsStuckOnTheNetwork() {
        StallServer(TestMedia.adtsTone, 40_000).use { s ->
            val d = FfmpegAudioDecoder(s.url)
            val lastChunk = AtomicLong(System.nanoTime())
            val done = CountDownLatch(1)
            val error = AtomicReference<Throwable?>()
            thread(name = "test-deck") {
                try { while (d.read() != null) lastChunk.set(System.nanoTime()) } catch (e: Throwable) { error.set(e) } finally { done.countDown() }
            }
            // The reader has had all the bytes there are: it now waits on the silent connection.
            assertTrue(until(10_000) { System.nanoTime() - lastChunk.get() > 1_000_000_000L })
            assertEquals("still waiting on the network", 1L, done.count)
            val t0 = System.nanoTime()
            d.close()
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("close() waited $ms ms for the read", ms < 20)
            assertTrue("the stuck read gives up", done.await(5, TimeUnit.SECONDS))
            d.close() // again: nothing happens
            assertNull("a closed read ends quietly: ${error.get()}", error.get())
        }
    }

    @Test
    fun closingAVideoClosesItsReaderAtOnce() {
        val file = FileSource(TestMedia.mp4)
        val closedAt = AtomicLong(0)
        val stuck = AtomicLong(0)
        // A reader that hangs on the network past the opening bytes, deaf to interrupts (as a socket read is).
        val src = object : ByteSource {
            override val length get() = file.length
            override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
                if (pos > 30_000) {
                    stuck.compareAndSet(0, System.nanoTime())
                    val end = System.nanoTime() + 5_000_000_000L
                    while (closedAt.get() == 0L && System.nanoTime() < end) Thread.onSpinWait()
                    throw IOException("closed")
                }
                return file.read(pos, dst, off, len)
            }
            override fun close() { closedAt.compareAndSet(0, System.nanoTime()); file.close() }
        }
        val v = VideoStream(VideoSource.Reader("stuck") { src }, hardware = false)
        // Frames are taken as a picture would, so the decoder reads on until the reader hangs.
        assertTrue(until(10_000) { v.take(0)?.let { v.recycle(it) }; stuck.get() != 0L || v.failure != null })
        assertNull("${v.failure}", v.failure)
        val t0 = System.nanoTime()
        v.close()
        assertTrue("the reader closed", until(2_000) { closedAt.get() != 0L })
        val ms = (closedAt.get() - t0) / 1_000_000
        assertTrue("the reader was closed $ms ms after the stream", ms < 500)
    }

    @Test
    fun aSeekPastTheEndDoesNotFreezeThePicture() {
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = false).use { v ->
            assertTrue(until(10_000) { v.info != null })
            v.seek(60_000)
            assertTrue("the end is reached", until(10_000) { v.ended })
            assertFalse("no seek is left hanging", v.seeking)
            v.seek(1_000)
            var first: VideoFrame? = null
            assertTrue(until(10_000) { first = v.take(0); first != null })
            assertTrue("frame at ${first!!.timeMs}", first!!.timeMs in 960..1_100)
        }
    }

    @Test
    fun aPlaylistCannotPointAtFiles() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="x",URI="file:///C:/Windows/win.ini"
            #EXT-X-STREAM-INF:BANDWIDTH=100000,CODECS="mp4a.40.2",AUDIO="a"
            concat:C:/Windows/win.ini|C:/Windows/system.ini
        """.trimIndent()
        val pick = LiveHls.soundPlaylist(master, "https://example.invalid/live/master.m3u8")
        assertTrue("picked $pick", pick == null || pick.startsWith("https://"))
        // A relative link still resolves against the playlist's own address.
        val ok = LiveHls.soundPlaylist(master.replace("file:///C:/Windows/win.ini", "audio/234.m3u8"), "https://example.invalid/live/master.m3u8")
        assertEquals("https://example.invalid/live/audio/234.m3u8", ok)
    }

    @Test
    fun theDecodersOpenOnlyHttpAndPlainFiles() {
        val tone = TestMedia.adtsTone.absolutePath.replace('\\', '/')
        for (url in listOf("file:$tone", "file:///$tone", "concat:$tone|$tone", "subfile,,start,0,end,100,,:$tone")) {
            try {
                FfmpegAudioDecoder(url).use { fail("opened $url") }
            } catch (_: IOException) {}
        }
        VideoStream(VideoSource.Link("file:${TestMedia.mp4.absolutePath.replace('\\', '/')}"), hardware = false).use { v ->
            assertTrue(until(5_000) { v.failure != null || v.info != null })
            assertNull("opened a file: link", v.info)
        }
        // A plain path still plays (Prism's own files: clips, tests).
        FfmpegAudioDecoder(TestMedia.adtsTone.absolutePath).use { assertTrue(it.read() != null) }
    }

    @Test
    fun anHttpPlaylistsFileSegmentsAreRefused() {
        val tone = TestMedia.hlsTone.parentFile
        val segment = File(tone, "index0.ts").absolutePath.replace('\\', '/')
        val dir = File(tone.parentFile, "crafted").apply { mkdirs() }
        File(dir, "list.m3u8").writeText(
            "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:1\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXTINF:1.0,\nfile:$segment\n#EXTINF:1.0,\nfile:$segment\n#EXT-X-ENDLIST\n",
        )
        TestMedia.serve(dir).use { s ->
            val sound = runCatching { FfmpegAudioDecoder(s.url("list.m3u8")).use { d -> generateSequence { runCatching { d.read() }.getOrNull() }.take(50).sumOf { it.frames } } }
            assertTrue("no sound from local files: ${sound.getOrNull()} frames", sound.isFailure || sound.getOrNull() == 0)
        }
    }

    @Test
    fun aLoopWhoseServerIsGoneFailsInsteadOfSpinning() {
        val dir = TestMedia.square.parentFile
        val s = TestMedia.serve(dir)
        val v = VideoStream(VideoSource.Link(s.url(TestMedia.square.name)), loop = true, hardware = false)
        try {
            assertTrue(until(10_000) { v.info != null })
            s.close()
            assertTrue("the loop gave up: decoded ${v.decoded}", until(20_000) { v.failure != null })
        } finally { v.close() }
    }

    @Test
    fun aPictureOfAnyShapeIsScaledWithinBounds() {
        for ((sw, sh) in listOf(100_000 to 10, 10 to 100_000, 16_384 to 16_384, 65_535 to 65_535, 1920 to 1080, 2 to 2)) {
            val (w, h) = VideoStream.scaledSize(sw, sh, 4096, 4096)
            assertTrue("${sw}x$sh -> ${w}x$h", w in 2..VideoStream.MAX_SIDE && h in 2..VideoStream.MAX_SIDE)
            assertTrue("${sw}x$sh -> ${w}x$h", w.toLong() * h <= VideoStream.MAX_PIXELS)
        }
        assertEquals(640 to 360, VideoStream.scaledSize(1920, 1080, 640, 360))
    }

    @Test
    fun pastTheEndThePickerHoldsTheLastFrameAndABackwardSeekStillWorks() {
        // The clock ran past the video's end: nothing to seek to.
        assertEquals(FramePicker.Pick(), FramePicker.pick(emptyList(), 60_000, 3_960, seeking = false, ended = true))
        // The song went back: the video starts again there.
        assertEquals(1_000L, FramePicker.pick(emptyList(), 1_000, 3_960, seeking = false, ended = true).seekTo)
        // Not ended: a clock far ahead still seeks (the decoder fell behind).
        assertEquals(60_000L, FramePicker.pick(emptyList(), 60_000, 3_960, seeking = false).seekTo)
    }

    @Test
    fun aServerThatIgnoresRangesStillGivesTheRightChunkOnly() {
        val file = TestMedia.mp4
        val chunk = 16 * 1024
        TestMedia.serve(file.parentFile).use { s ->
            val links = object : desktop.player.LinkSource {
                override fun current() = desktop.player.StreamLink(s.url(file.name))
                override fun refresh(code: Int) = current()
            }
            VideoHttpSource(okhttp3.OkHttpClient(), links, chunk = chunk, ahead = 0, keep = 2).use { src ->
                val at = 3L * chunk + 100
                val got = ByteArray(1000)
                val n = src.read(at, got, 0, got.size)
                assertTrue(n > 0)
                val want = file.readBytes().copyOfRange(at.toInt(), at.toInt() + n)
                assertTrue(want.contentEquals(got.copyOf(n)))
                assertTrue("kept only the chunks asked for (the length, then this one): fetched ${src.fetched}", src.fetched <= 2L * chunk)
            }
        }
    }

    @Test
    fun anOversizedPlaylistIsNotRead() {
        val dir = File(TestMedia.mp4.parentFile, "big-playlist").apply { mkdirs() }
        File(dir, "huge.m3u8").writeText("#EXTM3U\n" + "#EXT-X-STREAM-INF:BANDWIDTH=1,CODECS=\"mp4a.40.2\"\nv.m3u8\n".repeat(60_000))
        TestMedia.serve(dir).use { s ->
            val url = s.url("huge.m3u8")
            assertEquals("played as it is, not read whole", url, LiveHls.soundUrl(okhttp3.OkHttpClient(), url))
        }
    }

    @Test
    fun clipReadingStopsWhenCancelled() {
        val t0 = System.currentTimeMillis()
        try {
            desktop.canvas.ClipReader.frames(TestMedia.calmClip, 0, 10_000, System.currentTimeMillis() + 12_000) { System.currentTimeMillis() - t0 < 100 }
            fail("read on after being cancelled")
        } catch (_: kotlinx.coroutines.CancellationException) {}
        assertTrue("stopped after ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < 2_000)
    }
}
