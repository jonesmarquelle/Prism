package com.prism.music.playback

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Q1 (1.8.8.5): five people asked for Add to queue to work as Spotify's does (#428, #554, #568, #589, #599). Today a song
 * added while a playlist plays goes after the playlist's last song (#554). With "Next, in the order added" the first song
 * added plays next, the next one after it, and the playlist carries on after them.
 */
class QueueAddOrderTest {
    /** A queue as a list of names in queue order, [queued] the listener's; adds [names] one by one as the player would. */
    private class Q(vararg names: String, val current: Int = 0) {
        val items = names.toMutableList()
        val queued = mutableSetOf<Int>()
        fun ahead() = (current + 1 until items.size).toList()
        fun add(name: String) {
            val at = QueueEdit.nextInOrderSpot(ahead(), current) { it in queued }
            items.add(at, name)
            val shifted = queued.map { if (it >= at) it + 1 else it }.toMutableSet()
            queued.clear(); queued += shifted; queued += at
        }
        fun playNext(name: String) {
            val at = current + 1
            items.add(at, name)
            val shifted = queued.map { if (it >= at) it + 1 else it }.toMutableSet()
            queued.clear(); queued += shifted; queued += at
        }
    }

    @Test fun theFirstSongAddedPlaysNext() {
        val q = Q("Playing", "List 2", "List 3", "List 4")
        q.add("A")
        assertEquals(listOf("Playing", "A", "List 2", "List 3", "List 4"), q.items)
    }

    @Test fun threeAddsPlayInTheOrderAddedThenTheListCarriesOn() {
        val q = Q("Playing", "List 2", "List 3")
        q.add("A"); q.add("B"); q.add("C")
        assertEquals(listOf("Playing", "A", "B", "C", "List 2", "List 3"), q.items)
    }

    @Test fun playNextStillGoesFirstAndAnAddComesAfterIt() {
        val q = Q("Playing", "List 2")
        q.add("A")
        q.playNext("P")
        q.add("B")
        assertEquals(listOf("Playing", "P", "A", "B", "List 2"), q.items)
    }

    @Test fun theSameSongTwiceIsTwoPlaces() {
        val q = Q("Playing", "A", "List 3") // "A" is also on the list, not queued by the listener
        q.add("A")
        assertEquals(listOf("Playing", "A", "A", "List 3"), q.items)
        assertEquals(setOf(1), q.queued) // the listener's copy is the one just after the playing song
    }

    @Test fun aQueuedSongThatPlayedIsNoLongerInTheWay() {
        // Queue index 1 was queued and has played (the player is on 2 now): an add goes after the playing song.
        val spot = QueueEdit.nextInOrderSpot(listOf(3, 4), current = 2) { it == 1 }
        assertEquals(3, spot)
    }

    @Test fun shuffledTheAddLandsAfterTheQueuedRunInThePlayOrder() {
        // Shuffled play order: 0 (playing), 5 (queued by the listener), 2, 7, 1, 3, 4, 6.
        val order = intArrayOf(0, 5, 2, 7, 1, 3, 4, 6)
        val ahead = order.drop(1)
        val spot = QueueEdit.nextInOrderSpot(ahead, current = 0) { it == 5 }
        assertEquals(6, spot)
        // The player's shuffle order puts it straight after 5.
        val after = HistoryShuffleOrder(order) { 0 }.cloneAndInsert(spot, 1)
        val played = generateSequence(after.firstIndex) { i -> after.getNextIndex(i).takeIf { it != androidx.media3.common.C.INDEX_UNSET } }.toList()
        assertEquals(listOf(0, 5, 6, 2, 8, 1, 3, 4, 7), played)
    }

    @Test fun tappingASongFurtherOnTakesTheQueuedSongsAlong() {
        // 0 playing, 1 and 2 queued, 3 4 5 the list; the listener taps 4.
        assertEquals(listOf(1, 2), QueueEdit.carriedOnJump(current = 0, target = 4) { it == 1 || it == 2 })
    }

    @Test fun tappingASongBeforeTheQueuedOnesCarriesNothing() {
        assertEquals(emptyList<Int>(), QueueEdit.carriedOnJump(current = 3, target = 1) { it == 4 })
        assertEquals(emptyList<Int>(), QueueEdit.carriedOnJump(current = 0, target = 1) { it == 2 })
    }

    @Test fun theAddPlaysAfterTheLastQueuedSongComingNextWhereverItIsInTheQueue() {
        // Shuffled after a tap: 3 plays, the queued 1 and 2 come next though they're above it in the queue.
        assertEquals(2, QueueEdit.nextInOrderAfter(listOf(1, 2, 0, 4), current = 3) { it == 1 || it == 2 })
        assertEquals(3, QueueEdit.nextInOrderAfter(listOf(0, 4), current = 3) { it == 1 })
    }

    /** 1.8.8.5 check: a queued song kept for a new list that's on that list too played twice. */
    @Test fun aKeptSongsOwnCopyOnTheNewListIsLeftOutIfItWouldPlayLater() {
        val ids = listOf("a0", "x", "a2", "x", "a4")
        // In order from a2: the copy after it goes, the one before it (already behind) stays.
        assertEquals(listOf(0, 1, 2, 4), QueueEdit.listBesideKept(ids, start = 2, kept = setOf("x"), shuffled = false))
        // Shuffled every other song plays later: both copies go.
        assertEquals(listOf(0, 2, 4), QueueEdit.listBesideKept(ids, start = 2, kept = setOf("x"), shuffled = true))
        // The song it starts on always stays.
        assertEquals(listOf(0, 1, 2, 4), QueueEdit.listBesideKept(ids, start = 1, kept = setOf("x"), shuffled = false))
        assertEquals(ids.indices.toList(), QueueEdit.listBesideKept(ids, start = 0, kept = setOf("y"), shuffled = true))
    }
}
