package com.prism.music.connect

import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.playback.toMediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.lang.reflect.Proxy
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.time.Duration
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * 1.8.9.5 I250, the second read's points: the rules for the lyrics' time while a Prism TV plays, one at a time, with the
 * real [TvCast] and a fake phone player. A song the phone plays into waits for the TV to start it; a TV at its song's
 * end doesn't count as playing on; the player's "playing" (the lyrics' and the play button's) follows the TV while the
 * phone's own muted player is loading.
 */
@RunWith(RobolectricTestRunner::class)
class TvCastLyricsRulesTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container

    private fun song(id: String) = Song(id, "Song $id", listOf(ArtistRef("Artist", null)), durationSec = 180, thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg")
    private val a = song("aaaaaaaaaaa")
    private val b = song("bbbbbbbbbbb")

    private var server: ServerSocket? = null
    private var phoneLink: HLink? = null
    private var tvLink: HLink? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Before fun setUp() {
        val srv = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).also { server = it }
        val accepted = LinkedBlockingQueue<Socket>()
        thread { runCatching { accepted += srv.accept() } }
        phoneLink = HLink(Socket(InetAddress.getLoopbackAddress(), srv.localPort))
        tvLink = HLink(accepted.poll(5, TimeUnit.SECONDS)!!).also { link -> thread(isDaemon = true) { while (link.read() != null) Unit } }
    }

    @After fun tearDown() {
        runCatching { c.cast.disconnect(keepPlaying = true) }
        c.player.testPlayer = null
        scope.cancel()
        runCatching { phoneLink?.close() }
        runCatching { tvLink?.close() }
        runCatching { server?.close() }
    }

    private fun now() = SystemClock.elapsedRealtime()
    private fun idleFor(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** The phone's muted player: [a] then [b], playing on with the clock; [state] what it says it is doing. */
    private inner class Phone {
        val items = listOf(a, b).map { it.toMediaItem() }
        var index = 0
        var base = 0L
        var since = now()
        var playWhenReady = true
        var state = Player.STATE_READY
        var speed = 1f
        /** Every place the player was sent to. */
        val seeks = mutableListOf<Long>()
        fun position() = if (playWhenReady && state == Player.STATE_READY) base + ((now() - since) * speed).toLong() else base
        fun to(i: Int, ms: Long) { index = i; base = ms; since = now() }
        fun pause() { base = position(); playWhenReady = false }
        fun play() { since = now(); playWhenReady = true }

        val timeline = object : Timeline() {
            override fun getWindowCount() = items.size
            override fun getWindow(windowIndex: Int, window: Timeline.Window, defaultPositionProjectionUs: Long) = window
            override fun getPeriodCount() = items.size
            override fun getPeriod(periodIndex: Int, period: Timeline.Period, setIds: Boolean) = period.set(periodIndex, periodIndex, periodIndex, C.TIME_UNSET, 0)
            override fun getIndexOfPeriod(uid: Any) = (uid as? Int) ?: C.INDEX_UNSET
            override fun getUidOfPeriod(periodIndex: Int): Any = periodIndex
        }

        val player: ExoPlayer = Proxy.newProxyInstance(ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java)) { self, method, args ->
            when (method.name) {
                "hashCode" -> System.identityHashCode(self)
                "equals" -> self === args?.get(0)
                "toString" -> "phone"
                "getPlayWhenReady" -> playWhenReady
                "isPlaying" -> playWhenReady && state == Player.STATE_READY
                "getPlaybackState" -> state
                "getCurrentMediaItem" -> items[index]
                "getCurrentMediaItemIndex" -> index
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args!![0] as Int]
                "getCurrentTimeline" -> timeline
                "getDuration" -> 180_000L
                "getCurrentPosition" -> position()
                "getPlaybackParameters" -> PlaybackParameters(speed)
                "setPlaybackSpeed" -> { base = position(); since = now(); speed = args!![0] as Float; null }
                "seekTo" -> { val at = args!!.last() as Long; seeks += at; base = at; since = now(); null }
                "getRepeatMode" -> Player.REPEAT_MODE_OFF
                "getApplicationLooper" -> Looper.getMainLooper()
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

    private fun tvCast(phone: Phone) = TvCast(
        c, Renderer("prism:tv", "Living room TV", "Prism", "", "prism://127.0.0.1:1", null, kind = RendererKind.PRISM_TV),
        phoneLink!!, scope, { phone.player }, lost = {}, changed = {},
    ).also { it.took(TvCast.build(phone.player, 1, 0)) }

    /** What the TV says (its seq far on: it has taken every state the phone sent). */
    private fun where(id: String, ms: Long, playing: Boolean = true, buffering: Boolean = false, duration: Long = 180_000) =
        HMsg.Where(TvWhere(id, ms, playing, buffering, duration, 50, seq = 1_000))

    /**
     * Release check P1: the TV plays [a] as a video 30 s longer than the song. The phone's player is held near the song's
     * end; a pause on the way there, longer than the most it is held for (30 s and 10 s), doesn't use that time up. Time
     * is counted only while the TV plays, so after Play the phone waits on and doesn't jump to its end (it used to,
     * skipping the rest of the video).
     */
    @Test fun aLongPauseWhileWaitingForALongerVideoDoesNotSkipItsEnd() {
        val phone = Phone().apply { to(0, 176_000) }
        val cast = tvCast(phone)
        cast.resync()
        val video = 210_000L
        val runOut = 180_000L - TvSync.RUN_OUT_MS
        var tv = 176_000L
        // The TV reports once a second, as it does; the phone gets to its hold point and is held there.
        fun second(playing: Boolean) {
            if (playing) tv += 1_000
            cast.onMessage(where(a.id, tv, playing = playing, duration = video))
            idleFor(1_000)
        }
        repeat(6) { second(true) }
        assertEquals("held near the song's end", TvSync.HOLD_SPEED, phone.speed)
        // Paused (on the phone or the TV) for far longer than the 40 s it may be held for.
        phone.pause()
        cast.onPlayWhenReadyChanged()
        repeat(60) { second(false) }
        assertFalse("the pause didn't send the phone to its end: ${phone.seeks}", phone.seeks.any { it >= runOut })
        assertEquals("still held", TvSync.HOLD_SPEED, phone.speed)
        // Play: the video's outro plays on, and the phone still waits for it.
        phone.play()
        cast.onPlayWhenReadyChanged()
        repeat(5) { second(true) }
        assertFalse("no jump to the end after Play: ${phone.seeks}", phone.seeks.any { it >= runOut })
        assertEquals(TvSync.HOLD_SPEED, phone.speed)
        // A TV that stops short of its video's end (and keeps reporting) is waited for only as long as the video plays:
        // its extra time and a margin, as before.
        repeat(45) { cast.onMessage(where(a.id, 190_000, duration = video)); idleFor(1_000) }
        assertTrue("held no longer than the video's extra time and a margin: ${phone.seeks}", phone.seeks.any { it >= runOut })
        cast.end(back = false)
    }

    @Test fun aSongPlayedIntoWaitsForTheTvWhenTheTvIsntOnItYet() {
        val phone = Phone().apply { to(0, 177_000) }
        val cast = tvCast(phone)
        cast.resync()
        // The TV still finishing A (it lets a song end within a few seconds rather than cut it).
        cast.onMessage(where(a.id, 177_500))
        idleFor(500)
        phone.to(1, 0)
        cast.onMediaItemTransition(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        idleFor(2_000)
        val waiting = cast.lyricPlace(b.id)!!
        assertEquals("B's lyrics wait at its start for the TV (they ran ${waiting.ms} ms early)", 0L, waiting.ms)
        assertFalse(waiting.moving)
        // The TV on B: they start with it, from where it is.
        cast.onMessage(where(b.id, 200))
        idleFor(1_000)
        val on = cast.lyricPlace(b.id)!!
        assertTrue(on.moving)
        assertEquals(1_200L, on.ms)

        // Repeat one: the song again from the top, waiting for the TV to get back there.
        phone.to(1, 0)
        cast.onMediaItemTransition(Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT)
        idleFor(1_500)
        assertEquals(0L, cast.lyricPlace(b.id)!!.ms)
        cast.end(back = false)
    }

    @Test fun aTvAtItsSongsEndIsNotPlayingOn() {
        val phone = Phone().apply { to(0, 170_000) }
        val cast = tvCast(phone)
        cast.resync()
        // The TV's last song over (STATE_ENDED: still "playing", at its end).
        cast.onMessage(where(a.id, 180_000))
        idleFor(1_000)
        val r = cast.lyricPlace(a.id)!!
        assertFalse("a TV at its song's end isn't playing on", r.moving)
        assertEquals(180_000L, r.ms)
        cast.end(back = false)
    }

    @Test fun whileTheTvPlaysThePlayerShowsPlayingThoughThePhonesOwnPlayerIsLoading() {
        val phone = Phone().apply { to(0, 30_000) }
        c.player.testPlayer = phone.player
        val cast = tvCast(phone)
        c.cast.playAlongForTest(cast)
        // The phone's muted player loading (after a seek, or a song's start), the TV playing on.
        phone.state = Player.STATE_BUFFERING
        c.player.refreshForTest()
        cast.onMessage(where(a.id, 30_000))
        idleFor(100)
        assertTrue("the TV plays: the lyrics and the play button say so", c.player.isPlaying.value)
        assertTrue(c.player.lyricMoving)
        // The TV loading too: not playing.
        cast.onMessage(where(a.id, 30_100, buffering = true))
        idleFor(100)
        assertFalse(c.player.isPlaying.value)
    }
}
