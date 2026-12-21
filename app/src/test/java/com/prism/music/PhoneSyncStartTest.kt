package com.prism.music

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Phone sync after a restart (review of 06ce056b, item 1): a container that starts with a computer already paired for
 * sync builds the phone's sync by itself, off the main thread, so the computer's requests are answered and edits sync;
 * one with nothing paired builds nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PhoneSyncStartTest {
    private val app = RuntimeEnvironment.getApplication()
    // Made on first use, after a test has set up what it starts with.
    private val made = lazy { AppContainer(app) }
    @org.junit.After fun close() = made.closeAfterTest()

    private fun until(ms: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(25) }
        return cond()
    }

    @Test fun aContainerStartedWithAComputerPairedBuildsSync() {
        // What a sync pairing leaves in Prism Connect's store (the pairing, its name, its sync mark), as after a restart.
        app.getSharedPreferences("connect_handoff", 0).edit()
            .putString("k:pc-1", "ab".repeat(32)).putString("n:pc-1", "Prism on DESK").putString("y:pc-1", "1").commit()
        val c by made
        assertTrue("built at start", until(10_000) { c.phoneSyncMade })
        assertTrue("answers the computer", until(5_000) { c.syncLink.handler != null })
    }

    @Test fun aContainerStartedWithNothingPairedBuildsNothing() {
        val c by made
        c.phoneSyncMade
        Thread.sleep(1_500)
        assertFalse(c.phoneSyncMade)
    }
}
