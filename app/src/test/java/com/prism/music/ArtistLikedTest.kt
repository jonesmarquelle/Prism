package com.prism.music

import com.prism.music.data.ArtistLiked
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.ui.screens.settings.ArtistShow
import com.prism.music.ui.screens.settings.artistShowToMerged
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** I23 (1.8.8.5, u/dreddykrueger): "Your liked songs" on an artist's page. */
class ArtistLikedTest {
    private val id = "UCtaylor"
    private fun song(sid: String, vararg artists: ArtistRef) = Song(sid, "Song $sid", artists.toList())

    @Test fun byTheirPageOrTheirWholeName() {
        val liked = listOf(
            song("a", ArtistRef("Taylor Swift", id)),
            song("b", ArtistRef("Bon Iver"), ArtistRef("taylor swift")), // named without a link, another case
            song("c", ArtistRef("Taylor Swift Covers", "UCcovers")),
            song("d", ArtistRef("Someone else", "UCother")),
            song("e", ArtistRef("T. Swift", id)), // the same page under another name
        )
        assertEquals(listOf("a", "b", "e"), ArtistLiked.of(liked, id, "Taylor Swift").map { it.id })
    }

    @Test fun inLikedSongsOrderAndNoneWithoutAny() {
        val liked = listOf(song("new", ArtistRef("X", "UCx")), song("old", ArtistRef("X", "UCx")))
        assertEquals(listOf("new", "old"), ArtistLiked.of(liked, "UCx", "X").map { it.id })
        assertTrue(ArtistLiked.of(liked, "UCy", "Y").isEmpty())
        // A blank name matches no song that names nobody.
        assertTrue(ArtistLiked.of(listOf(song("n", ArtistRef(""))), "UCy", "").isEmpty())
    }

    @Test fun aChipOfShowOnArtistPagesOffAsPrismComes() {
        val d = com.prism.music.data.prefs.AppSettings()
        assertEquals(false, d.behavior.artistLiked)
        assertTrue(ArtistShow.LIKED in artistShowToMerged(false, false, false, liked = true))
        assertTrue(ArtistShow.LIKED !in artistShowToMerged(true, true, true))
    }
}
