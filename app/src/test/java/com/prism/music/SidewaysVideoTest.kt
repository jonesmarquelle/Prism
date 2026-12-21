package com.prism.music

import com.prism.music.data.prefs.BehaviorPrefs
import com.prism.music.ui.player.SidewaysVideo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #422 (1.8.8.5): a video shouldn't go full screen by itself every time. The decision, the listener's "stay in the
 * player" kept from video to video, the switch off, and the swipe down that leaves full screen.
 */
class SidewaysVideoTest {
    @Test
    fun asBeforeASidewaysVideoFillsTheScreen() {
        assertTrue("on as it comes", BehaviorPrefs().sidewaysVideoFull)
        assertTrue(SidewaysVideo.fills(landscape = true, autoFull = true, stayInPlayer = false))
        assertFalse("upright it never fills by itself", SidewaysVideo.fills(landscape = false, autoFull = true, stayInPlayer = false))
    }

    @Test
    fun switchedOffASidewaysVideoStaysInThePlayer() {
        assertFalse(SidewaysVideo.fills(landscape = true, autoFull = false, stayInPlayer = false))
    }

    @Test
    fun leavingFullScreenIsKeptForTheNextVideo() {
        // Sideways, full screen; the listener leaves it.
        var stay = SidewaysVideo.afterLeaving(stay = false, landscape = true)
        assertTrue(stay)
        // The video goes off and the next one comes (this used to reset it): still sideways, so it's kept.
        stay = SidewaysVideo.keeps(stay, landscape = true)
        assertTrue(stay)
        assertFalse("the next video stays in the player", SidewaysVideo.fills(landscape = true, autoFull = true, stayInPlayer = stay))
    }

    @Test
    fun turningUprightForgetsIt() {
        var stay = SidewaysVideo.afterLeaving(stay = false, landscape = true)
        stay = SidewaysVideo.keeps(stay, landscape = false)
        assertFalse(stay)
        assertTrue("sideways again, it fills the screen (#245)", SidewaysVideo.fills(landscape = true, autoFull = true, stayInPlayer = stay))
        assertFalse("leaving its full-screen button upright keeps nothing", SidewaysVideo.afterLeaving(stay = false, landscape = false))
    }

    @Test
    fun aSwipeDownLeavesFullScreen() {
        assertTrue(SidewaysVideo.swipeLeaves(pulledPx = 200f, leaveAfterPx = 180f))
        assertFalse("a short pull", SidewaysVideo.swipeLeaves(pulledPx = 40f, leaveAfterPx = 180f))
        assertFalse("up", SidewaysVideo.swipeLeaves(pulledPx = -300f, leaveAfterPx = 180f))
    }
}
