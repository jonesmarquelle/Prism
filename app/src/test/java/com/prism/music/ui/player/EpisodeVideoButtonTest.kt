package com.prism.music.ui.player

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performClick
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** I307 (1.8.9.6): a YouTube podcast episode's capsule has the Video button, by the songs' rules; sound stays the default. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h800dp-xxhdpi")
class EpisodeVideoButtonTest {
    @get:Rule val compose = createComposeRule()

    private fun show(videoShown: Boolean, videoMode: Boolean = false, onVideo: (Boolean) -> Unit = {}) = compose.setContent {
        PrismTheme(AppSettings(), artworkColor = null) {
            EpisodeCapsule(false, 1f, videoShown, videoMode, false, onSpeed = {}, onToggleQueue = {}, onVideoMode = onVideo)
        }
    }

    @Test fun anEpisodeWithAVideoShowsTheVideoButton() {
        show(videoShown = true)
        compose.onAllNodesWithContentDescription(tr(R.string.music_video_3)).assertCountEquals(1)
    }

    @Test fun anEpisodeWithoutOneHasNoButton() {
        show(videoShown = false)
        compose.onAllNodesWithContentDescription(tr(R.string.music_video_3)).assertCountEquals(0)
        compose.onAllNodesWithContentDescription(tr(R.string.back_to_the_song)).assertCountEquals(0)
    }

    @Test fun showingTheVideoTheButtonGoesBackToSound() {
        val asked = mutableListOf<Boolean>()
        show(videoShown = true, videoMode = true) { asked += it }
        compose.onAllNodesWithContentDescription(tr(R.string.back_to_the_song)).onFirst().performClick()
        assertEquals(listOf(false), asked)
    }

    @Test fun aTapAsksForTheVideo() {
        val asked = mutableListOf<Boolean>()
        show(videoShown = true) { asked += it }
        compose.onAllNodesWithContentDescription(tr(R.string.music_video_3)).onFirst().performClick()
        assertEquals(listOf(true), asked)
    }

    @Test fun theButtonFollowsTheSongVideoSwitchAndTheEpisodesVideo() {
        assertTrue("a YouTube episode, the switch on", episodeVideoShown(switchOn = true, videoAvailable = true, videoMode = false))
        assertFalse("Settings → Song / Video switch off", episodeVideoShown(switchOn = false, videoAvailable = true, videoMode = false))
        assertFalse("an RSS episode or no video (videoAvailable false)", episodeVideoShown(switchOn = true, videoAvailable = false, videoMode = false))
        assertTrue("showing the video: the way back stays", episodeVideoShown(switchOn = true, videoAvailable = false, videoMode = true))
        assertFalse("switch off wins even then", episodeVideoShown(switchOn = false, videoAvailable = false, videoMode = true))
    }
}
