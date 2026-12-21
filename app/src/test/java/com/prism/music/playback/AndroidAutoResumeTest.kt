package com.prism.music.playback

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

/**
 * 1.8.9.5 (I203, #741): Android Auto didn't bring back the last song after reconnecting. The service comes up for the car,
 * the car asks to resume ([MediaLibraryService.MediaLibrarySession.Callback.onPlaybackResumption]), and the queue saved
 * before must be what it gets; and a service that ends because the car went away must not leave an empty queue behind.
 */
@RunWith(RobolectricTestRunner::class)
class AndroidAutoResumeTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private var service: ServiceController<PlaybackService>? = null
    private val queueFile get() = File(app.filesDir, "queue.json")
    private val songs = (0 until 4).map { Song("car$it", "Car $it", durationSec = 200) }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun saved(index: Int = 2, positionMs: Long = 61_000) =
        InnerTube.json.encodeToString(SavedQueue.serializer(), SavedQueue(songs, index, positionMs, "Road trip"))

    @Before fun setUp() {
        queueFile.delete()
        File(app.filesDir, "queue-place.json").delete()
    }

    @After fun tearDown() {
        service?.let { runCatching { it.destroy() } }
        service = null
        PlaybackServices.running = null
        queueFile.delete()
        File(app.filesDir, "queue-place.json").delete()
        idle()
    }

    private fun startService(): PlaybackService {
        val s = Robolectric.buildService(PlaybackService::class.java).create()
        service = s
        idle()
        return s.get()
    }

    private fun callback(s: PlaybackService) =
        Class.forName(PlaybackService::class.java.name + "\$LibraryCallback")
            .getDeclaredConstructor(PlaybackService::class.java).apply { isAccessible = true }
            .newInstance(s) as MediaLibraryService.MediaLibrarySession.Callback

    /** The car (Android Auto's own package) asks the restarted service to resume: it gets the saved queue and place. */
    @Test fun theCarsResumeGetsTheSavedQueueAndPosition() {
        queueFile.writeText(saved())
        val s = startService()
        val gearhead = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
            "com.google.android.projection.gearhead", 1, 1, 0, 0, false, Bundle.EMPTY, true,
        )
        val session = s.onGetSession(gearhead)!!
        val asked = callback(s).onPlaybackResumption(session, gearhead, true)
        val until = System.currentTimeMillis() + 15_000
        while (!asked.isDone) {
            assertTrue("timed out waiting for the resume", System.currentTimeMillis() < until)
            idle(); Thread.sleep(20)
        }
        val r = asked.get()
        assertEquals(songs.map { it.id }, r.mediaItems.map { it.mediaId })
        assertEquals(2, r.startIndex)
        assertEquals(61_000L, r.startPositionMs)
        assertTrue(r.startPositionMs != C.TIME_UNSET)
    }

    /**
     * The car started the service, nothing was restored or played, then the car left and the service ended: its last
     * save used to write an empty queue over the saved one, so the next reconnect found nothing.
     */
    @Test fun aServiceThatEndsEmptyKeepsTheSavedQueue() {
        startService()
        // The queue as the last run left it, arriving after this service came up empty.
        queueFile.writeText(saved())
        service!!.destroy()
        service = null
        PlaybackServices.running = null
        idle()
        val after = InnerTube.json.decodeFromString(SavedQueue.serializer(), queueFile.readText())
        assertEquals(songs.map { it.id }, after.songs.map { it.id })
        assertEquals(2, after.index)
    }

    /** Second read: a queue the listener cleared right before the service ends is saved cleared (not brought back). */
    @Test fun aQueueClearedByTheListenerStaysCleared() {
        val s = startService()
        s.player.setMediaItems(songs.map { it.toMediaItem() }, 1, 7_000)
        idle()
        s.player.clearMediaItems()
        service!!.destroy()
        service = null
        PlaybackServices.running = null
        idle()
        val after = InnerTube.json.decodeFromString(SavedQueue.serializer(), queueFile.readText())
        assertEquals(emptyList<String>(), after.songs.map { it.id })
    }

    /** A queue that was played and then ended with the service is still saved as it was (the usual path). */
    @Test fun aServiceThatPlayedSavesItsQueueWhenItEnds() {
        val s = startService()
        s.player.setMediaItems(songs.map { it.toMediaItem() }, 1, 7_000)
        idle()
        service!!.destroy()
        service = null
        PlaybackServices.running = null
        idle()
        val after = InnerTube.json.decodeFromString(SavedQueue.serializer(), queueFile.readText())
        assertEquals(songs.map { it.id }, after.songs.map { it.id })
        assertEquals(1, after.index)
    }

    // ------------------------------------------------------------ #741: a car connecting to a restored, idle queue

    private val gearhead get() = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "com.google.android.projection.gearhead", 1, 1, 0, 0, false, Bundle.EMPTY, true,
    )

    /** The phone online (a network with internet) or offline (no network), as [com.prism.music.data.NetworkState] reads it. */
    private fun online(on: Boolean) {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val shadow = shadowOf(cm)
        if (!on) { shadow.setDefaultNetworkActive(false); shadow.setActiveNetworkInfo(null); return }
        val caps = ShadowNetworkCapabilities.newInstance()
        shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        shadowOf(caps).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        shadow.setNetworkCapabilities(cm.activeNetwork, caps)
    }

    /** The restart's state, as in felipeleon73's log: the saved queue on the player at its place, never got ready. */
    private fun restarted(): PlaybackService {
        queueFile.writeText(saved())
        val s = startService()
        assertEquals(Player.STATE_IDLE, s.player.playbackState)
        assertEquals("car2", s.player.currentMediaItem?.mediaId)
        return s
    }

    private fun connect(s: PlaybackService, controller: MediaSession.ControllerInfo) {
        val session = s.onGetSession(controller)!!
        callback(s).onConnect(session, controller)
    }

    /**
     * #741: after a restart the car connected and showed nothing to resume (an idle player is the legacy STATE_NONE). Now
     * the restored song is got ready for it, paused, at its place.
     */
    @Test fun aRestoredQueueIsReadyForTheCarWhenItConnects() {
        online(true)
        val s = restarted()
        connect(s, gearhead)
        // Straight away, before the car reads the session: no longer idle, and nothing plays.
        assertNotEquals(Player.STATE_IDLE, s.player.playbackState)
        assertFalse(s.player.playWhenReady)
        assertEquals("car2", s.player.currentMediaItem?.mediaId)
        assertEquals(2, s.player.currentMediaItemIndex)
        assertEquals(61_000L, s.player.currentPosition)
        // However its loading goes here (no real stream for "car2"), nothing starts or moves on by itself.
        idle()
        assertFalse(s.player.playWhenReady)
        assertFalse(s.player.isPlaying)
        assertEquals("car2", s.player.currentMediaItem?.mediaId)
    }

    /** Offline when the car connects: the restored song isn't got ready (its stream couldn't be had), and stays put. */
    @Test fun offlineTheCarConnectingLeavesTheRestoredQueueAsItWas() {
        online(false)
        val s = restarted()
        connect(s, gearhead)
        idle()
        assertEquals(Player.STATE_IDLE, s.player.playbackState)
        assertFalse(s.player.playWhenReady)
        assertEquals("car2", s.player.currentMediaItem?.mediaId)
        assertEquals(61_000L, s.player.currentPosition)
    }

    /**
     * The car's getting-ready fails (here: the next song couldn't be had, the error that otherwise moves on and plays at
     * once): the restored song stays current, paused.
     */
    @Test fun anErrorWhileGettingReadyForTheCarDoesntPlayOrSkip() {
        online(true)
        val s = restarted()
        connect(s, gearhead)
        assertNotEquals(Player.STATE_IDLE, s.player.playbackState)
        val failed = PlaybackException(
            "Source error", com.prism.music.data.stream.SongStreamException("car3", "no stream"),
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
        )
        s.onPlayerError(failed)
        assertFalse(s.player.playWhenReady)
        assertEquals("car2", s.player.currentMediaItem?.mediaId)
        assertEquals(2, s.player.currentMediaItemIndex)
    }

    /** Prism's own screens (and other apps) connecting don't get a restored queue ready: no loading on a plain restart. */
    @Test fun aPhoneControllerConnectingLeavesTheRestoredQueueIdle() {
        online(true)
        val s = restarted()
        for (pkg in listOf(app.packageName, "com.android.systemui")) {
            connect(s, MediaSession.ControllerInfo.createTestOnlyControllerInfo(pkg, 1, 1, 0, 0, false, Bundle.EMPTY, pkg == app.packageName))
        }
        idle()
        assertEquals(Player.STATE_IDLE, s.player.playbackState)
        assertFalse(s.player.playWhenReady)
        assertEquals("car2", s.player.currentMediaItem?.mediaId)
    }

    /** A car connecting to a service with nothing restored stays idle, and nothing breaks. */
    @Test fun aCarConnectingWithNoQueueStaysIdle() {
        online(true)
        val s = startService()
        connect(s, gearhead)
        idle()
        assertEquals(Player.STATE_IDLE, s.player.playbackState)
        assertEquals(0, s.player.mediaItemCount)
    }
}
