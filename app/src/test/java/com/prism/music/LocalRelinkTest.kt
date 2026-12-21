package com.prism.music

import android.net.Uri
import com.prism.music.data.local.LocalMusic
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * I6 (1.8.8.5, Reddit): "local files do not play in the Replay section". A file's id is Android's number for it, and
 * that number can change (its media list rebuilt, the file moved); Replay remembers the number the song had when it
 * played. Started from a list, such a song is found again by its title and artist and plays from where it is now.
 */
@RunWith(RobolectricTestRunner::class)
class LocalRelinkTest {
    private fun file(id: Long, title: String, artist: String, sec: Int) = LocalMusic.Track(
        Song("local:$id", title, listOf(ArtistRef(artist)), durationSec = sec), Uri.parse("content://media/external/audio/media/$id"),
        albumId = 0, trackNumber = 0, year = 0, addedAt = 0, mime = "audio/mpeg", size = 1,
    )

    private val onPhone = listOf(file(901, "Night Drive", "The Locals", 241), file(902, "Other Song", "The Locals", 180))

    @Test fun aFileUnderItsOldNumberIsFoundAgain() {
        val played = Song("local:17", "Night Drive", listOf(ArtistRef("The Locals")), durationSec = 240)
        assertEquals("local:901", LocalMusic.relink(played, onPhone)?.id)
    }

    @Test fun aDifferentArtistOrLengthIsntTheSameFile() {
        assertNull(LocalMusic.relink(Song("local:17", "Night Drive", listOf(ArtistRef("Someone Else")), durationSec = 241), onPhone))
        assertNull(LocalMusic.relink(Song("local:17", "Night Drive", listOf(ArtistRef("The Locals")), durationSec = 300), onPhone))
    }

    @Test fun ofTwoCopiesTheClosestInLength() {
        val two = onPhone + file(903, "Night Drive", "The Locals", 239)
        assertEquals("local:903", LocalMusic.relink(Song("local:17", "Night Drive", listOf(ArtistRef("The Locals")), durationSec = 238), two)?.id)
    }
}
