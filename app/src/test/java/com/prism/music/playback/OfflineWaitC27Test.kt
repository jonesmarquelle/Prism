package com.prism.music.playback

import android.net.ConnectivityManager
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.RenderersFactory
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.TestHooks
import com.prism.music.data.model.Song
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import java.net.UnknownHostException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/**
 * C27 (1.8.9.6): with no network, a streamed song that can't be had held playback up (1.8.9.5's night hunt: a streamed
 * song lost the network at 6:24 and sat stopped 73 s, until the Wi-Fi came back; 1.8.9's: a streamed song tapped
 * offline took about 3 s to fail each time). Now, offline, the stream fails at its first try, and the next song on the
 * phone plays at once; paused, nothing moves or starts.
 */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(UnstableApi::class)
class OfflineWaitC27Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var service: ServiceController<PlaybackService>? = null
    private var player: ExoPlayer? = null

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    /** Lets [ms] of test time go by (the player's own thread schedules its work and retries on this clock). */
    private fun tick(ms: Long = 10) = shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))

    private fun waitFor(what: String, timeoutMs: Long = 10_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!ok()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            tick()
            Thread.sleep(5)
        }
    }

    @After fun tearDown() {
        player?.release()
        player = null
        service?.let { runCatching { it.destroy() } }
        service = null
        PlaybackServices.running = null
        idle()
    }

    // ------------------------------------------------------------ the load: one try offline, not four over 3 s

    /** "prism://audio/stream…" fails as an unreachable host (counted); anything else is a silent WAV. */
    private inner class OfflineSource(private val tries: AtomicInteger) : BaseDataSource(true) {
        private var uri: Uri? = null
        private var pos = 0
        private var left = 0
        override fun open(dataSpec: DataSpec): Long {
            if (dataSpec.uri.lastPathSegment.orEmpty().startsWith("stream")) {
                tries.incrementAndGet()
                throw HttpDataSource.HttpDataSourceException(
                    UnknownHostException("Unable to resolve host \"rr1---sn-test.googlevideo.com\""), dataSpec,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN,
                )
            }
            uri = dataSpec.uri
            transferInitializing(dataSpec)
            pos = dataSpec.position.toInt().coerceIn(0, WAV.size)
            left = WAV.size - pos
            transferStarted(dataSpec)
            return left.toLong()
        }
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0) return C.RESULT_END_OF_INPUT
            val n = minOf(length, left)
            System.arraycopy(WAV, pos, buffer, offset, n)
            pos += n; left -= n
            bytesTransferred(n)
            return n
        }
        override fun getUri(): Uri? = uri
        override fun close() { if (uri != null) { uri = null; transferEnded() } }
    }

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

    /** Plays a streamed song with [offline] as the factory reads it: how many tries before the error, and how long it took (test time). */
    private fun streamFails(offline: Boolean): Pair<Int, Long> {
        val tries = AtomicInteger()
        val dsf = DataSource.Factory { OfflineSource(tries) }
        val p = ExoPlayer.Builder(app, RenderersFactory { _, _, _, _, _ -> arrayOf(SilentAudioRenderer()) })
            .setMediaSourceFactory(PrismMediaSourceFactory(dsf, dsf, offline = { offline }))
            .build().also { player = it }
        p.setMediaItem(MediaItem.Builder().setMediaId("stream1").setUri("prism://audio/stream1").build())
        val from = SystemClock.uptimeMillis()
        p.prepare()
        p.play()
        waitFor("the stream's error (tries so far: $tries)", 20_000) { p.playerError != null }
        return tries.get() to SystemClock.uptimeMillis() - from
    }

    /**
     * 1.8.9's hunt (03:19:37 to :40, :48 to :51) and 1.8.9.5's (23:46:35 to :38): offline, each play of a streamed song took
     * 3.1 s to fail, Media3's retries 0 + 1 + 2 s apart (four tries). Offline the first failed try is the answer (the
     * immediate second try may slip in before the player asks).
     */
    @Test(timeout = 30_000) fun offlineAStreamFailsAtItsFirstTry() {
        val (tries, ms) = streamFails(offline = true)
        // (Media3 tries a second time at once, 0 ms after the first; the third try waits 1 s, the fourth 2 s more.)
        assertTrue("tries before the error, offline: $tries", tries in 1..2)
        assertTrue("offline the error came after $ms ms of test time", ms < 1_000)
    }

    /** Online nothing changes: a failed connection still gets Media3's retries (a blip mid-song mustn't end the song). */
    @Test(timeout = 30_000) fun onlineAStreamStillGetsItsRetries() {
        val (tries, ms) = streamFails(offline = false)
        assertTrue("tries before the error, online: $tries", tries >= 4)
        assertTrue("online the retries take their time: $ms ms", ms >= 2_500)
    }

    // ------------------------------------------------------------ the service: on to the next song on the phone

    private val cm get() = app.getSystemService(ConnectivityManager::class.java)
    private val net = org.robolectric.shadows.ShadowNetwork.newInstance(7)

    /** The phone loses its network: a fresh check reads offline, and the callbacks hear it ([com.prism.music.data.NetworkState]). */
    private fun lose() {
        shadowOf(cm).setDefaultNetworkActive(false)
        shadowOf(cm).setActiveNetworkInfo(null)
        shadowOf(cm).networkCallbacks.toList().forEach { it.onLost(net) }
        idle()
        assertFalse(c.network.isOnline())
    }

    /** The network is back (a Wi-Fi with internet), as a fresh check and the callbacks read it. */
    private fun back() {
        val caps = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(android.net.NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(cm).setDefaultNetworkActive(true)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        shadowOf(cm).networkCallbacks.toList().forEach { it.onCapabilitiesChanged(net, caps) }
        idle()
        assertTrue(c.network.isOnline())
    }

    /** [ms] of test time, a little at a time (the service's waits and the player's thread run on it). */
    private fun pass(ms: Long) {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) { tick(); Thread.sleep(2) }
    }

    /** [id] saved whole in the song cache: it plays with no network ([com.prism.music.AppContainer.availableOffline]). */
    private fun onThePhone(id: String) {
        val spec = DataSpec.Builder().setUri("https://example.invalid/$id").setKey(c.songCacheKey(id)).build()
        CacheWriter(CacheDataSource(c.playerCache, ByteArrayDataSource(WAV)), spec, null, null).cache()
        assertTrue(c.availableOffline(id))
    }

    /** Streamed songs read from an address no test can reach (every request fails as offline: [noInternet]). */
    private fun item(song: Song) = song.toMediaItem().let {
        if (song.id.startsWith("c27stream")) it.buildUpon().setUri("https://c27.invalid/${song.id}").build() else it
    }

    private fun serviceWith(songs: List<Song>, playing: Boolean, at: Int = 0, setUp: (PlaybackService) -> Unit = {}): PlaybackService {
        service = Robolectric.buildService(PlaybackService::class.java).create()
        idle()
        val s = service!!.get()
        // Not got ready: the error comes by hand, as offline.
        s.player.setMediaItems(songs.map(::item), at, 0)
        setUp(s)
        s.player.playWhenReady = playing
        idle()
        return s
    }

    /** What the player reports when a streamed song's connection can't be made offline (the hunts' "UnknownHostException (no network)"). */
    private fun noNetwork() = PlaybackException(
        "Source error",
        HttpDataSource.HttpDataSourceException(UnknownHostException("Unable to resolve host"), DataSpec(Uri.parse("https://x.invalid")),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, HttpDataSource.HttpDataSourceException.TYPE_OPEN),
        PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    )

    private val streamed = Song("c27stream1", "Streamed", durationSec = 449)
    private val streamed2 = Song("c27stream2", "Streamed too", durationSec = 200)
    private val download = Song("c27download", "On the phone", durationSec = 20)
    private val download2 = Song("c27download2", "On the phone too", durationSec = 20)

    /** The network gone longer than the grace, then the playing streamed song fails (the hunt's case). */
    private fun goneThenFails(songs: List<Song>, playing: Boolean = true, at: Int = 0, setUp: (PlaybackService) -> Unit = {}): PlaybackService {
        val s = serviceWith(songs, playing, at, setUp)
        lose()
        pass(com.prism.music.data.NetworkState.OFFLINE_GRACE_MS + 500)
        s.onPlayerError(noNetwork())
        pass(50)
        return s
    }

    private fun assertStays(s: PlaybackService, id: String, index: Int) {
        pass(com.prism.music.data.NetworkState.OFFLINE_GRACE_MS + 1_000)
        assertEquals(id, s.player.currentMediaItem?.mediaId)
        assertEquals(index, s.player.currentMediaItemIndex)
    }

    /**
     * The hunt's case: playing, the network long gone, a streamed song's stream fails; a song on the phone comes later in
     * the queue (past another streamed one). It is the current song at once and ready within 5 s: before, the player sat
     * on the streamed song till the network came back (73 s that night).
     */
    @Test(timeout = 90_000) fun offlineAFailedStreamGivesWayToTheNextSongOnThePhone() {
        onThePhone(download.id)
        val s = goneThenFails(listOf(streamed, streamed2, download))
        val at = SystemClock.elapsedRealtime()
        assertEquals("the song on the phone is the one now", download.id, s.player.currentMediaItem?.mediaId)
        assertTrue("and it's meant to play", s.player.playWhenReady)
        while (s.player.playbackState != Player.STATE_READY && SystemClock.elapsedRealtime() - at < 5_000) { tick(); Thread.sleep(2) }
        assertEquals("the song on the phone is ready to play within 5 s", Player.STATE_READY, s.player.playbackState)
    }

    /** A moment's loss (a handover, a flap): the network is back within 2 s, so the same song plays on, nothing skipped. */
    @Test(timeout = 90_000) fun aNetworkBackWithin2sPlaysOnTheSameSong() {
        onThePhone(download.id)
        val s = serviceWith(listOf(streamed, download), playing = true)
        lose()
        s.onPlayerError(noNetwork())
        pass(1_500)
        assertEquals(streamed.id, s.player.currentMediaItem?.mediaId)
        back()
        pass(1_500)
        assertEquals("the same song", streamed.id, s.player.currentMediaItem?.mediaId)
        assertNotEquals("it's being got ready again where it stopped", Player.STATE_IDLE, s.player.playbackState)
        assertStays(s, streamed.id, 0)
    }

    /** Lost for good just as the song failed: it waits out the grace, then moves on to the song on the phone. */
    @Test(timeout = 90_000) fun lostForGoodItMovesOnAfterTheGrace() {
        onThePhone(download.id)
        val s = serviceWith(listOf(streamed, download), playing = true)
        lose()
        s.onPlayerError(noNetwork())
        pass(2_000)
        assertEquals("not yet: it may be a handover", streamed.id, s.player.currentMediaItem?.mediaId)
        pass(com.prism.music.data.NetworkState.OFFLINE_GRACE_MS)
        assertEquals("past the grace, still offline: the song on the phone", download.id, s.player.currentMediaItem?.mediaId)
        assertTrue(s.player.playWhenReady)
    }

    /** Paused: nothing moves on and nothing starts (it waits for the network, as before). */
    @Test(timeout = 90_000) fun pausedNothingMovesOrStarts() {
        onThePhone(download.id)
        val s = goneThenFails(listOf(streamed, download), playing = false)
        assertStays(s, streamed.id, 0)
        assertFalse(s.player.playWhenReady)
    }

    /** With no song on the phone ahead, it stops where it is (waiting for the network), and doesn't skip through the queue. */
    @Test(timeout = 90_000) fun withNoSongOnThePhoneAheadItStaysPut() {
        val s = goneThenFails(listOf(streamed, streamed2))
        assertStays(s, streamed.id, 0)
    }

    /** A Listen together guest follows the host's queue: it never jumps ahead by itself. */
    @Test(timeout = 90_000) fun aListenTogetherGuestDoesntMoveOn() {
        onThePhone(download.id)
        try {
            val s = goneThenFails(listOf(streamed, download)) { c.queue.followingHost = true }
            assertStays(s, streamed.id, 0)
        } finally { c.queue.followingHost = false }
    }

    /** Casting: the TV or speaker plays what it plays; the phone never seeks away from it. */
    @Test(timeout = 90_000) fun castingDoesntMoveOn() {
        onThePhone(download.id)
        val field = c.cast.javaClass.getDeclaredField("casting").apply { isAccessible = true }
        try {
            val s = goneThenFails(listOf(streamed, download)) { field.setBoolean(c.cast, true) }
            assertStays(s, streamed.id, 0)
        } finally { field.setBoolean(c.cast, false) }
    }

    /** Repeat one asked for this song: it waits for the network rather than leaving it. */
    @Test(timeout = 90_000) fun repeatOneDoesntMoveOn() {
        onThePhone(download.id)
        val s = goneThenFails(listOf(streamed, download)) { it.player.repeatMode = Player.REPEAT_MODE_ONE }
        assertStays(s, streamed.id, 0)
    }

    /** Repeat all: the queue comes round, so a song on the phone before this one is the next. */
    @Test(timeout = 90_000) fun repeatAllComesRoundToAnEarlierSongOnThePhone() {
        onThePhone(download.id)
        val s = goneThenFails(listOf(download, streamed, streamed2), at = 1) { it.player.repeatMode = Player.REPEAT_MODE_ALL }
        assertEquals(download.id, s.player.currentMediaItem?.mediaId)
        assertEquals(0, s.player.currentMediaItemIndex)
    }

    /** The explicit filter on: a song it skips is passed over for the next one on the phone. */
    @Test(timeout = 90_000) fun anExplicitSongTheFilterSkipsIsPassedOver() {
        val explicit = download2.copy(explicit = true)
        onThePhone(explicit.id)
        onThePhone(download.id)
        val was = c.settings.current.behavior.explicitContent
        c.settings.setExplicitContent(com.prism.music.data.prefs.ExplicitContent.SKIP)
        try {
            waitFor("the filter on") { c.settings.current.behavior.explicitContent == com.prism.music.data.prefs.ExplicitContent.SKIP }
            val s = goneThenFails(listOf(streamed, explicit, download))
            assertEquals(download.id, s.player.currentMediaItem?.mediaId)
        } finally {
            c.settings.setExplicitContent(was)
            waitFor("the filter back") { c.settings.current.behavior.explicitContent == was }
        }
    }

    companion object {
        /** 20 s of silent 8 kHz 16-bit mono WAV. */
        private val WAV: ByteArray by lazy {
            val rate = 8_000
            val data = rate * 2 * 20
            val out = ByteArray(44 + data)
            ByteBuffer.wrap(out, 0, 44).order(ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()); putInt(36 + data); put("WAVE".toByteArray())
                put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(rate); putInt(rate * 2); putShort(2); putShort(16)
                put("data".toByteArray()); putInt(data)
            }
            out
        }

        /** Nothing reaches the internet from these tests: every request fails as it does with no network. */
        @BeforeClass @JvmStatic fun noInternet() {
            TestHooks.network = okhttp3.Interceptor { throw UnknownHostException("offline (test)") }
        }

        @AfterClass @JvmStatic fun internetBack() { TestHooks.network = null }
    }
}
