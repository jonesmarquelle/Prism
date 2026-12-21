package com.prism.music

import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.FocusHolder
import com.prism.music.playback.FocusRoute
import com.prism.music.playback.LyricsOverlayPlayer
import com.prism.music.playback.PauseOnDuckFocus
import com.prism.music.playback.focusHolder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.8.9.5 (I41, #627): "Pause for navigation voice" — on a transient may-duck focus loss,
 * Prism pauses and resumes when focus returns, and preserves call / permanent-loss /
 * delayed-focus / manual-pause behavior. [FocusRoute] decides who holds focus (ExoPlayer,
 * [PauseOnDuckFocus] or nobody while casting) and hands over without both holding it at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PauseOnDuckFocusTest {

    private class FakeControls(
        override var playWhenReady: Boolean = true,
        override var playbackState: Int = Player.STATE_READY,
    ) : PauseOnDuckFocus.Controls {
        var pauses = 0
        var plays = 0
        var listener: Player.Listener? = null

        /** Like ExoPlayer: a pause or play that changes nothing reports nothing. */
        private fun set(v: Boolean, reason: Int) {
            if (playWhenReady == v) return
            playWhenReady = v
            listener?.onPlayWhenReadyChanged(v, reason)
        }

        override fun pause() {
            pauses++
            set(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        }

        override fun play() {
            plays++
            set(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        }

        fun userPause() = set(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        fun userPlay() = set(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)

        fun state(s: Int) {
            playbackState = s
            listener?.onPlaybackStateChanged(s)
        }
    }

    /** Hands each request a callback of its own, like a platform that makes a new focus client per request. */
    private class FakeFocusPort(var nextResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED) : PauseOnDuckFocus.FocusPort {
        var requests = 0
        var abandons = 0
        val callbacks = mutableListOf<(Int) -> Unit>()
        val onChange: (Int) -> Unit get() = callbacks.last()

        override fun request(onChange: (Int) -> Unit): Int {
            requests++
            callbacks += onChange
            return nextResult
        }

        override fun abandon() {
            abandons++
        }
    }

    private fun make(
        playing: Boolean = true,
        requestResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
    ): Triple<PauseOnDuckFocus, FakeControls, FakeFocusPort> {
        val controls = FakeControls(playWhenReady = playing)
        val port = FakeFocusPort(requestResult)
        val focus = PauseOnDuckFocus(port, controls)
        controls.listener = focus
        focus.sync()
        return Triple(focus, controls, port)
    }

    @Test fun defaultIsOff() {
        assertFalse(AppSettings().behavior.pauseOnDuck)
    }

    @Test fun mayDuckPausesAndResumesOnGain() {
        val (_, controls, port) = make()
        assertEquals(1, port.requests)
        assertTrue(controls.playWhenReady)

        port.onChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse("must pause on may-duck loss", controls.playWhenReady)
        assertEquals(1, controls.pauses)

        port.onChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue("must resume when focus returns", controls.playWhenReady)
        assertEquals(1, controls.plays)
    }

    @Test fun transientLossForCallPausesAndResumes() {
        val (_, controls, port) = make()
        port.onChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        assertFalse(controls.playWhenReady)

        port.onChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue(controls.playWhenReady)
    }

    @Test fun permanentLossPausesAndDoesNotResume() {
        val (_, controls, port) = make()
        val cb = port.onChange
        cb(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(controls.playWhenReady)
        assertTrue(port.abandons >= 1)

        cb(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse("permanent loss must not auto-resume", controls.playWhenReady)
    }

    @Test fun delayedFocusHoldsUntilGain() {
        val (_, controls, port) = make(requestResult = AudioManager.AUDIOFOCUS_REQUEST_DELAYED)
        assertFalse("delayed focus pauses until granted", controls.playWhenReady)

        port.onChange(AudioManager.AUDIOFOCUS_GAIN)
        assertTrue("delayed focus resumes on gain", controls.playWhenReady)
    }

    @Test fun alreadyPausedStaysPausedAfterMayDuckAndGain() {
        val (focus, controls, port) = make(playing = false)
        assertEquals("nothing to hold focus for while paused", 0, port.requests)
        focus.onFocusChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(controls.playWhenReady)

        focus.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse("must not start playing if user had paused", controls.playWhenReady)
    }

    @Test fun manualPauseCancelsPendingResume() {
        val (_, controls, port) = make()
        val cb = port.onChange
        cb(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(controls.playWhenReady)
        val abandonsBefore = port.abandons

        // The listener's pause through the session: playWhenReady is already false, so the player reports nothing.
        controls.userPause()
        focusOf(controls).listenerPaused()
        assertTrue("the listener's pause lets focus go", port.abandons > abandonsBefore)

        cb(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse("manual pause must cancel auto-resume", controls.playWhenReady)
        assertEquals(0, controls.plays)
    }

    /**
     * The listener's pause comes in through the session's player ([LyricsOverlayPlayer]): the app's controller, the
     * notification, media buttons and Android Auto all go through it. A pause while already paused still tells us.
     */
    @Test fun sessionPauseWhileAlreadyPausedCancelsTheResume() {
        val (focus, controls, port) = make()
        port.onChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(controls.playWhenReady)

        val exo = ExoPlayer.Builder(ApplicationProvider.getApplicationContext<android.app.Application>()).build()
        val session = LyricsOverlayPlayer(exo)
        var asked = 0
        session.pauseAsked = { asked++; focus.listenerPaused() }
        assertFalse(exo.playWhenReady)
        session.pause()
        assertEquals("a pause that changes nothing still reaches the hook", 1, asked)
        session.setPlayWhenReady(false)
        assertEquals(2, asked)
        session.play()
        assertEquals("play isn't a pause", 2, asked)
        session.release()

        port.onChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse("the listener's pause wins over the navigation pause's resume", controls.playWhenReady)
        assertEquals(0, controls.plays)
    }

    @Test fun listenerPauseWhilePlayingChangesNothingHere() {
        val (focus, controls, port) = make()
        focus.listenerPaused()
        assertEquals(0, port.abandons)
        controls.userPause()
        assertEquals("the ordinary pause still lets focus go", 1, port.abandons)
    }

    /**
     * Second read (I41): navigation speaks (may-duck loss, the old request stays on Android's stack), the listener
     * presses Play (a new request), and Android tells the OLD request it lost focus for good. That must not pause.
     */
    @Test fun staleRequestsLossIsIgnored() {
        val (_, controls, port) = make()
        val first = port.onChange
        first(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(controls.playWhenReady)

        controls.userPlay()
        assertEquals("asks for focus again", 2, port.requests)
        assertTrue(controls.playWhenReady)

        val abandons = port.abandons
        first(AudioManager.AUDIOFOCUS_LOSS)
        assertTrue("a stale request's loss must not pause", controls.playWhenReady)
        assertEquals("nor abandon the new request", abandons, port.abandons)

        // The live request still works.
        port.onChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertFalse(controls.playWhenReady)
    }

    @Test fun asksAgainAfterTransientLossWhenPlayPressed() {
        val (_, controls, port) = make()
        port.onChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT)
        controls.userPlay()
        assertEquals(2, port.requests)
        // The pending resume is gone: a later gain doesn't play twice.
        controls.userPause()
        port.onChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(controls.playWhenReady)
    }

    @Test fun asksAgainAfterDelayedRequestWhenPlayPressed() {
        val (_, controls, port) = make(requestResult = AudioManager.AUDIOFOCUS_REQUEST_DELAYED)
        assertFalse(controls.playWhenReady)
        port.nextResult = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        controls.userPlay()
        assertEquals(2, port.requests)
        assertTrue(controls.playWhenReady)
    }

    @Test fun endedOrIdleDropsFocusAndCancelsResume() {
        for (s in listOf(Player.STATE_ENDED, Player.STATE_IDLE)) {
            val (_, controls, port) = make()
            val cb = port.onChange
            cb(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
            controls.state(s)
            assertTrue("state $s abandons focus", port.abandons >= 1)
            cb(AudioManager.AUDIOFOCUS_GAIN)
            assertFalse("state $s: no resume after the queue ended or stopped", controls.playWhenReady)
        }
    }

    @Test fun bufferingAgainWhilePlayingAsksForFocus() {
        val (_, controls, port) = make()
        controls.state(Player.STATE_ENDED)
        assertEquals(1, port.abandons)
        controls.state(Player.STATE_BUFFERING)
        assertEquals("a new song playing asks again", 2, port.requests)
    }

    @Test fun releaseAbandonsAndIgnoresEverythingAfter() {
        val (focus, controls, port) = make()
        val cb = port.onChange
        cb(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        focus.release()
        assertEquals(1, port.abandons)
        cb(AudioManager.AUDIOFOCUS_GAIN)
        focus.onFocusChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse("no resume after release", controls.playWhenReady)
        controls.userPlay()
        focus.sync()
        assertEquals("no request after release", 1, port.requests)
        focus.release()
        assertEquals("release is once", 1, port.abandons)
    }

    @Test fun platformRequestSetsWillPauseWhenDuckedAndKeepsMusicAttributes() {
        val req = PauseOnDuckFocus.PlatformFocus.buildRequest(handler = Handler(Looper.getMainLooper())) {}
        assertTrue(req.willPauseWhenDucked())
        assertTrue(req.acceptsDelayedFocusGain())
        assertEquals(AudioManager.AUDIOFOCUS_GAIN, req.focusGain)
        assertEquals(AudioAttributes.USAGE_MEDIA, req.audioAttributes.usage)
        assertEquals(AudioAttributes.CONTENT_TYPE_MUSIC, req.audioAttributes.contentType)
    }

    // ------------------------------------------------------------ Who holds focus (FocusRoute)

    @Test fun oneDecisionForCastingAndTheSetting() {
        assertEquals(FocusHolder.PLAYER, focusHolder(local = true, pauseOnDuck = false))
        assertEquals(FocusHolder.PAUSE_ON_DUCK, focusHolder(local = true, pauseOnDuck = true))
        assertEquals(FocusHolder.NONE, focusHolder(local = false, pauseOnDuck = false))
        assertEquals(FocusHolder.NONE, focusHolder(local = false, pauseOnDuck = true))
    }

    /** Records what the route does; [afterPlayer] blocks wait until [drain] (the player's thread catching up). */
    private class FakeRoutePort : FocusRoute.Port {
        val log = mutableListOf<String>()
        val pending = mutableListOf<() -> Unit>()
        var oursOn = false
        var playerOn = false

        override fun setPlayerHandlesFocus(on: Boolean) {
            log += "player:$on"
        }

        override fun afterPlayer(block: () -> Unit) {
            log += "wait"
            pending += block
        }

        override fun startOurs() {
            log += "ours:start"
            check(!oursOn) { "started twice" }
            oursOn = true
        }

        /** Ours is holding the music paused for a voice. */
        var oursWaiting = false

        override fun stopOurs(): Boolean {
            if (oursOn) log += "ours:stop"
            val waiting = oursOn && oursWaiting
            oursOn = false
            oursWaiting = false
            return waiting
        }

        override fun resume() {
            log += "play"
        }

        fun drain() {
            val now = pending.toList()
            pending.clear()
            now.forEach { it() }
        }
    }

    // Release check P3: the setting switched off while a navigation voice has the music paused.

    @Test fun switchedOffWhileAVoiceHasTheMusicPausedItPlaysOnWithThePlayer() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = true)
        port.oursWaiting = true
        route.update(pauseOnDuck = false)
        assertEquals(listOf("ours:start", "ours:stop", "player:true", "play"), port.log)
    }

    @Test fun switchedOffWithNothingPausedDoesNotStartTheMusic() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = true)
        route.update(pauseOnDuck = false)
        assertEquals(listOf("ours:start", "ours:stop", "player:true"), port.log)
    }

    @Test fun castingStartingWhileAVoiceHasTheMusicPausedDoesNotPlayOnTheMutedPhone() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = true)
        port.oursWaiting = true
        route.update(local = false)
        assertEquals(listOf("ours:start", "ours:stop"), port.log)
    }

    @Test fun focusKnowsWhenItIsWaitingToResume() {
        val (focus, controls, port) = make()
        assertFalse(focus.waitingToResume)
        port.onChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        assertTrue(focus.waitingToResume)
        port.onChange(AudioManager.AUDIOFOCUS_GAIN)
        assertFalse(focus.waitingToResume)
        port.onChange(AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK)
        focus.listenerPaused()
        assertFalse("the listener's own pause cancels the resume", focus.waitingToResume)
        assertFalse(controls.playWhenReady)
    }

    @Test fun coldStartWithSettingOnAttachesAtOnce() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = true)
        assertEquals(FocusHolder.PAUSE_ON_DUCK, route.holder)
        assertEquals("attached synchronously, no wait", listOf("ours:start"), port.log)
        // The settings collector's first value then changes nothing.
        route.update(pauseOnDuck = true)
        assertEquals(listOf("ours:start"), port.log)
    }

    @Test fun coldStartWithSettingOffLeavesThePlayer() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = false)
        assertEquals(FocusHolder.PLAYER, route.holder)
        route.update(pauseOnDuck = false)
        assertEquals(emptyList<String>(), port.log)
    }

    @Test fun switchingOnLetsThePlayerGoFirstAndStartsOursOnlyAfterIt() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = false)
        route.update(pauseOnDuck = true)
        assertEquals(listOf("player:false", "wait"), port.log)
        assertFalse("ours waits for the player to let go", port.oursOn)
        port.drain()
        assertEquals(listOf("player:false", "wait", "ours:start"), port.log)
    }

    @Test fun switchingOffLetsOursGoBeforeThePlayerTakesFocus() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = true)
        port.log.clear()
        route.update(pauseOnDuck = false)
        assertEquals(listOf("ours:stop", "player:true"), port.log)
    }

    @Test fun quickOnOffOnStartsOursOnce() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = false)
        route.update(pauseOnDuck = true)
        route.update(pauseOnDuck = false)
        route.update(pauseOnDuck = true)
        port.drain()
        assertTrue(port.oursOn)
        assertEquals(1, port.log.count { it == "ours:start" })
        assertEquals("player:false", port.log.last { it.startsWith("player") })
    }

    @Test fun switchedOffBeforeTheWaitEndsNeverStartsOurs() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = false)
        route.update(pauseOnDuck = true)
        route.update(pauseOnDuck = false)
        port.drain()
        assertFalse(port.oursOn)
        assertEquals(listOf("player:false", "wait", "player:true"), port.log)
    }

    @Test fun castingWithSettingOnLetsOursGoAndLeavingTakesItBack() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = true)
        port.log.clear()
        route.update(local = false)
        assertEquals("nobody holds focus while casting", listOf("ours:stop"), port.log)
        assertEquals(FocusHolder.NONE, route.holder)

        // The setting changed while casting: still nobody, and the player isn't switched back on.
        route.update(pauseOnDuck = false)
        route.update(pauseOnDuck = true)
        assertEquals(listOf("ours:stop"), port.log)

        route.update(local = true)
        port.drain()
        assertEquals(listOf("ours:stop", "wait", "ours:start"), port.log)
        assertFalse("the player's own focus stays off", port.log.contains("player:true"))
    }

    @Test fun castingWithSettingOffTurnsThePlayersFocusOffAndBack() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = false)
        route.update(local = false)
        assertEquals(listOf("player:false"), port.log)
        route.update(local = true)
        assertEquals(listOf("player:false", "player:true"), port.log)
    }

    @Test fun switchingOffWhileCastingLeavesThePlayersFocusOff() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = true)
        route.update(local = false)
        port.log.clear()
        route.update(pauseOnDuck = false)
        assertEquals("Cast wants the player's focus off", emptyList<String>(), port.log)
        route.update(local = true)
        assertEquals(listOf("player:true"), port.log)
    }

    @Test fun castingStartsBeforeTheWaitEnds() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = false)
        route.update(pauseOnDuck = true)
        route.update(local = false)
        port.drain()
        assertFalse("casting won: ours must not start late", port.oursOn)
    }

    @Test fun releaseStopsOursAndCancelsAWait() {
        val port = FakeRoutePort()
        val route = FocusRoute(port, pauseOnDuck = true)
        route.release()
        assertFalse(port.oursOn)

        val port2 = FakeRoutePort()
        val route2 = FocusRoute(port2, pauseOnDuck = false)
        route2.update(pauseOnDuck = true)
        route2.release()
        port2.drain()
        assertFalse(port2.oursOn)
        route2.update(pauseOnDuck = false)
        assertFalse("nothing after release", port2.log.contains("player:true"))
    }

    // ------------------------------------------------------------ helpers

    private fun focusOf(c: FakeControls): PauseOnDuckFocus = c.listener as PauseOnDuckFocus
}
