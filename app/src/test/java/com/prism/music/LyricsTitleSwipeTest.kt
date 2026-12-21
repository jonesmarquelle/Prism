package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.PlayerGesture
import com.prism.music.ui.player.PlayFlash
import com.prism.music.ui.player.PlayFlashSign
import com.prism.music.ui.player.playFlashAfterTap
import com.prism.music.ui.player.sideSwipeGesture
import com.prism.music.ui.player.smallCoverTaps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * #551: over the lyrics, a sideways swipe on the song's title row goes to the next or previous song, with the cover's
 * own swipe code; and tapping the small cover to pause shows the pause sign at once, not the play sign first.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LyricsTitleSwipeTest {
    @get:Rule val compose = createComposeRule()

    private val ran = mutableListOf<PlayerGesture>()

    private fun row(enabled: Boolean = true, left: PlayerGesture = PlayerGesture.NEXT, right: PlayerGesture = PlayerGesture.PREVIOUS) =
        compose.setContent {
            Box(
                Modifier.size(360.dp, 64.dp).testTag("row")
                    .sideSwipeGesture(enabled, gesture = { toLeft -> if (toLeft) left else right }) { ran += it },
            )
        }

    @Test fun aSwipeLeftGoesToTheNextSong() {
        row()
        compose.onNodeWithTag("row").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertEquals(listOf(PlayerGesture.NEXT), ran)
    }

    @Test fun aSwipeRightGoesBack() {
        row()
        compose.onNodeWithTag("row").performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertEquals(listOf(PlayerGesture.PREVIOUS), ran)
    }

    @Test fun aSwipeSetToNothingDoesNothing() {
        row(left = PlayerGesture.NONE)
        compose.onNodeWithTag("row").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue(ran.isEmpty())
    }

    @Test fun offItTakesNoSwipe() {
        row(enabled = false)
        compose.onNodeWithTag("row").performTouchInput { swipeLeft() }
        compose.waitForIdle()
        assertTrue(ran.isEmpty())
    }

    @Test fun theTitleRowOverTheLyricsHasTheSwipe() {
        val source = File("src/main/java/com/prism/music/ui/player/NowPlaying.kt").readText()
        assertTrue("val titleSwipe = sideSwipe(panelOpen = !(lyricsOpen && !queueOpen && !statsOpen))" in source)
        assertTrue(".then(titleSwipe)\n                            .testTag(\"playerTitleRow\")" in source.replace("\r\n", "\n"))
    }

    /**
     * The player says it's paused a moment after the tap. The sign shown in between is the one the tap is going to,
     * the pause sign, never the play sign.
     */
    @Test fun aPauseTapShowsThePauseSignFirst() {
        var playing by mutableStateOf(true)
        var flash by mutableStateOf<PlayFlash?>(null)
        compose.setContent {
            Box(
                Modifier.size(56.dp).testTag("cover")
                    .smallCoverTaps(lyricsOpen = true, otherPanelOpen = false, tapPlays = true, isPlaying = playing,
                        onPlayPause = { flash = playFlashAfterTap(playing) }, onClose = {}),
            ) {
                flash?.let { PlayFlashSign(it, RoundedCornerShape(8.dp), Modifier.size(56.dp)) }
            }
        }
        compose.onNodeWithTag("cover").performClick()
        compose.waitForIdle()
        // Still "playing": the player hasn't caught up.
        compose.onNodeWithTag("playFlashPause", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("playFlashPlay", useUnmergedTree = true).assertDoesNotExist()
        playing = false
        compose.waitForIdle()
        compose.onNodeWithTag("playFlashPause", useUnmergedTree = true).assertExists()
    }

    @Test fun aPlayTapShowsThePlaySign() {
        assertEquals(false, playFlashAfterTap(wasPlaying = false).pausing)
        assertEquals(true, playFlashAfterTap(wasPlaying = true).pausing)
    }
}
