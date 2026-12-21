package desktop.ui.settings

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.AppContainer
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.ui.theme.LocalContainer
import desktop.data.backup.BackupPart
import desktop.data.backup.PhoneBackupException
import desktop.test.TestSettings
import desktop.ui.settings.pages.BackupActions
import desktop.ui.settings.pages.BackupTags
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** Settings → Backup & about → Backup: picking the parts, saving, restoring (with the file dialogs stood in for). */
@OptIn(ExperimentalTestApi::class)
class BackupUiTest {
    @get:Rule val rule = createComposeRule()

    private val dir: File = Files.createTempDirectory("backup-ui-").toFile()
    private var exported: Pair<File, Set<BackupPart>>? = null
    private var staged: File? = null
    private var restarted = 0

    private fun actions(
        save: File? = File(dir, "picked"),
        open: File? = File(dir, "phone.zip"),
        parts: (File) -> Set<BackupPart> = { setOf(BackupPart.SETTINGS, BackupPart.HISTORY) },
        stage: (File) -> Unit = { staged = it },
        canRelaunch: Boolean = true,
    ) = BackupActions(
        export = { f, p -> exported = f to p },
        estimate = { 3L * 1_048_576 },
        partsOf = parts,
        stage = stage,
        restart = { restarted++ },
        canRelaunch = canRelaunch,
        pickSave = { save },
        pickOpen = { open },
        io = Dispatchers.Unconfined,
    )

    private fun show(actions: BackupActions?, repo: SettingsRepository = TestSettings.fresh()) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, SettingsPage.BACKUP_ABOUT, {}, actions = SettingsActions(backups = actions))
                }
            }
        }
        rule.waitForIdle()
    }

    @Test fun backingUpPicksThePartsThenTheFile() {
        show(actions())
        rule.onNodeWithTag(BackupTags.BACK_UP).performScrollTo().performClick()
        rule.onNodeWithTag(BackupTags.PICK_DIALOG).assertIsDisplayed()
        // Every part a computer has is ticked; Accounts out.
        rule.onNodeWithTag(BackupTags.part(BackupPart.ACCOUNTS)).performClick()
        rule.onNodeWithText("About 3 MB.").assertIsDisplayed()
        rule.onNodeWithTag(BackupTags.CHOOSE_WHERE).performClick()
        rule.waitForIdle()
        // ".zip" added to the name picked.
        assertEquals(File(dir, "picked.zip") to setOf(BackupPart.SETTINGS, BackupPart.LIBRARY, BackupPart.HISTORY), exported)
        rule.onNodeWithText("Backed up").assertIsDisplayed()
        rule.onNodeWithTag(BackupTags.OK).performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(BackupTags.MESSAGE).assertDoesNotExist()
    }

    @Test fun cancellingTheSaveDialogWritesNothing() {
        show(actions(save = null))
        rule.onNodeWithTag(BackupTags.BACK_UP).performScrollTo().performClick()
        rule.onNodeWithTag(BackupTags.CHOOSE_WHERE).performClick()
        rule.waitForIdle()
        assertNull(exported)
        rule.onNodeWithTag(BackupTags.PICK_DIALOG).assertDoesNotExist()
    }

    @Test fun restoringShowsWhatItHoldsThenRestarts() {
        show(actions())
        rule.onNodeWithTag(BackupTags.RESTORE).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(BackupTags.CONFIRM).assertIsDisplayed()
        rule.onNodeWithText("It holds: Settings & Looks and Listening history & Replay.", substring = true).assertIsDisplayed()
        rule.onNodeWithTag(BackupTags.OK).performClick()
        rule.waitForIdle()
        assertEquals(File(dir, "phone.zip"), staged)
        assertEquals(1, restarted)
    }

    @Test fun whenPrismCantStartItselfItSaysSoFirst() {
        show(actions(canRelaunch = false))
        rule.onNodeWithTag(BackupTags.RESTORE).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(BackupTags.OK).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Prism closes now. Open it again to finish restoring.").assertIsDisplayed()
        assertEquals(0, restarted)
        rule.onNodeWithTag(BackupTags.OK).performClick()
        rule.waitForIdle()
        assertEquals(1, restarted)
    }

    @Test fun aFileThatIsntABackupIsSaidPlainly() {
        show(actions(parts = { throw PhoneBackupException("That file isn't a Prism backup") }))
        rule.onNodeWithTag(BackupTags.RESTORE).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Couldn't restore: That file isn't a Prism backup").assertIsDisplayed()
        assertNull(staged)
        assertEquals(0, restarted)
    }

    @Test fun aRestoreThatFailsToStageDoesntRestart() {
        show(actions(stage = { throw PhoneBackupException("That backup is from a newer Prism; update first") }))
        rule.onNodeWithTag(BackupTags.RESTORE).performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(BackupTags.OK).performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Couldn't restore: That backup is from a newer Prism; update first").assertIsDisplayed()
        assertEquals(0, restarted)
    }

    @Test fun withoutBackupsTheGroupIsHidden() {
        show(null)
        rule.onNodeWithTag(BackupTags.BACK_UP).assertDoesNotExist()
        assertTrue(true)
    }
}
