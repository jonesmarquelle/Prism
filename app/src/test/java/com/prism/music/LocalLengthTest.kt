package com.prism.music

import com.prism.music.data.local.LocalMusic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * I85 (1.8.9.5 check on the A16): an Apple Lossless M4A came in with no length from Samsung's media scanner and none
 * from MediaMetadataRetriever, so Library, Local files left it out although it played when opened. A song-format file
 * of unknown length is listed now; anything else still needs a song's length.
 */
class LocalLengthTest {
    @Test fun anAlacFileWithNoLengthAnywhereIsListed() {
        assertEquals(0L, LocalMusic.lengthToList(storedMs = 0, readMs = null, mime = "audio/mp4"))
        assertEquals(0L, LocalMusic.lengthToList(storedMs = 0, readMs = 0, mime = "audio/x-m4a"))
        assertEquals(0L, LocalMusic.lengthToList(storedMs = 0, readMs = null, mime = "audio/flac"))
    }

    @Test fun otherFilesWithNoLengthStayOut() {
        assertNull(LocalMusic.lengthToList(storedMs = 0, readMs = null, mime = "audio/mpeg"))
        assertNull(LocalMusic.lengthToList(storedMs = 0, readMs = null, mime = "audio/ogg"))
        assertNull(LocalMusic.lengthToList(storedMs = 0, readMs = null, mime = null))
    }

    @Test fun aKnownLengthDecidesAsBefore() {
        assertEquals(44_000L, LocalMusic.lengthToList(storedMs = 44_000, readMs = null, mime = "audio/mpeg"))
        assertEquals(185_000L, LocalMusic.lengthToList(storedMs = 0, readMs = 185_000, mime = "audio/mp4"))
        // Shorter than a song (a notification sound filed as music): left out, whatever the format.
        assertNull(LocalMusic.lengthToList(storedMs = 5_000, readMs = null, mime = "audio/mp4"))
        assertNull(LocalMusic.lengthToList(storedMs = 0, readMs = 5_000, mime = "audio/flac"))
    }
}
