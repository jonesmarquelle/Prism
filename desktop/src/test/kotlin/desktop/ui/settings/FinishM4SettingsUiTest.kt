package desktop.ui.settings

import android.content.FilePrefs
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.AppContainer
import com.prism.music.R
import com.prism.music.data.SelfTestChecks
import com.prism.music.data.innertube.YouTubeSeen
import com.prism.music.data.imports.ImportSource
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.playback.AudioDiagnostics
import com.prism.music.tr
import com.prism.music.ui.support.Supporters
import com.prism.music.ui.theme.LocalContainer
import desktop.data.DesktopDatabase
import desktop.data.imports.DesktopImports
import desktop.data.imports.ImportFixtures
import desktop.diagnostics.CrashLog
import desktop.diagnostics.DiagnosticsActions
import desktop.test.TestSettings
import desktop.ui.settings.pages.BackupAboutTags
import desktop.ui.settings.pages.BringHistoryTags
import desktop.ui.settings.pages.HOME_ADD_SECTION
import desktop.ui.settings.pages.ImportActions
import desktop.ui.settings.pages.SupportersPage
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Settings for milestone 4's last rows (desktop/finish-m4): Backup & about's Diagnostics (the self-test, the crash log,
 * Copy diagnostics) and Supporters, Customize Home's "Add a section", and Bring your history's Last.fm and "Count
 * history from".
 */
@OptIn(ExperimentalTestApi::class)
class FinishM4SettingsUiTest {
    @get:Rule val rule = createComposeRule()

    private val dir: File = Files.createTempDirectory("finish-m4-ui-").toFile()
    private val copied = ArrayList<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var db: DesktopDatabase? = null

    @After fun close() {
        AudioDiagnostics.setEnabled(false) { "" }
        scope.cancel()
        db?.close()
    }

