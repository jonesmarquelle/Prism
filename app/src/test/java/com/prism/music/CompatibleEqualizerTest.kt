package com.prism.music

import android.content.ContextWrapper
import android.content.Intent
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.EqSettings
import com.prism.music.playback.AudioEffects
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * I103 / I194 (1.8.9.5): "Compatible equalizer" for phones where Android's 10-band DynamicsProcessing goes silent
 * (a POCO F5 Pro, a Poco C55), and the plain Equalizer's latent bug from the plan's second read (§12.6).
 *
 * Plain JUnit, like [AudioEffectsTrackTest]: Android's effect classes are the build's stand-ins, so what's checked is
 * what Prism asks of Android, through [AudioEffects.trace]. The SDK level is set to 33 so the 10-band effect is the
 * one normally made (the stand-in Android reports 0).
 */
class CompatibleEqualizerTest {
    private val executor = Executors.newSingleThreadExecutor()
    private val events = Collections.synchronizedList(mutableListOf<String>())
    private val context = object : ContextWrapper(null) {
        override fun sendBroadcast(intent: Intent?) {}
        override fun getPackageName() = "com.prism.music.test"
    }

    @After fun stop() { executor.shutdownNow() }

    private fun effects(settings: MutableStateFlow<AppSettings>? = null) =
        AudioEffects(context, executor, settings = settings, sdk = 33).also { e -> e.trace = { events += it } }

    private fun settle() { executor.submit {}.get(5, TimeUnit.SECONDS) }

    /** The effect kinds asked of Android, in order ("dynamics", "equalizer", "bass", "loudness"). */
    private fun made() = events.filter { it.startsWith("make") }.map { it.split(' ')[1] }
    private fun released() = events.filter { it.startsWith("release") }.map { it.split(' ')[1] }

    private val ON = EqSettings(enabled = true, bands = List(10) { if (it == 1) 4f else 0f })

    private fun playing(e: AudioEffects, s: EqSettings = ON, normalizationDb: Float = 0f) = e.also {
        it.attach(42)
        if (normalizationDb != 0f) it.setNormalization(normalizationDb)
        it.apply(s)
        it.trackReady()
        settle()
    }

    @Test fun offByDefaultTheTenBandEffectIsMade() {
        assertEquals(false, AppSettings().sound.eqCompatible)
        playing(effects())
        assertEquals(listOf("dynamics"), made())
    }

    @Test fun switchedOnThePlainEqualizerIsMadeNotDynamicsProcessing() {
        val e = effects().apply { setCompatible(true) }
        playing(e)
        assertEquals("compatible: $events", listOf("equalizer"), made())
        assertTrue(e.activeSummary, e.activeSummary.contains("EQ compatible"))
    }

    @Test fun flatWithNoPreampMakesNothingInEitherMode() {
        playing(effects().apply { setCompatible(true) }, EqSettings(enabled = true))
        assertEquals(emptyList<String>(), made())
        playing(effects(), EqSettings(enabled = true))
        assertEquals(emptyList<String>(), made())
    }

    @Test fun aModeChangeLetsGoOfTheOtherEffectFirst() {
        val e = playing(effects())
        assertEquals(listOf("dynamics"), made())
        e.setCompatible(true)
        settle()
        // The 10-band effect goes before the plain one is made: never both on the sound.
        val i = events.indexOf("release dynamics 42")
        assertTrue("dynamics not let go of: $events", i >= 0)
        assertTrue("plain equalizer not made after it: $events", events.indexOf("make equalizer 42") > i)
        events.clear()
        e.setCompatible(false)
        settle()
        assertEquals("back: $events", listOf("dynamics"), made())
        assertEquals("back: $events", listOf("equalizer"), released())
        // Second read: and the plain one goes first, for phones with room for one equalizer a session.
        assertTrue("plain let go before the 10-band one is made: $events", events.indexOf("release equalizer 42") < events.indexOf("make dynamics 42"))
        // Switching while nothing asks for an equalizer makes nothing, and lets go of what's left.
        events.clear()
        e.apply(EqSettings(enabled = false))
        e.setCompatible(true)
        settle()
        assertEquals("nothing asked: $events", emptyList<String>(), made())
        assertEquals("nothing asked: $events", listOf("dynamics"), released())
    }

    @Test fun theSettingIsFollowedWithoutTheServicePassingIt() {
        val settings = MutableStateFlow(AppSettings().let { it.copy(sound = it.sound.copy(eqCompatible = true)) })
        val e = playing(effects(settings))
        // Read as it was made: the plain equalizer from the first effect, no 10-band one first.
        assertEquals(listOf("equalizer"), made())
        settings.value = settings.value.let { it.copy(sound = it.sound.copy(eqCompatible = false)) }
        val until = System.currentTimeMillis() + 5_000
        while ("dynamics" !in made() && System.currentTimeMillis() < until) Thread.sleep(10)
        settle()
        assertEquals(listOf("equalizer", "dynamics"), made())
        assertEquals(listOf("equalizer"), released())
        e.shutdown()
    }

    /** §12.6: with the equalizer off and only normalization asking for an effect, the bands and preamp left on the sliders stay out. */
    @Test fun equalizerOffWithNormalizationAppliesNoBands() {
        val left = EqSettings(enabled = false, bands = List(10) { 5f }, preampDb = 2f)
        assertArrayEquals(FloatArray(10) { -3f }, AudioEffects.legacyGainsDb(left, -3f), 0.001f)
        // On, they're all there: band, preamp and normalization.
        assertArrayEquals(FloatArray(10) { 4f }, AudioEffects.legacyGainsDb(left.copy(enabled = true), -3f), 0.001f)
        // And the plain equalizer is made for normalization alone, in compatible mode.
        playing(effects().apply { setCompatible(true) }, EqSettings(enabled = false), normalizationDb = -3f)
        assertEquals(listOf("equalizer"), made())
    }

    @Test fun tenBandsAreCombinedOntoTheFewBands() {
        // A typical 5-band Equalizer: 60, 230, 910, 3600, 14000 Hz.
        val centers = floatArrayOf(60f, 230f, 910f, 3600f, 14000f)
        val gains = floatArrayOf(6f, 4f, 2f, 0f, -2f, -4f, 1f, 3f, 10f, 24f)
        val levels = AudioEffects.legacyLevels(centers, gains, -1500, 1500)
        // 31 + 62 → 60 Hz, 125 + 250 → 230 Hz, 500 + 1k → 910 Hz, 2k + 4k → 3.6 kHz, 8k + 16k → 14 kHz (clamped).
        assertArrayEquals(intArrayOf(500, 100, -300, 200, 1500), levels)
        // Every slider counts: none is left out on a 5-band phone (it used to take only the nearest band).
        for (i in 0 until 10) {
            val one = FloatArray(10).also { it[i] = 6f }
            assertTrue("band $i did nothing", AudioEffects.legacyLevels(centers, one, -1500, 1500).any { it != 0 })
        }
        // More bands than 10 (some phones): each takes the nearest.
        val many = FloatArray(12) { 20f * Math.pow(2.0, it.toDouble()).toFloat() }
        assertEquals(12, AudioEffects.legacyLevels(many, gains, -1500, 1500).size)
        assertEquals(0, AudioEffects.legacyLevels(FloatArray(0), gains, -1500, 1500).size)
        // A range reported upside down still gives levels, no exception (second read).
        assertEquals(centers.size, AudioEffects.legacyLevels(centers, gains, 1500, -1500).size)
    }
}
