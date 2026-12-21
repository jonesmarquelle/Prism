package com.prism.music

import android.app.Service
import android.content.Intent
import com.prism.music.download.PrismDownloadService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config

/**
 * #631 (1.8.9): starting [PrismDownloadService] with a null intent (system restart) or while Prism isn't visible must
 * hold downloads, stop cleanly without calling `startForeground`, and return [Service.START_NOT_STICKY].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = PrismApp::class)
class PrismDownloadServiceBackgroundTest {
    private val app get() = RuntimeEnvironment.getApplication() as PrismApp

    @Before fun setBackground() {
        app.container.visible.value = false
    }

    @After fun tearDown() {
        app.container.visible.value = false
    }

    @Test fun nullIntentWhileNotVisibleStopsWithoutForeground() {
        val controller = Robolectric.buildService(PrismDownloadService::class.java)
        val service = controller.create().get()
        val result = service.onStartCommand(null, 0, 1)
        assertEquals(Service.START_NOT_STICKY, result)
        val shadow = Shadows.shadowOf(service)
        assertTrue("service should stop itself when started in background", shadow.isStoppedBySelf)
        assertNull("must not call startForeground while app isn't visible", shadow.lastForegroundNotification)
        controller.destroy()
    }

    /**
     * 1.8.9 review: the service drops what it's sent while Prism is out of sight, so a removal from the background
     * (Smart Downloads tidying up) mustn't be sent to it, or it's lost. It goes to the manager; on screen, the service.
     */
    @Test fun aRemovalOutOfSightDoesntGoThroughTheService() {
        val shadowApp = Shadows.shadowOf(app)
        while (shadowApp.nextStartedService != null) Unit
        app.container.downloads.remove("abcdefghijk", byListener = false)
        assertNull("out of sight: no service start (it would drop the removal)", shadowApp.nextStartedService)
        app.container.visible.value = true
        app.container.downloads.remove("abcdefghijk", byListener = false)
        assertEquals(PrismDownloadService::class.java.name, shadowApp.nextStartedService?.component?.className)
    }

    @Test fun nonNullIntentWhileNotVisibleStopsWithoutForeground() {
        val intent = Intent(app, PrismDownloadService::class.java)
        val controller = Robolectric.buildService(PrismDownloadService::class.java, intent)
        val service = controller.create().get()
        val result = service.onStartCommand(intent, 0, 2)
        assertEquals(Service.START_NOT_STICKY, result)
        val shadow = Shadows.shadowOf(service)
        assertTrue("service should stop itself when app isn't visible", shadow.isStoppedBySelf)
        assertNull("must not call startForeground while app isn't visible", shadow.lastForegroundNotification)
        controller.destroy()
    }

    /** N3: an add sent while Prism was on screen, reaching the service after it left, still gets to the manager. */
    @Test fun anAddIntentAfterLeavingTheScreenStillReachesTheManager() {
        val request = androidx.media3.exoplayer.offline.DownloadRequest.Builder("n3-add", android.net.Uri.parse("https://example.invalid/n3.mp3")).build()
        val intent = androidx.media3.exoplayer.offline.DownloadService.buildAddDownloadIntent(app, PrismDownloadService::class.java, request, false)
        val controller = Robolectric.buildService(PrismDownloadService::class.java, intent)
        val service = controller.create().get()
        try {
            service.onStartCommand(intent, 0, 3)
            val manager = app.container.downloads.manager
            val end = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < end && manager.currentDownloads.none { it.request.id == "n3-add" }) {
                Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }
            assertTrue("the request reached the manager", manager.currentDownloads.any { it.request.id == "n3-add" })
            assertNull(Shadows.shadowOf(service).lastForegroundNotification)
        } finally {
            controller.destroy()
        }
    }

    /** N3: holding at once (the service starting out of sight) leaves a running download alone; with none running it holds. */
    @Test fun holdingNowLeavesARunningDownloadAlone() {
        val repo = app.container.downloads
        val running = androidx.media3.exoplayer.offline.Download.STATE_DOWNLOADING
        val queued = androidx.media3.exoplayer.offline.Download.STATE_QUEUED
        assertTrue("nothing running: hold", repo.shouldHold(false, emptyList()))
        assertTrue("only queued ones: hold", repo.shouldHold(false, listOf(queued)))
        assertTrue("one is downloading: don't pause it", !repo.shouldHold(false, listOf(queued, running)))
        assertTrue("already held: nothing more to do", !repo.shouldHold(true, emptyList()))
    }
}
