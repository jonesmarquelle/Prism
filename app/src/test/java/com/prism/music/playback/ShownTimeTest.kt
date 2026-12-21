package com.prism.music.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 1.8.8.5 (plan Q0, the owner's recording of 2026-11-22): with "Blend when I skip" on, Next showed the chosen song's
 * cover and title at once, but for about 1½ s the time row still read the song before (0:22 → 0:23, −2:52), then jumped
 * to 0:01. The main player stays on the old song until the hand-over; the chosen song plays on the second player. The
 * time the player shows now comes from the song shown.
 */
class ShownTimeTest {
    private val main = 22_000L to 194_000L      // "Notion" at 0:22 of 3:14
    private val head = 1_200L to 201_000L       // "These Days" 1.2 s in, 3:21 long

    @Test fun duringASkipBlendTheTimeIsTheChosenSongs() {
        val t = shownTime("notion", BlendNow("notion", "these-days", 0.3f), main, head, 201_000L)
        assertEquals(head, t)
    }

    @Test fun beforeTheChosenSongHasLoadedItStartsAtZeroWithItsOwnLength() {
        val t = shownTime("notion", BlendNow("notion", "these-days", 0f), main, 0L to androidx.media3.common.C.TIME_UNSET, 201_000L)
        assertEquals(0L to 201_000L, t)
    }

    @Test fun withNoSecondPlayerYetTheSongsLengthStillShows() {
        assertEquals(0L to 201_000L, shownTime("notion", BlendNow("notion", "these-days", 0f), main, null, 201_000L))
    }

    @Test fun anEndOfSongBlendHasAlreadyMovedTheMainPlayer() {
        // The main player is on the next song already: its own time is the right one.
        assertEquals(main, shownTime("these-days", BlendNow("notion", "these-days", 0.5f), main, head, 201_000L))
    }

    @Test fun noBlendNoChange() {
        assertEquals(main, shownTime("notion", null, main, head, 201_000L))
    }
}
