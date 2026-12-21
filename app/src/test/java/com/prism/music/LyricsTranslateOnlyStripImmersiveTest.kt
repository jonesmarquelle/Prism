package com.prism.music

import android.app.Application
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.LyricsTranslator
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsMotion
import com.prism.music.ui.player.CurrentLyricStripSynced
import com.prism.music.ui.player.ImmersiveLineAtATimeBody
import com.prism.music.ui.player.ImmersiveLyricsOverAllBody
import com.prism.music.ui.player.LyricsLook
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.8.9.6 I300 (#816): "Show only the translation" applies to the one-line lyric strip under the title
 * and to Immersive mode (both line-at-a-time and full-screen list).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w384dp-h800dp", application = Application::class)
class LyricsTranslateOnlyStripImmersiveTest {
    @get:Rule val compose = createComposeRule()

    private val song = Song("i300Song", "Song", listOf(ArtistRef("Artist")), durationSec = 180)
    private val lines = listOf(
        LyricLine(
            timeMs = 1_000L,
            text = "こんにちは 世界",
            endMs = 4_000L,
            words = listOf(
                LyricWord(1_000L, 2_500L, "こんにちは "),
                LyricWord(2_500L, 4_000L, "世界"),
            ),
        ),
        LyricLine(
            timeMs = 5_000L,
            text = "さようなら",
            endMs = 8_000L,
        ),
        LyricLine(
            timeMs = 9_000L,
            text = "また明日",
            endMs = 12_000L,
        ),
    )
    private val roman = listOf(
        LyricLine(1_000L, "konnichiwa sekai", 4_000L),
        LyricLine(5_000L, "sayounara", 8_000L),
        LyricLine(9_000L, "mata ashita", 12_000L),
    )
    private val translation = LyricsTranslator.Translation(
        from = "ja",
        to = "en",
        translations = listOf("Hello world", null, "See you tomorrow"),
    )

    private fun settings(translate: Boolean, translateOnly: Boolean) = AppSettings().let {
        it.copy(lyrics = it.lyrics.copy(translate = translate, translateOnly = translateOnly))
    }

    @Test fun stripShowsTranslationWhenTranslateOnlyIsOnAndFallsBackToOriginal() {
        val clock = mutableLongStateOf(2_000L)
        val appSettings = settings(translate = true, translateOnly = true)
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides appSettings) {
                PrismTheme(appSettings, artworkColor = null) {
                    CurrentLyricStripSynced(
                        rawLines = lines,
                        roman = roman,
                        romanInstead = false,
                        translation = translation,
                        clock = clock,
                        look = LyricsLook(motion = LyricsMotion.GROW, wordByWord = true),
                        centered = false,
                        rows = 1,
                        baseStyle = MaterialTheme.typography.titleMedium,
                        onClick = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Hello world").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("こんにちは 世界").fetchSemanticsNodes().size)

        // Line 1 has no translation: falls back to the original.
        clock.longValue = 6_000L
        compose.waitForIdle()
        compose.onNodeWithText("さようなら").assertIsDisplayed()
    }

    @Test fun stripShowsOriginalWhenTranslateOnlyIsOff() {
        val clock = mutableLongStateOf(2_000L)
        val appSettings = settings(translate = true, translateOnly = false)
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides appSettings) {
                PrismTheme(appSettings, artworkColor = null) {
                    CurrentLyricStripSynced(
                        rawLines = lines,
                        roman = null,
                        romanInstead = false,
                        translation = translation,
                        clock = clock,
                        look = LyricsLook(),
                        centered = false,
                        rows = 1,
                        baseStyle = MaterialTheme.typography.titleMedium,
                        onClick = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Hello world").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("こんにちは 世界").fetchSemanticsNodes().size)
    }

    @Test fun stripShowsOriginalWhenTranslationsAreOff() {
        val clock = mutableLongStateOf(2_000L)
        val appSettings = settings(translate = false, translateOnly = true)
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides appSettings) {
                PrismTheme(appSettings, artworkColor = null) {
                    CurrentLyricStripSynced(
                        rawLines = lines,
                        roman = null,
                        romanInstead = false,
                        translation = translation,
                        clock = clock,
                        look = LyricsLook(),
                        centered = false,
                        rows = 1,
                        baseStyle = MaterialTheme.typography.titleMedium,
                        onClick = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(0, compose.onAllNodesWithText("Hello world").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("こんにちは 世界").fetchSemanticsNodes().size)
    }

    @Test fun immersiveLineAtATimeShowsOnlyTranslationWhenOnAndFallsBackToOriginal() {
        val clock = mutableLongStateOf(2_000L)
        val appSettings = settings(translate = true, translateOnly = true)
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides appSettings) {
                PrismTheme(appSettings, artworkColor = null) {
                    ImmersiveLineAtATimeBody(
                        song = song,
                        rawLines = lines,
                        roman = roman,
                        romanInstead = false,
                        translation = translation,
                        clock = clock,
                        look = LyricsLook(motion = LyricsMotion.GROW, wordByWord = true),
                        axis = null,
                        align = Alignment.Center,
                    )
                }
            }
        }
        compose.waitForIdle()
        // Translation shown once as the main line; original and romanization hidden; next line (no translation) shows original.
        assertEquals(1, compose.onAllNodesWithText("Hello world").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("こんにちは 世界").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("konnichiwa sekai").fetchSemanticsNodes().size)
        compose.onNodeWithText("さようなら").assertIsDisplayed()

        // Move to line 1 (no translation): shows original (keeping wordByWord), and next line (line 2, translated) shows its translation.
        clock.longValue = 6_000L
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("さようなら").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("See you tomorrow").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("また明日").fetchSemanticsNodes().size)
    }

    @Test fun immersiveLineAtATimeShowsOriginalAndTranslationWhenTranslateOnlyIsOff() {
        val clock = mutableLongStateOf(2_000L)
        val appSettings = settings(translate = true, translateOnly = false)
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides appSettings) {
                PrismTheme(appSettings, artworkColor = null) {
                    ImmersiveLineAtATimeBody(
                        song = song,
                        rawLines = lines,
                        roman = null,
                        romanInstead = false,
                        translation = translation,
                        clock = clock,
                        look = LyricsLook(),
                        axis = null,
                        align = Alignment.Center,
                    )
                }
            }
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("こんにちは 世界").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Hello world").assertIsDisplayed()
    }

    @Test fun immersiveLyricsOverAllShowsOnlyTranslationWhenOnAndFallsBackToOriginal() {
        val clock = mutableLongStateOf(2_000L)
        val appSettings = settings(translate = true, translateOnly = true)
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides appSettings) {
                PrismTheme(appSettings, artworkColor = null) {
                    ImmersiveLyricsOverAllBody(
                        rawLines = lines,
                        roman = roman,
                        romanInstead = false,
                        translation = translation,
                        clock = clock,
                        look = LyricsLook(motion = LyricsMotion.GROW, wordByWord = true),
                        axis = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertEquals(1, compose.onAllNodesWithText("Hello world").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("こんにちは 世界").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("konnichiwa sekai").fetchSemanticsNodes().size)
        compose.onNodeWithText("さようなら").assertIsDisplayed()
        compose.onNodeWithText("See you tomorrow").assertIsDisplayed()
        assertEquals(0, compose.onAllNodesWithText("また明日").fetchSemanticsNodes().size)
    }

    @Test fun immersiveLyricsOverAllShowsOriginalAndTranslationWhenTranslateOnlyIsOff() {
        val clock = mutableLongStateOf(2_000L)
        val appSettings = settings(translate = true, translateOnly = false)
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides appSettings) {
                PrismTheme(appSettings, artworkColor = null) {
                    ImmersiveLyricsOverAllBody(
                        rawLines = lines,
                        roman = null,
                        romanInstead = false,
                        translation = translation,
                        clock = clock,
                        look = LyricsLook(),
                        axis = null,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("こんにちは 世界").fetchSemanticsNodes().isNotEmpty())
        compose.onNodeWithText("Hello world").assertIsDisplayed()
    }
}
