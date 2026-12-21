package desktop.ui.settings

import android.content.FilePrefsContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.prism.music.AppContainer
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.EqPresetStore
import com.prism.music.data.prefs.EqSettings
import com.prism.music.data.prefs.SettingsRepository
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Settings → Sound & quality → Equalizer → Your presets: save, rename, copy, delete, paste, and one for this device. */
class EqualizerPresetsUiTest {
    @get:Rule val rule = createComposeRule()

    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { stored.first(ok) } }
    private fun click(tag: String) { rule.onNodeWithTag(tag).performScrollTo().performClick(); rule.waitForIdle() }
    /** In the name dialog (nothing to scroll). */
    private fun press(tag: String) { rule.onNodeWithTag(tag).performClick(); rule.waitForIdle() }

    @Test fun yourPresetsSaveRenameShareAndFollowTheDevice() {
        val repo = TestSettings.fresh()
        repo.setEq(EqSettings(enabled = true, preset = "Custom", bands = List(10) { 1f }))
        val store = EqPresetStore(FilePrefsContext(Files.createTempDirectory("eqp-").toFile()))
        val corrections = HeadphoneCorrections(File(Files.createTempDirectory("hq-").toFile(), "headphone_eq.json"), outputName = { "Speakers (Made-up)" })
        var clipboard: String? = null
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    EqualizerPage(
                        PageContext(s, repo, null, SettingsActions(copy = { clipboard = it }, paste = { clipboard })),
                        EqWrites(repo::setEq, repo::setSpatial, repo::setSpatialAmount), corrections, onBack = {}, presets = store,
                    )
                }
            }
        }
        rule.waitForIdle()

        // Save as a preset: named, and the equalizer now plays it.
        click(EqualizerTags.PRESETS_SAVE)
        rule.onNodeWithTag(EqualizerTags.PRESETS_NAME).performTextInput("Late night")
        press(EqualizerTags.PRESETS_CONFIRM)
        assertEquals(listOf("Late night"), store.saved.value.map { it.name })
        assertEquals(List(10) { 1f }, store.saved.value.single().bands)
        repo.readsBack { it.eq.preset == "Late night" }

        // Picked for the device playing now.
        rule.waitUntil(5_000) { rule.onAllNodes(androidx.compose.ui.test.hasTestTag(EqualizerTags.forOutput("Late night"))).fetchSemanticsNodes().isNotEmpty() }
        click(EqualizerTags.forOutput("Late night"))
        assertEquals("Late night", store.outputs.value["win:Speakers (Made-up)"])

        // Renamed: the device and the equalizer follow it.
        click(EqualizerTags.mineRename("Late night"))
        rule.onNodeWithTag(EqualizerTags.PRESETS_NAME).performTextClearance()
        rule.onNodeWithTag(EqualizerTags.PRESETS_NAME).performTextInput("Drive")
        press(EqualizerTags.PRESETS_CONFIRM)
        assertEquals(listOf("Drive"), store.saved.value.map { it.name })
        assertEquals("Drive", store.outputs.value["win:Speakers (Made-up)"])
        repo.readsBack { it.eq.preset == "Drive" }

        // Copied as a code, deleted, pasted back.
        click(EqualizerTags.mineCopy("Drive"))
        assertTrue(clipboard.orEmpty().startsWith("PRISMEQ1:"))
        click(EqualizerTags.mineDelete("Drive"))
        assertTrue(store.saved.value.isEmpty())
        assertTrue("its device plays as set again", store.outputs.value.isEmpty())
        click(EqualizerTags.PRESETS_PASTE)
        assertEquals(listOf("Drive"), store.saved.value.map { it.name })
        rule.onNodeWithTag(EqualizerTags.mine("Drive")).assertExists()

        // Nothing to paste: it says so.
        clipboard = "nothing useful"
        click(EqualizerTags.PRESETS_PASTE)
        rule.onNodeWithTag(EqualizerTags.PRESETS_MESSAGE, useUnmergedTree = true).assertExists()
        assertEquals(1, store.saved.value.size)
    }
}
