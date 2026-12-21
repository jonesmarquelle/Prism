package com.prism.music.ui.player

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

/**
 * C13a (1.8.9.6): on the A16, Get Lucky's 360 px animated cover set straight over Dance The Night's 1080 px one drew no
 * frame at all (the player kept the old video decoder and only reconfigured it; the stall line said "buffering, loaded
 * 10000 ms, set over another clip" for 30 s and more). [loadClip] stops the player first when another clip is loaded,
 * so the new clip gets a decoder of its own, as a fresh player does.
 */
class CanvasLoadClipTest {

    /** A player that only says what it holds and writes down what it is asked to do. */
    private class Recorder(var item: MediaItem?, var state: Int) {
        val calls = ArrayList<String>()
        val player: Player = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, args ->
            when (method.name) {
                "getCurrentMediaItem" -> item
                "getPlaybackState" -> state
                "stop" -> { calls += "stop"; state = Player.STATE_IDLE; null }
                "setMediaItem" -> { calls += "setMediaItem"; item = args!![0] as MediaItem; null }
                "prepare" -> { calls += "prepare"; state = Player.STATE_BUFFERING; null }
                "hashCode" -> System.identityHashCode(this)
                "equals" -> false
                "toString" -> "Recorder"
                else -> error("unexpected call ${method.name}")
            }
        } as Player
    }

    private val barbie = MediaItem.fromUri("https://mvod.itunes.apple.com/x/P584322342_default.m3u8")
    private val getLucky = MediaItem.fromUri("https://mvod.itunes.apple.com/x/P629560320_default.m3u8")

    @Test fun overAPlayingClipTheOldDecoderGoesFirst() {
        // Before C13a: setMediaItem, prepare (the decoder kept) and Get Lucky's cover never showed.
        val r = Recorder(barbie, Player.STATE_READY)
        assertTrue(loadClip(r.player, getLucky))
        assertEquals(listOf("stop", "setMediaItem", "prepare"), r.calls)
        assertEquals(getLucky, r.item)
    }

    @Test fun overAClipStillLoadingToo() {
        val r = Recorder(barbie, Player.STATE_BUFFERING)
        assertTrue(loadClip(r.player, getLucky))
        assertEquals("stop", r.calls.first())
    }

    @Test fun aFreshPlayerIsNotStopped() {
        val r = Recorder(null, Player.STATE_IDLE)
        assertFalse(loadClip(r.player, getLucky))
        assertEquals(listOf("setMediaItem", "prepare"), r.calls)
    }

    @Test fun aPlayerTakenBackAndAlreadyStoppedIsNotStoppedAgain() {
        // [CanvasPlayers.take] stops a kept player that held another clip: idle, its item still set.
        val r = Recorder(barbie, Player.STATE_IDLE)
        assertFalse(loadClip(r.player, getLucky))
        assertEquals(listOf("setMediaItem", "prepare"), r.calls)
    }
}
