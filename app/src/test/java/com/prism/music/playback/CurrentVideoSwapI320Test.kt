package com.prism.music.playback

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Looper
import androidx.media3.common.Player
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.meta.PairSource
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.TapSong
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * I320 (#588, 1.8.9.6): "This Is America" (VYOjWnS4cMY) and "Smack That" (bKDdT_nyP54) already match their studio
 * tracks in [com.prism.music.data.innertube.YouTubeMusic.songForVideo], yet still played the music video's sound
 * when jumped to in a queue (skip/queue tap) or tapped with "Plays it now, keeps your queue":
 * - [PlaybackService] only swapped the *next* item ([songForNextVideo]), never a music video that became current;
 * - [PlayerConnection.playTapped] with [TapSong.KEEPS_THE_QUEUE] inserted the raw video and skipped straight to it.
 */
@RunWith(RobolectricTestRunner::class)
class CurrentVideoSwapI320Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var serviceCtrl: ServiceController<PlaybackService>? = null

    private val opener = Song("s0", "Opener", listOf(ArtistRef("Artist")), durationSec = 200)
    private val thisIsAmericaVideo = Song("VYOjWnS4cMY", "This Is America (Official Video)", listOf(ArtistRef("Childish Gambino")), durationSec = 245, isVideo = true)
    private val thisIsAmericaSong = Song("3P3w9Y50cxU", "This Is America", listOf(ArtistRef("Childish Gambino")), AlbumRef("This Is America"), durationSec = 226)
    private val smackThatVideo = Song("bKDdT_nyP54", "Smack That (feat. Eminem)", listOf(ArtistRef("Akon")), durationSec = 252, isVideo = true)
    private val smackThatSong = Song("5HZ7QBnMX34", "Smack That (feat. Eminem)", listOf(ArtistRef("Akon")), AlbumRef("Konvicted"), durationSec = 213)
    private val playlist = QueueSource(QueueKind.PLAYLIST, "Mix", originId = "PL588")

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    private fun online(on: Boolean) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val shadow = shadowOf(cm)
        if (!on) { shadow.setDefaultNetworkActive(false); shadow.setActiveNetworkInfo(null); return }
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadow.setNetworkCapabilities(cm.activeNetwork, caps)
    }

    private fun startService(): PlaybackService {
        val ctrl = Robolectric.buildService(PlaybackService::class.java).create()
        serviceCtrl = ctrl
        idle()
        return ctrl.get()
    }

    private fun waitForMediaId(player: Player, wanted: String, timeoutMs: Long = 3_000): String? {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            idle()
            if (player.currentMediaItem?.mediaId == wanted) return wanted
            Thread.sleep(20)
        }
        return player.currentMediaItem?.mediaId
    }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        online(true)
        c.plays.learn(thisIsAmericaVideo.id, thisIsAmericaSong, PairSource.VIDEO_MATCH)
        c.plays.learn(smackThatVideo.id, smackThatSong, PairSource.VIDEO_MATCH)
    }

    @After fun tearDown() {
        serviceCtrl?.let { runCatching { it.destroy() } }
        serviceCtrl = null
        PlaybackServices.running = null
        c.player.testPlayer = null
        runBlocking { c.settings.editNow { it.clear() } }
        idle()
    }

    @Test fun jumpingToAMusicVideoInQueueSwapsCurrentItemToItsSong() {
        c.settings.setRadioSongsOnly(true)
        c.settings.setSongsEverywhere(true)
        settled { it.radioSongsOnly && it.songsEverywhere }
        val svc = startService()
        c.player.attach(svc)
        idle()

        // Start on opener, then jump directly past track 1 to index 2 ("This Is America" MV).
        svc.player.setMediaItems(listOf(opener.toMediaItem(), smackThatVideo.toMediaItem(), thisIsAmericaVideo.toMediaItem()), 0, 0)
        c.queue.source.value = playlist
        idle()

        c.player.skipTo(2)
        idle()
        assertEquals("3P3w9Y50cxU", waitForMediaId(svc.player, "3P3w9Y50cxU"))
        assertEquals("VYOjWnS4cMY", c.queue.counterparts["3P3w9Y50cxU"])
    }

    @Test fun videoModeItemIsNotSwappedBackToAudio() {
        c.settings.setRadioSongsOnly(true)
        c.settings.setSongsEverywhere(true)
        settled { it.radioSongsOnly && it.songsEverywhere }
        val svc = startService()
        c.player.attach(svc)
        idle()

        // Explicitly opened in video mode (videoModeId != null): must stay as the video.
        svc.player.setMediaItems(listOf(opener.toMediaItem(), thisIsAmericaVideo.toMediaItem(thisIsAmericaVideo.id)), 0, 0)
        c.queue.source.value = playlist
        idle()

        c.player.skipTo(1)
        idle()
        Thread.sleep(150)
        idle()
        assertEquals("VYOjWnS4cMY", svc.player.currentMediaItem?.mediaId)
    }

    @Test fun tapSongKeepsTheQueueSwapsKnownVideoForItsSong() {
        c.settings.setRadioSongsOnly(true)
        c.settings.setSongsEverywhere(true)
        c.settings.setTapSong(TapSong.KEEPS_THE_QUEUE)
        settled { it.radioSongsOnly && it.songsEverywhere && it.behavior.tapSong == TapSong.KEEPS_THE_QUEUE }
        val svc = startService()
        c.player.attach(svc)
        idle()

        svc.player.setMediaItems(listOf(opener.toMediaItem(), Song("s1", "After").toMediaItem()), 0, 0)
        c.queue.source.value = playlist
        idle()

        c.player.playTapped(listOf(smackThatVideo), 0, playlist)
        idle()
        assertEquals("5HZ7QBnMX34", waitForMediaId(svc.player, "5HZ7QBnMX34"))
        assertEquals("bKDdT_nyP54", c.queue.counterparts["5HZ7QBnMX34"])
    }

    @Test fun aGuestInAListenTogetherSessionKeepsTheVideo() {
        c.settings.setRadioSongsOnly(true)
        c.settings.setSongsEverywhere(true)
        settled { it.radioSongsOnly && it.songsEverywhere }
        val svc = startService()
        c.player.attach(svc)
        idle()
        c.queue.followingHost = true
        try {
            svc.player.setMediaItems(listOf(opener.toMediaItem(), Song("s1", "After").toMediaItem(), thisIsAmericaVideo.toMediaItem()), 0, 0)
            c.queue.source.value = playlist
            idle()
            c.player.skipTo(2)
            idle()
            Thread.sleep(2_500)
            idle()
            assertEquals("VYOjWnS4cMY", svc.player.currentMediaItem?.mediaId)
        } finally { c.queue.followingHost = false }
    }

    @Test fun tappedVideoFurtherDownTheQueueIsNotLeftToPlayAgain() {
        c.settings.setRadioSongsOnly(true)
        c.settings.setSongsEverywhere(true)
        c.settings.setTapSong(TapSong.KEEPS_THE_QUEUE)
        settled { it.radioSongsOnly && it.songsEverywhere && it.behavior.tapSong == TapSong.KEEPS_THE_QUEUE }
        val svc = startService()
        c.player.attach(svc)
        idle()
        val after = Song("s1", "After")
        svc.player.setMediaItems(listOf(opener.toMediaItem(), after.toMediaItem(), smackThatVideo.toMediaItem()), 0, 0)
        c.queue.source.value = playlist
        idle()

        c.player.playTapped(listOf(smackThatVideo), 0, playlist)
        idle()
        assertEquals("5HZ7QBnMX34", waitForMediaId(svc.player, "5HZ7QBnMX34"))
        val ids = (0 until svc.player.mediaItemCount).map { svc.player.getMediaItemAt(it).mediaId }
        assertEquals(listOf("s0", "5HZ7QBnMX34", "s1"), ids)
    }
}
