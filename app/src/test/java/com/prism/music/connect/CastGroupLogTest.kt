package com.prism.music.connect

import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.playback.AudioDiagnostics
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * 1.8.9.6 I269 (#793): casting to a Google speaker group writes "cast to a group" and the format streamed songs go as
 * into the playback log, so a report from someone whose group plays on one speaker shows it. One speaker doesn't.
 */
@RunWith(RobolectricTestRunner::class)
class CastGroupLogTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var player: ExoPlayer? = null
    private var fake: FakeCastDevice? = null
    private val log get() = File(app.filesDir, "diagnostics/audio.log")

    private val hooks = object : Cast.Hooks {
        override fun beforeCasting() = Unit
        override fun afterCasting() = Unit
        override fun remoteChanged() = Unit
        override fun phoneSoundChanged(here: Boolean) = Unit
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 20_000
        while (!ok()) {
            assertTrue("timed out waiting for $what (log: ${runCatching { log.readText() }.getOrDefault("none")})", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(20)
        }
    }

    private fun logText() = runCatching { log.readText() }.getOrDefault("")

    @Before fun setUp() {
        AudioDiagnostics.init(app)
        log.delete()
        AudioDiagnostics.setEnabled(true) { "test" }
    }

    @After fun tearDown() {
        c.cast.disconnect(keepPlaying = true)
        player?.let { c.cast.detach(it); it.release() }
        player = null
        fake?.close()
        AudioDiagnostics.setEnabled(false) { "" }
        shadowOf(Looper.getMainLooper()).idle()
    }

    /** Casts to [r] with an empty queue (nothing is sent), until the "casting to" line is in the log. */
    private fun castTo(r: Renderer) {
        val p = ExoPlayer.Builder(app).build().also { player = it }
        c.cast.attach(p, hooks)
        c.cast.connect(r)
        waitFor("casting") { c.cast.state.value is CastState.Casting }
        waitFor("the casting line") { "casting to" in logText() }
    }

    @Test fun aGroupSessionLogsItWithTheFormat() {
        val f = FakeCastDevice(fetch = false, tls = true).also { fake = it }
        castTo(f.renderer().copy(name = "Downstairs", model = GoogleCastDevices.GROUP_MODEL))
        waitFor("the group line") { "cast to a group" in logText() }
        val line = logText().lines().first { "cast to a group" in it }
        assertTrue(line, "[cast]" in line)
        assertTrue("the format streamed songs go as: $line", "WAV (audio/wav)" in line)
    }

    @Test fun oneSpeakerDoesntSayGroup() {
        val f = FakeCastDevice(fetch = false, tls = true).also { fake = it }
        castTo(f.renderer().copy(model = "Google Nest Mini"))
        Thread.sleep(300) // the writer thread is behind by a line at most
        assertFalse(logText(), "cast to a group" in logText())
    }

    @Test fun onlyAGoogleCastGroupIsAGroup() {
        val group = GoogleCastDevices.renderer("Group-1", "192.168.1.21", 32187, mapOf("fn" to "Downstairs", "md" to "Google Cast Group"))!!
        assertTrue(group.isCastGroup)
        assertEquals(
            "cast to a group (Google Cast Group): streamed songs go as L16 (audio/L16), own files as the original where it takes them",
            Cast.groupLine(group, CastFormat.L16 to "audio/L16"),
        )
        val speaker = GoogleCastDevices.renderer("Nest-1", "192.168.1.22", 8009, mapOf("fn" to "Kitchen", "md" to "Google Nest Mini"))!!
        assertFalse(speaker.isCastGroup)
        assertNull(Cast.groupLine(speaker, CastFormat.WAV to "audio/wav"))
        // A UPnP speaker that happened to call itself that is still not a Cast group.
        assertFalse(group.copy(kind = RendererKind.UPNP).isCastGroup)
    }
}
