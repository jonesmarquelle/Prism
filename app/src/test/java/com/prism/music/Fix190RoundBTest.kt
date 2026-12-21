package com.prism.music

import com.prism.music.ui.screens.feedMayApply
import com.prism.music.ui.screens.libraryRestoreReady
import com.prism.music.ui.screens.libraryRestoreShouldJump
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.9.0 check round B: the decisions behind U1 (Library scroll restore) and U4 (feed players after release). */
class Fix190RoundBTest {
    @Test fun restoreWaitsUntilTheSavedItemExists() {
        // The old rule was "any item at all": a header alone (1 item) counted, and a jump to item 120 clamped.
        assertFalse(libraryRestoreReady(savedIndex = 120, totalItems = 1, timedOut = false))
        assertFalse(libraryRestoreReady(120, 120, false))
        assertTrue(libraryRestoreReady(120, 121, false))
    }

    @Test fun anEmptyTopNeedsOnlyOneItem() {
        assertTrue(libraryRestoreReady(0, 1, false))
        assertFalse(libraryRestoreReady(0, 0, false))
    }

    @Test fun aShorterListStopsWaitingAfterTheTimeoutButNeverOnAnEmptyOne() {
        assertTrue(libraryRestoreReady(120, 30, timedOut = true))
        assertFalse(libraryRestoreReady(120, 0, timedOut = true))
    }

    @Test fun noJumpOnceTheListenerScrolled() {
        assertTrue(libraryRestoreShouldJump(0, 0, scrolling = false))
        assertFalse(libraryRestoreShouldJump(0, 0, scrolling = true))
        assertFalse(libraryRestoreShouldJump(3, 0, scrolling = false))
        assertFalse(libraryRestoreShouldJump(0, 40, scrolling = false))
    }

    @Test fun aReleasedFeedMakesNoPlayers() {
        assertTrue(feedMayApply(released = false))
        assertFalse(feedMayApply(released = true))
    }
}
