package com.prism.music

import com.prism.music.ui.player.UpNextPillMotion
import org.junit.Assert.assertEquals
import org.junit.Test

/** I221 (#752): the Up Next button pill's old and new buttons cross-fade together and its size runs on the cover's curve. */
class UpNextPillMotionTest {
    @Test fun fadeStartsAtOnce() = assertEquals(0, UpNextPillMotion.FADE_DELAY_MS)

    @Test fun sizeRunsAsLongAsTheCoverShrink() = assertEquals(420, UpNextPillMotion.sizeMs(false))

    @Test fun fadeIsNoLongerThanTheResize() = assert(UpNextPillMotion.fadeMs(false) in 1..UpNextPillMotion.sizeMs(false))

    @Test fun reduceMotionSwapsAtOnce() {
        assertEquals(0, UpNextPillMotion.fadeMs(true))
        assertEquals(0, UpNextPillMotion.sizeMs(true))
    }
}
