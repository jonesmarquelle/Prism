package desktop.ui.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import com.prism.music.Strings
import com.prism.music.data.looks.LookStore
import desktop.test.TestSettings
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.junit.Rule
import org.junit.Test

/** Verifies desktop wording overrides appear on Settings pages instead of phone-only wording. */
class DesktopWordingOverrideUiTest {
    @get:Rule val rule = createComposeRule()

    private fun showPage(start: SettingsPage) {
        val repo = TestSettings.fresh()
        val looks = LookStore(
            android.content.FilePrefsContext(TestSettings.newDir()),
            repo,
            CoroutineScope(SupervisorJob() + Dispatchers.Default),
        )
        rule.setContent {
            val s by repo.flow.collectAsState()
            var page by androidx.compose.runtime.remember { mutableStateOf(start) }
            PrismDesktopTheme(settings = s) {
                SettingsScreen(prefs = repo, page = page, onPage = { page = it }, looks = looks)
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun performanceModeShowsComputerWording() {
        Strings.withLanguage("en") {
            showPage(SettingsPage.LOOKS)
            rule.onNodeWithText("For slower computers: lighter, fewer effects").assertIsDisplayed()
            rule.onNode(hasText("For slower phones", substring = true)).assertDoesNotExist()
        }
    }

    @Test
    fun looksPageOmitsPhoneUndoBarWording() {
        Strings.withLanguage("en") {
            showPage(SettingsPage.LOOKS)
            rule.onNode(hasText("Pick one and everything changes at once.", substring = true)).assertIsDisplayed()
            rule.onNode(hasText("Undo puts it back", substring = true)).assertDoesNotExist()
        }
    }

    @Test
    fun keysMousePageShowsDoubleClickWording() {
        Strings.withLanguage("en") {
            showPage(SettingsPage.KEYS_MOUSE)
            rule.onNodeWithText("A double-click seeks").performScrollTo().assertIsDisplayed()
            rule.onNode(hasText("A double tap seeks", substring = true)).assertDoesNotExist()
        }
    }

    @Test
    fun playbackPageShowsKeepPlayingInTrayAndClickWording() {
        Strings.withLanguage("en") {
            showPage(SettingsPage.PLAYBACK)
            rule.onNodeWithText("Keep playing in the tray").performScrollTo().assertIsDisplayed()
            rule.onNodeWithText("Clicking a song in a list").performScrollTo().assertIsDisplayed()
        }
    }
}
