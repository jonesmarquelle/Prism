package com.prism.music.ui.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * #422 (1.8.8.5): whether a music video fills the screen by itself while the phone or tablet is sideways.
 *
 * Before, leaving that full screen (its exit or Back) kept the video in the player only until the video went off, so on
 * a tablet held sideways every new video went full screen again. Now the listener's "stay in the player" is kept for as
 * long as Prism runs, video after video and with the player closed and opened again, until the phone is turned upright
 * (turning it sideways again is how a phone asks for full screen, #245). "Videos go full screen when sideways" off
 * (Settings, Player, Modes) never fills the screen by itself; the full-screen button still does.
 */
object SidewaysVideo {
    /** The listener left a sideways video's full screen: it stays in the player. Kept for the app's run. */
    var stayInPlayer by mutableStateOf(false)

    /** Whether the sideways screen shows the video full screen by itself. */
    fun fills(landscape: Boolean, autoFull: Boolean, stayInPlayer: Boolean): Boolean = landscape && autoFull && !stayInPlayer

    /** [stay] after the phone's turn or a new video: only turning it upright forgets it. */
    fun keeps(stay: Boolean, landscape: Boolean): Boolean = stay && landscape

    /** Leaving full screen while sideways keeps the video in the player from then on; upright there's nothing to keep. */
    fun afterLeaving(stay: Boolean, landscape: Boolean): Boolean = stay || landscape

    /** How far down (dp) a swipe on the full-screen video goes before it leaves full screen. */
    const val SWIPE_DOWN_DP = 72

    /** A swipe of [pulledPx] (down is positive) leaves full screen once it's past [leaveAfterPx]; up does nothing. */
    fun swipeLeaves(pulledPx: Float, leaveAfterPx: Float): Boolean = pulledPx >= leaveAfterPx
}
