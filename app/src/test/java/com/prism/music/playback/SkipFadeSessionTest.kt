package com.prism.music.playback

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.FlagSet
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.Size
import androidx.media3.exoplayer.ExoPlayer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy
import java.time.Duration

/**
 * I92 (found on the A16): during a skip-blend the main player is still on the song left, so the notification and lock
 * screen showed it for about 6 s after Next. What the media session reads ([LyricsOverlayPlayer.follow]) is the chosen
 * song from the press, with its own place and length, and whatever really plays once the run is over.
 */
@RunWith(RobolectricTestRunner::class)
class SkipFadeSessionTest {
    private fun item(id: String) = MediaItem.Builder().setMediaId(id).setUri("https://example.invalid/$id")
        .setMediaMetadata(MediaMetadata.Builder().setTitle("Title $id").setDurationMs(if (id == "b") 123_000L else 200_000L).build()).build()

    private fun now() = SystemClock.elapsedRealtime()

    private class Queue(private val items: List<MediaItem>) : Timeline() {
        override fun getWindowCount() = items.size
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
            window.set(items[windowIndex].mediaId, items[windowIndex], null, 0, 0, 0, true, false, null, 0, C.TIME_UNSET, windowIndex, windowIndex, 0)
        override fun getPeriodCount() = items.size
        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
            period.set(items[periodIndex].mediaId, items[periodIndex].mediaId, periodIndex, C.TIME_UNSET, 0)
        override fun getIndexOfPeriod(uid: Any) = items.indexOfFirst { it.mediaId == uid }
        override fun getUidOfPeriod(periodIndex: Int): Any = items[periodIndex].mediaId
    }

