package com.prism.music.playback

import com.prism.music.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 1.8.9.5 C5 (I124 #681, I177 #718, I238): offline, play, shuffle and skip go only to songs that play without a network.
 * A kept playlist of 10 with 4 downloaded: a queue built while online, then offline.
 */
class OfflineQueueTest {
    private val list = (0 until 10).map { Song(id = "s$it", title = "Song $it") }
    private val downloaded = setOf("s1", "s4", "s5", "s8")
    private val here = { s: Song -> s.id in downloaded }

    @Test fun shuffleOfTheKeptPlaylistQueuesOnlyTheDownloaded() {
        val (queue, at) = OfflineQueue.playable(list, startIndex = 0, available = here)!!
        assertEquals(listOf("s1", "s4", "s5", "s8"), queue.map { it.id })
        assertEquals(0, at) // starts on the first that is here
    }

    @Test fun theTappedSongStaysTheStart() {
        val (queue, at) = OfflineQueue.playable(list, startIndex = 5, available = here)!!
        assertEquals("s5", queue[at].id)
    }

    @Test fun aTappedSongThatIsNotHereGivesWayToTheNextOneThatIs() {
        val (queue, at) = OfflineQueue.playable(list, startIndex = 6, available = here)!!
        assertEquals("s8", queue[at].id)
        val (q2, at2) = OfflineQueue.playable(list, startIndex = 9, available = here)!!
        assertEquals("s8", q2[at2].id) // none after it: the last one before
    }

    @Test fun nothingDownloadedGivesNothing() {
        assertNull(OfflineQueue.playable(list, 0) { false })
    }

    @Test fun nextAndPreviousNeverLandOnASongThatIsNotHere() {
        // The queue as it was built online (all 10), play order 0..9, playing s1 when the network goes.
        val next = { i: Int -> if (i + 1 < list.size) i + 1 else -1 }
        val previous = { i: Int -> i - 1 }
        val ok = { i: Int -> list[i].id in downloaded }
        assertEquals(4, OfflineQueue.passOver(1, next, ok)) // Next from s1: s2, s3 passed over
        assertEquals(5, OfflineQueue.passOver(4, next, ok))
        assertEquals(8, OfflineQueue.passOver(5, next, ok))
        assertNull(OfflineQueue.passOver(8, next, ok)) // none after the last one here
        assertEquals(5, OfflineQueue.passOver(8, previous, ok)) // Previous from s8: s7, s6 passed over
        assertEquals(1, OfflineQueue.passOver(4, previous, ok))
        assertNull(OfflineQueue.passOver(1, previous, ok))
    }
}
