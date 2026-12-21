package desktop.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import com.prism.music.data.prefs.EqSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.playback.EqFilter
import com.prism.music.playback.EqPresets
import com.prism.music.playback.EqProfile
import desktop.test.TestSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The equalizer's settings in the phone's keys (`eq`, `soft_spatial`, `soft_spatial_amount`), the presets kept in step
 * with the phone's, and headphone correction's store (AutoEq's index, a correction for each sound device).
 */
class EqualizerDataTest {
    private fun SettingsRepository.landed() = runBlocking { editNow { } }

    /** What is in a settings file, by key name, read with DataStore itself (from a copy, never the open file). */
    private fun storedIn(dataDir: File): Map<String, Any> {
        val copy = File(TestSettings.newDir(), "read.preferences_pb")
        DesktopSettings.file(dataDir).copyTo(copy)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val p: Preferences = runBlocking { PreferenceDataStoreFactory.create(scope = scope) { copy }.data.first() }
            return p.asMap().mapKeys { it.key.name }
        } finally {
            scope.cancel()
        }
    }

    @Test fun theEqualizerAndSpatialAreStoredInThePhonesKeys() {
        val dir = TestSettings.newDir()
        val repo = DesktopSettings.open(dir)
        val eq = EqSettings(enabled = true, preset = "Rock", bands = EqPresets.presets.getValue("Rock"), preampDb = -1.5f, bassBoost = 250, loudnessGainMb = 120)
        repo.setEq(eq)
        repo.setSpatial(true)
        repo.setSpatialAmount(0.4f)
        repo.landed()
        val stored = storedIn(dir)
        // The phone's own form: `eq` holds the settings as JSON, the two spatial keys their values.
        assertEquals(eq, Json { ignoreUnknownKeys = true }.decodeFromString(EqSettings.serializer(), stored["eq"] as String))
        assertEquals(true, stored["soft_spatial"])
        assertEquals(0.4f, stored["soft_spatial_amount"])
        // And back from the file.
        val again = TestSettings.newDir().also { DesktopSettings.file(dir).copyTo(DesktopSettings.file(it)) }
        val s = DesktopSettings.open(again).current
        assertEquals(eq, s.eq)
        assertTrue(s.spatial)
        assertEquals(0.4f, s.spatialAmount)
    }

    @Test fun aNewInstallHasTheEqualizerAndSpatialOff() {
        val s = TestSettings.fresh().current
        assertEquals(false, s.eq.enabled)
        assertEquals(false, s.spatial)
    }

    // ------------------------------------------------------------ the presets

    /** The phone's EqPresets, read from its AudioEffects.kt: the bands' frequencies and every preset's gains. */
    @Test fun thePresetsAreThePhones() {
        val text = File("../app/src/main/java/com/prism/music/playback/AudioEffects.kt").readText()
        val block = text.substringAfter("object EqPresets {").substringBefore("fun label(")
        val freqs = Regex("""frequencies = floatArrayOf\(([^)]*)\)""").find(block)!!.groupValues[1]
            .split(',').map { it.trim().removeSuffix("f").toFloat() }
        assertEquals(EqPresets.frequencies.toList(), freqs)
        val phone = Regex(""""([^"]+)" to (?:listOf\(([^)]*)\)|List\(10\) \{ 0f \})""").findAll(block).associate { m ->
            m.groupValues[1] to (if (m.groupValues[2].isEmpty()) List(10) { 0f } else m.groupValues[2].split(',').map { it.trim().removeSuffix("f").toFloat() })
        }
        assertEquals("the same presets in the same order", phone.keys.toList(), EqPresets.presets.keys.toList())
        assertEquals(phone, EqPresets.presets)
        val labels = Regex("""labels = listOf\(([^)]*)\)""").find(block)!!.groupValues[1].split(',').map { it.trim().trim('"') }
        assertEquals(labels, EqPresets.labels)
    }

    // ------------------------------------------------------------ headphone correction

    private val index = """
        # Index
        - [Sony WH-1000XM4](./oratory1990/over-ear/Sony%20WH-1000XM4) by oratory1990
        - [Sony WH-1000XM4](./crinacle/GRAS%2043AG-7%20over-ear/Sony%20WH-1000XM4) by crinacle on GRAS 43AG-7
        - [Made-up Buds Pro](./Rtings/in-ear/Made-up%20Buds%20Pro) by Rtings
        - not a line of the index
    """.trimIndent()

    @Test fun autoEqsIndexIsReadAndSearchedAsOnThePhone() {
        val entries = HeadphoneCorrections.parseIndex(index)
        assertEquals(3, entries.size)
        assertEquals(listOf("crinacle", "GRAS 43AG-7 over-ear", "Sony WH-1000XM4"), entries[1].path)
        assertEquals("GRAS 43AG-7", entries[1].rig)
        val sony = HeadphoneCorrections.searchIn(entries, "sony xm4")
        assertEquals("both measurements, oratory1990 first", listOf("oratory1990", "crinacle"), sony.map { it.source })
        assertTrue(HeadphoneCorrections.searchIn(entries, "nothing like it").isEmpty())
        assertEquals("WH-1000XM4", HeadphoneCorrections.modelOf("Headphones (WH-1000XM4)"))
        assertEquals("", HeadphoneCorrections.modelOf("Speakers (Realtek(R) Audio)"))
    }

    @Test fun aCachedIndexIsSearchedWithoutTheNetwork() {
        val cache = Files.createTempDirectory("autoeq-").toFile()
        File(cache, "autoeq").mkdirs()
        File(cache, "autoeq/INDEX.md").writeText(index)
        val store = HeadphoneCorrections(null, http = null, cacheDir = cache)
        assertEquals(1, runBlocking { store.search("buds") }.size)
    }

    @Test fun eachSoundDeviceKeepsItsOwnCorrection() {
        val file = File(Files.createTempDirectory("hq-").toFile(), "headphone_eq.json")
        var device: String? = "Headphones (Made-up Phones)"
        var now = 0L
        val store = HeadphoneCorrections(file, outputName = { device }, clock = { now })
        val profile = EqProfile("Made-up Phones", -4.0, listOf(EqFilter(EqFilter.Type.PEAK, 3000.0, 3.0, 1.2)), "oratory1990")
        assertNull(store.active())
        store.bind(store.output(), profile, 0.8f)
        assertEquals(profile, store.active()?.profile)
        assertEquals(0.8f, store.active()?.strength)
        // Another device plays (looked at again after two seconds): no correction for it.
        device = "Speakers (Made-up Audio)"
        now += 2_500
        assertNull(store.active())
        // Back on the headphones: theirs again, and kept in the file for next time.
        device = "Headphones (Made-up Phones)"
        now += 2_500
        assertEquals(profile, store.active()?.profile)
        val again = HeadphoneCorrections(file, outputName = { device })
        assertEquals(profile, again.active()?.profile)
        again.setStrength(again.output().key, 0.5f)
        assertEquals(0.5f, HeadphoneCorrections(file, outputName = { device }).active()?.strength)
        again.unbind(again.output().key)
        assertNull(HeadphoneCorrections(file, outputName = { device }).active())
    }
}
