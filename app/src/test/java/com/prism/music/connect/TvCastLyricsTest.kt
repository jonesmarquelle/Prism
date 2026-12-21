package com.prism.music.connect

import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.playback.PrismMediaSourceFactory
import com.prism.music.playback.toMediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowLooper
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * 1.8.9.5 I250 (a supporter on 1.8.9: casting to a Prism TV, the phone's lyrics no longer ran smooth, choppy and
 * freezing). Since 1.8.9 (I84) the phone's own player has its sound off while casting, and Media3 then moves its playhead
 * in one-second steps (no renderer on, its playback thread wakes once a second), which the lyrics went by. Now, while a
 * Prism TV plays, the lyrics go by the TV's place, run on smoothly between its reports.
 *
 * A Connect session in virtual time: a real ExoPlayer on the phone (silent songs, its sound turned off by [Cast] as when
 * casting), the real [Cast] and [TvCast] (its link to the TV a loopback connection), and the TV a model that plays from
 * where the phone sends it and says where it is when it takes a state and then every 3 s, a little off each time.
 */
@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
class TvCastLyricsTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container

    private fun song(id: String) = Song(id, "Song $id", listOf(ArtistRef("Artist", null)), durationSec = 60, thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg")
    private val songs = listOf(song("aaaaaaaaaaa"), song("bbbbbbbbbbb"))

    private var server: ServerSocket? = null
    private var phoneLink: HLink? = null
    private var tvLink: HLink? = null
    private val sent = LinkedBlockingQueue<FollowState>()
    private var player: ExoPlayer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val hooks = object : Cast.Hooks {
        override fun beforeCasting() = Unit
        override fun afterCasting() = Unit
        override fun remoteChanged() = Unit
    }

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
        runCatching { c.cast.disconnect(keepPlaying = true) }
        scope.cancel()
        player?.let { p -> c.cast.detach(p); p.release() }
        player = null
        c.player.testPlayer = null
        c.cast.prepareGate.setGated(false)
        runCatching { phoneLink?.close() }
        runCatching { tvLink?.close() }
        runCatching { server?.close() }
    }

    private fun now() = SystemClock.elapsedRealtime()

    /** [ms] of virtual time on, the player's own thread given a moment of real time to keep up. */
    private fun step(ms: Long) {
        ShadowLooper.idleMainLooper(ms, TimeUnit.MILLISECONDS)
        Thread.sleep(4)
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!ok()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    /** The TV: plays from where the phone's state puts it, and says where it is. */
    private inner class Tv {
        var base = 0L
        var since = 0L
        var seq = 0L
        fun place() = base + (now() - since)
        fun take(f: FollowState) {
            seq = f.seq
            if (f.seekTo >= 0) { base = f.seekTo; since = now() }
        }
        fun where(off: Long = 0) = TvWhere(songs[0].id, place() + off, playing = true, buffering = false, durationMs = 60_000, volume = 50, seq = seq)
    }

    @Test fun thePhonesLyricsRunSmoothlyBetweenTheTvsReportsAndGoWithItsSeeks() {
        val p = ExoPlayer.Builder(app, RenderersFactory { _, _, _, _, _ -> arrayOf(SilentAudioRenderer()) })
            .setMediaSourceFactory(PrismMediaSourceFactory(WAV, WAV, prepareGate = c.cast.prepareGate))
            .build().also { player = it }
        c.player.testPlayer = p
        c.cast.attach(p, hooks)
        p.setMediaItems(songs.map { it.toMediaItem() })
        p.prepare()
        p.play()
        waitFor("playing") { p.playbackState == Player.STATE_READY }
        step(500)
        c.player.refreshForTest()

        // Casting starts: the phone's sound off, the TV sent where it plays from.
        val cast = TvCast(
            c, Renderer("prism:tv", "Living room TV", "Prism", "", "prism://127.0.0.1:1", null, kind = RendererKind.PRISM_TV),
            phoneLink!!, scope, { player }, lost = {}, changed = {},
        )
        cast.took(TvCast.build(p, 1, p.currentPosition))
        c.cast.playAlongForTest(cast)
        assertTrue("the phone's sound is off while casting", C.TRACK_TYPE_AUDIO in p.trackSelectionParameters.disabledTrackTypes)
        val tv = Tv()
        // What the phone sent the TV: the first state waited for (a loopback connection, a moment in real time), the rest
        // taken as they come without waiting.
        fun takeSent(waitMs: Long = 0) {
            var took = false
            if (waitMs > 0) { tv.take(sent.poll(waitMs, TimeUnit.MILLISECONDS) ?: error("the TV was never sent where to play from")); took = true }
            while (true) { tv.take(sent.poll() ?: break); took = true }
            // The TV says where it is as it takes a state (as TvFollower does).
            if (took) { cast.onMessage(HMsg.Where(tv.where())); ShadowLooper.idleMainLooper() }
        }
        takeSent(waitMs = 5_000)

        // The lyrics' time, read every 10 ms as the lyrics are drawn, for [ms]; the TV says where it is every 3 s, a little
        // off each time (its report's delay, the phone's), as [offsets] cycle.
        val offsets = listOf(-80L, 60L, -40L, 90L)
        var reports = 0
        fun watch(ms: Long, check: (prev: Long, cur: Long) -> Unit) {
            var prev = c.player.lyricPosition
            var nextReport = now() + 3_000
            val end = now() + ms
            while (now() < end) {
                step(10)
                if (now() >= nextReport) {
                    nextReport += 3_000
                    cast.onMessage(HMsg.Where(tv.where(offsets[reports++ % offsets.size])))
                }
                takeSent()
                val cur = c.player.lyricPosition
                check(prev, cur)
                prev = cur
            }
        }

        var biggest = 0L
        var back = 0L
        var furthest = 0L
        watch(12_000) { prev, cur ->
            biggest = maxOf(biggest, cur - prev)
            back = maxOf(back, prev - cur)
            furthest = maxOf(furthest, abs(cur - tv.place()))
        }
        assertTrue("the lyrics stepped ${biggest} ms at once (in 10 ms); they should glide", biggest <= 100)
        assertEquals("the lyrics went back on a small correction", 0L, back)
        assertTrue("the lyrics stayed with the TV (at most ${furthest} ms off)", furthest <= 200)

        // A seek on the TV's remote, 25 s on: the lyrics go there with its report.
        tv.base = tv.place() + 25_000
        tv.since = now()
        cast.onMessage(HMsg.Where(tv.where()))
        step(10)
        assertTrue("the lyrics went with the TV's seek: ${c.player.lyricPosition} against ${tv.place()}", abs(c.player.lyricPosition - tv.place()) <= 100)
        biggest = 0; back = 0; furthest = 0
        watch(7_000) { prev, cur ->
            biggest = maxOf(biggest, cur - prev)
            back = maxOf(back, prev - cur)
            furthest = maxOf(furthest, abs(cur - tv.place()))
        }
        assertTrue("after the seek, the lyrics stepped ${biggest} ms at once", biggest <= 100)
        assertEquals(0L, back)
        assertTrue("after the seek, the lyrics stayed with the TV (at most ${furthest} ms off)", furthest <= 200)
    }

    /** Every song a minute of silence (8 kHz, 16-bit mono WAV). */
    private object WAV : DataSource.Factory {
        override fun createDataSource(): DataSource = WavSource()
        val bytes: ByteArray by lazy {
            val data = 8_000 * 2 * 60
            ByteArray(44 + data).also { out ->
                ByteBuffer.wrap(out, 0, 44).order(ByteOrder.LITTLE_ENDIAN).apply {
                    put("RIFF".toByteArray()); putInt(36 + data); put("WAVE".toByteArray()); put("fmt ".toByteArray())
                    putInt(16); putShort(1); putShort(1); putInt(8_000); putInt(16_000); putShort(2); putShort(16)
                    put("data".toByteArray()); putInt(data)
                }
            }
        }
    }

    private class WavSource : BaseDataSource(false) {
        private var uri: Uri? = null
        private var pos = 0
        private var left = 0
        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            pos = dataSpec.position.toInt().coerceIn(0, WAV.bytes.size)
            left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length.toInt(), WAV.bytes.size - pos) else WAV.bytes.size - pos
            transferStarted(dataSpec)
            return left.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0) return C.RESULT_END_OF_INPUT
            val n = minOf(length, left)
            System.arraycopy(WAV.bytes, pos, buffer, offset, n)
            pos += n; left -= n
            bytesTransferred(n)
            return n
        }
        override fun getUri(): Uri? = uri
        override fun close() { if (uri != null) { uri = null; transferEnded() } }
    }

    /** An audio renderer for Robolectric: takes the songs' PCM and plays nothing, paced by the clock. */
    private class SilentAudioRenderer : BaseRenderer(C.TRACK_TYPE_AUDIO) {
        private val buf = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
        private var ended = false
        override fun getName() = "SilentAudioRenderer"
        override fun supportsFormat(format: Format): Int =
            RendererCapabilities.create(if (MimeTypes.isAudio(format.sampleMimeType)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) { ended = false }
        override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
            while (!ended) {
                buf.clear()
                when (readSource(formatHolder, buf, 0)) {
                    C.RESULT_BUFFER_READ -> if (buf.isEndOfStream) ended = true else if (buf.timeUs > positionUs + 100_000L) return
                    C.RESULT_FORMAT_READ -> Unit
                    else -> return
                }
            }
        }
        override fun isReady() = true
        override fun isEnded() = ended
    }
}
