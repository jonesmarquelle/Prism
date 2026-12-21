package desktop.ui.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.CheckStatus
import com.prism.music.data.SelfTest
import com.prism.music.data.SelfTestRow
import com.prism.music.data.SelfTestText
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.support.SupportAsks
import com.prism.music.ui.support.Supporters
import desktop.diagnostics.DesktopSelfTest
import desktop.diagnostics.DiagnosticsActions
import desktop.support.DesktopSupport
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import desktop.ui.settings.SheetOfRows
import desktop.ui.settings.StateLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

private const val SOURCE_URL = "https://github.com/Yigder/Prism"

/** Opens [url] in the browser (only on a click). */
private fun openInBrowser(url: String) = DesktopSupport.openInBrowser(url)

/** Tags for tests. */
object BackupAboutTags {
    const val SUPPORTERS = "about_supporters"
    const val SUPPORTERS_PAGE = "supporters_page"
    const val SUPPORTERS_BACK = "supporters_back"
    const val SUPPORTER_NAME = "supporters:name"
    const val SUPPORTERS_EMPTY = "supporters:empty"
    const val SELF_TEST = "diag_selftest"
    const val SELF_TEST_ROW = "diag_selftest_row"
    const val SELF_TEST_COPY = "diag_selftest_copy"
    const val SELF_TEST_AGAIN = "diag_selftest_again"
    const val LAST_CRASH = "diag_last_crash"
    const val FORGET_CRASHES = "diag_forget_crashes"
    const val COPY = "diag_copy"
    const val OPEN_FOLDER = "diag_open_folder"
    const val CLEAR = "diag_clear"
}

/**
 * Settings → Backup & about: Backup (back up, and restore a phone's or this computer's backup; [BackupFlows]), About
 * (Support Prism, I've supported Prism, Supporters, source code, About Prism with its licenses) and Diagnostics (the
 * self-test, the diagnostics log and the crash log, milestone 4 B47). Updates show across the top; the Guide isn't on
 * the desktop yet.
 */
object BackupAboutPage : PageSpec {
    override val keys = listOf("supported", "audio_diagnostics")

    override fun value(s: AppSettings): String = tr(R.string.gpl_3_0_or_later)

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        // The Supporters list, in this page's place (the phone's own screen, opened from About).
        var supporters by remember { mutableStateOf(false) }
        if (supporters) {
            SupportersPage(onBack = { supporters = false })
            return
        }
        // The backup's dialogs live here, at the page, not in a row (a row scrolled away would take its dialog with it).
        val backups = ctx.actions.backups?.let { rememberBackupFlows(it) }
        backups?.Dialogs()
        val diagnostics = ctx.actions.diagnostics
        var selfTest by remember { mutableStateOf(false) }
        if (selfTest && diagnostics?.probe != null) SelfTestSheet(diagnostics, ctx.actions.copy) { selfTest = false }
        SettingsPageFrame(SettingsPage.BACKUP_ABOUT, ctx, keys) {
            if (backups != null) Group(tr(R.string.backup)) {
                LinkRow(
                    tr(R.string.back_up), Modifier.testTag(BackupTags.BACK_UP), info = tr(R.string.settings_library_replay_sign_in_you),
                    action = true, onClick = backups::backUp,
                )
                LinkRow(
                    tr(R.string.restore_from_a_backup), Modifier.testTag(BackupTags.RESTORE), info = tr(R.string.replaces_what_the_backup_holds_then),
                    action = true, onClick = backups::restore,
                )
            }
            Group(tr(R.string.about_3), info = tr(R.string.d_override_about_data_info)) {
                ctx.actions.openGuide?.let { open ->
                    LinkRow(tr(R.string.guide), Modifier.testTag("about_guide"), value = tr(R.string.guide_info), onClick = open)
                }
                ctx.actions.openWhatsNew?.let { open ->
                    LinkRow(tr(R.string.whats_new), Modifier.testTag("about_whats_new"), onClick = open)
                }
                LinkRow(tr(R.string.support_prism), value = "Ko-fi", info = tr(R.string.d_override_support_prism_info), external = true) { openInBrowser(SupportAsks.KOFI_URL) }
                SwitchRow(
                    tr(R.string.i_ve_supported_prism), s.behavior.supported, info = tr(R.string.i_ve_supported_prism_info),
                    changed = s.behavior.supported != d.behavior.supported,
                ) { ctx.prefs.setSupported(it) }
                LinkRow(tr(R.string.supporters), Modifier.testTag(BackupAboutTags.SUPPORTERS), value = tr(R.string.supporters_line)) { supporters = true }
                LinkRow(tr(R.string.source_code), value = tr(R.string.open_on_github), external = true) { openInBrowser(SOURCE_URL) }
                LinkRow(tr(R.string.open_source_licenses), value = tr(R.string.gpl_3_0_or_later)) { ctx.actions.openAbout() }
            }
            Group(tr(R.string.diagnostics)) { DiagnosticsRows(s, d, ctx, diagnostics) { selfTest = true } }
        }
    }
}

