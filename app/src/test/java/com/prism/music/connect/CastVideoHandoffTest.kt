package com.prism.music.connect

import android.content.Context
import android.os.Looper
import androidx.media3.common.C
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.playback.PlaybackService
import com.prism.music.playback.PlaybackServices
import com.prism.music.playback.toMediaItem
import com.prism.music.playback.videoModeId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * 1.8.9 (I73): handing off to a Prism TV while the phone is in music-video mode leaves video mode synchronously
 * inside [Cast.Hooks.beforeCasting] before [TvCast] attaches and calls [TvCast.resync], and shifts the initial
 * [FollowState] position by the known video intro offset — so the TV receives the exact song and audio-synced
 * position with no mid-swap seek to 0 or duplicate state race.
 */
@RunWith(RobolectricTestRunner::class)
class CastVideoHandoffTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var service: ServiceController<PlaybackService>? = null
    private var server: ServerSocket? = null
    private var serverThread: Thread? = null

    private val tvId = "tv-video-handoff-test"
    private val song0 = Song("aaaaaaaaaaa", "Song Zero", listOf(ArtistRef("Artist", null)), durationSec = 200, thumbnail = "https://i.ytimg.com/vi/aaaaaaaaaaa/hqdefault.jpg")
    private val song1 = Song("bbbbbbbbbbb", "Song One", listOf(ArtistRef("Artist", null)), durationSec = 210, thumbnail = "https://i.ytimg.com/vi/bbbbbbbbbbb/hqdefault.jpg")
    private val song2 = Song("ccccccccccc", "Song Two", listOf(ArtistRef("Artist", null)), durationSec = 220, thumbnail = "https://i.ytimg.com/vi/ccccccccccc/hqdefault.jpg")
    private val videoId1 = "vvvvvvvvvvv"

    private class RecordingTv(override val device: String, secret: String, phoneId: String) : HandoffLocal {
        override val name = "Bedroom TV"
        override val isTv = true
        val states = CopyOnWriteArrayList<FollowState>()
        private val secrets = mutableMapOf(phoneId to secret)

        override fun secretFor(device: String): String? = secrets[device]
        override fun savePairing(device: String, name: String, secret: String) { secrets[device] = secret }
        override fun forget(device: String) { secrets.remove(device) }
        override fun showCode(code: String?, from: String) = Unit
        override fun snapshot(): HandoffSnapshot? = null
        override fun takeOver(s: HandoffSnapshot, from: String): String? = null
        override fun stepAside() = Unit
        override fun followStart(from: String): String? = null
        override fun follow(link: HLink, first: FollowState, from: String) {
            states += first
            while (true) {
                when (val m = link.read() ?: break) {
                    is HMsg.FollowNow -> states += m.state
                    is HMsg.FollowEnd -> break
                    else -> Unit
                }
            }
        }
    }

    private fun waitFor(what: String, timeoutMs: Long = 15_000, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!ok()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Before fun setUp() {
        service = Robolectric.buildService(PlaybackService::class.java).create().also {
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @After fun tearDown() {
        c.cast.disconnect(keepPlaying = true)
        c.handoff.forget(tvId)
        c.videoSync.forget(song1.id, videoId1)
        runCatching { server?.close() }
        serverThread?.join(2_000)
        service?.let { runCatching { it.destroy() } }
        service = null
        PlaybackServices.running = null
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun handoffFromMusicVideoModeExitsVideoSynchronouslyAndKeepsSongAndAudioPosition() {
        val svc = service!!.get()
        // Video has a 10 s intro ahead of the album song: video 25 s == song 15 s.
        app.getSharedPreferences("video_sync", Context.MODE_PRIVATE)
            .edit().putLong("${song1.id}|$videoId1", 10_000L).commit()

        val secret = LinkKeys.hex(LinkKeys.nonce() + LinkKeys.nonce())
        c.handoff.savePairing(tvId, "Bedroom TV", secret)
        val tv = RecordingTv(tvId, secret, c.handoff.device)
        val srv = ServerSocket(0, 5, InetAddress.getLoopbackAddress()).also { server = it }
        serverThread = thread {
            runCatching { srv.accept().use { s -> HLink(s).use { HandoffPeer(tv).serve(it) } } }
        }

        // Queue with song1 in music-video mode at video position 25_000 ms (paused so time doesn't drift).
        svc.player.setMediaItems(
            listOf(song0.toMediaItem(), song1.toMediaItem(videoId1), song2.toMediaItem()),
            /* startIndex= */ 1,
            /* startPositionMs= */ 25_000L,
        )
        svc.player.playWhenReady = false
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(videoId1, svc.player.currentMediaItem?.videoModeId)

        val device = PrismDevice(
            name = "Bedroom TV",
            host = "127.0.0.1",
            port = srv.localPort,
            id = tvId,
            key = tvId,
            paired = true,
            tv = true,
        )
        c.cast.connectTv(device)
        waitFor("casting to Prism TV and resync received") {
            c.cast.state.value is CastState.Casting && tv.states.size >= 2
        }
        // Let any posted main-looper tasks run to verify no delayed async setVideoMode(false) fires extra FollowNow.
        repeat(10) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(25)
        }

        // Phone player exited video mode synchronously, kept song1 at index 1, and engaged audio-off + prepare gate.
        assertEquals(1, svc.player.currentMediaItemIndex)
        assertEquals(song1.id, svc.player.currentMediaItem?.mediaId)
        assertNull("phone must leave video mode before casting settles", svc.player.currentMediaItem?.videoModeId)
        assertTrue(C.TRACK_TYPE_AUDIO in svc.player.trackSelectionParameters.disabledTrackTypes)
        assertTrue(c.cast.prepareGate.isGated)

        // Both FollowStart (seq 1) and resync FollowNow (seq 2) name song1 at audio-synced position (~15_000 ms),
        // with no spurious extra state seeking back to 0 or jumping to another song.
        assertEquals("expected only FollowStart + resync FollowNow, got ${tv.states}", 2, tv.states.size)
        for (st in tv.states) {
            assertEquals("TV must receive song1, not another song", song1.id, st.songs.getOrNull(st.index)?.id)
            assertEquals("TV seekTo must be audio-synced (~15 s), not video time (25 s) or 0", 15_000L, st.seekTo)
        }
    }
}
