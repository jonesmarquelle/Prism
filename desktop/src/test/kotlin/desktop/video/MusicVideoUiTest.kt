package desktop.video

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.components.LocalHiddenByPlayer
import desktop.player.FileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.CopyOnWriteArrayList

/** B28: the Song/Video switch, the video on the player's clock, and its full-window view, from a made-up clip (no network). */
@OptIn(ExperimentalTestApi::class)
class MusicVideoUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val videos by lazy {
        MusicVideos(null, { null }, OkHttpClient(), OkHttpClient(), tmp.root, scope, { AppSettings() }).also { v ->
            v.opener = { id -> VideoSource.Reader("video $id") { FileSource(TestMedia.mp4) } }
        }
    }
    private val clip = Song("vid1", "Made-up video", isVideo = true)

    @After fun end() = scope.cancel()

    private fun waitFor(what: () -> Boolean) {
        val end = System.currentTimeMillis() + 15_000
        while (!what() && System.currentTimeMillis() < end) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(5) }
    }

    @Test
    fun theSwitchTurnsTheVideoOnAndOff() {
        videos.follow(clip)
        rule.setContent { VideoSwitch(videos, clip, Color.White) }
        rule.onNodeWithTag(MusicVideoTags.SWITCH_VIDEO).performClick()
        rule.waitForIdle()
        assertTrue(videos.mode.value)
        rule.onNodeWithTag(MusicVideoTags.SWITCH_SONG).performClick()
        rule.waitForIdle()
        assertFalse(videos.mode.value)
    }

    @Test
    fun noSwitchForAStation() {
        rule.setContent { VideoSwitch(videos, Song("l", "Radio", isLive = true), Color.White) }
        assertTrue(rule.onAllNodesWithTag(MusicVideoTags.SWITCH).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun thePictureFollowsThePlayersClockPlusTheLag() {
        val shown = CopyOnWriteArrayList<Long>()
        rule.mainClock.autoAdvance = false
        // The song is at 1.0 s and paused; the video runs 2.0 s ahead of it: the frame near 3.0 s shows.
        val found = MusicVideos.Found("s", "v", lagMs = 2_000, measured = true)
        rule.setContent {
            MusicVideoPicture(videos, found, { 1_000L }, playing = false, Modifier.size(320.dp, 180.dp), onFrame = { shown += it.timeMs })
        }
        waitFor { shown.isNotEmpty() }
        assertTrue("frames $shown", shown.isNotEmpty())
        assertTrue("shown ${shown.last()}", shown.last() in 2_900..3_000)
    }

    @Test
    fun aHiddenWindowDecodesNothingNew() {
        val shown = CopyOnWriteArrayList<Long>()
        rule.mainClock.autoAdvance = false
        val found = MusicVideos.Found("s", "v", lagMs = 0, measured = true)
        rule.setContent {
            CompositionLocalProvider(LocalHiddenByPlayer provides { true }) {
                MusicVideoPicture(videos, found, { 0L }, playing = true, Modifier.size(320.dp, 180.dp), onFrame = { shown += it.timeMs })
            }
        }
        repeat(60) { rule.mainClock.advanceTimeByFrame(); Thread.sleep(5) }
        assertTrue("while hidden the picture holds: $shown", shown.size <= 1)
    }

    @Test
    fun theButtonsFillTheWindowAndEscGoesBack() {
        videos.follow(clip)
        videos.setMode(true)
        val found = MusicVideos.Found("vid1", "vid1", 0, measured = true)
        rule.setContent {
            Box(Modifier.size(640.dp, 360.dp)) {
                MusicVideoPicture(videos, found, { 0L }, playing = false, Modifier.size(320.dp, 180.dp), buttons = playerVideoButtons(videos))
            }
        }
        rule.onNodeWithTag(MusicVideoTags.PICTURE).performMouseInput { moveTo(center) }
        rule.waitForIdle()
        rule.onNodeWithTag(MusicVideoTags.TO_FULL).performClick()
        rule.waitForIdle()
        assertEquals(MusicVideos.Where.FULL_WINDOW, videos.where.value)

        rule.setContent { FullWindowVideo(videos, found, { 0L }, playing = false, lyrics = null, reduceMotion = false) }
        rule.waitForIdle()
        rule.onNodeWithTag(MusicVideoTags.FULL_WINDOW).performKeyInput { pressKey(Key.Escape) }
        rule.waitForIdle()
        assertEquals(MusicVideos.Where.PLAYER, videos.where.value)
        assertTrue("the video stays on", videos.mode.value)
    }

    @Test
    fun noVideoSaysSo() {
        rule.setContent { NoMusicVideo(Color.White) }
        assertEquals(1, rule.onAllNodesWithTag(MusicVideoTags.NONE).fetchSemanticsNodes().size)
    }
}
