package desktop.ui.lyrics

import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.prefs.LyricsSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTimingTest {
    private val sampleLines = listOf(
        LyricLine(timeMs = 5_000L, text = "First made-up line", endMs = 9_000L),
        LyricLine(timeMs = 10_000L, text = "Second made-up line", endMs = 15_000L),
        LyricLine(timeMs = 15_000L, text = "", isGap = true),
        LyricLine(timeMs = 20_000L, text = "Third made-up line", endMs = 25_000L),
    )

    @Test
    fun activeLineIndexTracksPlaybackPosition() {
        assertEquals(-1, activeLineIndex(emptyList(), 1_000L))
        assertEquals(-1, activeLineIndex(sampleLines, 0L))
        assertEquals(-1, activeLineIndex(sampleLines, 4_999L))
        assertEquals(0, activeLineIndex(sampleLines, 5_000L))
        assertEquals(0, activeLineIndex(sampleLines, 9_999L))
        assertEquals(1, activeLineIndex(sampleLines, 10_000L))
        assertEquals(1, activeLineIndex(sampleLines, 14_500L))
        assertEquals(2, activeLineIndex(sampleLines, 16_000L))
        assertEquals(3, activeLineIndex(sampleLines, 20_000L))
        assertEquals(3, activeLineIndex(sampleLines, 99_000L))
    }

    @Test
    fun activeLineIndexReturnsMinusOneForPlainLines() {
        val plain = listOf(
            LyricLine(timeMs = -1L, text = "First made-up line"),
            LyricLine(timeMs = -1L, text = "Second made-up line"),
        )
        assertEquals(-1, activeLineIndex(plain, 12_000L))
    }

    @Test
    fun wordProgressInterpolatesAcrossWordTiming() {
        val word = LyricWord(startMs = 2_000L, endMs = 3_000L, text = "Made-up ")
        assertEquals(0f, wordProgress(word, 1_500L), 0.0001f)
        assertEquals(0f, wordProgress(word, 2_000L), 0.0001f)
        assertEquals(0.25f, wordProgress(word, 2_250L), 0.0001f)
        assertEquals(0.5f, wordProgress(word, 2_500L), 0.0001f)
        assertEquals(1f, wordProgress(word, 3_000L), 0.0001f)
        assertEquals(1f, wordProgress(word, 4_500L), 0.0001f)

        val zeroSpan = LyricWord(startMs = 2_000L, endMs = 2_000L, text = "Instant")
        assertEquals(0f, wordProgress(zeroSpan, 1_999L), 0.0001f)
        assertEquals(1f, wordProgress(zeroSpan, 2_000L), 0.0001f)
    }

    @Test
    fun lineProgressUsesEndMsOrNextLineStart() {
        assertEquals(0.5f, lineProgress(sampleLines, 0, 7_000L), 0.0001f)
        assertEquals(1f, lineProgress(sampleLines, 0, 9_500L), 0.0001f)

        val noEndLines = listOf(
            LyricLine(timeMs = 1_000L, text = "First made-up line"),
            LyricLine(timeMs = 5_000L, text = "Second made-up line"),
        )
        assertEquals(0.5f, lineProgress(noEndLines, 0, 3_000L), 0.0001f)
        assertEquals(1f, lineProgress(noEndLines, 1, 6_000L), 0.0001f)
    }

    @Test
    fun seekTargetAllowsSyncedLinesAndRejectsPlainOrGaps() {
        assertEquals(5_000L, seekTargetForLine(sampleLines[0], synced = true))
        assertNull(seekTargetForLine(sampleLines[0], synced = false))
        assertNull(seekTargetForLine(sampleLines[2], synced = true))
        assertNull(seekTargetForLine(LyricLine(-1L, "Plain made-up line"), synced = true))
    }

    @Test
    fun romanizerHandlesSupportedScriptsAndKeepsWordTimings() {
        val latinOnly = listOf(LyricLine(1_000L, "First made-up line"))
        assertFalse(DesktopRomanizer.canRomanize(latinOnly))
        assertNull(DesktopRomanizer.romanizeLine(latinOnly.first()))

        // Synthetic non-Latin phrases (not song lyrics)
        val hangulWords = listOf(
            LyricWord(1_000L, 1_500L, "안녕 "),
            LyricWord(1_500L, 2_000L, "세상"),
        )
        val hangulLine = LyricLine(1_000L, "안녕 세상", 2_000L, hangulWords)
        assertTrue(DesktopRomanizer.canRomanize(listOf(hangulLine)))
        val romanHangul = DesktopRomanizer.romanizeLine(hangulLine)
        assertNotNull(romanHangul)
        assertEquals(2, romanHangul!!.words.size)
        assertEquals(1_000L, romanHangul.words[0].startMs)
        assertEquals(1_500L, romanHangul.words[0].endMs)
        assertEquals(1_500L, romanHangul.words[1].startMs)
        assertEquals(2_000L, romanHangul.words[1].endMs)
        assertTrue(romanHangul.text.all { it.code < 128 })

        val kanaLine = LyricLine(2_000L, "こんにちは")
        assertTrue(DesktopRomanizer.canRomanize(listOf(kanaLine)))
        assertEquals("konnichiha", DesktopRomanizer.romanizeLine(kanaLine)?.text)

        val cyrillicLine = LyricLine(3_000L, "привет")
        assertTrue(DesktopRomanizer.canRomanize(listOf(cyrillicLine)))
        assertEquals("privet", DesktopRomanizer.romanizeLine(cyrillicLine)?.text)

        val greekLine = LyricLine(4_000L, "καλημέρα")
        assertTrue(DesktopRomanizer.canRomanize(listOf(greekLine)))
        assertEquals("kalimera", DesktopRomanizer.romanizeLine(greekLine)?.text)
    }

    @Test
    fun footerLabelReflectsSyncKindAndSource() {
        val word = Lyrics(
            LyricsSource.LYRICSPLUS,
            synced = true,
            lines = listOf(
                LyricLine(0L, "First made-up line", 2_000L, listOf(LyricWord(0L, 1_000L, "First "))),
            ),
        )
        assertEquals("Word-synced · LyricsPlus", lyricsFooterLabel(word))

        val synced = Lyrics(
            LyricsSource.LRCLIB,
            synced = true,
            lines = listOf(LyricLine(0L, "First made-up line")),
        )
        assertEquals("Synced · LRCLIB", lyricsFooterLabel(synced))

        val plain = Lyrics(
            LyricsSource.GENIUS,
            synced = false,
            lines = listOf(LyricLine(-1L, "First made-up line")),
        )
        assertEquals("Plain · Genius", lyricsFooterLabel(plain))
    }
}
