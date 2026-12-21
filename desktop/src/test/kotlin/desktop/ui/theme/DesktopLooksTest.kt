package desktop.ui.theme

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.graphics.ColorUtils
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.Corners
import com.prism.music.data.prefs.FontChoice
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ThemeMode
import desktop.test.TestSettings
import desktop.ui.PrismDesktopShell
import desktop.ui.chrome.ThemeMenuActions
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** A Look code from the phone, pasted on the desktop, changes the stored settings and how Prism looks; Reset undoes it. */
class DesktopLooksTest {
    @get:Rule val rule = createComposeRule()

    private val pink = 0xFFFF2E93.toInt()

    /** A made-up Look, as the phone's Share Look would encode it. */
    private val code = LookCode.encode(
        Look(
            id = "", name = "Night test",
            values = mapOf(
                "theme_mode" to "s:DARK", "accent" to "i:$pink", "corners" to "s:SHARP", "font_choice" to "s:MONO",
                // A value the desktop doesn't draw yet: kept, so the Look goes back to the phone whole.
                "player_layout" to "s:VINYL",
            ),
        ),
    )

    private fun hue(c: Color): Float = FloatArray(3).also { ColorUtils.colorToHSL(c.toArgb(), it) }[0]
    private fun hueGap(a: Float, b: Float): Float = kotlin.math.abs(((a - b + 540f) % 360f) - 180f)
    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean) = runBlocking { withTimeout(5_000) { flow.first(ok) } }

    @Test
    fun aLookCodeChangesTheStoredKeysAndTheDrawnColors() {
        val repo = TestSettings.fresh()
        val looks = DesktopLooks(repo)
        var drawn: PrismDesktopColors? = null
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = false) { drawn = PrismDesktopTheme.colors }
        }
        rule.waitForIdle()
        assertTrue(drawn!!.material.background.luminance() > 0.8f)

        // Pasted the way a message carries it, with words around the code.
        val result = runBlocking { looks.applyCode("Try my Look: $code !") }
        assertEquals(DesktopLooks.Result.Applied("Night test"), result)
        val s = repo.readsBack { it.themeMode == ThemeMode.DARK }
        assertEquals(pink, s.accent)
        assertEquals(Corners.SHARP, s.corners)
        assertEquals(FontChoice.MONO, s.fontChoice)
        assertEquals("VINYL", runBlocking { repo.prefsLatest() }[androidx.datastore.preferences.core.stringPreferencesKey("player_layout")])

        rule.waitUntil(5_000) { drawn!!.material.background.luminance() < 0.05f }
        rule.waitUntil(5_000) { hueGap(hue(drawn!!.material.primary), hue(Color(pink))) < 12f }

        // Reset look: every look setting back to Prism's own.
        runBlocking { looks.reset() }
        val back = repo.readsBack { it.themeMode == ThemeMode.SYSTEM }
        assertEquals(AppSettings().accent, back.accent)
        assertEquals(AppSettings().corners, back.corners)
        rule.waitUntil(5_000) { drawn!!.material.background.luminance() > 0.8f }
    }

    @Test
    fun somethingThatIsntALookChangesNothing() {
        val repo = TestSettings.fresh()
        val looks = DesktopLooks(repo)
        assertEquals(DesktopLooks.Result.NotALook, runBlocking { looks.applyCode("hello") })
        assertEquals(DesktopLooks.Result.NotALook, runBlocking { looks.applyCode("PRISMLOOK1:not-really-a-code") })
        runBlocking { repo.editNow { } }
        assertEquals(AppSettings().themeMode, repo.current.themeMode)
        assertEquals(AppSettings().accent, repo.current.accent)
    }

    @Test
    fun theTitleBarsThemeMenuWritesTheSettingAndTakesALookCode() {
        val repo = TestSettings.fresh()
        val looks = DesktopLooks(repo)
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = false) {
                PrismDesktopShell(
                    player = FakePlayer.withDemoQueue(),
                    searchSource = SearchSource { SearchSections() },
                    themeMenu = ThemeMenuActions(s.themeMode, repo::setThemeMode, looks),
                )
            }
        }
        // The theme mode, the real setting.
        rule.onNodeWithTag("title_theme_toggle").performClick()
        rule.onNodeWithTag("theme_mode_dark").performClick()
        repo.readsBack { it.themeMode == ThemeMode.DARK }

        // A code that can't be read says so and changes nothing.
        rule.onNodeWithTag("title_theme_toggle").performClick()
        rule.onNodeWithTag("theme_paste_look").performClick()
        rule.onNodeWithTag("dialog_look_code_input").performTextInput("PRISMLOOK1:nope")
        rule.onNodeWithTag("dialog_look_code_apply").performClick()
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("dialog_look_code_error").assertExists() }.isSuccess }

        // The real one is put in place and the dialog closes.
        rule.onNodeWithTag("dialog_look_code_input").performTextInput(code)
        rule.onNodeWithTag("dialog_look_code_apply").performClick()
        repo.readsBack { it.accent == pink && it.corners == Corners.SHARP }
        rule.waitUntil(5_000) { runCatching { rule.onNodeWithTag("dialog_look_code").assertDoesNotExist() }.isSuccess }

        // Reset look.
        rule.onNodeWithTag("title_theme_toggle").performClick()
        rule.onNodeWithTag("theme_reset_look").performClick()
        repo.readsBack { it.accent == AppSettings().accent && it.themeMode == ThemeMode.SYSTEM }
    }
}
