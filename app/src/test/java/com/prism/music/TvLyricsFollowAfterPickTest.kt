package com.prism.music

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.tv.LocalTvFocusMemory
import com.prism.music.ui.tv.LocalTvScreen
import com.prism.music.ui.tv.TAG_LYRICS
import com.prism.music.ui.tv.TvFocusMemory
import com.prism.music.ui.tv.TvLyricsPlace
import com.prism.music.ui.tv.TvNow
import com.prism.music.ui.tv.TvTheme
import com.prism.music.ui.tv.tvCurrentLine
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * I72: TV lyrics stopped following playback after picking a line because `current` was remembered keyed only on
 * `lines` while `clock` was recreated under `key(jumps)` on seek. Keying `tvCurrentLine` on `(lines, clock)` keeps
 * updating the active line as playback advances after a seek.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi", application = android.app.Application::class)
class TvLyricsFollowAfterPickTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val now = TvNow("A song", "An artist", null, null, 0.2f, "0:08", "3:00", playing = true, hasLyrics = true)
    private val lines = (0 until 10).map { i -> LyricLine(i * 4_000L, "Line number ${i + 1}", i * 4_000L + 3_500) }

    @Test
    fun pickingALineKeepsFollowingAsPlaybackAdvances() {
        var jumps by mutableIntStateOf(0)
        var seekPos by mutableLongStateOf(8_500L)
        var clockRef: androidx.compose.runtime.MutableLongState? = null
        var observedCurrent = -1

        compose.setContent {
            TvTheme(AppSettings()) {
                val memory = remember { TvFocusMemory() }
                // Mirrors TvSongLyrics: each seek increments jumps and creates a fresh clock instance at the new position.
                val clock = key(jumps) { remember { mutableLongStateOf(seekPos) }.also { clockRef = it } }
                val current = tvCurrentLine(lines, clock)
                observedCurrent = current
                CompositionLocalProvider(LocalTvFocusMemory provides memory, LocalTvScreen provides "lyrics") {
                    TvLyricsPlace(now, lines, current, clock, loading = false, unavailable = false, source = null, accent = null) { ms ->
                        seekPos = ms
                        jumps++
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        assertEquals("starts on line 2 (8.5 s)", 2, observedCurrent)

        // Pick the next line (line 3 at 12_000 ms) with D-pad Down + OK.
        compose.onNode(hasTestTag("$TAG_LYRICS/lines")).performKeyInput { pressKey(Key.DirectionDown) }
        compose.waitForIdle()
        compose.onNode(hasTestTag("$TAG_LYRICS/lines")).performKeyInput { pressKey(Key.DirectionCenter) }
        compose.waitForIdle()
        assertEquals("seeked to line 3", 3, observedCurrent)

        // Playback continues on the new clock -> active line must keep advancing!
        compose.runOnUiThread { clockRef!!.longValue = 16_500L }
        compose.waitForIdle()
        assertEquals("advances to line 4 after seek", 4, observedCurrent)

        compose.runOnUiThread { clockRef!!.longValue = 20_500L }
        compose.waitForIdle()
        assertEquals("advances to line 5 after seek", 5, observedCurrent)
    }
}
