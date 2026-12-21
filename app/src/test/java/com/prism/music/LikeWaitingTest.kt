package com.prism.music

import com.prism.music.data.LibraryRepository
import com.prism.music.data.LikeWaiting
import com.prism.music.data.WaitingLike
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L1 (1.8.8.5, #609): likes made in Prism that YouTube Music hasn't shown yet aren't lost at the next sync. Today a like
 * that never reached the account is dropped by the sync after it (the reporter's 16 liked songs never grew).
 */
class LikeWaitingTest {
    private val now = 1_000_000L

    @Test fun aWaitingLikeIsNotTakenAwayBySync() {
        val before = setOf("liked-in-prism", "old")
        val remote = setOf("old")
        val waiting = mapOf("liked-in-prism" to WaitingLike(liked = true, at = now))
        val kept = LikeWaiting.keepLiked(waiting)
        assertEquals(emptyList<String>(), LibraryRepository.likesToDrop(before, remote, kept))
    }

    @Test fun aLikeTheAccountShowsHasLanded() {
        val s = LikeWaiting.settle(mapOf("a" to WaitingLike(true, now), "b" to WaitingLike(false, now)), remote = setOf("a"))
        assertEquals("a liked song listed and an unliked one gone: both landed", emptyMap<String, WaitingLike>(), s.still)
        assertEquals(emptyList<Pair<String, Boolean>>(), s.resend)
    }

    @Test fun oneNotLandedIsSentAgainWithOneMoreTry() {
        val s = LikeWaiting.settle(mapOf("a" to WaitingLike(true, now, tries = 1), "b" to WaitingLike(false, now, tries = 1)), remote = setOf("b"))
        assertEquals(listOf("a" to true, "b" to false), s.resend)
        assertEquals(2, s.still.getValue("a").tries)
        assertEquals(2, s.still.getValue("b").tries)
        assertEquals(emptyList<String>(), s.givenUp)
    }

    @Test fun afterThreeTriesPrismSaysSoOnceAndKeepsItHere() {
        val third = LikeWaiting.settle(mapOf("a" to WaitingLike(true, now, tries = 3)), remote = emptySet())
        assertEquals("told once", listOf("a"), third.givenUp)
        assertEquals(emptyList<Pair<String, Boolean>>(), third.resend)
        assertTrue("still kept liked in Prism", third.still.getValue("a").told)
        assertEquals(setOf("a"), LikeWaiting.keepLiked(third.still))

        val after = LikeWaiting.settle(third.still, remote = emptySet())
        assertEquals("not told again", emptyList<String>(), after.givenUp)
        assertEquals("not sent again", emptyList<Pair<String, Boolean>>(), after.resend)
        assertEquals(setOf("a"), LikeWaiting.keepLiked(after.still))
    }

    @Test fun aGivenUpLikeThatLandsLaterStopsWaiting() {
        val s = LikeWaiting.settle(mapOf("a" to WaitingLike(true, now, tries = 3, told = true)), remote = setOf("a"))
        assertEquals(emptyMap<String, WaitingLike>(), s.still)
    }

    /** A given-up unlike hid the song for ever, even liked again in YouTube Music's own app: after a week the account's word goes. */
    @Test fun aGivenUpUnlikeLastsAWeek() {
        val w = mapOf("u" to WaitingLike(false, now, tries = 3, told = true))
        val day = 24 * 3_600_000L
        assertEquals(setOf("u"), LikeWaiting.settle(w, remote = setOf("u"), now = now + 6 * day).still.keys)
        assertEquals(emptyMap<String, WaitingLike>(), LikeWaiting.settle(w, remote = setOf("u"), now = now + 8 * day).still)
        // A given-up like is Prism's own (it can be unliked here): kept.
        val l = mapOf("l" to WaitingLike(true, now, tries = 3, told = true))
        assertEquals(setOf("l"), LikeWaiting.settle(l, remote = emptySet(), now = now + 30 * day).still.keys)
    }

    /** u/Sikstienajn: when a page of the account's likes failed to load, the sync unliked every song after it on the phone. */
    @Test fun aPartReadTakesNoLikeAway() {
        val before = setOf("a", "b", "c")
        assertEquals(listOf("c"), LibraryRepository.likesToDrop(before, setOf("a", "b"), emptySet()))
        assertEquals(emptyList<String>(), LibraryRepository.likesToDrop(before, setOf("a"), emptySet(), complete = false))
    }

    @Test fun aPartReadNeitherCountsATryForALikeNorCallsItLanded() {
        val w = mapOf("a" to WaitingLike(true, now, tries = 3), "u" to WaitingLike(false, now, tries = 1))
        val s = LikeWaiting.settle(w, remote = setOf("u"), now = now, complete = false)
        // The like may be further down the list: as it was, not given up, not resent.
        assertEquals(w.getValue("a"), s.still.getValue("a"))
        assertEquals(emptyList<String>(), s.givenUp)
        // The unlike is plainly still on the account (it's in what was read): sent again.
        assertEquals(listOf("u" to false), s.resend)
    }

    @Test fun aPartReadDoesNotForgetAnAbsentUnlike() {
        val w = mapOf("u" to WaitingLike(liked = false, at = now, tries = 2), "l" to WaitingLike(liked = true, at = now, tries = 1))
        val s = LikeWaiting.settle(w, remote = setOf("l"), now = now, complete = false)
        // The like is in what was read: landed.
        assertFalse("l" in s.still)
        // The unlike isn't in the partial list, so it can't be judged: kept as it was, no try counted.
        assertEquals(w.getValue("u"), s.still.getValue("u"))
        assertEquals(emptyList<Pair<String, Boolean>>(), s.resend)
        assertEquals(emptyList<String>(), s.givenUp)
    }

    @Test fun aWaitingUnlikeIsNotBroughtBack() {
        val waiting = mapOf("u" to WaitingLike(liked = false, at = now), "l" to WaitingLike(liked = true, at = now))
        assertEquals(setOf("u"), LikeWaiting.keepUnliked(waiting))
        assertEquals(setOf("l"), LikeWaiting.keepLiked(waiting))
    }
}
