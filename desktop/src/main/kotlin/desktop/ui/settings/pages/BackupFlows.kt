package desktop.ui.settings.pages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.looks.LookLabels
import com.prism.music.tr
import desktop.data.backup.BackupPart
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * What Settings → Backup & about's Backup rows do (desktop.data.backup), as plain calls so tests can stand in for them.
 * [export], [estimate], [partsOf] and [stage] block (run off the UI thread); [restart] quits Prism so the staged restore
 * goes in place at the next start (and starts it again where it can: [canRelaunch]).
 */
class BackupActions(
    val export: (File, Set<BackupPart>) -> Unit,
    val estimate: (Set<BackupPart>) -> Long,
    val partsOf: (File) -> Set<BackupPart>,
    val stage: (File) -> Unit,
    val restart: () -> Unit,
    val canRelaunch: Boolean,
    val pickSave: (String) -> File? = ::saveBackupFile,
    val pickOpen: () -> File? = ::openBackupFile,
    val io: CoroutineDispatcher = Dispatchers.IO,
)

/** The desktop's words for backing up (phone strings where they fit, else `d_` ones). */
object BackupWords {
    /** The parts a computer backs up and restores (downloads stay on the phone), in the phone's order. */
    val PARTS = listOf(BackupPart.SETTINGS, BackupPart.LIBRARY, BackupPart.HISTORY, BackupPart.ACCOUNTS)

    fun label(p: BackupPart): String = when (p) {
        BackupPart.SETTINGS -> tr(R.string.settings_looks)
        BackupPart.LIBRARY -> tr(R.string.library)
        BackupPart.HISTORY -> tr(R.string.listening_history_replay)
        BackupPart.ACCOUNTS -> tr(R.string.accounts)
        BackupPart.DOWNLOADS -> tr(R.string.downloaded_songs)
    }

    fun detail(p: BackupPart): String = when (p) {
        BackupPart.SETTINGS -> tr(R.string.everything_you_ve_set_your_looks)
        BackupPart.LIBRARY -> tr(R.string.d_backup_library_detail)
        BackupPart.HISTORY -> tr(R.string.what_you_ve_played_likes_replay)
        BackupPart.ACCOUNTS -> tr(R.string.your_youtube_music_sign_in_and)
        BackupPart.DOWNLOADS -> tr(R.string.the_audio_itself_otherwise_they_re)
    }

    /** Shown at the top after a start where a picked restore couldn't be put in place. */
    val RESTORE_UNDONE: String get() = tr(R.string.d_restore_undone)

    fun sizeText(bytes: Long) = when {
        bytes >= 1_073_741_824L -> tr(R.string.t_1f_gb).format(bytes / 1_073_741_824.0)
        else -> tr(R.string.t_0f_mb).format(maxOf(bytes, 1_048_576L) / 1_048_576.0)
    }

    /** "Prism backup 2026-12-12.zip" (the phone's name). */
    fun fileName(): String =
        tr(R.string.prism_backup) + java.text.SimpleDateFormat(tr(R.string.yyyy_mm_dd), java.util.Locale.US).format(java.util.Date()) + ".zip"
}

/** Tags for tests. */
object BackupTags {
    const val BACK_UP = "backup_back_up"
    const val RESTORE = "backup_restore"
    const val PICK_DIALOG = "backup_pick"
    const val CHOOSE_WHERE = "backup_choose_where"
    const val CONFIRM = "backup_confirm_restore"
    const val MESSAGE = "backup_message"
    const val OK = "backup_ok"
    const val WORKING = "backup_working"
    fun part(p: BackupPart) = "backup_part_${p.name.lowercase()}"
}

private sealed interface BackupStep {
    data object Idle : BackupStep
    data class Picking(val parts: Set<BackupPart>) : BackupStep
    data class Working(val text: String) : BackupStep
    data class ConfirmRestore(val file: File, val parts: Set<BackupPart>) : BackupStep
    data class Message(val text: String, val then: (() -> Unit)? = null) : BackupStep
}

/** The two flows and their dialogs: [backUp] and [restore] start them; [Dialogs] draws whichever is open. */
class BackupFlows internal constructor(private val actions: BackupActions, private val launch: (suspend () -> Unit) -> Unit) {
    private var step by mutableStateOf<BackupStep>(BackupStep.Idle)

    /** Back up: pick the parts, then where to save the file. */
    fun backUp() { step = BackupStep.Picking(BackupWords.PARTS.toSet()) }

    /** Restore: pick a backup, see what it holds, confirm; Prism then restarts with it. */
    fun restore() {
        val file = actions.pickOpen() ?: return
        step = BackupStep.Working(tr(R.string.restoring))
        launch {
            step = runCatching { withContext(actions.io) { actions.partsOf(file) } }.fold(
                { parts -> BackupStep.ConfirmRestore(file, parts) },
                { e -> BackupStep.Message(tr(R.string.couldn_t_restore, e.message ?: tr(R.string.that_file_isn_t_a_prism_2))) },
            )
        }
    }

