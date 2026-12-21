package com.prism.music

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.tv.TAG_AMBIENT
import com.prism.music.ui.tv.TvAmbientScreen
import com.prism.music.ui.tv.TvNow
import com.prism.music.ui.tv.TvTheme
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #636 (1.8.9): the TV's resting (ambient) screen has a "Black" choice, off by default; when enabled it renders a pure
 * black screen with no title, artist, lyrics or clock.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp", application = android.app.Application::class)
class TvAmbientBlackTest {
    @get:Rule val compose = createComposeRule()

    @Test fun blackRestingScreenIsOffByDefault() {
        assertFalse(AppSettings().tv.ambientBlack)
    }

    @Test fun blackModeShowsOnlyBlackScreenWithoutSongOrClock() {
        val now = TvNow("Midnight City", "M83", null, null, 0.3f, "1:10", "4:03", true)
        compose.setContent {
            TvTheme(AppSettings()) {
                TvAmbientScreen(now, line = "Waiting in a car", clock = "10:15 PM", black = true)
            }
        }
        compose.onNodeWithTag(TAG_AMBIENT).assertExists()
        compose.onNodeWithText("Midnight City").assertDoesNotExist()
        compose.onNodeWithText("M83").assertDoesNotExist()
        compose.onNodeWithText("Waiting in a car").assertDoesNotExist()
        compose.onNodeWithText("10:15 PM").assertDoesNotExist()
    }

    @Test fun defaultModeShowsSongLyricsAndClock() {
        val now = TvNow("Midnight City", "M83", null, null, 0.3f, "1:10", "4:03", true)
        compose.setContent {
            TvTheme(AppSettings()) {
                TvAmbientScreen(now, line = "Waiting in a car", clock = "10:15 PM", black = false)
            }
        }
        compose.onNodeWithTag(TAG_AMBIENT).assertExists()
        compose.onNodeWithText("Midnight City").assertExists()
        compose.onNodeWithText("M83").assertExists()
        compose.onNodeWithText("Waiting in a car").assertExists()
        compose.onNodeWithText("10:15 PM").assertExists()
    }
}
