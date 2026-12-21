package com.prism.music.ui.player

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.9.0 Karaoke, found on the A16 (14 Dec): over the lyrics the deck went after 5 s, the score panel with it, and the
 * microphone stopped, so a song could only be scored for its first few seconds. While the score runs the deck stays.
 */
class LyricsDeckKaraokeTest {
    @Test
    fun theDeckStillGoesByItselfOverTheLyrics() {
        assertTrue(lyricsDeckHides(lyricsOpen = true, controlsOpen = true, volumeDragging = false, singControls = false, controlsStay = false, karaokeScoring = false))
    }

    @Test
    fun whileTheScoreRunsTheDeckStays() {
        assertFalse(lyricsDeckHides(lyricsOpen = true, controlsOpen = true, volumeDragging = false, singControls = false, controlsStay = false, karaokeScoring = true))
    }

    @Test
    fun theOtherReasonsToStayStillHold() {
        assertFalse(lyricsDeckHides(true, true, volumeDragging = true, singControls = false, controlsStay = false, karaokeScoring = false))
        assertFalse(lyricsDeckHides(true, true, volumeDragging = false, singControls = true, controlsStay = false, karaokeScoring = false))
        assertFalse(lyricsDeckHides(true, true, volumeDragging = false, singControls = false, controlsStay = true, karaokeScoring = false))
        assertFalse(lyricsDeckHides(lyricsOpen = false, controlsOpen = true, volumeDragging = false, singControls = false, controlsStay = false, karaokeScoring = false))
    }
}