/**
 * The Diagnostics group (the phone's): the self-test first, then the log's switch; the last crash and Forget crashes
 * while one is kept; Copy diagnostics, Open the folder and Clear diagnostics while the log is kept.
 */
@Composable
private fun DiagnosticsRows(s: AppSettings, d: AppSettings, ctx: PageContext, actions: DiagnosticsActions?, openSelfTest: () -> Unit) {
    val scope = rememberCoroutineScope()
    // Read again after Forget crashes and after a copy (a crash can't come while the page is open and Prism still runs).
    var crashTick by remember { mutableIntStateOf(0) }
    val crashAt = remember(actions, crashTick) { actions?.crashes?.lastAt() }
    var copied by remember { mutableStateOf<String?>(null) }
    var cleared by remember { mutableStateOf(false) }
    fun copyReport(tag: String) {
        val a = actions ?: return
        scope.launch {
            ctx.actions.copy(withContext(Dispatchers.IO) { a.report() })
            copied = tag
        }
    }
    if (actions?.probe != null) LinkRow(tr(R.string.selftest_title), Modifier.testTag(BackupAboutTags.SELF_TEST), info = tr(R.string.selftest_info), onClick = openSelfTest)
    SwitchRow(
        tr(R.string.playback_diagnostics), s.audioDiagnostics, info = tr(R.string.d_override_keeps_audio_log),
        changed = s.audioDiagnostics != d.audioDiagnostics,
    ) { ctx.prefs.setAudioDiagnostics(it); cleared = false }
    if (actions != null && crashAt != null) {
        LinkRow(
            tr(R.string.last_crash), Modifier.testTag(BackupAboutTags.LAST_CRASH),
            value = if (copied == BackupAboutTags.LAST_CRASH) tr(R.string.copied)
            else tr(R.string.d_last_crash_copy, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(crashAt))),
            info = tr(R.string.d_crash_info), action = true,
        ) { copyReport(BackupAboutTags.LAST_CRASH) }
        LinkRow(tr(R.string.forget_crashes), Modifier.testTag(BackupAboutTags.FORGET_CRASHES), action = true) {
            actions.crashes.clear(); crashTick++
        }
    }
    if (actions != null && s.audioDiagnostics) {
        LinkRow(
            tr(R.string.d_copy_diagnostics), Modifier.testTag(BackupAboutTags.COPY),
            value = if (copied == BackupAboutTags.COPY) tr(R.string.copied) else null, info = tr(R.string.d_copy_diagnostics_info), action = true,
        ) { copyReport(BackupAboutTags.COPY) }
        LinkRow(tr(R.string.d_open_diagnostics_folder), Modifier.testTag(BackupAboutTags.OPEN_FOLDER), info = tr(R.string.d_open_diagnostics_folder_info), action = true) {
            actions.open()
        }
        LinkRow(
            tr(R.string.clear_diagnostics), Modifier.testTag(BackupAboutTags.CLEAR),
            value = if (cleared) tr(R.string.diagnostics_cleared) else null, info = tr(R.string.starts_the_log_again), action = true,
        ) {
            scope.launch(Dispatchers.IO) { actions.clearLog() }
            cleared = true
        }
    }
}

