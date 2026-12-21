package desktop.video

import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** B28: the Song/Video switch and where the video shows follow the song playing, with no network (no lookups). */
class MusicVideosTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var settings = AppSettings()
    private val videos by lazy { MusicVideos(null, { null }, OkHttpClient(), OkHttpClient(), tmp.root, scope, { settings }) }

    @After fun end() = scope.cancel()

    private fun until(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!what() && System.currentTimeMillis() < end) Thread.sleep(10)
    }

    private val clip = Song("vid1", "Made-up video", isVideo = true)
    private val clip2 = Song("vid2", "Another made-up video", isVideo = true)

    @Test
    fun aVideoIsItsOwnVideoWithNoLag() {
        videos.follow(clip)
        assertNull("off: nothing looked up", videos.video.value)
        videos.setMode(true)
        until { videos.video.value != null }
        assertEquals(MusicVideos.Found("vid1", "vid1", 0L, measured = true), videos.video.value)
    }

    @Test
    fun theSwitchStaysOnForTheNextSongOnlyWhenAsked() {
        settings = settings.copy(videoContinues = true)
        videos.follow(clip)
        videos.setMode(true)
        videos.follow(clip2)
        assertTrue(videos.mode.value)
        until { videos.video.value?.songId == "vid2" }
        assertEquals("vid2", videos.video.value?.videoId)

        settings = settings.copy(videoContinues = false)
        videos.follow(clip)
        assertFalse("back to the song for the next one", videos.mode.value)
    }

    @Test
    fun stationsFilesAndEpisodesTurnItOffAndHaveNoSwitch() {
        videos.follow(clip)
        videos.show(MusicVideos.Where.SMALL_WINDOW)
        assertTrue(videos.mode.value)
        assertEquals(MusicVideos.Where.SMALL_WINDOW, videos.where.value)
        for (s in listOf(Song("l", "Radio", isLive = true), Song(Song.LOCAL_PREFIX + "f", "File"), Song("e", "Ep", isEpisode = true))) {
            assertFalse(videos.mayHaveVideo(s))
        }
        videos.follow(Song("l", "Radio", isLive = true))
        assertFalse(videos.mode.value)
        assertEquals("off puts the picture back in the player", MusicVideos.Where.PLAYER, videos.where.value)
        assertTrue(videos.mayHaveVideo(clip))
    }

    @Test
    fun aSongWithNoVideoSaysSo() {
        // No lookup service (as when signed out or offline): the song has no video, and the player says so.
        val song = Song("s1", "Made-up song")
        videos.follow(song)
        videos.setMode(true)
        until { videos.missing.value != null }
        assertEquals("s1", videos.missing.value)
        assertNull(videos.video.value)
        assertFalse("no switch for it any more", videos.mayHaveVideo(song))
    }
}
