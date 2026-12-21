package com.prism.music.playback

import android.os.Bundle
import android.os.Looper
import androidx.media3.session.MediaSession
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/**
 * #569: Prism closed and the music stopped. Two of the per-icon playback services (PlaybackServices.kt) were alive in one
 * process, both built a media session with Media3's default id "", and the second one's onCreate threw "Session ID must
 * be unique", which killed the process. Now each variant's session has its own id, and a second variant started beside
 * a running one makes no second player: it stops itself, and takes over only once the first one has gone.
 */
@RunWith(RobolectricTestRunner::class)
class TwoPlaybackServicesTest {
    private val made = mutableListOf<ServiceController<out PlaybackService>>()

    private fun <T : PlaybackService> start(cls: Class<T>): ServiceController<T> =
        Robolectric.buildService(cls).also { made += it }.create().also { shadowOf(Looper.getMainLooper()).idle() }

    private fun destroy(s: ServiceController<out PlaybackService>) {
        s.destroy()
        made.remove(s)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private val someone = MediaSession.ControllerInfo.createTestOnlyControllerInfo(
        "com.example.controller", 1, 1, 0, 0, false, Bundle.EMPTY, true,
    )

    @After fun tearDown() {
        made.reversed().forEach { runCatching { it.destroy() } }
        made.clear()
        PlaybackServices.running = null
    }

    @Test fun aSecondVariantBesideARunningOneDoesNotCloseTheApp() {
        val first = start(PlaybackService::class.java)
        // Before the fix: IllegalStateException "Session ID must be unique. ID=" from MediaSession's constructor.
        val second = start(PlaybackServiceWave::class.java)

        assertEquals("the first one stays the one playing", PlaybackService::class.java, PlaybackServices.running)
        assertNull("no second player or session for anyone who connects to the second", second.get().onGetSession(someone))
        assertTrue("the second one stops itself", shadowOf(second.get()).isStoppedBySelf)
        assertSame("the app's player is still the first one's", first.get().player, PlaybackServices.playerForTest)
        assertNotNull(first.get().onGetSession(someone))

        // It goes without taking anything of the first one's with it.
        destroy(second)
        assertEquals(PlaybackService::class.java, PlaybackServices.running)
        assertSame(first.get().player, PlaybackServices.playerForTest)
        destroy(first)
        assertNull(PlaybackServices.running)
    }

    /**
     * A media button reaching the newly enabled icon's service while the old one plays starts it as a foreground service.
     * Without a session Media3 never went to the foreground, and Android would close Prism for that (#569, second way).
     */
    @Test fun aSecondVariantStartedByAMediaButtonGoesToTheForegroundAndLeaves() {
        start(PlaybackService::class.java)
        val second = start(PlaybackServiceWave::class.java)
        val button = android.content.Intent(android.content.Intent.ACTION_MEDIA_BUTTON)
            .putExtra(android.content.Intent.EXTRA_KEY_EVENT, android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_MEDIA_PLAY))
        second.get().onStartCommand(button, 0, 7)
        shadowOf(Looper.getMainLooper()).idle()
        val shadow = shadowOf(second.get())
        assertEquals("it went to the foreground, with its own notification", 1569, shadow.lastForegroundNotificationId)
        assertTrue("and left it", shadow.isForegroundStopped)
        assertTrue(shadow.isStoppedBySelf)
        assertEquals("the first one still plays", PlaybackService::class.java, PlaybackServices.running)
    }

    @Test fun eachVariantsSessionHasItsOwnId() {
        val first = start(PlaybackServiceGold::class.java)
        assertEquals(PlaybackServiceGold::class.java.name, first.get().onGetSession(someone)?.id)
    }

    @Test fun theSecondTakesOverOnceTheFirstHasGone() {
        val first = start(PlaybackService::class.java)
        val second = start(PlaybackServiceWave::class.java)
        destroy(first)
        assertNull(PlaybackServices.running)

        // Someone connects to the second one again (Prism itself, once the first one has gone): it plays now.
        val session = second.get().onGetSession(someone)
        assertNotNull(session)
        assertEquals(PlaybackServiceWave::class.java, PlaybackServices.running)
        assertSame(second.get().player, PlaybackServices.playerForTest)
        destroy(second)
        assertNull(PlaybackServices.running)
    }
}
