package com.prism.music.playback

import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.view.KeyEvent
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionResult
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.model.Song
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.time.Duration

/**
 * I297 (1.8.9.6, #812): holding the car's next / previous skipped song after song. With "Hold next or previous in the
 * car to seek" on, the service seeks instead: a Bluetooth key's repeat ([MediaSession.Callback.onMediaButtonEvent]), and
 * Android Auto's next / previous coming again within 400 ms ([MediaSession.Callback.onPlayerCommandRequest]). The
 * service harness is [AndroidAutoResumeTest]'s.
 */
@RunWith(RobolectricTestRunner::class)
class CarHoldSeekServiceTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var service: ServiceController<PlaybackService>? = null
    private val songs = (0 until 4).map { Song("hold$it", "Hold $it", durationSec = 200) }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun later(ms: Long) = ShadowSystemClock.advanceBy(Duration.ofMillis(ms))

    private fun clean() {
        File(app.filesDir, "queue.json").delete()
        File(app.filesDir, "queue-place.json").delete()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    @Before fun setUp() = clean()

    @After fun tearDown() {
        service?.let { runCatching { it.destroy() } }
        service = null
        PlaybackServices.running = null
        clean()
        idle()
    }

    private fun switch(on: Boolean) {
        c.settings.setCarHoldSeeks(on)
        runBlocking { withTimeout(10_000) { c.settings.flow.first { it.behavior.carHoldSeeks == on } } }
        assertEquals(on, c.settings.current.behavior.carHoldSeeks)
    }

    /** The service with the four songs, on the second at [positionMs], paused (never got ready: nothing plays here). */
    private fun started(positionMs: Long = 30_000): PlaybackService {
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        service = controller
        idle()
        val s = controller.get()
        s.player.setMediaItems(songs.map { it.toMediaItem() }, 1, positionMs)
        idle()
        return s
    }

    private fun callback(s: PlaybackService) =
        Class.forName(PlaybackService::class.java.name + "\$LibraryCallback")
            .getDeclaredConstructor(PlaybackService::class.java).apply { isAccessible = true }
            .newInstance(s) as MediaLibraryService.MediaLibrarySession.Callback

    private val gearhead = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "com.google.android.projection.gearhead", 1, 1, 0, 0, false, Bundle.EMPTY, true,
    )

    private val bluetooth = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "com.android.bluetooth", 2, 2, 0, 0, false, Bundle.EMPTY, true,
    )

    private fun keyIntent(code: Int, repeat: Int, action: Int = KeyEvent.ACTION_DOWN) =
        Intent(Intent.ACTION_MEDIA_BUTTON).putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(0, 0, action, code, repeat))

    /** A key event as Media3 hands it to Prism's callback: true when Prism handled it (Media3 then does nothing more). */
    private fun key(s: PlaybackService, code: Int, repeat: Int, action: Int = KeyEvent.ACTION_DOWN): Boolean {
        val session = s.onGetSession(bluetooth)!!
        return callback(s).onMediaButtonEvent(session, bluetooth, keyIntent(code, repeat, action))
    }

    private fun carCommand(s: PlaybackService, command: Int, from: MediaSession.ControllerInfo = gearhead): Int {
        val session = s.onGetSession(from)!!
        return callback(s).onPlayerCommandRequest(session, from, command)
    }

    @Test fun aHeldNextKeySeeksAndKeepsTheSongAFirstPressIsLeftToSkip() {
        switch(on = true)
        val s = started()
        assertFalse("a first press goes on to Media3, which skips", key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 0))
        assertEquals(30_000L, s.player.currentPosition)
        assertTrue("its repeat is a hold", key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 1))
        assertEquals(40_000L, s.player.currentPosition)
        assertEquals("hold1", s.player.currentMediaItem?.mediaId)
        assertTrue(key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 2))
        assertEquals(50_000L, s.player.currentPosition)
        assertFalse("never started", s.player.playWhenReady)
        // The release is left to Media3.
        assertFalse(key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 0, action = KeyEvent.ACTION_UP))
        assertEquals("hold1", s.player.currentMediaItem?.mediaId)
    }

    @Test fun aHeldPreviousKeySeeksBackNeverBelowTheStart() {
        switch(on = true)
        val s = started(positionMs = 14_000)
        key(s, KeyEvent.KEYCODE_MEDIA_PREVIOUS, repeat = 0)
        assertTrue(key(s, KeyEvent.KEYCODE_MEDIA_PREVIOUS, repeat = 1))
        assertEquals(4_000L, s.player.currentPosition)
        assertTrue(key(s, KeyEvent.KEYCODE_MEDIA_PREVIOUS, repeat = 2))
        assertEquals(0L, s.player.currentPosition)
        assertEquals("hold1", s.player.currentMediaItem?.mediaId)
        assertFalse(s.player.playWhenReady)
    }

    @Test fun switchOffAHeldKeyIsLeftAsBefore() {
        val s = started()
        assertFalse(c.settings.current.behavior.carHoldSeeks)
        assertFalse(key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 0))
        assertFalse(key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 1))
        assertEquals(30_000L, s.player.currentPosition)
    }

    /**
     * Fix after review: the notification's Next and Previous. Media3 1.11 sends each tap as `KeyEvent(ACTION_DOWN, code)`
     * with no release (PlaybackPendingIntentBuilder), through the service's start and Media3's own handling, from the
     * media notification controller. With the switch on, taps a second apart and taps 300 ms apart all skip.
     */
    @Test fun notificationTapsAlwaysSkip() {
        switch(on = true)
        val s = started()
        fun tap(code: Int) {
            // As the notification's pending intent carries it: a lone press, no repeat, no release.
            val intent = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(app.packageName)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, code))
            service!!.withIntent(intent).startCommand(0, 1)
            idle()
        }
        tap(KeyEvent.KEYCODE_MEDIA_NEXT)
        assertEquals("a tap skips", "hold2", s.player.currentMediaItem?.mediaId)
        later(1_000)
        tap(KeyEvent.KEYCODE_MEDIA_NEXT)
        assertEquals("a second tap a second later skips too", "hold3", s.player.currentMediaItem?.mediaId)
        later(300)
        tap(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        assertEquals("hold2", s.player.currentMediaItem?.mediaId)
        later(300)
        tap(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
        assertEquals("a quick double tap is two skips", "hold1", s.player.currentMediaItem?.mediaId)
        assertFalse(s.player.playWhenReady)
    }

    /** Fix after review: any other source that sends presses alone: two taps a second apart are both left to skip. */
    @Test fun pressesWithNoReleaseFromAnotherSourceSkip() {
        switch(on = true)
        val s = started()
        val remote = MediaSession.ControllerInfo.createTestOnlyControllerInfo("com.example.remote", 4, 4, 0, 0, false, Bundle.EMPTY, true)
        val session = s.onGetSession(remote)!!
        fun tap() = callback(s).onMediaButtonEvent(session, remote, keyIntent(KeyEvent.KEYCODE_MEDIA_NEXT, 0))
        assertFalse(tap())
        later(1_000)
        assertFalse("not \"still down\": this source never sent a release", tap())
        later(600)
        assertFalse(tap())
        assertEquals(30_000L, s.player.currentPosition)
    }

    /**
     * Fix after review: the hold's first press skips to a song still loading, whose length the player doesn't know yet.
     * The song's own length keeps the seek inside it; with no length at all, a forward hold stays (and doesn't skip).
     */
    @Test fun aSongStillLoadingUsesItsOwnLength() {
        switch(on = true)
        val s = started(positionMs = 195_000)
        assertTrue(s.player.duration <= 0)
        key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 0)
        assertTrue(key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 1))
        assertEquals("a second before the end of its 200 s", 199_000L, s.player.currentPosition)
        // A song with no length anywhere.
        s.player.setMediaItems(listOf(Song("nolength", "No length").toMediaItem()), 0, 20_000)
        idle()
        key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 0)
        assertTrue("taken (not a skip)", key(s, KeyEvent.KEYCODE_MEDIA_NEXT, repeat = 1))
        assertEquals("stays", 20_000L, s.player.currentPosition)
        assertTrue("back still works", key(s, KeyEvent.KEYCODE_MEDIA_PREVIOUS, repeat = 1))
        assertEquals(10_000L, s.player.currentPosition)
        assertEquals("nolength", s.player.currentMediaItem?.mediaId)
    }

    @Test fun twoCarNextsCloseTogetherTheSecondSeeks() {
        switch(on = true)
        val s = started()
        assertEquals("the first goes ahead (a skip)", SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_NEXT))
        later(300)
        assertEquals("the second, 300 ms on, is taken over", SessionResult.RESULT_INFO_SKIPPED, carCommand(s, Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(40_000L, s.player.currentPosition)
        assertEquals("hold1", s.player.currentMediaItem?.mediaId)
        later(300)
        assertEquals(SessionResult.RESULT_INFO_SKIPPED, carCommand(s, Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(50_000L, s.player.currentPosition)
        assertFalse("never started", s.player.playWhenReady)
        // Let go, then a press 600 ms later: a skip again.
        later(600)
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(50_000L, s.player.currentPosition)
    }

    @Test fun carNextsFarApartOrSwitchOffSkip() {
        val s = started()
        // Off: two nexts 300 ms apart both go ahead.
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_NEXT))
        later(300)
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(30_000L, s.player.currentPosition)
        // On: 600 ms apart, both go ahead.
        switch(on = true)
        later(1_000)
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_NEXT))
        later(600)
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_NEXT))
        assertEquals(30_000L, s.player.currentPosition)
        // Not a car (another app's next): never taken over.
        val widget = MediaSession.ControllerInfo.createTestOnlyControllerInfo("com.example.widget", 3, 3, 0, 0, false, Bundle.EMPTY, true)
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_NEXT, widget))
        later(100)
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_NEXT, widget))
        assertEquals(30_000L, s.player.currentPosition)
    }

    @Test fun aCarsHeldPreviousSeeksBackNeverBelowTheStart() {
        switch(on = true)
        val s = started(positionMs = 15_000)
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_SEEK_TO_PREVIOUS))
        later(250)
        assertEquals(SessionResult.RESULT_INFO_SKIPPED, carCommand(s, Player.COMMAND_SEEK_TO_PREVIOUS))
        assertEquals(5_000L, s.player.currentPosition)
        later(250)
        assertEquals(SessionResult.RESULT_INFO_SKIPPED, carCommand(s, Player.COMMAND_SEEK_TO_PREVIOUS))
        assertEquals(0L, s.player.currentPosition)
        assertEquals("hold1", s.player.currentMediaItem?.mediaId)
        // Other commands from the car are left alone.
        later(100)
        assertEquals(SessionResult.RESULT_SUCCESS, carCommand(s, Player.COMMAND_PLAY_PAUSE))
    }
}
