package desktop.ui.settings

import android.content.FilePrefs
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.AppContainer
import com.prism.music.data.imports.ImportKeys
import com.prism.music.data.imports.ImportSource
import com.prism.music.ui.theme.LocalContainer
import desktop.data.DesktopDatabase
import desktop.data.imports.DesktopImports
import desktop.data.imports.ImportFixtures
import desktop.test.TestSettings
import desktop.ui.settings.pages.BringHistoryTags
import desktop.ui.settings.pages.ImportActions
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Settings → Accounts & sharing → Bring your history: pick, look, bring, Needs a look, remove (the dialog stood in for). */
@OptIn(ExperimentalTestApi::class)
class BringHistoryUiTest {
    @get:Rule val rule = createComposeRule()

    private val dir: File = Files.createTempDirectory("bring-history-ui-").toFile()
    private val db = DesktopDatabase.open(File(dir, "prism.db"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val imports = DesktopImports(db, FilePrefs(File(dir, "prefs/imports.json")), ImportFixtures.search, scope, pause = {}, autoMatch = false)
    private var picked: List<File> = emptyList()
    private var asked: String? = null

    @After fun close() {
        scope.cancel()
        db.close()
    }

    private fun show(actions: ImportActions? = ImportActions(imports) { title -> asked = title; picked }) {
        val repo = TestSettings.fresh()
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, SettingsPage.ACCOUNTS_SHARING, {}, actions = SettingsActions(imports = actions))
                }
            }
        }
        rule.waitForIdle()
    }

    private fun waitFor(tag: String) = rule.waitUntil(15_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(text: String) = rule.waitUntil(15_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test fun withoutImportsTheRowIsntThere() {
        show(actions = null)
        assertTrue(rule.onAllNodesWithTag(BringHistoryTags.OPEN).fetchSemanticsNodes().isEmpty())
    }

    @Test fun aSpotifyDownloadIsLookedAtThenBrought() {
        picked = listOf(ImportFixtures.spotifyExtended(dir), ImportFixtures.spotifyLibrary(dir))
        show()
        rule.onNodeWithTag(BringHistoryTags.OPEN).performScrollTo().performClick()
        rule.onNodeWithTag(BringHistoryTags.PAGE).assertIsDisplayed()
        rule.onNodeWithTag(BringHistoryTags.SPOTIFY).performClick()
        assertEquals("Spotify", asked)
        waitFor(BringHistoryTags.PREVIEW)
        rule.onNodeWithText("4 plays of 2 songs", substring = true).assertIsDisplayed()
        // Its Liked Songs and playlists stay for the phone, and it says so.
        rule.onNodeWithText("aren't brought on the computer yet", substring = true).assertIsDisplayed()
        rule.onNodeWithTag(BringHistoryTags.BRING).performClick()
        waitForText("Brought 4 plays of 2 songs")
        assertEquals(4, db.read { it.imports().indexRows("spotify") }.size)
        // Its line under Your imports, and matching's.
        waitForText("0% matched")
        rule.onNodeWithTag(BringHistoryTags.remove(ImportSource.SPOTIFY)).assertIsDisplayed()
    }

    @Test fun aFileWithNothingToBringSaysSo() {
        picked = listOf(File(dir, "notes.json").apply { writeText("[]") })
        show()
        rule.onNodeWithTag(BringHistoryTags.OPEN).performScrollTo().performClick()
        rule.onNodeWithTag(BringHistoryTags.TAKEOUT).performClick()
        waitFor(BringHistoryTags.MESSAGE)
        rule.onNodeWithText("Nothing Prism can bring was in it", substring = true).assertIsDisplayed()
    }

    @Test fun needsALookTakesTheListenersPickAndRemovingTakesThePlays() {
        val files = listOf(ImportFixtures.spotifyExtended(dir))
        runBlocking {
            imports.bring(ImportSource.SPOTIFY, files, imports.preview(ImportSource.SPOTIFY, files))
            imports.matchSome(Long.MAX_VALUE) { false }
        }
        show()
        rule.onNodeWithTag(BringHistoryTags.OPEN).performScrollTo().performClick()
        waitFor(BringHistoryTags.REVIEW)
        rule.onNodeWithTag(BringHistoryTags.REVIEW).performScrollTo().performClick()
        val copper = ImportKeys.songKey("Copper Rain", "Mira Holt")
        waitFor(BringHistoryTags.pick(copper, 0))
        rule.onNodeWithTag(BringHistoryTags.TAKE_ALL).assertIsDisplayed()
        rule.onNodeWithTag(BringHistoryTags.pick(copper, 0)).performClick()
        waitForText("All sorted")
        assertEquals("FIXED", db.read { it.imports().match(copper) }!!.status)

        rule.onNodeWithTag(BringHistoryTags.BACK).performClick()
        waitFor(BringHistoryTags.remove(ImportSource.SPOTIFY))
        rule.onNodeWithTag(BringHistoryTags.remove(ImportSource.SPOTIFY)).performScrollTo().performClick()
        rule.onNodeWithTag(BringHistoryTags.REMOVE_YES).performClick()
        rule.waitUntil(15_000) { db.read { it.imports().indexRows("spotify") }.isEmpty() }
        rule.waitUntil(15_000) { rule.onAllNodesWithTag(BringHistoryTags.remove(ImportSource.SPOTIFY)).fetchSemanticsNodes().isEmpty() }
    }
}
