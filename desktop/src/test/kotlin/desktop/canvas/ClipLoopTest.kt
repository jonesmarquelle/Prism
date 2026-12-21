package desktop.canvas

import com.prism.music.data.canvas.Bars
import com.prism.music.data.canvas.ClipRefine
import com.prism.music.data.canvas.SceneCrop
import com.prism.music.data.canvas.VideoClip
import com.prism.music.data.db.CanvasClipEntity
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import desktop.data.DesktopDatabase
import desktop.video.TestMedia
import desktop.video.VideoFit
import desktop.video.VideoSource
import desktop.video.VideoStream
import desktop.video.videoRects
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** B30: loops cut from music videos on the desktop, on made-up clips (no network). */
class ClipLoopTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun loopOf(start: Long, end: Long, fileStart: Long = 0, bars: Bars = Bars.NONE) =
        VideoClip(videoId = "v", startMs = start, endMs = end, height = 180, fileStartMs = fileStart, bars = bars)

    @Test
    fun aCalmLoopIsReadAndJudgedOnItsRealFrames() = runBlocking {
        val r = ClipReader.refine(TestMedia.calmClip, loopOf(2_000, 10_000))
        assertNotNull(ClipReader.last, r)
        assertFalse("calm: ${ClipReader.last}", r!!.flashing)
        assertTrue("ends inside the file: ${r.endMs}", r.endMs in 2_001..10_000)
        assertNull("no faces on a computer: the finder's crop stays", r.cropX)
        println("calm clip: ${ClipReader.last}")
    }

    @Test
    fun aFlashingLoopIsCaught() = runBlocking {
        val r = ClipReader.refine(TestMedia.flashingClip, loopOf(1_000, 9_000))
        assertNotNull(ClipReader.last, r)
        assertTrue("flashing: ${ClipReader.last}", r!!.flashing)
    }

    @Test
    fun theLoopsTimesComeBackOnTheVideosClock() = runBlocking {
        // The kept file starts 30 s into the video: what the reader says is in the video's time again.
        val r = ClipReader.refine(TestMedia.calmClip, loopOf(32_000, 40_000, fileStart = 30_000))!!
        assertTrue("end ${r.endMs}", r.endMs in 32_001..40_000)
        assertTrue(r.cutsMs.all { it >= 30_000 })
    }

    @Test
    fun aMissingFileGivesNothing() = runBlocking {
        assertNull(ClipReader.refine(java.io.File(tmp.root, "gone.mp4"), loopOf(0, 8_000)))
    }

    @Test
    fun theGridIsTheFramesBrightness() {
        val w = 64; val h = 36
        val white = ByteArray(w * h * 4) { if (it % 4 == 3) -1 else -1 }
        assertTrue(ClipReader.grid(white, w, h).all { (it.toInt() and 0xff) == 255 })
        val black = ByteArray(w * h * 4) { if (it % 4 == 3) -1 else 0 }
        assertTrue(ClipReader.grid(black, w, h).all { it.toInt() == 0 })
        assertEquals(ClipRefine.GRID_W * ClipRefine.GRID_H, ClipReader.grid(black, w, h).size)
    }

    @Test
    fun onlyTheLoopsPartPlaysRoundAndRoundCountingOn() {
        VideoStream(VideoSource.Link(TestMedia.calmClip.absolutePath), loop = true, hardware = false, part = 3_000L..4_000L).use { v ->
            val times = ArrayList<Long>()
            val until = System.currentTimeMillis() + 10_000
            while (times.size < 60 && System.currentTimeMillis() < until) {
                v.failure?.let { throw AssertionError(it) }
                val f = v.take(0) ?: run { Thread.sleep(2); null } ?: continue
                times += f.timeMs; v.recycle(f)
            }
            assertEquals(60, times.size)
            assertEquals("from the part's start", 0L, times.first())
            assertEquals("in order, counting on", times.sorted(), times)
            // 25 frames a second: the part is 25 frames, then it goes round (the 26th is a second on).
            assertTrue("one pass: ${times.take(26)}", times[24] in 940..1_000 && times[25] in 1_000..1_040)
        }
    }

    @Test
    fun aClipsAddressAndPartAreThePhones() {
        val loop = loopOf(32_500, 40_500, fileStart = 30_000)
        assertEquals("C:/x/clip.mp4", clipFile("file://C:/x/clip.mp4#32500-40500"))
        assertEquals(2_500L..10_500L, clipPart(loop))
    }

    @Test
    fun blackBarsAreLeftOutOfTheCrop() {
        // A 21:9 film in a 16:9 frame: 0.125 bars top and bottom; a square view takes the middle of the picture inside.
        val (src, _) = videoRects(1920, 1080, 400f, 400f, VideoFit.CROP, bars = floatArrayOf(0f, 0.125f, 0f, 0.125f))
        assertEquals(135f, src.top, 0.01f)
        assertEquals(810f, src.height, 0.01f)
        assertEquals(810f, src.width, 0.01f)
        assertEquals((1920 - 810) / 2f, src.left, 0.01f)
        // The crop sits where the scene says (cropX 0: the left edge of the picture).
        val (left, _) = videoRects(1920, 1080, 400f, 400f, VideoFit.CROP, focusX = 0f, bars = floatArrayOf(0f, 0.125f, 0f, 0.125f))
        assertEquals(0f, left.left, 0.01f)
    }

    @Test
    fun eachSceneKeepsItsOwnCrop() {
        val loop = loopOf(10_000, 18_000).copy(cropX = 0.5f, crops = listOf(SceneCrop(12_000, 0.2f), SceneCrop(15_000, -1f)))
        assertEquals(0.5f, loop.cropAt(11_000), 0f)
        assertEquals(0.2f, loop.cropAt(13_000), 0f)
        assertEquals("below 0: the loop's own", 0.5f, loop.cropAt(16_000), 0f)
    }

    @Test
    fun theRowsLiveInTheDatabaseAndTheSwitchesAreThePhones() {
        DesktopDatabase.open(java.io.File(tmp.root, "prism.db")).use { db ->
            val dao = DesktopClips.dao(db)
            runBlocking {
                assertNull(dao.get("a"))
                val row = CanvasClipEntity(
                    songId = "a", videoId = "v", why = "", videoType = null, height = 720, itag = 136, startMs = 1_000, endMs = 9_000,
                    cropX = 0.5f, barLeft = 0f, barTop = 0f, barRight = 0f, barBottom = 0f, windows = "", refined = false, picked = false,
                    rejectedVideos = "", prefer = null, checkedAt = 1, crops = "",
                )
                dao.put(row)
                assertEquals(row, dao.get("a"))
                assertEquals(1, dao.count())
                dao.clearGuesses()
                assertNull("a guess goes", dao.get("a"))
            }
            var s = AppSettings()
            val clips = DesktopClips(okhttp3.OkHttpClient(), okhttp3.OkHttpClient(), com.prism.music.data.innertube.InnerTube(okhttp3.OkHttpClient(), { s }),
                com.prism.music.data.innertube.YouTubeMusic(com.prism.music.data.innertube.InnerTube(okhttp3.OkHttpClient(), { s })), db, tmp.root, { s })
            runBlocking {
                // Loops off (as Prism comes): nothing asked.
                s = s.copy(behavior = s.behavior.copy(canvas = s.behavior.canvas.copy(useVideos = false)))
                assertNull(clips.loop(Song("a", "Made-up"), hasCover = false, spotifys = false, hidden = false))
                s = s.copy(behavior = s.behavior.copy(canvas = s.behavior.canvas.copy(useVideos = true)))
                assertNull("switched off for the song", clips.loop(Song("a", "Made-up"), hasCover = false, spotifys = false, hidden = true))
                assertNull("a live station", clips.loop(Song("l", "Radio", isLive = true), hasCover = false, spotifys = false, hidden = false))
            }
        }
    }

    @Test
    fun theMenusLoopSwitchIsThePhones() {
        assertTrue(loopSwitchShown(canvasOn = true, useVideos = true, hasVideo = true, switchedOff = false))
        assertTrue(loopSwitchShown(canvasOn = true, useVideos = true, hasVideo = false, switchedOff = true))
        assertFalse(loopSwitchShown(canvasOn = true, useVideos = false, hasVideo = true, switchedOff = false))
        assertFalse(loopSwitchShown(canvasOn = true, useVideos = true, hasVideo = false, switchedOff = false))
    }
}
