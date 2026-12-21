package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.lyrics.LyricsSyncSession
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.ui.player.LyricsState
import com.prism.music.ui.player.LyricsSyncDialog
import com.prism.music.ui.player.hasUnsavedTaps
import com.prism.music.ui.player.syncTapAllowed
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 1.8.9 review of "Sync it yourself": the screen syncs the song it opened on. When that song ends and the next one
 * plays, the taps so far stay (the screen used to start over on the new song's lyrics) and the tap button waits, since
 * the playhead is the other song's; when the song plays again, tapping goes on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w384dp-h800dp", application = Application::class)
class LyricsSyncSongChangeTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @After fun close() { made.closeAfterTest() }

    private val first = Song("syncSongA", "First", listOf(ArtistRef("Artist")), durationSec = 180)
    private val second = Song("syncSongB", "Second", listOf(ArtistRef("Artist")), durationSec = 200)

    @Suppress("UNCHECKED_CAST")
    private fun playing(song: Song?) {
        val f = c.player.javaClass.getDeclaredField("_current").apply { isAccessible = true }
        (f.get(c.player) as MutableStateFlow<Song?>).value = song
    }

    private fun stateFor(song: Song, vararg lines: String) = LyricsState(c.lyrics, song, c.scope).apply {
        lyrics = Lyrics(LyricsSource.LRCLIB, false, lines.map { LyricLine(-1, it) })
    }

    @Test fun tapsWaitWhileAnotherSongPlaysAndTheSessionIsKept() {
        playing(first)
        val shown = mutableStateOf(first to stateFor(first, "one", "two", "three"))
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    val (song, state) = shown.value
                    LyricsSyncDialog(song, state) {}
                }
            }
        }
        compose.onNodeWithTag("syncTapButton").assertIsEnabled().performClick()
        compose.onNodeWithTag("syncUndoButton").assertIsEnabled()

        // The song ends: the next one plays, and the player hands the screen the new song and its lyrics.
        playing(second)
        shown.value = second to stateFor(second, "other", "words")
        compose.waitForIdle()
        compose.onNodeWithTag("syncTapButton").assertIsNotEnabled()
        // The tap made on the first song is still there to undo (it used to start over on the new song).
        compose.onNodeWithTag("syncUndoButton").assertIsEnabled()

        // The first song plays again: tapping goes on.
        playing(first)
        compose.waitForIdle()
        compose.onNodeWithTag("syncTapButton").assertIsEnabled()
    }

    @Test fun onlyTheSyncedSongsPlayheadCounts() {
        assertTrue(syncTapAllowed("a", "a"))
        assertFalse(syncTapAllowed("b", "a"))
        assertFalse(syncTapAllowed(null, "a"))
    }

    @Test fun partialSaveDoesNotOfferShareToLrclibAndFullSaveDoes() {
        playing(first)
        var dismissed = false
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    LyricsSyncDialog(first, stateFor(first, "one", "two")) { dismissed = true }
                }
            }
        }
        // Tap only 1 of 2 lines, go to Review, see untimed notice, and Save.
        compose.onNodeWithTag("syncTapButton").performClick()
        compose.onNodeWithText("Review").performClick()
        compose.onNodeWithTag("syncUntimedNotice").assertIsDisplayed()
        compose.onNodeWithTag("syncSaveButton").performClick()
        compose.waitUntil(5_000L) {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            dismissed
        }
        compose.onNodeWithTag("lrclibShareScreen").assertDoesNotExist()
    }

    @Test fun hasUnsavedTapsDecisionLogic() {
        val fresh = LyricsSyncSession.fromPlainText("one\ntwo")
        assertFalse(hasUnsavedTaps(fresh, hasUnsavedChanges = false))
        assertFalse(hasUnsavedTaps(fresh, hasUnsavedChanges = true))

        val tapped = fresh.tap(1_000L)
        assertTrue(hasUnsavedTaps(tapped, hasUnsavedChanges = true))
        assertFalse(hasUnsavedTaps(tapped, hasUnsavedChanges = false))

        val undone = tapped.undo()
        assertFalse(hasUnsavedTaps(undone, hasUnsavedChanges = true))
    }

    @Test fun fullSaveOffersShareToLrclib() {
        playing(first)
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    LyricsSyncDialog(first, stateFor(first, "one", "two")) {}
                }
            }
        }
        compose.onNodeWithTag("syncTapButton").performClick()
        compose.onNodeWithTag("syncTapButton").performClick()
        compose.onNodeWithTag("syncSaveButton").performClick()
        compose.waitUntil(5_000L) {
            runCatching { compose.onNodeWithTag("lrclibShareScreen").assertIsDisplayed(); true }.getOrDefault(false)
        }
    }

    @Test fun closingWithUnsavedTapsAsksForConfirmation() {
        playing(first)
        var dismissed = false
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    LyricsSyncDialog(first, stateFor(first, "one", "two", "three")) { dismissed = true }
                }
            }
        }
        // Tap one line so there are unsaved timings, then press X.
        compose.onNodeWithTag("syncTapButton").performClick()
        compose.onNodeWithContentDescription("Close").performClick()
        compose.waitForIdle()
        assertFalse("Closing with unsaved taps must ask before dismissing", dismissed)
        compose.onNodeWithText("Discard your timings?").assertIsDisplayed()

        // Keeping timings dismisses the dialog and keeps the sheet open.
        compose.onNodeWithText("Keep timing").performClick()
        compose.waitForIdle()
        assertFalse(dismissed)

        // Pressing X again and confirming Discard closes the sheet.
        compose.onNodeWithContentDescription("Close").performClick()
        compose.onNodeWithText("Discard").performClick()
        compose.waitForIdle()
        assertTrue(dismissed)
    }
}
