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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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
 * 1.8.9.5 C4 (I171, Ege: music videos cast to the TV skipped early, at 3:28). Playing on a Prism TV, the TV plays a song
 * as its music video, which can run longer than the song (an intro, an outro), while the phone's muted player, which
 * leads what plays, has only the song: it reached its end first and moved the TV on with the video still going. Now the
 * TV's own end decides: the phone waits for it, and moves on within 2 s after; a video no longer than its song changes
 * nothing.
 *
 * A Connect session in virtual time: the real [TvCast] on the phone's side (its link to the TV a real loopback
 * connection), the phone's player a fake that plays on with the clock, and the TV a model that takes the phone's states
 * by the TV's own rules ([TvSync.plan], as [TvFollower] does) and says where it is once a second.
 */
@RunWith(RobolectricTestRunner::class)
class TvLongVideoTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()

    private fun song(id: String, sec: Int) = Song(id, "Song $id", listOf(ArtistRef("Artist", null)), durationSec = sec, thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg")
    private val a = song("aaaaaaaaaaa", 180)
    private val b = song("bbbbbbbbbbb", 200)
    private val d = song("ddddddddddd", 190)
    private val songs = listOf(a, b, d)
    private val audioMs = songs.associate { it.id to it.durationSec * 1000L }

    private fun now() = SystemClock.elapsedRealtime()

    /** The phone's player: muted, plays on with the clock at its speed, and moves on by itself at each song's end. */
    private inner class Phone {
        var index = 0
        private var base = 0L
        private var since = now()
        var speed = 1f
            set(v) { hold(); field = v; speeds += v }
        var playWhenReady = true
            set(v) { hold(); field = v }
        val speeds = ArrayList<Float>()
        /** When it went on to each song by itself (or was moved): (time, index). */
        val moves = ArrayList<Pair<Long, Int>>()
        lateinit var cast: TvCast
        val items = songs.map { it.toMediaItem() }

        fun duration() = audioMs.getValue(items[index].mediaId)
        fun position(): Long = minOf(if (playWhenReady) base + ((now() - since) * speed).toLong() else base, duration())
        private fun hold() { base = position(); since = now() }
        private fun ended() = index == items.lastIndex && position() >= duration()

        /** At its song's end: on to the next by itself, as ExoPlayer does. */
        fun tick() {
            if (!playWhenReady || index >= items.lastIndex || position() < duration()) return
            val over = ((now() - since) * speed).toLong() + base - duration()
            index++; base = over.coerceAtLeast(0); since = now()
            moves += now() to index
            cast.onMediaItemTransition(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }

        fun seek(i: Int, ms: Long) {
            val same = i == index
            index = i; base = ms.coerceIn(0, duration()); since = now()
            if (!same) moves += now() to index
            // As Cast's listener: a seek is said to TvCast (a song changed, as a transition).
            if (same) cast.onSeek(true, base) else cast.onMediaItemTransition(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK)
        }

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
                "isPlaying" -> playWhenReady && !ended()
                "getPlaybackState" -> if (ended()) Player.STATE_ENDED else Player.STATE_READY
                "getCurrentMediaItem" -> items[index]
                "getCurrentMediaItemIndex" -> index
                "getMediaItemCount" -> items.size
                "getMediaItemAt" -> items[args!![0] as Int]
                "getCurrentTimeline" -> timeline
                "getDuration" -> duration()
                "getCurrentPosition" -> position()
                "getPlaybackParameters" -> PlaybackParameters(speed)
                "setPlaybackSpeed" -> { speed = args!![0] as Float; null }
                "setPlaybackParameters" -> { speed = (args!![0] as PlaybackParameters).speed; null }
                "getRepeatMode" -> Player.REPEAT_MODE_OFF
                "getShuffleModeEnabled" -> false
                "seekTo" -> { if (args!!.size == 2) seek(args[0] as Int, args[1] as Long) else seek(index, args[0] as Long); null }
                "seekToDefaultPosition" -> { seek(if (args.isNullOrEmpty()) index else args[0] as Int, 0); null }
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

    /** The TV: takes the phone's states by [TvSync.plan], plays each song for [length] (its video's), and moves on by itself. */
    private inner class Tv(val length: (String) -> Long) {
        var ids = listOf<String>()
        var index = -1
        var pos = 0L
        var playing = false
        var seq = 0L
        private var reachedFrom: String? = null
        /** Songs the phone's state made it load (cutting what played): (time, song). */
        val loads = ArrayList<Pair<Long, String>>()
        /** When it went on to the next song by itself, at its own end: (time, song). */
        val ranInto = ArrayList<Pair<Long, String>>()
        val current get() = ids.getOrNull(index)

        fun apply(f: FollowState) {
            seq = f.seq
            val have = TvSync.Have(ids, index, current?.let { (length(it) - pos).coerceAtLeast(0) } ?: -1)
            val plan = TvSync.plan(have, f, reachedFrom)
            if (f.songs.getOrNull(f.index)?.id != reachedFrom) reachedFrom = null
            when {
                plan.load -> { ids = f.songs.map { it.id }; index = f.index; pos = plan.startMs; playing = plan.playing; loads += now() to ids[index] }
                plan.around -> { ids = f.songs.map { it.id }; index = f.index }
            }
            if (plan.seekTo != null && !plan.load) pos = plan.seekTo
            if (!plan.load && !plan.wait) playing = plan.playing
        }

        /** [dt] ms on; true when it ran into the next song by itself (it then says where it is at once). */
        fun tick(dt: Long): Boolean {
            val id = current ?: return false
            if (!playing) return false
            pos += dt
            if (pos < length(id)) return false
            if (index + 1 >= ids.size) { pos = length(id); return false }
            reachedFrom = id
            pos -= length(id); index++
            ranInto += now() to ids[index]
            return true
        }

        fun where() = TvWhere(current, pos, playing, false, current?.let(length) ?: 0, 50, seq)
    }

    private var server: ServerSocket? = null
    private var phoneLink: HLink? = null
    private var tvLink: HLink? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val sent = LinkedBlockingQueue<FollowState>()

    @Before fun setUp() {
        val srv = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).also { server = it }
        val accepted = LinkedBlockingQueue<Socket>()
        thread { runCatching { accepted += srv.accept() } }
        phoneLink = HLink(Socket(InetAddress.getLoopbackAddress(), srv.localPort))
        tvLink = HLink(accepted.poll(5, TimeUnit.SECONDS)!!).also { link ->
            thread(isDaemon = true) {
                while (true) {
                    when (val m = link.read() ?: break) {
                        is HMsg.FollowNow -> sent += m.state
                        else -> Unit
                    }
                }
            }
        }
    }

    @After fun tearDown() {
        scope.cancel()
        runCatching { phoneLink?.close() }
        runCatching { tvLink?.close() }
        runCatching { server?.close() }
    }

    /**
     * Plays [a] then [b] with the TV playing [a] for [aOnTv] ms, for [forMs]; [check] after every step. The phone starts
     * [a] from the top with the TV, as a connection's first state does.
     */
    private fun session(aOnTv: Long, forMs: Long, check: (Phone, Tv) -> Unit = { _, _ -> }): Pair<Phone, Tv> {
        val phone = Phone()
        val tv = Tv { id -> if (id == a.id) aOnTv else audioMs.getValue(id) }
        val cast = TvCast(
            app.container, Renderer("prism:tv", "Living room TV", "Prism", "", "prism://127.0.0.1:1", null, kind = RendererKind.PRISM_TV),
            phoneLink!!, scope, { phone.player }, lost = {}, changed = {},
        )
        phone.cast = cast
        val first = TvCast.build(phone.player, 1, 0)
        cast.took(first)
        tv.apply(first.state)
        // The connection's first state starts the song on the TV: not a cut.
        tv.loads.clear()
        val looper = shadowOf(Looper.getMainLooper())
        val step = 100L
        var nextWhere = now() + TvFollower.WHERE_EVERY_MS
        var nextKeepalive = now() + 3_000
        val end = now() + forMs
        while (now() < end) {
            looper.idleFor(Duration.ofMillis(step))
            phone.tick()
            looper.idle()
            // What the phone sent: a loopback connection, a moment in real time.
            sent.poll(3, TimeUnit.MILLISECONDS)?.let { tv.apply(it) }
            while (true) tv.apply(sent.poll() ?: break)
            val ranOn = tv.tick(step)
            if (ranOn || now() >= nextWhere) {
                if (!ranOn) nextWhere += TvFollower.WHERE_EVERY_MS
                cast.onMessage(HMsg.Where(tv.where()))
                looper.idle()
            }
            // The connection's keepalive: the phone's state again every 3 s (the songs, playing, no seek).
            if (now() >= nextKeepalive) { nextKeepalive += 3_000; cast.onQueueChanged() }
            check(phone, tv)
        }
        cast.end(back = false)
        return phone to tv
    }

    @Test fun aVideoFortySecondsLongerThanItsSongPlaysToItsEndAndThePhoneMovesOnWithinTwoSecondsAfter() {
        val start = now()
        val videoMs = audioMs.getValue(a.id) + 40_000
        val (phone, tv) = session(aOnTv = videoMs, forMs = videoMs + 15_000) { p, t ->
            // Not on before the TV's video ends: the phone's still on the song, and the TV plays its video.
            if (now() - start < videoMs - 200) {
                assertEquals("the phone moved on ${(now() - start) / 1000} s in, before the TV's video ended", 0, p.index)
                assertEquals(a.id, t.current)
            }
        }
        assertEquals("the TV was never cut short by the phone moving on: ${tv.loads}", emptyList<Pair<Long, String>>(), tv.loads)
        val tvOn = tv.ranInto.firstOrNull { it.second == b.id }
        assertNotNull("the TV ran into the next song by itself at its video's end", tvOn)
        assertTrue("the TV's video played to its end", tvOn!!.first - start >= videoMs - 200)
        val phoneOn = phone.moves.firstOrNull { it.second == 1 }
        assertNotNull("the phone moved on", phoneOn)
        val after = phoneOn!!.first - tvOn.first
        assertTrue("the phone moved on $after ms after the TV's video ended (within 2 s)", after in 0..2_000)
        // Held at its end, then its own speed again for the next song.
        assertTrue("the phone was held while the video played on: ${phone.speeds}", TvSync.HOLD_SPEED in phone.speeds)
        assertEquals(1f, phone.speed)
        assertEquals(b.id, tv.current)
    }

    @Test fun aVideoShorterThanItsSongStillMovesOnAtTheSongsEnd() {
        val start = now()
        val songMs = audioMs.getValue(a.id)
        val (phone, tv) = session(aOnTv = songMs - 20_000, forMs = songMs + 10_000)
        val phoneOn = phone.moves.firstOrNull { it.second == 1 }
        assertNotNull("the phone moved on", phoneOn)
        val at = phoneOn!!.first - start
        assertTrue("the phone moved on at the song's end ($at ms, the song ${songMs} ms)", at in songMs - 1_000..songMs + 500)
        assertFalse("never held: ${phone.speeds}", TvSync.HOLD_SPEED in phone.speeds)
        assertEquals(b.id, tv.current)
    }

    @Test fun theLongerVideosRulesOnTheirOwn() {
        val w = TvWhere(a.id, 150_000, playing = true, durationMs = 220_000)
        // Longer than the song by more than the margin, on the same song only.
        assertTrue(TvSync.longerOnTv(a.id, 180_000, w))
        assertFalse(TvSync.longerOnTv(a.id, 219_500, w))
        assertFalse(TvSync.longerOnTv(b.id, 180_000, w))
        assertFalse(TvSync.longerOnTv(a.id, C.TIME_UNSET, w))
        assertFalse(TvSync.longerOnTv(a.id, 180_000, null))
        // A follow-seek never lands past where the phone waits (the old code sent it to 190 s, past the song's 180 s end).
        assertEquals(179_000L, TvSync.follow(150_000, w.copy(positionMs = 190_000), 0, TvSync.holdAt(180_000)))
        assertNull(TvSync.follow(179_000, w.copy(positionMs = 200_000), 0, TvSync.holdAt(180_000)))
        // Held, the TV is done with the song when it's on another, at its own end, or back at the start (repeat one).
        assertFalse(TvSync.tvDone(a.id, 179_000, w.copy(positionMs = 200_000)))
        assertTrue(TvSync.tvDone(a.id, 179_000, w.copy(songId = b.id, positionMs = 300)))
        assertTrue(TvSync.tvDone(a.id, 179_000, w.copy(positionMs = 220_000)))
        assertTrue(TvSync.tvDone(a.id, 179_000, w.copy(positionMs = 1_000)))
        // Second read: a short song on repeat one is "back at the start" too; and a hold has an end.
        assertTrue(TvSync.tvDone(a.id, 9_000, w.copy(positionMs = 1_000, durationMs = 20_000)))
        assertEquals(50_000L, TvSync.maxHoldMs(220_000, 180_000))
        assertEquals(10_000L, TvSync.maxHoldMs(170_000, 180_000))
    }
}
