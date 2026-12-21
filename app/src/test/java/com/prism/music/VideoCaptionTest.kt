package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.foundation.layout.height
import androidx.compose.ui.unit.dp
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.lyrics.LyricsTranslator
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.ui.player.CAPTION_LIFT
import com.prism.music.ui.player.LyricsState
import com.prism.music.ui.player.TAG_VIDEO_CAPTION
import com.prism.music.ui.player.VideoCaption
import com.prism.music.ui.player.VideoCaptionBody
import com.prism.music.ui.player.captionBottom
import com.prism.music.ui.player.captionIndexAt
import com.prism.music.ui.player.rememberLyricsLook
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 1.8.9.5 (L1, I193): captions on music videos. With "Lyrics on music videos" on, the line being sung shows along the
 * bottom of the video and moves with the playhead, its translation under it, above the controls while they show; off, no
 * caption is drawn at all; a tap opens the lyrics.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w384dp-h800dp", application = Application::class)
class VideoCaptionTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @After fun close() { made.closeAfterTest() }

    private val song = Song("captionSong", "Caption", listOf(ArtistRef("Artist")), durationSec = 180)
    private val lines = listOf(
        LyricLine(1_000, "first line"),
        LyricLine(5_000, "second line"),
        LyricLine(9_000, "", isGap = true),
        LyricLine(12_000, "third line"),
    )

    private fun settings(on: Boolean) = AppSettings().let { it.copy(lyrics = it.lyrics.copy(onVideos = on)) }

    @Test fun theSwitchIsOffAsPrismComes() {
        assertTrue(!AppSettings().lyrics.onVideos)
    }

    @Test fun theLineBeingSungIsFoundByTheClock() {
        assertEquals(-1, captionIndexAt(lines, 500))
        assertEquals(0, captionIndexAt(lines, 1_000))
        assertEquals(1, captionIndexAt(lines, 8_999))
        assertEquals(2, captionIndexAt(lines, 9_500))
        assertEquals(3, captionIndexAt(lines, 60_000))
    }

    @Test fun theCaptionShowsTheCurrentLineAndMovesWithTheClock() {
        val clock = mutableLongStateOf(1_500L)
        compose.setContent {
            PrismTheme(settings(true), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    VideoCaptionBody(lines, null, clock, rememberLyricsLook(settings(true), null), controlsShown = false, onOpenLyrics = {})
                }
            }
        }
        compose.onNodeWithTag(TAG_VIDEO_CAPTION).assertIsDisplayed()
        compose.onNodeWithText("first line").assertIsDisplayed()
        clock.longValue = 6_000L
        compose.waitForIdle()
        compose.onNodeWithText("second line").assertIsDisplayed()
        // A break between lines: the picture is left alone.
        clock.longValue = 10_000L
        compose.waitForIdle()
        compose.onAllNodesWithTagCount(TAG_VIDEO_CAPTION).let { assertEquals(0, it) }
        clock.longValue = 13_000L
        compose.waitForIdle()
        compose.onNodeWithText("third line").assertIsDisplayed()
    }

    @Test fun aWordTimedLineIsDrawnToo() {
        val timed = listOf(LyricLine(0, "sung word", 2_000, listOf(LyricWord(0, 1_000, "sung "), LyricWord(1_000, 2_000, "word"))))
        val clock = mutableLongStateOf(500L)
        compose.setContent {
            PrismTheme(settings(true), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    VideoCaptionBody(timed, null, clock, rememberLyricsLook(settings(true), null), controlsShown = false, onOpenLyrics = {})
                }
            }
        }
        compose.onNodeWithTag(TAG_VIDEO_CAPTION).assertIsDisplayed()
    }

    @Test fun theTranslationIsUnderTheLine() {
        val clock = mutableLongStateOf(1_500L)
        val translation = LyricsTranslator.Translation("es", "en", listOf("primera linea", "segunda linea", null, null))
        compose.setContent {
            PrismTheme(settings(true), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    VideoCaptionBody(lines, translation, clock, rememberLyricsLook(settings(true), null), controlsShown = false, onOpenLyrics = {})
                }
            }
        }
        compose.onNodeWithText("first line").assertIsDisplayed()
        try { compose.onNodeWithTag("$TAG_VIDEO_CAPTION/translation", useUnmergedTree = true).assertIsDisplayed() } catch (e: AssertionError) {
            throw AssertionError(e.message + "\n" + compose.onRoot(useUnmergedTree = true).printToString(), e)
        }
        compose.onNodeWithText("primera linea", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun noTranslationRowWithoutOne() {
        val clock = mutableLongStateOf(1_500L)
        compose.setContent {
            PrismTheme(settings(true), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    VideoCaptionBody(lines, null, clock, rememberLyricsLook(settings(true), null), controlsShown = false, onOpenLyrics = {})
                }
            }
        }
        assertEquals(0, compose.onAllNodesWithTagCount("$TAG_VIDEO_CAPTION/translation"))
    }

    @Test fun theCaptionRisesWhileTheControlsShow() {
        assertTrue(captionBottom(true) - captionBottom(false) == CAPTION_LIFT)
        val clock = mutableLongStateOf(1_500L)
        val shown = androidx.compose.runtime.mutableStateOf(false)
        compose.setContent {
            PrismTheme(settings(true), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    androidx.compose.foundation.layout.Box(androidx.compose.ui.Modifier.height(400.dp)) {
                        VideoCaptionBody(lines, null, clock, rememberLyricsLook(settings(true), null), controlsShown = shown.value, onOpenLyrics = {}, modifier = androidx.compose.ui.Modifier.align(androidx.compose.ui.Alignment.BottomCenter))
                    }
                }
            }
        }
        compose.waitForIdle()
        val resting = compose.onNodeWithText("first line", useUnmergedTree = true).getBoundsInRoot().bottom
        shown.value = true
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        val raised = compose.onNodeWithText("first line", useUnmergedTree = true).getBoundsInRoot().bottom
        assertTrue("the caption rose by about ${CAPTION_LIFT}: $resting -> $raised", resting - raised >= CAPTION_LIFT - 2.dp)
    }

    @Test fun aTapOpensTheLyrics() {
        val clock = mutableLongStateOf(1_500L)
        var opened = 0
        compose.setContent {
            PrismTheme(settings(true), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    VideoCaptionBody(lines, null, clock, rememberLyricsLook(settings(true), null), controlsShown = false, onOpenLyrics = { opened++ })
                }
            }
        }
        compose.onNodeWithTag(TAG_VIDEO_CAPTION).performClick()
        assertEquals(1, opened)
    }

    @Test fun withTheSwitchOnTheSongsLyricsAreCaptioned() {
        val state = LyricsState(c.lyrics, song, c.scope).apply { lyrics = Lyrics(LyricsSource.LRCLIB, true, lines) }
        compose.setContent {
            PrismTheme(settings(true), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) { VideoCaption(state, false, false, {}) }
            }
        }
        // Paused at the start: before the first line nothing is sung yet, so no caption (the picture is left alone).
        assertEquals(0, compose.onAllNodesWithTagCount(TAG_VIDEO_CAPTION))
    }

    @Test fun withTheSwitchOffNoCaptionNodeIsMade() {
        val state = LyricsState(c.lyrics, song, c.scope).apply {
            lyrics = Lyrics(LyricsSource.LRCLIB, true, listOf(LyricLine(0, "from the start"), LyricLine(60_000, "later")))
        }
        compose.setContent {
            PrismTheme(settings(false), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) { VideoCaption(state, false, false, {}) }
            }
        }
        assertEquals(0, compose.onAllNodesWithTagCount(TAG_VIDEO_CAPTION))
        compose.onAllNodesWithText("from the start").fetchSemanticsNodes().let { assertTrue(it.isEmpty()) }
    }

    @Test fun withTheSwitchOnALineFromTheStartShows() {
        val state = LyricsState(c.lyrics, song, c.scope).apply {
            lyrics = Lyrics(LyricsSource.LRCLIB, true, listOf(LyricLine(0, "from the start"), LyricLine(60_000, "later")))
        }
        compose.setContent {
            PrismTheme(settings(true), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) { VideoCaption(state, false, false, {}) }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("from the start").assertIsDisplayed()
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTagCount(tag: String): Int =
        onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size
}
