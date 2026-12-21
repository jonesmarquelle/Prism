package desktop.ui.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
import com.prism.music.R
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.looks.LookStore
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.Corners
import com.prism.music.data.prefs.FontChoice
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.tr
import desktop.test.TestSettings
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.settings.pages.LooksTags
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopColors
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The settings pages in use: a control writes the real key, the theme follows at once, a Look applies, Ctrl+, opens it, search finds a row. */
@OptIn(ExperimentalTestApi::class)
class SettingsUiTest {
    @get:Rule val rule = createComposeRule()

    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean) = runBlocking { withTimeout(5_000) { flow.first(ok) } }

    private fun lookStore(repo: SettingsRepository) =
        LookStore(android.content.FilePrefsContext(TestSettings.newDir()), repo, CoroutineScope(SupervisorJob() + Dispatchers.Default))

    /** Settings on [start], in the theme the stored settings ask for; [drawn] gets the colors drawn. */
    private fun show(repo: SettingsRepository, start: SettingsPage, looks: LookStore? = null, actions: SettingsActions = SettingsActions(), drawn: (PrismDesktopColors) -> Unit = {}) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            var page by androidx.compose.runtime.remember { mutableStateOf(start) }
            PrismDesktopTheme(settings = s, systemDark = false) {
                drawn(PrismDesktopTheme.colors)
                SettingsScreen(repo, page, { page = it }, looks, actions)
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun aSwitchWritesTheRealKey() {
        val repo = TestSettings.fresh()
        assertEquals(false, repo.flow.value.sound.pauseFade)
        show(repo, SettingsPage.PLAYBACK)
        rule.onNode(isToggleable() and hasText(tr(R.string.fade_on_pause_and_play))).performScrollTo().performClick()
        assertTrue(repo.readsBack { it.sound.pauseFade }.sound.pauseFade)
        // And back off: the page's switch follows what is stored.
        rule.onNode(isToggleable() and hasText(tr(R.string.fade_on_pause_and_play))).performScrollTo().performClick()
        assertEquals(false, repo.readsBack { !it.sound.pauseFade }.sound.pauseFade)
    }

    @Test
    fun theThemeChangesAtOnce() {
        val repo = TestSettings.fresh()
        var colors: PrismDesktopColors? = null
        show(repo, SettingsPage.THEME_COLORS, drawn = { colors = it })
        assertTrue(colors!!.material.background.luminance() > 0.8f)

        rule.onAllNodes(hasText(tr(R.string.dark)) and hasClickAction())[0].performClick()
        assertEquals(ThemeMode.DARK, repo.readsBack { it.themeMode == ThemeMode.DARK }.themeMode)
        rule.waitUntil(5_000) { colors!!.material.background.luminance() < 0.05f }

        rule.onAllNodes(hasText(tr(R.string.light)) and hasClickAction())[0].performClick()
        repo.readsBack { it.themeMode == ThemeMode.LIGHT }
        rule.waitUntil(5_000) { colors!!.material.background.luminance() > 0.8f }
    }

    @Test
    fun applyingPrismsLookChangesTheStoredKeys() {
        val repo = TestSettings.fresh()
        val looks = lookStore(repo)
        show(repo, SettingsPage.LOOKS, looks)
        val start = repo.readsBack { true }
        // Paper: light, serif, softly rounded corners.
        rule.onNodeWithTag(LooksTags.card("paper")).performScrollTo().performClick()
        // The click starts on the page's own scope: wait on the UI clock, not by blocking it.
        rule.waitUntil(5_000) { repo.flow.value.fontChoice == FontChoice.SERIF }
        val s = repo.flow.value
        assertEquals(ThemeMode.LIGHT, s.themeMode)
        assertEquals(Corners.SUBTLE, s.corners)
        // Which Look is on is worked out off the UI thread, after the keys land.
        rule.waitUntil(15_000) { looks.currentId.value == "paper" }

        // Reset everything: font, corners and layout go back to how Prism ships; colors (light, here) stay, as on the phone.
        rule.onNodeWithTag(LooksTags.RESET).performScrollTo().performClick()
        rule.onNodeWithTag(LooksTags.RESET_CONFIRM).performClick()
        rule.waitUntil(5_000) { repo.flow.value.let { it.fontChoice == start.fontChoice && it.corners == start.corners } }
        assertEquals(ThemeMode.LIGHT, repo.flow.value.themeMode)
    }

    @Test
    fun aPastedLookCodeAppliesAfterUseThisLook() {
        val repo = TestSettings.fresh()
        val code = LookCode.encode(Look(id = "", name = "Test night", values = mapOf("theme_mode" to "s:DARK", "corners" to "s:SHARP", "font_choice" to "s:MONO")))
        show(repo, SettingsPage.LOOKS, lookStore(repo), SettingsActions(paste = { "Try this: $code" }))
        rule.onNodeWithTag(LooksTags.PASTE).performScrollTo().performClick()
        rule.onNodeWithTag(LooksTags.USE).performClick()
        rule.waitUntil(5_000) { repo.flow.value.themeMode == ThemeMode.DARK }
        val s = repo.flow.value
        assertEquals(Corners.SHARP, s.corners)
        assertEquals(FontChoice.MONO, s.fontChoice)
    }

    @Test
    fun somethingThatIsntALookChangesNothing() {
        val repo = TestSettings.fresh()
        show(repo, SettingsPage.LOOKS, lookStore(repo), SettingsActions(paste = { "just some words" }))
        rule.onNodeWithTag(LooksTags.PASTE).performScrollTo().performClick()
        rule.onAllNodesWithTag(LooksTags.USE).assertCountEquals(0)
        rule.onNode(hasText(tr(R.string.that_isn_t_a_prism_look))).assertExists()
        assertEquals(AppSettings().themeMode, repo.flow.value.themeMode)
    }

    @Test
    fun searchFindsARowAndOpensItsPage() {
        val repo = TestSettings.fresh()
        show(repo, SettingsPage.LOOKS)
        rule.onNode(androidx.compose.ui.test.hasSetTextAction() and androidx.compose.ui.test.hasAnyAncestor(androidx.compose.ui.test.hasTestTag(SettingsScreenTags.SEARCH))).performTextInput("fade on pause")
        rule.waitForIdle()
        rule.onAllNodesWithTag(SettingsScreenTags.RESULT)[0].performClick()
        rule.onNodeWithTag(SettingsScreenTags.PAGE_TITLE).assertIsDisplayed()
        rule.onNode(hasText(SettingsPage.PLAYBACK.title) and androidx.compose.ui.test.hasTestTag(SettingsScreenTags.PAGE_TITLE)).assertExists()
    }

    @Test
    fun ctrlCommaAndTheSidebarOpenSettings() {
        val player = FakePlayer.withDemoQueue()
        val emptySearch = SearchSource { SearchSections() }
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player, searchSource = emptySearch,
                    settingsContent = { _, _ -> Box(Modifier.fillMaxSize().testTag("settings_here")) },
                )
            }
        }
        rule.onNodeWithTag("screen_home").assertIsDisplayed()
        rule.onNodeWithTag("nav_settings").performClick()
        rule.onNodeWithTag("settings_here").assertExists()

        rule.onNodeWithTag("nav_home").performClick()
        rule.onNodeWithTag("screen_home").assertIsDisplayed()
        rule.onNodeWithTag("sidebar_search_input").performKeyInput { withKeyDown(Key.CtrlLeft) { pressKey(Key.Comma) } }
        rule.waitForIdle()
        rule.onNodeWithTag("settings_here").assertExists()
    }
}