    private fun save(parts: Set<BackupPart>) {
        val picked = actions.pickSave(BackupWords.fileName())
        if (picked == null) { step = BackupStep.Idle; return }
        val file = if (picked.name.endsWith(".zip", ignoreCase = true)) picked else File(picked.path + ".zip")
        step = BackupStep.Working(tr(R.string.backing_up))
        launch {
            val r = runCatching { withContext(actions.io) { actions.export(file, parts) } }
            step = BackupStep.Message(r.exceptionOrNull()?.let { tr(R.string.backup_failed, it.message ?: it.toString()) } ?: tr(R.string.backed_up))
        }
    }

    private fun confirmRestore(file: File) {
        step = BackupStep.Working(tr(R.string.restoring))
        launch {
            val r = runCatching { withContext(actions.io) { actions.stage(file) } }
            step = r.exceptionOrNull()?.let { BackupStep.Message(tr(R.string.couldn_t_restore, it.message ?: it.toString())) }
                ?: if (actions.canRelaunch) { actions.restart(); BackupStep.Working(tr(R.string.restoring)) }
                else BackupStep.Message(tr(R.string.d_restore_open_again), then = actions.restart)
        }
    }

    @Composable
    fun Dialogs() {
        when (val s = step) {
            BackupStep.Idle -> Unit
            is BackupStep.Picking -> PickParts(s.parts)
            is BackupStep.Working -> AlertDialog(
                onDismissRequest = {}, confirmButton = {}, modifier = Modifier.testTag(BackupTags.WORKING),
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                        Spacer(Modifier.width(16.dp))
                        Text(s.text)
                    }
                },
            )
            is BackupStep.ConfirmRestore -> AlertDialog(
                onDismissRequest = { step = BackupStep.Idle },
                modifier = Modifier.testTag(BackupTags.CONFIRM),
                title = { Text(tr(R.string.restore_this_backup)) },
                text = { Text(tr(R.string.d_restore_it_holds, LookLabels.listed(BackupWords.PARTS.filter { it in s.parts }.map(BackupWords::label)))) },
                confirmButton = {
                    TextButton(onClick = { confirmRestore(s.file) }, enabled = s.parts.isNotEmpty(), modifier = Modifier.testTag(BackupTags.OK)) {
                        Text(tr(R.string.restore))
                    }
                },
                dismissButton = { TextButton(onClick = { step = BackupStep.Idle }) { Text(tr(R.string.cancel)) } },
            )
            is BackupStep.Message -> AlertDialog(
                onDismissRequest = { step = BackupStep.Idle; s.then?.invoke() },
                modifier = Modifier.testTag(BackupTags.MESSAGE),
                text = { Text(s.text) },
                confirmButton = {
                    TextButton(onClick = { step = BackupStep.Idle; s.then?.invoke() }, modifier = Modifier.testTag(BackupTags.OK)) { Text(tr(R.string.d_ok)) }
                },
            )
        }
    }

    @Composable
    private fun PickParts(parts: Set<BackupPart>) {
        var size by remember { mutableLongStateOf(0L) }
        LaunchedEffect(parts) { size = withContext(actions.io) { runCatching { actions.estimate(parts) }.getOrDefault(0L) } }
        AlertDialog(
            onDismissRequest = { step = BackupStep.Idle },
            modifier = Modifier.testTag(BackupTags.PICK_DIALOG),
            title = { Text(tr(R.string.back_up_prism)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(tr(R.string.pick_what_goes_into_the_file), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(6.dp))
                    BackupWords.PARTS.forEach { part ->
                        fun flip() { step = BackupStep.Picking(if (part in parts) parts - part else parts + part) }
                        Row(
                            Modifier.clickable { flip() }.padding(vertical = 2.dp).testTag(BackupTags.part(part)),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(part in parts, onCheckedChange = { flip() })
                            Column(Modifier.weight(1f).padding(vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(BackupWords.label(part), style = MaterialTheme.typography.bodyLarge)
                                Text(BackupWords.detail(part), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        tr(R.string.about_2, BackupWords.sizeText(size)) + if (BackupPart.ACCOUNTS in parts) tr(R.string.keep_it_private_it_can_sign) else "",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { save(parts) }, enabled = parts.isNotEmpty(), modifier = Modifier.testTag(BackupTags.CHOOSE_WHERE)) {
                    Text(tr(R.string.choose_where))
                }
            },
            dismissButton = { TextButton(onClick = { step = BackupStep.Idle }) { Text(tr(R.string.cancel)) } },
        )
    }
}

/** The backup flows for a page: kept at the page, not in a row, so a row scrolled away doesn't take its dialog with it. */
@Composable
fun rememberBackupFlows(actions: BackupActions): BackupFlows {
    val scope = rememberCoroutineScope()
    return remember(actions) { BackupFlows(actions) { block -> scope.launch { block() } } }
}

/** Windows' own Save dialog for a backup. Null when the listener cancels. */
fun saveBackupFile(suggested: String): File? = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, tr(R.string.back_up_prism), java.awt.FileDialog.SAVE)
    dialog.file = suggested
    dialog.isVisible = true
    val name = dialog.file ?: return null
    File(dialog.directory, name)
}.getOrNull()

/** Windows' own Open dialog for a backup (a phone's or this computer's). Null when the listener cancels. */
fun openBackupFile(): File? = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, tr(R.string.restore_from_a_backup), java.awt.FileDialog.LOAD)
    dialog.file = "*.zip"
    dialog.isVisible = true
    val name = dialog.file ?: return null
    File(dialog.directory, name)
}.getOrNull()
