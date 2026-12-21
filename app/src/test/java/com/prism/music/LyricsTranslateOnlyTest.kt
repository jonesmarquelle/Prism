package com.prism.music

import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.LyricsTranslator
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsMotion
import com.prism.music.ui.player.LyricsLook
import com.prism.music.ui.player.SungKind
import com.prism.music.ui.player.displayedLyricLine
import com.prism.music.ui.player.sungPlan
import com.prism.music.ui.player.timesWords
import com.prism.music.ui.player.translatedLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #552: "Show only the translation" in the player's lyrics. */
class LyricsTranslateOnlyTest {

    private val wordSyncedLine = LyricLine(
        timeMs = 10_000L,
        text = "こんにちは 世界",
        endMs = 14_000L,
        words = listOf(
            LyricWord(10_000L, 12_000L, "こんにちは "),
            LyricWord(12_000L, 14_000L, "世界"),
        ),
        alignEnd = true,
        background = listOf(LyricWord(13_000L, 14_000L, "(世界)")),
    )

    private val romanLine = LyricLine(
        timeMs = 10_000L,
        text = "konnichiwa sekai",
        endMs = 14_000L,
        words = listOf(
            LyricWord(10_000L, 12_000L, "konnichiwa "),
            LyricWord(12_000L, 14_000L, "sekai"),
        ),
        alignEnd = true,
    )

    @Test
    fun settingIsOffByDefault() {
        assertFalse(AppSettings().lyrics.translateOnly)
    }

    @Test
    fun translateOnlyReplacesOriginalAndFallsBackToWholeLine() {
        val result = displayedLyricLine(
            line = wordSyncedLine,
            romanLine = romanLine,
            romanInstead = true,
            translated = "Hello world",
            translateOnly = true,
        )
        assertTrue(result.showsTranslationOnly)
        assertEquals("Hello world", result.line.text)
        assertEquals(10_000L, result.line.timeMs)
        assertEquals(14_000L, result.line.endMs)
        assertTrue(result.line.alignEnd)
        assertFalse(result.line.isWordSynced)
        assertTrue(result.line.words.isEmpty())
        assertTrue(result.line.background.isEmpty())

        // Even with "Word by word on every line" enabled, clearing wordByWord on the translated line's look
        // ensures whole-line (PLAIN) highlighting for every motion style.
        for (motion in LyricsMotion.entries) {
            val lineLook = LyricsLook(motion = motion, wordByWord = true).copy(wordByWord = false)
            assertFalse(lineLook.timesWords)
            val plan = lineLook.sungPlan(result.line.isWordSynced, onCard = false, strip = false, axis = true, dimAlpha = 0.38f)
            assertEquals("Expected PLAIN for $motion", SungKind.PLAIN, plan.kind)
        }
    }

    @Test
    fun noTranslationKeepsOriginalLineAndWordTimings() {
        for (missing in listOf(null, "", "   ")) {
            val result = displayedLyricLine(
                line = wordSyncedLine,
                romanLine = null,
                romanInstead = false,
                translated = missing,
                translateOnly = true,
            )
            assertFalse(result.showsTranslationOnly)
            assertEquals(wordSyncedLine, result.line)
            assertTrue(result.line.isWordSynced)
        }
    }

    @Test
    fun noTranslationRespectsRomanInstead() {
        val result = displayedLyricLine(
            line = wordSyncedLine,
            romanLine = romanLine,
            romanInstead = true,
            translated = null,
            translateOnly = true,
        )
        assertFalse(result.showsTranslationOnly)
        assertEquals(romanLine, result.line)
    }

    @Test
    fun translationsOffChangesNothing() {
        // When translations are off, LyricsPanel computes translateOnly = translate && setting = false
        // and translation = null.
        val resultWithNull = displayedLyricLine(
            line = wordSyncedLine,
            romanLine = null,
            romanInstead = false,
            translated = null,
            translateOnly = false,
        )
        assertFalse(resultWithNull.showsTranslationOnly)
        assertEquals(wordSyncedLine, resultWithNull.line)

        // Even if a translation string is present, translateOnly = false keeps the original line.
        val resultWithOff = displayedLyricLine(
            line = wordSyncedLine,
            romanLine = null,
            romanInstead = false,
            translated = "Hello world",
            translateOnly = false,
        )
        assertFalse(resultWithOff.showsTranslationOnly)
        assertEquals(wordSyncedLine, resultWithOff.line)
        assertTrue(resultWithOff.line.isWordSynced)
    }

    @Test
    fun translatedLineFiltersMissingBlankSameLanguageAndIdentical() {
        val tr = LyricsTranslator.Translation(from = "ja", to = "en", translations = listOf("Hello world", null, "   ", "Oh yeah"))
        assertEquals("Hello world", translatedLine(tr, 0, "こんにちは 世界"))
        assertNull(translatedLine(tr, 1, "こんにちは"))
        assertNull(translatedLine(tr, 2, "こんにちは"))
        assertNull(translatedLine(tr, 3, "oh yeah"))
        assertNull(translatedLine(tr, 4, "out of bounds"))

        val sameLang = LyricsTranslator.Translation(from = "en", to = "en", translations = listOf("Hello world"))
        assertNull(translatedLine(sameLang, 0, "Hi world"))
        assertNull(translatedLine(null, 0, "こんにちは"))
    }
}