    private fun show(page: SettingsPage, actions: SettingsActions, repo: SettingsRepository = TestSettings.fresh()) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, page, {}, actions = actions)
                }
            }
        }
        rule.waitForIdle()
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    private fun waitFor(tag: String) = rule.waitUntil(15_000) { exists(tag) }
    private fun waitForText(text: String) = rule.waitUntil(15_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    // ------------------------------------------------------------------ Diagnostics

    private fun diagnostics(crashes: CrashLog = CrashLog(File(dir, "crashes"), "1.8.9.6")) = DiagnosticsActions(
        crashes, File(dir, "diagnostics"), { "Computer: made-up" }, probe = { OkProbe }, openFolder = { true },
    ).also { AudioDiagnostics.init(File(dir, "diagnostics")) }

    @Test fun theLastCrashIsCopiedAndForgotten() {
        val crashes = CrashLog(File(dir, "crashes"), "1.8.9.6")
        crashes.write(Thread.currentThread(), IllegalStateException("made-up crash"))
        show(SettingsPage.BACKUP_ABOUT, SettingsActions(copy = { copied += it }, diagnostics = diagnostics(crashes)))
        rule.onNodeWithTag(BackupAboutTags.LAST_CRASH).performScrollTo().performClick()
        rule.waitUntil(10_000) { copied.isNotEmpty() }
        assertTrue(copied.last().contains("made-up crash"))
        rule.onNodeWithTag(BackupAboutTags.FORGET_CRASHES).performScrollTo().performClick()
        rule.waitForIdle()
        assertFalse(exists(BackupAboutTags.LAST_CRASH))
        assertTrue(crashes.all().isEmpty())
    }

    @Test fun copyAndTheFolderShowOnlyWhileTheLogIsKept() {
        val repo = TestSettings.fresh()
        show(SettingsPage.BACKUP_ABOUT, SettingsActions(copy = { copied += it }, diagnostics = diagnostics()), repo)
        assertFalse(exists(BackupAboutTags.COPY))
        repo.setAudioDiagnostics(true)
        AudioDiagnostics.setEnabled(true) { "Computer: made-up" }
        waitFor(BackupAboutTags.COPY)
        assertTrue(exists(BackupAboutTags.OPEN_FOLDER))
        rule.onNodeWithTag(BackupAboutTags.COPY).performScrollTo().performClick()
        rule.waitUntil(10_000) { copied.isNotEmpty() }
        assertTrue(copied.last().startsWith("Prism Desktop diagnostics"))
        assertTrue(copied.last().contains("Computer: made-up"))
    }

    @Test fun theSelfTestRunsAndItsResultIsCopied() {
        show(SettingsPage.BACKUP_ABOUT, SettingsActions(copy = { copied += it }, diagnostics = diagnostics()))
        rule.onNodeWithTag(BackupAboutTags.SELF_TEST).performScrollTo().performClick()
        waitFor("${BackupAboutTags.SELF_TEST_ROW}_0")
        // Every check works with the made-up probe; the phone's two about Android aren't there.
        rule.waitUntil(15_000) { rule.onAllNodesWithText(tr(R.string.selftest_ok)).fetchSemanticsNodes().size == 10 }
        assertTrue(rule.onAllNodesWithText(tr(R.string.selftest_battery)).fetchSemanticsNodes().isEmpty())
        rule.onNodeWithTag(BackupAboutTags.SELF_TEST_COPY).performClick()
        rule.waitForIdle()
        assertTrue(copied.last().startsWith(tr(R.string.selftest_title)))
    }

    @Test fun withoutDiagnosticsActionsOnlyTheSwitchIsThere() {
        show(SettingsPage.BACKUP_ABOUT, SettingsActions())
        rule.onNodeWithText(tr(R.string.playback_diagnostics)).performScrollTo()
        assertFalse(exists(BackupAboutTags.SELF_TEST))
        assertFalse(exists(BackupAboutTags.LAST_CRASH))
    }

    // ------------------------------------------------------------------ Supporters

    @Test fun supportersOpenFromAboutWithTheShippedNames() {
        show(SettingsPage.BACKUP_ABOUT, SettingsActions())
        rule.onNodeWithTag(BackupAboutTags.SUPPORTERS).performScrollTo().performClick()
        waitFor(BackupAboutTags.SUPPORTERS_PAGE)
        val list = desktop.support.DesktopSupport.supporters()
        assertEquals(list.members.size + list.supporters.size, rule.onAllNodesWithTag(BackupAboutTags.SUPPORTER_NAME).fetchSemanticsNodes().size)
        rule.onNodeWithText(tr(R.string.supporters_members)).assertExists()
        rule.onNodeWithTag(BackupAboutTags.SUPPORTERS_BACK).performClick()
        waitFor(BackupAboutTags.SUPPORTERS)
    }

    @Test fun anEmptyListSaysSoWithTheWayToKofi() {
        rule.setContent { PrismDesktopTheme(settings = com.prism.music.data.prefs.AppSettings(), systemDark = true) { SupportersPage(onBack = {}, list = Supporters()) } }
        rule.waitForIdle()
        assertTrue(exists(BackupAboutTags.SUPPORTERS_EMPTY))
        rule.onNodeWithText(tr(R.string.supporters_empty)).assertExists()
    }

    // ------------------------------------------------------------------ Customize Home: Add a section

    @Test fun addASectionPutsItOnHome() {
        val repo = TestSettings.fresh()
        repo.setHomeLayout(listOf(com.prism.music.data.prefs.HomeSectionConfig(HomeSections.QUICK_PICKS, "Quick picks")))
        rule.waitUntil(5_000) { repo.current.home.layout.size == 1 }
        show(SettingsPage.HOME_LIBRARY, SettingsActions(playedYears = { listOf(2025) }), repo)
        rule.onNodeWithText(tr(R.string.customize_home)).performScrollTo().performClick()
        rule.onNode(hasClickAction() and hasText(tr(R.string.sections))).performScrollTo().performClick()
        rule.onNodeWithTag(HOME_ADD_SECTION).performScrollTo().performClick()
        waitFor("home_add_${HomeSections.NEW_RELEASES}")
        assertTrue(exists("home_add_${HomeSections.yearKey(2025)}"))
        rule.onNodeWithTag("home_add_${HomeSections.NEW_RELEASES}").performScrollTo().performClick()
        rule.waitUntil(5_000) { repo.current.home.layout.any { it.key == HomeSections.NEW_RELEASES } }
        assertEquals(HomeSections.NEW_RELEASES, repo.current.home.layout.last().key)
        assertTrue(repo.current.home.layout.last().visible)
    }

    // ------------------------------------------------------------------ Bring your history

    private fun imports(user: String? = "made_up_listener"): DesktopImports {
        val d = DesktopDatabase.open(File(dir, "prism.db")).also { db = it }
        val page = """{"recenttracks":{"track":[
            {"artist":{"#text":"Mira Holt"},"name":"Glass Harbor","date":{"uts":"1740000000"}},
            {"artist":{"#text":"The Velvet Orchard"},"name":"Paper Lanterns","date":{"uts":"1739999700"}}],
            "@attr":{"page":"1","totalPages":"1","total":"2"}}}"""
        return DesktopImports(
            d, FilePrefs(File(dir, "prefs/imports.json")), ImportFixtures.search, scope, pause = {}, autoMatch = false,
            lastFm = DesktopImports.LastFmAccount({ user }) { _, _, _ -> page },
        ).also { it.lastFmPause = 0 }
    }

    @Test fun lastFmIsLookedAtBroughtAndThenCountable() {
        val i = imports()
        show(SettingsPage.ACCOUNTS_SHARING, SettingsActions(imports = ImportActions(i) { emptyList() }))
        rule.onNodeWithTag(BringHistoryTags.OPEN).performScrollTo().performClick()
        waitFor(BringHistoryTags.LASTFM)
        rule.onNodeWithTag(BringHistoryTags.LASTFM).performClick()
        waitFor(BringHistoryTags.LASTFM_PEEK)
        rule.onNodeWithTag(BringHistoryTags.LASTFM_BRING).performClick()
        waitFor(BringHistoryTags.count(ImportSource.LASTFM))
        assertFalse(ImportSource.LASTFM in i.counted.value)
        rule.onNodeWithTag(BringHistoryTags.count(ImportSource.LASTFM)).performScrollTo().performClick()
        rule.waitUntil(5_000) { ImportSource.LASTFM in i.counted.value }
    }

    @Test fun withoutALastFmAccountTheRowSaysToConnectFirst() {
        val i = imports(user = null)
        show(SettingsPage.ACCOUNTS_SHARING, SettingsActions(imports = ImportActions(i) { emptyList() }))
        rule.onNodeWithTag(BringHistoryTags.OPEN).performScrollTo().performClick()
        waitFor(BringHistoryTags.LASTFM)
        rule.onNodeWithTag(BringHistoryTags.LASTFM).performClick()
        waitForText(tr(R.string.imp_lastfm_connect))
        assertFalse(exists(BringHistoryTags.LASTFM_PEEK))
    }

    /** Every check works. */
    private object OkProbe : SelfTestChecks.Probe {
        override fun online() = true
        override suspend fun youtube() {}
        override fun signedIn() = true
        override fun signedInAt(): Long? = null
        override suspend fun accountSeen() = YouTubeSeen(true, null)
        override suspend fun streamLink() = SelfTestChecks.StreamLink("https://example.invalid/a", 251, 160, "WEB_REMIX")
        override suspend fun readStart(link: SelfTestChecks.StreamLink) = SelfTestChecks.Read(206, 20_000)
        override suspend fun solver() {}
        override suspend fun botAsked() = false
        override fun premium() = SelfTestChecks.Premium.GETTING
        override suspend fun lyrics() = true
        override fun output() = SelfTestChecks.Output("Made-up Speakers", false)
        override fun backgroundAllowed() = true
        override fun notificationsAllowed() = true
    }
}
