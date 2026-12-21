package desktop.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.prism.music.AppContainer
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.EqSettings
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.playback.EqFilter
import com.prism.music.playback.EqPresets
import com.prism.music.playback.EqProfile
import com.prism.music.ui.theme.LocalContainer
import desktop.data.HeadphoneCorrections
import desktop.test.TestSettings
import desktop.ui.settings.pages.EqWrites
import desktop.ui.settings.pages.EqualizerPage
import desktop.ui.settings.pages.EqualizerTags
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Settings → Sound & quality → Equalizer on the desktop: opened from the Sound group, the curve dragged with the mouse,
 * a preset, the switches, importing a headphone correction; and its pictures, dark and light.
 */
@OptIn(ExperimentalTestApi::class)
class EqualizerUiTest {
    @get:Rule val rule = createComposeRule()

    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { stored.first(ok) } }

    private fun corrections(device: String? = "Headphones (Made-up Phones)") =
        HeadphoneCorrections(File(Files.createTempDirectory("hq-").toFile(), "headphone_eq.json"), outputName = { device })

    private fun showPage(repo: SettingsRepository, corrections: HeadphoneCorrections? = corrections(), pick: () -> File? = { null }) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    EqualizerPage(
                        PageContext(s, repo, null, SettingsActions()), EqWrites(repo::setEq, repo::setSpatial, repo::setSpatialAmount),
                        corrections, onBack = {}, pickFile = pick,
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun soundAndQualityOpensTheEqualizerAndBack() {
        val repo = TestSettings.fresh()
        rule.setContent {
            val s by repo.flow.collectAsState()
            var page by remember { mutableStateOf(SettingsPage.SOUND_QUALITY) }
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, page, { page = it }, actions = SettingsActions(corrections = corrections()))
                }
            }
        }
        rule.onNodeWithTag(EqualizerTags.LINK).performScrollTo().performClick()
        rule.onNodeWithTag(EqualizerTags.PAGE).assertExists()
        rule.onNodeWithTag(EqualizerTags.BACK).performClick()
        rule.onNodeWithTag(EqualizerTags.PAGE).assertDoesNotExist()
        rule.onNodeWithTag(SettingsScreenTags.PAGE_TITLE).assertExists()
    }

    @Test fun draggingABandUpTheCurveWritesIt() {
        val repo = TestSettings.fresh()
        showPage(repo)
        rule.onNodeWithTag(EqualizerTags.CURVE).performScrollTo().performMouseInput {
            val x = width * 5.5f / 10
            moveTo(androidx.compose.ui.geometry.Offset(x, height / 2f))
            press()
            for (i in 1..10) moveTo(androidx.compose.ui.geometry.Offset(x, height / 2f - i * height / 20f))
            moveTo(androidx.compose.ui.geometry.Offset(x, 0f))
            release()
        }
        val s = repo.readsBack { it.eq.bands.getOrNull(5) == 12f }
        assertTrue("dragging turns the equalizer on", s.eq.enabled)
        assertEquals("Custom", s.eq.preset)
        assertEquals(List(10) { if (it == 5) 12f else 0f }, s.eq.bands)
    }

    @Test fun sweepingAcrossTheCurveSetsEveryBandItCrosses() {
        val repo = TestSettings.fresh()
        showPage(repo)
        rule.onNodeWithTag(EqualizerTags.CURVE).performScrollTo().performMouseInput {
            val y = height.toFloat() - 1f
            moveTo(androidx.compose.ui.geometry.Offset(width * 2.5f / 10, y))
            press()
            for (i in 26..75) moveTo(androidx.compose.ui.geometry.Offset(width * i / 100f, y))
            release()
        }
        val s = repo.readsBack { it.eq.bands.getOrNull(7) == -12f }
        assertEquals(List(10) { if (it in 2..7) -12f else 0f }, s.eq.bands)
    }

    @Test fun theWheelOverABandMovesItHalfADb() {
        val repo = TestSettings.fresh()
        showPage(repo)
        rule.onNodeWithTag(EqualizerTags.CURVE).performScrollTo().performMouseInput {
            moveTo(androidx.compose.ui.geometry.Offset(width * 0.5f / 10, height / 2f))
            scroll(-1f)
        }
        assertEquals(0.5f, repo.readsBack { it.eq.bands[0] != 0f }.eq.bands[0])
    }

    @Test fun aPresetSetsEveryBand() {
        val repo = TestSettings.fresh()
        showPage(repo)
        rule.onNodeWithTag(EqualizerTags.preset("Rock")).performScrollTo().performClick()
        val s = repo.readsBack { it.eq.preset == "Rock" }
        assertTrue(s.eq.enabled)
        assertEquals(EqPresets.presets.getValue("Rock"), s.eq.bands)
        rule.onNodeWithTag(EqualizerTags.preset("Flat")).performScrollTo().performClick()
        assertEquals(List(10) { 0f }, repo.readsBack { it.eq.preset == "Flat" }.eq.bands)
    }

    @Test fun theSwitchesWriteTheirKeys() {
        val repo = TestSettings.fresh()
        showPage(repo)
        rule.onNodeWithTag(EqualizerTags.SWITCH).performClick()
        assertTrue(repo.readsBack { it.eq.enabled }.eq.enabled)
        rule.onNodeWithTag(EqualizerTags.SPATIAL).performScrollTo().performClick()
        assertTrue(repo.readsBack { it.spatial }.spatial)
    }

    @Test fun aParametricEqFileBecomesThisDevicesCorrection() {
        val repo = TestSettings.fresh()
        val store = corrections()
        val good = File(Files.createTempDirectory("peq-").toFile(), "Made-up Phones ParametricEQ.txt").apply {
            writeText("Preamp: -5.2 dB\nFilter 1: ON PK Fc 105 Hz Gain 2.5 dB Q 0.70\nFilter 2: ON HSC Fc 10000 Hz Gain -3.0 dB Q 0.71\n")
        }
        var pick: File? = File(good.parentFile, "notes.txt").apply { writeText("Some made-up notes, nothing to apply.") }
        showPage(repo, store) { pick }
        rule.onNodeWithTag(EqualizerTags.CORRECTION_IMPORT).performScrollTo().performClick()
        rule.waitUntil(5_000) { rule.onAllNodes(androidx.compose.ui.test.hasTestTag(EqualizerTags.CORRECTION_ERROR)).fetchSemanticsNodes().isNotEmpty() }
        assertEquals(null, store.active())
        pick = good
        rule.onNodeWithTag(EqualizerTags.CORRECTION_IMPORT).performScrollTo().performClick()
        rule.waitUntil(5_000) { store.active() != null }
        val b = store.active()!!
        assertEquals("Made-up Phones", b.profile.name)
        assertEquals(-5.2, b.profile.preampDb, 1e-9)
        assertEquals(2, b.profile.filters.size)
        assertEquals("Headphones (Made-up Phones)", b.deviceName)
        rule.onNodeWithTag(EqualizerTags.CORRECTION_NAME, useUnmergedTree = true).assertExists()
        rule.onNodeWithTag(EqualizerTags.CORRECTION_REMOVE).performScrollTo().performClick()
        rule.waitUntil(5_000) { store.active() == null }
    }

    // ------------------------------------------------------------ pictures

    /** The page, dark and light, for the owner: build/shots/eq, copied to the project's proofs folder when it's there. */
    @Test fun picturesOfTheEqualizerDarkAndLight() {
        val buildDir = File("build/shots/eq").apply { mkdirs() }
        val proofsDir: File? = File("C:/Dev/Prism/.claude/desktop").takeIf { it.isDirectory }?.let { File(it, "proofs/eq").apply { mkdirs() } }
        for (dark in listOf(false, true)) {
            val repo = TestSettings.fresh()
            val mode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT
            repo.setThemeMode(mode)
            repo.setEq(EqSettings(enabled = true, preset = "Rock", bands = EqPresets.presets.getValue("Rock"), bassBoost = 200, loudnessGainMb = 0, preampDb = -1f))
            repo.setSpatial(true)
            repo.readsBack { it.themeMode == mode && it.spatial && it.eq.preset == "Rock" }
            val store = corrections().apply {
                bind(output(), EqProfile(
                    "Made-up Phones", -5.5,
                    listOf(
                        EqFilter(EqFilter.Type.LOW_SHELF, 105.0, 5.5, 0.7), EqFilter(EqFilter.Type.PEAK, 180.0, -3.1, 0.9),
                        EqFilter(EqFilter.Type.PEAK, 2300.0, 4.2, 1.6), EqFilter(EqFilter.Type.PEAK, 5600.0, -4.8, 3.0),
                        EqFilter(EqFilter.Type.HIGH_SHELF, 10000.0, -2.5, 0.7),
                    ),
                    "oratory1990",
                ), 0.85f)
            }
            val name = "equalizer-${if (dark) "dark" else "light"}.png"
            val scene = ImageComposeScene(width = 1100, height = 1500, density = Density(1f)) {
                val s by repo.flow.collectAsState()
                PrismDesktopTheme(settings = s, systemDark = dark) {
                    androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.background) {
                        CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                            EqualizerPage(PageContext(s, repo, null, SettingsActions()), EqWrites(repo::setEq, repo::setSpatial, repo::setSpatialAmount), store, onBack = {})
                        }
                    }
                }
            }
            try {
                scene.render(0L)
                repeat(8) { i -> scene.render((i + 1) * 16_000_000L); Thread.sleep(80) }
                val bytes = scene.render(600_000_000L).encodeToData(EncodedImageFormat.PNG)?.bytes ?: error("no PNG for $name")
                val file = File(buildDir, name).apply { writeBytes(bytes) }
                proofsDir?.let { file.copyTo(File(it, name), overwrite = true) }
                assertTrue("$name is empty", file.length() > 10_000)
            } finally {
                scene.close()
            }
        }
    }
}
