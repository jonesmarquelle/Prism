package com.prism.music

import com.prism.music.ui.screens.comparableBefore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.8.8.5 check (Rewind on the A16): November's recap read "24669% more than the month before" against ~1.5 minutes. */
class StoryCompareTest {
    private val min = 60_000L

    @Test fun aNearlyEmptyMonthBeforeIsNotComparedWith() {
        assertNull(comparableBefore(totalMs = 370 * min, previousMs = 90_000))
    }

    @Test fun aRealMonthBeforeIs() {
        assertEquals(300 * min, comparableBefore(totalMs = 370 * min, previousMs = 300 * min))
        assertEquals(37 * min, comparableBefore(totalMs = 370 * min, previousMs = 37 * min))
    }

    @Test fun aMinuteOrLessNeverIs() {
        assertNull(comparableBefore(totalMs = 2 * min, previousMs = min))
    }
}
