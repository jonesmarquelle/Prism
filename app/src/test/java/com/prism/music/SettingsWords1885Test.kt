package com.prism.music

import com.prism.music.data.prefs.LyricsSource
import com.prism.music.ui.screens.settings.VideoControls
import com.prism.music.ui.screens.settings.carButtonsValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 1.8.8.5's settings words (`.claude/words-1.8.8.5.md`, owner 2026-11-23: "Yes to all"): the wordings that are code,
 * not only a string's text.
 */
@RunWith(RobolectricTestRunner::class)
class SettingsWords1885Test {
    @Test fun carButtonsFitOnOneLine() {
        assertEquals("Like · Start radio", carButtonsValue(listOf("Like", "Start radio")))
        assertEquals("Like, Start radio and 1 more", carButtonsValue(listOf("Like", "Start radio", "Not for me")))
        assertEquals("Like, Start radio and 2 more", carButtonsValue(listOf("Like", "Start radio", "Not for me", "Shuffle")))
    }

    @Test fun theNewNames() {
        assertEquals("Always shown", VideoControls.ALWAYS.label)
        assertEquals("YouTube Music (LyricFind)", LyricsSource.YTMUSIC.label)
        // "Prism Music" stays for Autoplay and the end of the queue.
        assertEquals("Prism Music", tr(R.string.prism_music))
        assertEquals("Same loudness", tr(R.string.normalized))
        assertEquals("Make a Prism account", tr(R.string.make_a_prism_account))
        assertEquals("Your light", tr(R.string.the_light))
        assertTrue(tr(R.string.crossfade_choice_info).startsWith("Off: songs play one after another, except the transitions you made yourself."))
    }
}
