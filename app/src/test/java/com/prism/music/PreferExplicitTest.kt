package com.prism.music

import com.prism.music.data.SongVersions
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ExplicitContent
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I294 (1.8.9.6, #810 "Ric Flair Drip"): with "Prefer the explicit version" on, a clean song that is played gives way to
 * the explicit copy of the same recording. The decision is [SongVersions.preferringExplicit], which the player asks
 * (with one search) when a clean song is tapped; search ranking is not touched.
 */
class PreferExplicitTest {
    private fun song(id: String, title: String, explicit: Boolean, album: String? = "Drip Season", sec: Int = 200, artist: String = "The Band") =
        Song(id, title, listOf(ArtistRef(artist)), album?.let { AlbumRef(it) }, sec, explicit = explicit)

    private val clean = song("clean", "Ric Flair Drip", explicit = false)
    private val dirty = song("dirty", "Ric Flair Drip", explicit = true)

    /** What a search for the song returns: the clean copy first (as the ranking puts it), the explicit one second. */
    private val results = listOf(clean, dirty, song("cover", "Ric Flair Drip (Cover)", explicit = true, artist = "Some Guy"))

    private fun swap(
        on: Boolean = true, mode: ExplicitContent = ExplicitContent.SHOW, online: Boolean = true, onPhone: Boolean = false,
        tapped: Song = clean, found: List<Song>? = results, asked: IntArray = IntArray(1),
    ): Song = runBlocking {
        SongVersions.preferringExplicit(tapped, on, mode, online, onPhone) { asked[0]++; found }
    }

    @Test fun offByDefault() {
        assertFalse(AppSettings().behavior.preferExplicit)
    }

    @Test fun theExplicitCopyPlaysWhenTheCleanOneIsFirstAndTheExplicitOneSecond() {
        assertEquals(dirty, swap())
    }

    @Test fun nothingChangesWithTheSwitchOff() {
        val asked = IntArray(1)
        assertEquals(clean, swap(on = false, asked = asked))
        assertEquals("YouTube isn't asked", 0, asked[0])
    }

    @Test fun neverWithSkipOrHide() {
        for (mode in listOf(ExplicitContent.SKIP, ExplicitContent.HIDE)) {
            val asked = IntArray(1)
            assertEquals(mode.name, clean, swap(mode = mode, asked = asked))
            assertEquals("$mode: YouTube isn't asked", 0, asked[0])
        }
    }

    @Test fun neverOffline() {
        val asked = IntArray(1)
        assertEquals(clean, swap(online = false, asked = asked))
        assertEquals(0, asked[0])
    }

    @Test fun aSongOnThePhonePlaysAsItIs() {
        val asked = IntArray(1)
        assertEquals(clean, swap(onPhone = true, asked = asked))
        assertEquals(0, asked[0])
    }

    @Test fun anExplicitSongOrAVideoIsLeftAlone() {
        val asked = IntArray(1)
        assertEquals(dirty, swap(tapped = dirty, asked = asked))
        val video = clean.copy(id = "vid", isVideo = true)
        assertEquals(video, swap(tapped = video, asked = asked))
        assertEquals(0, asked[0])
    }

    @Test fun onlyTheSameRecordingCounts() {
        // Another album, another length, another artist or a video: not the same recording.
        assertNull(SongVersions.explicitSibling(clean, listOf(dirty.copy(album = AlbumRef("Other album")))))
        assertNull(SongVersions.explicitSibling(clean, listOf(dirty.copy(durationSec = 260))))
        assertNull(SongVersions.explicitSibling(clean, listOf(dirty.copy(isVideo = true))))
        assertEquals("dirty", SongVersions.explicitSibling(clean, listOf(dirty.copy(durationSec = 201)))?.id)
        // No copy found, or the search didn't answer: the clean song plays.
        assertEquals(clean, swap(found = listOf(clean)))
        assertEquals(clean, swap(found = null))
    }

    @Test fun theRulesInOnePlace() {
        assertTrue(SongVersions.looksForExplicit(clean, true, ExplicitContent.SHOW, online = true, onPhone = false))
        assertFalse(SongVersions.looksForExplicit(clean, true, ExplicitContent.HIDE, online = true, onPhone = false))
        assertFalse(SongVersions.looksForExplicit(clean, true, ExplicitContent.SHOW, online = false, onPhone = false))
    }
}
