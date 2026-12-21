package com.prism.music.playback

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.connect.CastState
import com.prism.music.connect.Describe
import com.prism.music.connect.FakeRenderer
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController

/**
 * 1.8.9 (I84): Mix's [PlaybackService.scanAhead] does nothing while casting, and starting cast cancels any scan job
 * already waiting, so the phone doesn't download whole songs to scan them while a TV or speaker plays.
 */
@RunWith(RobolectricTestRunner::class)
class CastScanAheadTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var service: ServiceController<PlaybackService>? = null
    private lateinit var fake: FakeRenderer
    private var prevNormalize = false

    private fun song(id: String) = Song(id, "Song $id", listOf(ArtistRef("Artist", null)), durationSec = 200)

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 15_000
        while (!ok()) {
            assertTrue("timed out waiting for $what", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    @Before fun setUp() {
        prevNormalize = c.settings.current.normalize
        c.settings.setNormalize(true)
        waitFor("normalize enabled") { c.settings.current.normalize }
        fake = FakeRenderer()
        service = Robolectric.buildService(PlaybackService::class.java).create().also {
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    @After fun tearDown() {
        c.cast.disconnect(keepPlaying = true)
        service?.let { runCatching { it.destroy() } }
        service = null
        PlaybackServices.running = null
        fake.close()
        c.settings.setNormalize(prevNormalize)
        waitFor("normalize restored") { c.settings.current.normalize == prevNormalize }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun scanAheadDoesNothingWhileCastingAndCancelsOnCastStart() {
        val svc = service!!.get()
        val a = song("scan_a_1234").toMediaItem()
        val b = song("scan_b_1234").toMediaItem()
        // Keep the player paused (not under way) so scanAhead stays suspended in untilUnderWay without hitting network.
        svc.player.setMediaItems(listOf(a, b))
        shadowOf(Looper.getMainLooper()).idle()

        // Not casting: scanAhead schedules work.
        svc.scanAhead(a, b)
        assertTrue("expected scanAhead to schedule when not casting", svc.isScanScheduled)

        // Start casting: beforeCasting cancels the pending scan job.
        val r = Describe.fetch(c.http, fake.location)!!
        c.cast.connect(r)
        waitFor("casting") { c.cast.state.value is CastState.Casting }
        assertFalse("expected beforeCasting to cancel any running scanAhead job", svc.isScanScheduled)

        // Calling scanAhead while casting must return early and schedule nothing.
        svc.scanAhead(a, b)
        assertFalse("expected scanAhead to do nothing while casting", svc.isScanScheduled)

        // Stopping cast allows scanAhead to schedule again.
        c.cast.disconnect(keepPlaying = true)
        shadowOf(Looper.getMainLooper()).idle()
        svc.scanAhead(a, b)
        assertTrue("expected scanAhead to work again after casting stops", svc.isScanScheduled)
    }
}
