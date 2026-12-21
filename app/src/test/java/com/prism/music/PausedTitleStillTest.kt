package com.prism.music

import com.prism.music.ui.player.playerTitleScrolls
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.8.8.5 check, C25: the A16's paused player drew 58 frames a second, the scrolling artist line among them. A long
 * title and artist scroll only while the song plays; paused, they stand still (and end in "…").
 */
class PausedTitleStillTest {
    @Test fun scrollsWhilePlaying() {
        assertTrue(playerTitleScrolls(open = true, covered = false, setting = true, playing = true))
    }

    @Test fun pausedStandsStill() {
        assertFalse(playerTitleScrolls(open = true, covered = false, setting = true, playing = false))
    }

    @Test fun theSettingAndThePlayerStillDecide() {
        assertFalse(playerTitleScrolls(open = true, covered = false, setting = false, playing = true))
        assertFalse(playerTitleScrolls(open = false, covered = false, setting = true, playing = true))
        assertFalse(playerTitleScrolls(open = true, covered = true, setting = true, playing = true))
    }
}
