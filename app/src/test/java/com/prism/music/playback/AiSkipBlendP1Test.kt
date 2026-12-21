package com.prism.music.playback

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.foryou.AiSongs
import com.prism.music.data.innertube.AiArtistList
import com.prism.music.data.model.Song
import kotlinx.coroutines.Job
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File
import java.time.Duration

/**
 * 1.9.0 check P1: "Skip AI-made songs" asked for YouTube's label only when a song came on by itself at the last one's end.
 * A crossfade or Mix hand-over moves the player with a seek, so with Crossfade on no radio song was ever checked. Now it
 * is, the song passed over only once the blend is over, and a song the listener picked or lined up is never asked about.
 * The service with its real player; the hand-over is the engine's own flag around a seek (MixBlendTest checks the engine's
 * side of it).
 */
@RunWith(RobolectricTestRunner::class)
class AiSkipBlendP1Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var ctrl: ServiceController<PlaybackService>? = null
    private val asked = mutableListOf<String>()
    private var before: AiSongs? = null
    private val songs = listOf("seed", "ai1", "human", "ai2").map { Song(it, it, durationSec = 200) }

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    private fun clean() {
        File(app.filesDir, "queue.json").delete()
        File(app.filesDir, "queue-place.json").delete()
        c.queue.source.value = QueueSource(QueueKind.OTHER, "")
        c.queue.autoplayStart.value = -1
        c.queue.userQueued.value = emptySet()
    }

    @Before fun setUp() {
        clean()
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        before = c.exclusions.aiSongs
        c.exclusions.aiSongs = AiSongs({ true }, { AiArtistList.EMPTY }, { emptyList() }, { id -> asked += id; id.startsWith("ai") })
    }

    @After fun tearDown() {
        c.exclusions.aiSongs = before
        ctrl?.let { runCatching { it.destroy() } }
        ctrl = null
        PlaybackServices.running = null
        clean()
        idle()
    }

    private fun mixField(s: PlaybackService, name: String) = MixEngine::class.java.getDeclaredField(name).apply { isAccessible = true } to
        PlaybackService::class.java.getDeclaredField("mix").apply { isAccessible = true }.get(s) as MixEngine

    private fun phase(s: PlaybackService, name: String) = mixField(s, "phase").let { (f, mix) ->
        f.set(mix, f.type.enumConstants!!.first { it.toString() == name })
    }

    /** A radio on its first song; the engine's own loop is stopped, so its step is what the test says. */
    private fun radio(): PlaybackService {
        val made = Robolectric.buildService(PlaybackService::class.java).create()
        ctrl = made
        idle()
        val s = made.get()
        s.player.setMediaItems(songs.map { it.toMediaItem() }, 0, 0)
        c.queue.source.value = QueueSource(QueueKind.RADIO, "Radio")
        mixField(s, "loop").let { (f, mix) -> (f.get(mix) as Job).cancel() }
        idle()
        asked.clear()
        return s
    }

    /** What the engine does at a hand-over: says so, and seeks. */
    private fun handOver(s: PlaybackService, to: Int) {
        val (flag, mix) = mixField(s, "handingOver")
        phase(s, "BLENDING")
        flag.set(mix, true)
        try { s.player.seekTo(to, 0L) } finally { flag.set(mix, false) }
    }

    @Test fun aRadioSongReachedByABlendIsCheckedAndPassedOverOnceTheBlendIsOver() {
        val s = radio()
        handOver(s, 1)
        idle(3_000)
        assertEquals("asked once, as it comes in", listOf("ai1"), asked.toList())
        assertEquals("the blend isn't cut", "ai1", s.player.currentMediaItem?.mediaId)
        phase(s, "SETTLING")
        idle(3_000)
        assertEquals("nor while the tempo settles", "ai1", s.player.currentMediaItem?.mediaId)
        phase(s, "IDLE")
        idle(1_000)
        assertEquals("human", s.player.currentMediaItem?.mediaId)
        assertEquals("the one it moves on to is checked too", listOf("ai1", "human"), asked.toList())
    }

    @Test fun aSongWithoutTheLabelPlaysOnAfterTheBlend() {
        val s = radio()
        handOver(s, 2)
        idle(1_000)
        phase(s, "IDLE")
        idle(1_000)
        assertEquals(listOf("human"), asked.toList())
        assertEquals("human", s.player.currentMediaItem?.mediaId)
    }

    @Test fun aSongTheListenerSkipsToIsNeverAskedAbout() {
        val s = radio()
        s.player.seekTo(1, 0L)
        idle(1_000)
        assertTrue(asked.isEmpty())
        assertEquals("ai1", s.player.currentMediaItem?.mediaId)
    }

    @Test fun aSongTheListenerLinedUpIsNeverPassedOver() {
        val s = radio()
        c.queue.userQueued.value = setOf("ai1")
        handOver(s, 1)
        phase(s, "IDLE")
        idle(1_000)
        assertTrue(asked.isEmpty())
        assertEquals("ai1", s.player.currentMediaItem?.mediaId)
    }

    /** The listener skips on during the blend: nothing of the check moves the player afterwards. */
    @Test fun aSkipDuringTheBlendIsLeftAlone() {
        val s = radio()
        handOver(s, 1)
        idle(1_000)
        s.player.seekTo(3, 0L)
        phase(s, "IDLE")
        idle(1_000)
        assertEquals("ai2", s.player.currentMediaItem?.mediaId)
        assertEquals(listOf("ai1"), asked.toList())
    }
}
