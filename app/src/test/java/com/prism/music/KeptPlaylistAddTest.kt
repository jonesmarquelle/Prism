package com.prism.music

import com.prism.music.data.model.Song
import com.prism.music.download.PlaylistDownloads
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * L3 (1.8.8.5, #608): a song added in Prism to a YouTube playlist kept downloaded comes down at once. It used to wait
 * for the playlist's next read (an hour at the least, or never while the playlist wasn't opened).
 */
class KeptPlaylistAddTest {
    private val kept = setOf("PLmine")

    @Test fun addedToAKeptPlaylistItsSongsAreFetchedNow() {
        val song = Song("dQw4w9WgXcQ", "Added")
        assertEquals("PLmine", PlaylistDownloads.keptFor("VLPLmine", kept))
        assertEquals("PLmine", PlaylistDownloads.keptFor("PLmine", kept))
        // What it fetches is what keeping it downloaded fetches: the new song, nothing known or failed.
        assertEquals(listOf(song), PlaylistDownloads.toFetch(listOf(song), emptySet(), emptyMap(), known = emptySet(), failed = emptySet()))
    }

    @Test fun addedToAPlaylistNotKeptNothingComesDown() {
        assertNull(PlaylistDownloads.keptFor("PLother", kept))
    }
}