/**
 * "Is playback working?" (the phone's sheet): the checks run one after another as it opens, each row saying what it
 * found and, on a problem, what to do. "Copy the result" puts it on the clipboard (and into Copy diagnostics while
 * Prism runs); "Check again" runs them again.
 */
@Composable
private fun SelfTestSheet(actions: DiagnosticsActions, copy: (String) -> Unit, onDismiss: () -> Unit) {
    var run by remember { mutableIntStateOf(0) }
    var rows by remember { mutableStateOf<List<SelfTestRow>>(emptyList()) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(run) {
        copied = false
        val probe = actions.probe?.invoke() ?: return@LaunchedEffect
        SelfTest(DesktopSelfTest.checks(probe)).run { rows = it }
    }
    val running = rows.isEmpty() || rows.any { it.result.status == CheckStatus.WAITING || it.result.status == CheckStatus.RUNNING }
    SheetOfRows(tr(R.string.selftest_title), onDismiss, info = tr(R.string.selftest_info)) {
        rows.forEachIndexed { i, row ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("${BackupAboutTags.SELF_TEST_ROW}_$i")) {
                Text(row.check.title, style = MaterialTheme.typography.bodyLarge)
                Text(
                    SelfTestText.value(row.result), style = MaterialTheme.typography.bodySmall,
                    color = if (row.result.status == CheckStatus.PROBLEM) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
            TextButton(
                onClick = {
                    val text = SelfTestText.report(rows)
                    SelfTestText.last = text
                    copy(text)
                    copied = true
                },
                enabled = !running, modifier = Modifier.testTag(BackupAboutTags.SELF_TEST_COPY),
            ) { Text(if (copied) tr(R.string.copied) else tr(R.string.d_selftest_copy)) }
            TextButton(onClick = { rows = emptyList(); run++ }, enabled = !running, modifier = Modifier.testTag(BackupAboutTags.SELF_TEST_AGAIN)) {
                Text(tr(R.string.selftest_again))
            }
        }
    }
}

/**
 * The people who supported Prism (the phone's Supporters screen): monthly members first under their own heading, then
 * everyone else, from the list shipped in the app ([Supporters], the phone's `supporters.json`, read only). Nothing is
 * fetched. An empty list says so in one line, with the way to Ko-fi.
 */
@Composable
internal fun SupportersPage(onBack: () -> Unit, list: Supporters = remember { DesktopSupport.supporters() }) {
    SubPageFrame(tr(R.string.supporters), tr(R.string.supporters_line), onBack, BackupAboutTags.SUPPORTERS_PAGE, BackupAboutTags.SUPPORTERS_BACK) {
        if (list.isEmpty) {
            Group(tr(R.string.supporters), info = tr(R.string.supporters_info)) {
                Column(Modifier.testTag(BackupAboutTags.SUPPORTERS_EMPTY)) { StateLine(tr(R.string.supporters_empty)) }
                LinkRow(tr(R.string.support_prism), value = "Ko-fi", external = true) { openInBrowser(SupportAsks.KOFI_URL) }
            }
            return@SubPageFrame
        }
        @Composable fun names(title: String, names: List<String>, info: String?) {
            Group(title, info = info) {
                names.forEach { n ->
                    Text(
                        n, Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag(BackupAboutTags.SUPPORTER_NAME),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            }
        }
        if (list.members.isNotEmpty()) names(tr(R.string.supporters_members), list.members, tr(R.string.supporters_info))
        if (list.supporters.isNotEmpty()) names(tr(R.string.supporters_thank_you), list.supporters, if (list.members.isEmpty()) tr(R.string.supporters_info) else null)
    }
}
