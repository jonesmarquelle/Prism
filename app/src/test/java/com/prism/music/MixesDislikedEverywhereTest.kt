package com.prism.music

import com.prism.music.data.foryou.MadeForYou
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.ui.tv.TV_PLAY
import com.prism.music.ui.tv.tvPlaySongs
import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.8.9.5 I38 follow-up: Auto's and TV's mixes leave disliked songs out; a radio keeps the song asked for. */
class MixesDislikedEverywhereTest {
    private fun song(id: String) = Song(id, id, listOf(ArtistRef("Mira Vale")), durationSec = 200)
    private val list = listOf(song("a"), song("b"), song("c"))
    private val disliked = setOf("a", "b")

    @Test fun tvMixCardDropsDislikedSongs() {
        assertEquals(listOf("c"), tvPlaySongs(TV_PLAY + "mix:daily:1", list, disliked).map { it.id })
    }

    @Test fun tvOtherOwnListsStayAsTheyAre() {
        assertEquals(list, tvPlaySongs(TV_PLAY + "replay", list, disliked))
    }

    @Test fun autoFoldersUseTheSameFilterForPrismMixesAndHolidayMixes() {
        assertEquals(listOf("c"), MadeForYou.filterDisliked("daily:1", list, disliked).map { it.id })
    }

    @Test fun radioKeepsTheFirstSongWhenAskedFor() {
        assertEquals(listOf("a", "c"), MadeForYou.filterRadio(list, disliked, keepFirst = true).map { it.id })
    }

    @Test fun radioDropsEveryDislikedSongOtherwise() {
        assertEquals(listOf("c"), MadeForYou.filterRadio(list, disliked, keepFirst = false).map { it.id })
    }
}
