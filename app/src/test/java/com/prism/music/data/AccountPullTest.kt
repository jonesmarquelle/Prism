package com.prism.music.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The account read again by itself: back to the front at most every 5 minutes, the start counting as a read. */
class AccountPullTest {
    private var t = 1_000_000L
    private val pull = AccountPull(now = { t })

    @Test
    fun theStartCountsAsARead() {
        assertFalse(pull.onReturn())
        t += 4 * 60_000 + 59_000
        assertFalse(pull.onReturn())
    }

    @Test
    fun returnReadsAtMostEveryFiveMinutes() {
        t += 5 * 60_000
        assertTrue("away five minutes, back to the front", pull.onReturn())
        pull.pulled()
        t += 60_000
        assertFalse("a minute later: no read", pull.onReturn())
        t += 4 * 60_000
        assertTrue("five minutes on", pull.onReturn())
    }

    @Test
    fun anyReadResetsTheGap() {
        t += 4 * 60_000
        pull.pulled() // pull-to-refresh, say
        t += 2 * 60_000
        assertFalse(pull.onReturn())
    }
}
