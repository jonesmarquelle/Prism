package desktop.video

import desktop.player.FileSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F2: FFmpeg decodes pictures from test clips made at test time (no network); the clock, not the decoder, picks. */
class VideoStreamTest {
    /** Takes frames as a viewer would, until [count] or [ms] pass; returns their times. */
    private fun drain(v: VideoStream, count: Int, ms: Long = 10_000): List<Long> {
        val got = ArrayList<Long>()
        val until = System.currentTimeMillis() + ms
        while (got.size < count && System.currentTimeMillis() < until) {
            v.failure?.let { throw AssertionError("decoder failed", it) }
            val f = v.take(0)
            if (f == null) { if (v.ended) break; Thread.sleep(2); continue }
            got += f.timeMs
            v.recycle(f)
        }
        return got
    }

    private fun waitInfo(v: VideoStream): VideoInfo {
        val until = System.currentTimeMillis() + 10_000
        while (v.info == null && v.failure == null && System.currentTimeMillis() < until) Thread.sleep(5)
        v.failure?.let { throw AssertionError("decoder failed", it) }
        return assertNotNull(v.info).let { v.info!! }
    }

    @Test
    fun decodesAnMp4FromAFileLinkInOrder() {
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = false).use { v ->
            val info = waitInfo(v)
            assertEquals(320, info.width)
            assertEquals(240, info.height)
            assertEquals("h264", info.codec)
            assertTrue("duration ${info.durationMs}", info.durationMs in 3_900..4_100)
            val times = drain(v, 200)
            assertEquals("every frame of 4 s at 25 fps", 100, times.size)
            assertEquals(0L, times.first())
            assertTrue("in order", times.zipWithNext().all { (a, b) -> b > a })
            assertTrue(v.ended)
        }
    }

    @Test
    fun readsThroughPrismsOwnReader() {
        // googlevideo's streams come through Prism's bounded-range reader, not FFmpeg's http.
        VideoStream(VideoSource.Reader("clip") { FileSource(TestMedia.mp4) }, hardware = false).use { v ->
            assertEquals(320, waitInfo(v).width)
            assertEquals(100, drain(v, 200).size)
        }
    }

    @Test
    fun scalesDownToTheViewNeverUp() {
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = false).use { v ->
            v.setMaxSize(160, 120)
            waitInfo(v)
            Thread.sleep(50)
            v.seek(0)
            val f = waitFrame(v)
            assertEquals(160, f.width)
            assertEquals(120, f.height)
            assertEquals(160 * 120 * 4, f.pixels.size)
        }
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = false).use { v ->
            v.setMaxSize(4000, 4000)
            val f = waitFrame(v)
            assertEquals("never above the video's own size", 320, f.width)
        }
    }

    private fun waitFrame(v: VideoStream): VideoFrame {
        val until = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < until) {
            v.failure?.let { throw AssertionError("decoder failed", it) }
            v.take(0)?.let { return it }
            Thread.sleep(2)
        }
        throw AssertionError("no frame")
    }

    @Test
    fun seekLandsOnTheTimeAsked() {
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = false).use { v ->
            waitInfo(v)
            v.seek(2_500)
            val f = waitFrame(v)
            assertTrue("first frame after the seek at ${f.timeMs}", f.timeMs in 2_460..2_540)
            // Back again, before the frames decoded so far.
            v.seek(400)
            val g = waitFrame(v)
            assertTrue("back to ${g.timeMs}", g.timeMs in 360..440)
        }
    }

    @Test
    fun startsWhereAsked() {
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = false, startMs = 3_000).use { v ->
            val f = waitFrame(v)
            assertTrue("started at ${f.timeMs}", f.timeMs in 2_960..3_040)
        }
    }

    @Test
    fun aLoopCountsOnPastItsEnd() {
        VideoStream(VideoSource.Link(TestMedia.square.absolutePath), loop = true, hardware = false).use { v ->
            waitInfo(v)
            // 3 s at 20 fps is 60 frames: three passes go well past it, the times still rising.
            val times = drain(v, 150)
            assertEquals(150, times.size)
            assertTrue("rising through the loop", times.zipWithNext().all { (a, b) -> b > a })
            assertTrue("third pass ${times.last()}", times.last() in 7_400..7_600)
            assertTrue("never ends", !v.ended)
        }
    }

    @Test
    fun pausedDecodesNothing() {
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = false).use { v ->
            v.setPaused(true)
            waitInfo(v)
            Thread.sleep(200)
            assertEquals(0L, v.decoded)
            v.setPaused(false)
            assertNotNull(waitFrame(v))
        }
    }

    @Test
    fun readsHlsOverHttp() {
        TestMedia.serve(TestMedia.hlsVideo.parentFile).use { server ->
            VideoStream(VideoSource.Link(server.url("index.m3u8")), loop = true, hardware = false).use { v ->
                val info = waitInfo(v)
                assertEquals(240, info.width)
                val times = drain(v, 100)
                assertEquals("4 s of 20 fps and on round the loop", 100, times.size)
                assertTrue(times.zipWithNext().all { (a, b) -> b > a })
            }
        }
    }

    @Test
    fun aMissingFileFailsQuietly() {
        VideoStream(VideoSource.Link("C:/no/such/clip.mp4"), hardware = false).use { v ->
            val until = System.currentTimeMillis() + 5_000
            while (v.failure == null && System.currentTimeMillis() < until) Thread.sleep(5)
            assertNotNull(v.failure)
            assertNull(v.info)
        }
    }

    @Test
    fun windowsDecoderOrItsFallbackGivesTheSameFrames() {
        // With D3D11 where the computer has it, FFmpeg's own where it doesn't: the frames are the same either way.
        VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = true).use { v ->
            waitInfo(v)
            val times = drain(v, 200)
            assertEquals(100, times.size)
            println("hardware decoding: ${v.info?.hardware}")
        }
    }

    @Test
    fun windowsDecoderRefusingMidwayHandsOverToFFmpegsOwn() {
        // A crash before (B29's tests): the decode loop kept the context the fallback had freed.
        repeat(3) {
            VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = true).use { v ->
                val info = waitInfo(v)
                v.refuseHardware = true
                val times = drain(v, 200)
                assertTrue("frames after the switch: ${times.size}", times.size >= 90)
                assertEquals("in order", times.sorted(), times)
                if (info.hardware) assertTrue("the refusal was used", !v.refuseHardware)
            }
        }
    }

    @Test
    fun manyStreamsOneAfterAnotherShareFFmpegsCallbacks() {
        // JavaCPP has about ten native slots per kind of callback: a callback made per stream ran out and FFmpeg called
        // address 0. 40 streams (hardware, so the picture-format callback is used too) all decode and give their handles back.
        val before = FfmpegCallbacks.live()
        repeat(40) { n ->
            VideoStream(VideoSource.Link(TestMedia.mp4.absolutePath), hardware = true).use { v ->
                waitInfo(v)
                assertTrue("stream $n", drain(v, 5).size == 5)
            }
        }
        val until = System.currentTimeMillis() + 5_000
        while (FfmpegCallbacks.live() > before && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(before, FfmpegCallbacks.live())
    }

    @Test
    fun theFramesCarryThePicture() {
        // Black and white frames in turn: the pixels say so (BGRA, opaque). Before, the scaler refused every frame and
        // the pictures were black: nothing had looked at the pixels.
        for (hw in listOf(false, true)) VideoStream(VideoSource.Link(TestMedia.flashingClip.absolutePath), hardware = hw).use { v ->
            v.setMaxSize(64, 36)
            val means = ArrayList<Int>()
            val until = System.currentTimeMillis() + 10_000
            while (means.size < 6 && System.currentTimeMillis() < until) {
                v.failure?.let { throw AssertionError(it) }
                val f = v.take(0) ?: run { Thread.sleep(2); null } ?: continue
                var sum = 0L
                for (i in 0 until f.width * f.height) sum += f.pixels[i * 4 + 1].toInt() and 0xff
                means += (sum / (f.width * f.height)).toInt()
                v.recycle(f)
            }
            assertEquals("scaler refusals", 0, v.scaleFailures)
            assertEquals("hardware $hw: $means", listOf(true, false, true, false, true, false), means.map { it < 40 })
            assertTrue("hardware $hw: $means", means.filterIndexed { i, _ -> i % 2 == 1 }.all { it > 215 })
        }
    }
}
