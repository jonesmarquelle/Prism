package com.prism.music

import com.prism.music.ui.player.shownSongKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * 1.8.8.5 check (#7): with Blend on, after Next the new title showed the old song's time and bar for about 250 ms. The
 * player now reads its place again the moment the song it shows changes: when a skip-blend picks the next song, not
 * when the blend's progress moves or when the main player catches up with the chosen song.
 */
class BlendSkipPlaceTest {
    @Test fun aSkipBlendChangesTheShownSongAtOnce() {
        assertNotEquals(shownSongKey("old", null), shownSongKey("old", "new"))
        assertEquals("new", shownSongKey("old", "new"))
    }

    @Test fun theHandOverKeepsTheSameSong() {
        // The main player moves on to the chosen song and the blend ends: same song shown, no extra re-read.
        assertEquals(shownSongKey("old", "new"), shownSongKey("new", null))
    }

    @Test fun noBlendShowsThePlayingSong() {
        assertEquals("a", shownSongKey("a", null))
        assertEquals(null, shownSongKey(null, null))
    }
}