    /** A player that plays on with the clock once ready, and tells its listeners when it moves or is ready again. */
    private inner class Fake(private val loadMs: Long = 0, private val restartMs: Long = 0) {
        var items = listOf<MediaItem>()
        var index = 0
        private var base = 0L
        private var since = now()
        private var readyAt = 0L
        private var playWhenReady = true
        var prepared = false
        private var released = false
        private var volume = 1f
        private val listeners = ArrayList<Player.Listener>()

        private fun ready() = prepared && !released && now() >= readyAt
        private fun running() = playWhenReady && ready()
        fun position(): Long = if (running()) base + (now() - maxOf(since, readyAt)).coerceAtLeast(0) else base
        private fun state() = if (released || !prepared) Player.STATE_IDLE else if (!ready()) Player.STATE_BUFFERING else Player.STATE_READY

        private fun tell() {
            val events = Player.Events(FlagSet.Builder().add(Player.EVENT_POSITION_DISCONTINUITY).build())
            listeners.toList().forEach { it.onEvents(player, events) }
        }

        fun moveTo(i: Int, ms: Long) {
            index = i; base = ms; since = now(); readyAt = now() + restartMs
            tell()
            if (restartMs > 0) android.os.Handler(Looper.getMainLooper()).postDelayed({ tell() }, restartMs)
        }

        val player: ExoPlayer = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.get(0)
                "toString" -> "fake"
                "addListener" -> { listeners += args!![0] as Player.Listener; null }
                "removeListener" -> { listeners -= args!![0] as Player.Listener; null }
                "getApplicationLooper" -> Looper.getMainLooper()
                "getAvailableCommands" -> Player.Commands.Builder().addAllCommands().build()
                "isCommandAvailable" -> true
                "isPlaying" -> running()
                "getPlayWhenReady" -> playWhenReady
                "setPlayWhenReady" -> { base = position(); since = now(); playWhenReady = args!![0] as Boolean; null }
                "getPlaybackState" -> state()
                "getCurrentMediaItem" -> items.getOrNull(index)
                "getCurrentMediaItemIndex" -> index
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args!![0] as Int]
                "getNextMediaItemIndex" -> if (index + 1 < items.size) index + 1 else C.INDEX_UNSET
                "getCurrentTimeline" -> Queue(items)
                "getCurrentPosition", "getContentPosition", "getContentBufferedPosition" -> position()
                "getCurrentAdGroupIndex", "getCurrentAdIndexInAdGroup" -> C.INDEX_UNSET
                "getVolume" -> volume
                "setVolume" -> { volume = args!![0] as Float; null }
                "getPlaybackParameters" -> PlaybackParameters.DEFAULT
                "getTrackSelectionParameters" -> TrackSelectionParameters.DEFAULT
                "getAudioAttributes" -> AudioAttributes.DEFAULT
                "getVideoSize" -> VideoSize.UNKNOWN
                "getCurrentCues" -> CueGroup.EMPTY_TIME_ZERO
                "getDeviceInfo" -> DeviceInfo.UNKNOWN
                "getSurfaceSize" -> Size.UNKNOWN
                "getPlaylistMetadata" -> MediaMetadata.EMPTY
                "getMediaMetadata" -> items.getOrNull(index)?.mediaMetadata ?: MediaMetadata.EMPTY
                "getCurrentTracks" -> Tracks.EMPTY
                "getDuration" -> C.TIME_UNSET
                "seekTo" -> { if (args!!.size == 2) moveTo(args[0] as Int, args[1] as Long) else moveTo(index, args[0] as Long); null }
                "seekToDefaultPosition" -> { if (args?.size == 1) moveTo(args[0] as Int, 0) else moveTo(index, 0); null }
                "setMediaItem" -> { items = listOf(args!![0] as MediaItem); index = 0; null }
                "prepare" -> { prepared = true; readyAt = now() + loadMs; since = now(); null }
                "release" -> { playWhenReady = false; released = true; null }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    else -> null
                }
            }
        } as ExoPlayer
    }

    private val main = Fake(restartMs = 600)
    private val state = MixState()
    private var headLoadMs = 200L
    private lateinit var skip: SkipFade
    private lateinit var session: LyricsOverlayPlayer

    @Before
    fun start() {
        main.items = listOf(item("a"), item("b"), item("c"))
        main.prepared = true
        main.moveTo(0, 60_000)
        run(700)
        skip = SkipFade(
            main = main.player,
            buildHead = { Fake(loadMs = headLoadMs).player },
            firstSoundMs = { 0L },
            on = { true },
            light = { false },
            allowed = { _, _ -> true },
            warm = { _, isNext -> isNext },
            state = state,
            note = {},
        )
        session = LyricsOverlayPlayer(main.player)
        session.follow(skip)
        assertEquals("a", shownId())
    }

    private fun run(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** The run, stepped as [MixEngine]'s loop steps it, until [done]. */
    private fun stepUntil(what: String, done: () -> Boolean) {
        var waited = 0L
        while (!done()) {
            assertTrue("never: $what", waited < 14_000)
            run(10); waited += 10
            skip.tick()
        }
    }

    private fun shownId() = session.currentMediaItem?.mediaId

    @Test fun theSessionShowsTheChosenSongFromThePressAndStaysOnItThroughTheBlend() {
        assertTrue(skip.press(SkipKind.NEXT, 1))
        // No time has passed: the notification already has the new song, its title and length, from the start.
        assertEquals("b", shownId())
        assertEquals("Title b", session.mediaMetadata.title.toString())
        assertEquals(123_000L, session.duration)
        assertTrue("at ${session.currentPosition}", session.currentPosition < 1_000)
        assertEquals("the main player is still on the old song", 0, main.index)
        var last = 0L
        var moved = false
        var loadingSeen = false
        stepUntil("over") {
            assertEquals("b", shownId())
            assertTrue("back from $last to ${session.currentPosition}", session.currentPosition >= last - 100)
            last = session.currentPosition
            if (main.index == 1 && main.player.playbackState == Player.STATE_BUFFERING && skip.active) {
                moved = true
                if (session.playbackState != Player.STATE_READY) loadingSeen = true
                assertEquals("the app's own button, too", "b", state.carrying.value)
            }
            !skip.active
        }
        assertTrue("the main player's restart was looked at", moved)
        assertFalse("shown as loading while the song plays on", loadingSeen)
        assertEquals("b", shownId())
        assertEquals(null, state.carrying.value)
    }

    @Test fun aSecondNextShowsTheSongAfterAtOnce() {
        assertTrue(skip.press(SkipKind.NEXT, 1))
        run(500)
        assertTrue(skip.press(SkipKind.NEXT, 1))
        run(700)
        assertEquals("c", shownId())
        assertEquals(2, main.index)
    }

    @Test fun aSeekFromTheNotificationDuringTheBlendIsInTheSongItShows() {
        assertTrue(skip.press(SkipKind.NEXT, 1))
        stepUntil("the fade under way") { skip.rules.progress > 0.2f }
        session.seekTo(90_000)
        assertFalse(skip.active)
        assertEquals(1, main.index)
        assertTrue("at ${main.position()}", main.position() in 90_000L..90_100L)
        assertEquals("b", shownId())
    }

    @Test fun cancelledTheSessionShowsWhatPlays() {
        // The listener goes back to the song they left while it still blends.
        assertTrue(skip.press(SkipKind.NEXT, 1))
        stepUntil("the fade under way") { skip.rules.progress > 0.2f }
        assertTrue(skip.press(SkipKind.JUMP, 0))
        run(700)
        assertEquals(0, main.index)
        assertEquals("a", shownId())
        assertEquals("Title a", session.mediaMetadata.title.toString())
    }

    @Test fun aNewQueueDuringTheBlendShowsItsOwnSong() {
        assertTrue(skip.press(SkipKind.NEXT, 1))
        run(500)
        skip.fadeOutThen { main.items = listOf(item("x"), item("y")); main.moveTo(0, 0) }
        run(700)
        assertEquals("x", shownId())
    }

    @Test fun aSongThatNeverLoadsEndsOnWhatPlays() {
        headLoadMs = 60_000
        assertTrue(skip.press(SkipKind.NEXT, 1))
        assertEquals("b", shownId())
        stepUntil("over") { !skip.active }
        run(700)
        assertEquals(1, main.index)
        assertEquals("b", shownId())
    }
}
