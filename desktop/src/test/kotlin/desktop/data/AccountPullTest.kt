package desktop.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The account read again by itself: on focus at most every 5 minutes, and every 15 minutes while open. */
class AccountPullTest {
    private var t = 1_000_000L
    private val pull = AccountPull(now = { t })

    @Test
    fun focusReadsAtMostEveryFiveMinutes() {
        assertFalse("the start read the account already", pull.onFocus())
        t += 5 * 60_000
        assertTrue("away five minutes, back to the front", pull.onFocus())
        pull.pulled()
        t += 60_000
        assertFalse("a minute later, alt-tab back: no read", pull.onFocus())
        t += 4 * 60_000
        assertTrue("five minutes on", pull.onFocus())
    }

    @Test
    fun theTimerReadsEveryFifteenMinutesUnlessARecentReadDid() {
        pull.pulled()
        t += pull.everyMs
        assertTrue(pull.onTimer())
        pull.pulled()
        t += 10 * 60_000
        pull.pulled() // a focus read
        t += 5 * 60_000
        assertFalse("five minutes after a focus read, the timer waits", pull.onTimer())
    }
}
