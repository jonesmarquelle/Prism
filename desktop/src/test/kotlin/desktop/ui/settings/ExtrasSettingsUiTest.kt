package desktop.ui.settings

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.R
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.tr
import com.prism.music.ui.theme.IconPack
import com.prism.music.ui.theme.IconStyle
import desktop.services.DesktopServices
import desktop.signin.Protector
import desktop.test.TestSettings
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files

/** Text & icons → Pack, and Accounts & sharing's Last.fm and Discord rows (milestone 4's extras). */
class ExtrasSettingsUiTest {
    @get:Rule val rule = createComposeRule()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @After fun end() {
        scope.cancel()
        IconStyle.load(android.content.FilePrefsContext(Files.createTempDirectory("icon-style-empty").toFile()))
    }

    private fun show(repo: SettingsRepository, page: SettingsPage, actions: SettingsActions) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = false) {
                SettingsScreen(repo, page, {}, null, actions)
            }
        }
        rule.waitForIdle()
    }

    /** No network at all: a test that reached Last.fm would fail here. */
    private val noNetwork = OkHttpClient.Builder().addInterceptor { error("no network in this test") }.build()

    private object FakeProtector : Protector {
        override fun protect(plain: ByteArray) = plain.reversedArray()
        override fun unprotect(sealed: ByteArray) = sealed.reversedArray()
    }

    @Test
    fun theIconPackIsPickedAndDrawnAtOnce() {
        val prefs = android.content.FilePrefsContext(Files.createTempDirectory("icon-style").toFile())
        show(TestSettings.fresh(), SettingsPage.TEXT_ICONS, SettingsActions(iconPrefs = prefs))
        rule.onNode(hasText(tr(R.string.pack))).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onAllNodesWithText(IconPack.DOTS.label)[0].performClick()
        rule.waitForIdle()
        assertEquals(IconPack.DOTS, IconStyle.pack)
        assertEquals(IconPack.DOTS, IconStyle.savedPack(prefs))
    }

    @Test
    fun withoutAPlaceToSaveThereIsNoPackRow() {
        show(TestSettings.fresh(), SettingsPage.TEXT_ICONS, SettingsActions())
        assertEquals(0, rule.onAllNodesWithText(tr(R.string.pack)).fetchSemanticsNodes().size)
    }

    @Test
    fun discordsSwitchWritesThePhonesKeyAndSaysWhenNoDiscordIsOpen() {
        val repo = TestSettings.fresh()
        val services = DesktopServices.create(TestSettings.newDir(), noNetwork, scope, { repo.current }, keys = "" to "", pipes = { null })
        show(repo, SettingsPage.ACCOUNTS_SHARING, SettingsActions(services = services))
        // A build without Prism's Last.fm key says so, as the phone's does.
        rule.onNode(hasText(tr(R.string.this_copy_of_prism_was_built))).performScrollTo()
        rule.onNode(isToggleable() and hasText(tr(R.string.cn_discord_show))).performScrollTo().performClick()
        assertTrue(runBlocking { withTimeout(5_000) { repo.flow.first { it.discordPresence } }.discordPresence })
        // (Main's DesktopServices.start follows the switch; here it's turned on by hand. No Discord app: it says so.)
        services.discord.setEnabled(true)
        rule.waitUntil(5_000) { rule.onAllNodesWithText(tr(R.string.d_discord_no_app)).fetchSemanticsNodes().isNotEmpty() }
        services.close()
    }

    @Test
    fun lastFmOffersToConnectWithoutReachingLastFm() {
        val repo = TestSettings.fresh()
        val services = DesktopServices.create(TestSettings.newDir(), noNetwork, scope, { repo.current }, keys = "K" to "S", protector = { FakeProtector }, pipes = { null })
        show(repo, SettingsPage.ACCOUNTS_SHARING, SettingsActions(services = services))
        rule.onNode(hasText(tr(R.string.d_lastfm))).performScrollTo()
        rule.onNode(hasText(tr(R.string.cn_not_connected))).performScrollTo()
        services.close()
    }
}
