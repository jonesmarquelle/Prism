package desktop.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.AppContainer
import com.prism.music.R
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.tr
import com.prism.music.ui.theme.LocalContainer
import desktop.test.TestSettings
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * desktop/devices: Settings → Speakers, TVs & browser is shown now, with the phone's two switches (off as Prism comes).
 * Without the app's Connect pieces (as here) nothing is looked for and nothing listens.
 */
class SpeakersTvsBrowserUiTest {
    @get:Rule val rule = createComposeRule()

    private fun show(repo: SettingsRepository) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, SettingsPage.SPEAKERS_TVS_BROWSER, {}, actions = SettingsActions())
                }
            }
        }
    }

    @Test
    fun thePageIsShownWithItsTwoSwitchesOffAsPrismComes() {
        assertTrue(SettingsPage.SPEAKERS_TVS_BROWSER.shown)
        val repo = TestSettings.fresh()
        assertFalse(repo.current.webRemote)
        assertFalse(repo.current.handoffAvailable)
        show(repo)
        rule.onNodeWithText(tr(R.string.control_from_a_browser)).performScrollTo().performClick()
        rule.waitUntil(5_000) { repo.current.webRemote }
        rule.onNodeWithText(tr(R.string.available_for_handoff)).performScrollTo().performClick()
        rule.waitUntil(5_000) { repo.current.handoffAvailable }
        rule.onNodeWithText(tr(R.string.available_for_handoff)).performClick()
        rule.waitUntil(5_000) { !repo.current.handoffAvailable }
    }
}
