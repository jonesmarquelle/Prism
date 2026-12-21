package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.EqSettings
import com.prism.music.playback.EqFilter
import com.prism.music.playback.EqProfile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * The equalizer, Prism Spatial and headphone correction through the whole player (settings → player → engine → the
 * mix), on a test tone at volume 0 into a clock-paced stand-in output: what was heard is read from the mixed samples (a
 * tap after the effects, before the volume). Nothing plays out loud.
 */
class EqualizerPlayerTest {
    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }

    @Volatile private var prefs = PlayerPrefs()
    @Volatile private var correction: Pair<EqProfile?, Float> = null to 1f

    private fun player(files: Map<String, java.io.File>) = DesktopPlayer(
        PlayerTest.FileOpener(files), NullOutput(paced = true, speed = 4.0), initialVolume = 0f, skipAfterFailureMs = 300,
        tickMs = 50, watch = false, prefs = { prefs }, correction = { correction },
    ).also { players += it; assertEquals("tests are silent", 0f, it.engine.volume) }

    private fun await(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    private fun tone(name: String) = TestMedia.sine("eq_$name", 48000, 0.0, 4.0, "opus")
    private fun playedThrough(p: DesktopPlayer) = await("the end") { !p.state.value.playing && p.state.value.durationMs > 0 && p.state.value.positionMs > 0 }

    /** What was heard (left RMS, and side/mid), from a second in to near the end. */
    private fun heard(settings: PlayerPrefs, corr: Pair<EqProfile?, Float> = null to 1f): Pair<Double, Double> {
        prefs = settings
        correction = corr
        val p = player(mapOf("a" to tone("t")))
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(listOf(Song("a", "Made-up tone", durationSec = 4)))
        playedThrough(p)
        val pcm = cap.samples()
        val from = 48000; val to = pcm.size / 2 - 24000
        var mid = 0.0; var side = 0.0
        for (i in from until to) { val l = pcm[2 * i].toDouble(); val r = pcm[2 * i + 1].toDouble(); mid += (l + r) * (l + r) / 4; side += (l - r) * (l - r) / 4 }
        return Signal.rms(pcm, from, to) to sqrt(side / mid)
    }

    private val fullRms = 0.5 / sqrt(2.0)

    @Test fun theEqualizerAsSetIsHeard() {
        val (dryRms, _) = heard(PlayerPrefs())
        assertEquals("the tone as made", fullRms, dryRms, 0.01)
        // The 500 Hz band down 6 dB: the 440 Hz tone goes down by what the curve says there.
        val eq = EqSettings(enabled = true, preset = "Custom", bands = List(10) { if (it == 4) -6f else 0f })
        val want = EqCurve.responseDb(eq, 440.0)
        val (rms, _) = heard(PlayerPrefs(eq = eq))
        val got = 20 * log10(rms / dryRms)
        println("500 Hz band -6 dB: the 440 Hz tone %.2f dB (the curve says %.2f)".format(got, want))
        assertEquals(want, got, 0.3)
        assertTrue("it went down", got < -4)
    }

    @Test fun spatialFollowsItsSwitch() {
        val (_, off) = heard(PlayerPrefs(spatial = false))
        val (_, on) = heard(PlayerPrefs(spatial = true, spatialAmount = 1f))
        println("a centered tone, side/mid: spatial off %.4f, on %.4f".format(off, on))
        assertEquals("off: the tone stays in the middle", 0.0, off, 1e-4)
        assertTrue("on: the room puts some sound around it", on > 0.02)
    }

    @Test fun theHeadphoneCorrectionIsHeard() {
        val profile = EqProfile("Made-up Phones", -3.0, listOf(EqFilter(EqFilter.Type.PEAK, 8000.0, 4.0, 1.0)))
        val (dryRms, _) = heard(PlayerPrefs())
        val (rms, _) = heard(PlayerPrefs(), profile to 1f)
        val got = 20 * log10(rms / dryRms)
        println("a correction with a -3 dB preamp: the tone %.2f dB".format(got))
        assertEquals(-3.0, got, 0.2)
    }

    @Test fun thePlayersSettingsComeFromThePhonesKeys() {
        val s = AppSettings().copy(
            eq = EqSettings(enabled = true, preset = "Rock", bands = List(10) { it.toFloat() }, preampDb = -2f, bassBoost = 100, loudnessGainMb = 50),
            spatial = true, spatialAmount = 0.4f,
        )
        val pr = PlayerPrefs.of(s)
        assertEquals(s.eq, pr.eq)
        assertTrue(pr.spatial)
        assertEquals(0.4f, pr.spatialAmount)
        // A new install: the equalizer and Prism Spatial are off.
        val fresh = PlayerPrefs.of(AppSettings())
        assertEquals(false, fresh.eq.enabled)
        assertEquals(false, fresh.spatial)
        assertEquals(false, EqCurve.asks(fresh.eq))
    }
}
