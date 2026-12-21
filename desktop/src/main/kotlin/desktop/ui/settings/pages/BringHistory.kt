package desktop.ui.settings.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.db.ReviewRow
import com.prism.music.data.imports.CountSources
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.LastFmPeek
import com.prism.music.data.imports.ImportPreview
import com.prism.music.data.imports.ImportSource
import com.prism.music.data.imports.MatchStatus
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.data.imports.DesktopImports
import desktop.ui.settings.Group
import desktop.ui.settings.StateLine
import kotlinx.coroutines.launch
import java.io.File
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** What Bring your history needs: the imports and a way to pick files ([pick] gets the dialog's title). */
class ImportActions(
    val imports: DesktopImports,
    val pick: (String) -> List<File> = ::openImportFiles,
)

/** Tags for tests. */
object BringHistoryTags {
    const val PAGE = "bring_history_page"
    const val BACK = "bring_history_back"
    const val OPEN = "bring_history_open"
    const val SPOTIFY = "bring_history_spotify"
    const val TAKEOUT = "bring_history_takeout"
    const val LASTFM = "bring_history_lastfm"
    const val LASTFM_PEEK = "bring_history_lastfm_peek"
    const val LASTFM_BRING = "bring_history_lastfm_bring"
    const val COUNT = "bring_history_count"
    fun count(s: ImportSource) = "bring_history_count_${s.key}"
    const val MESSAGE = "bring_history_message"
    const val PREVIEW = "bring_history_preview"
    const val BRING = "bring_history_bring"
    const val CANCEL = "bring_history_cancel"
    const val REMOVE_YES = "bring_history_remove_yes"
    const val REVIEW = "bring_history_review"
    const val REVIEW_PAGE = "bring_history_review_page"
    const val TAKE_ALL = "bring_history_take_all"
    const val TAKE_ALL_YES = "bring_history_take_all_yes"
    fun remove(s: ImportSource) = "bring_history_remove_${s.key}"
    fun pick(key: String, index: Int) = "bring_history_pick_${key}_$index"
    fun none(key: String) = "bring_history_none_$key"
}

private fun count(n: Int): String = NumberFormat.getIntegerInstance().format(n)
private fun day(ms: Long?): String = ms?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) } ?: "–"

/** What an import brought, said after it (the phone's words, but for what the desktop brings: plays). */
internal fun broughtMessage(stats: HistoryImporter.Stats?): String {
    stats ?: return tr(R.string.imp_cant_read)
    return when {
        stats.stored > 0 -> tr(R.string.d_imp_brought, count(stats.stored), count(stats.songs))
        stats.alreadyThere > 0 -> tr(R.string.imp_already_there, count(stats.alreadyThere))
        // Every play in it was one Prism played itself (it reports them to that history): counted already.
        stats.prismsOwn > 0 -> trp(R.plurals.imp_all_prisms_own, stats.prismsOwn, count(stats.prismsOwn))
        else -> tr(R.string.d_imp_brought, count(stats.stored), count(stats.songs))
    }
}

/**
 * What a download's library brings (desktop/spotify-web): its Liked Songs and playlists come into Library, how many of
 * them are new; null when it has none.
 */
internal fun libraryLine(p: ImportPreview): String? {
    if (p.library.liked.isEmpty() && p.library.playlists.isEmpty()) return null
    return tr(R.string.d_imp_library_comes, count(p.libraryNews.liked), count(p.libraryNews.playlists))
}

/** What the page says when picked files are looked at, or null to show what's in them (the phone's rules). */
internal fun pickedMessage(p: ImportPreview?): String? = when {
    p == null -> tr(R.string.imp_nothing_found)
    p.plays == 0 && p.entries > 0 -> trp(R.plurals.imp_no_music_plays, p.entries, count(p.entries))
    // Only a library in it: its Liked Songs and playlists can still be brought (the preview says so).
    p.plays == 0 && (p.library.liked.isNotEmpty() || p.library.playlists.isNotEmpty()) -> null
    p.plays == 0 -> tr(R.string.imp_nothing_found)
    // An older or the same download again.
    p.isRepeat && p.newPlays == 0 -> tr(R.string.imp_nothing_new_range, day(p.firstAt), day(p.lastAt))
    else -> null
}

/**
 * Bring your history (milestone 4, B8), opened from Accounts & sharing: pick Spotify's data download or a Google Takeout
 * file (Windows' open dialog, several at once), see what's in it, bring the plays; then the imports, how matching is
 * going, "Needs a look", and removing a source. The phone's page and words, for what the desktop brings.
 */
@Composable
fun BringHistoryPage(actions: ImportActions, onBack: () -> Unit) {
    val imports = actions.imports
    val scope = rememberCoroutineScope()
    var reviewing by remember { mutableStateOf(false) }
    if (reviewing) {
        NeedsALookPage(imports, onBack = { reviewing = false })
        return
    }
    val summaries by imports.summaries.collectAsState(emptyList())
    val statuses by imports.statuses.collectAsState(emptyList())
    val reading by imports.reading.collectAsState()
    val matching by imports.matching.collectAsState()

    var source by remember { mutableStateOf<ImportSource?>(null) }
    var files by remember { mutableStateOf<List<File>>(emptyList()) }
    var preview by remember { mutableStateOf<ImportPreview?>(null) }
    var looking by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<ImportSource?>(null) }
    var lastFmPeek by remember { mutableStateOf<LastFmPeek.Peek?>(null) }
    val lastImports by imports.lastImports.collectAsState()
    val counted by imports.counted.collectAsState()

    fun pickFrom(s: ImportSource) {
        if (reading != null || looking) return
        val picked = actions.pick(s.label)
        if (picked.isEmpty()) return
        source = s; files = picked; preview = null; lastFmPeek = null; message = null; looking = true
        scope.launch {
            val p = runCatching { imports.preview(s, picked) }.getOrNull()
            looking = false
            val said = pickedMessage(p)
            if (said != null || p == null) message = said else preview = p
        }
    }

    removing?.let { r ->
        AlertDialog(
            onDismissRequest = { removing = null },
            title = { Text(tr(R.string.imp_remove_title, r.label)) },
            text = { Text(tr(R.string.d_imp_remove_text)) },
            confirmButton = {
                TextButton(onClick = { removing = null; scope.launch { imports.remove(r) } }, modifier = Modifier.testTag(BringHistoryTags.REMOVE_YES)) {
                    Text(tr(R.string.remove))
                }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text(tr(R.string.cancel)) } },
        )
    }

    SubPageFrame(tr(R.string.imp_title), tr(R.string.d_imp_subtitle), onBack, BringHistoryTags.PAGE) {
        Group(tr(R.string.imp_bring_from), info = tr(R.string.d_imp_bring_from_info)) {
            LinkRow(ImportSource.SPOTIFY.label, Modifier.testTag(BringHistoryTags.SPOTIFY), value = tr(R.string.d_imp_spotify_detail), icon = PrismIcons.PlaylistPlay) {
                pickFrom(ImportSource.SPOTIFY)
            }
            LinkRow(ImportSource.TAKEOUT.label, Modifier.testTag(BringHistoryTags.TAKEOUT), value = tr(R.string.imp_takeout_detail), icon = PrismIcons.History) {
                pickFrom(ImportSource.TAKEOUT)
            }
            // Last.fm's scrobbles, through the account connected in Accounts & sharing: a look first, then Bring them.
            imports.lastFm?.let { lf ->
                val user = lf.user()
                LinkRow(
                    ImportSource.LASTFM.label, Modifier.testTag(BringHistoryTags.LASTFM),
                    value = user?.let { u -> lastImports[ImportSource.LASTFM]?.let { tr(R.string.imp_lastfm_detail_since, u, day(it)) } ?: tr(R.string.imp_lastfm_detail, u) }
                        ?: tr(R.string.imp_lastfm_connect),
                    icon = PrismIcons.Replay,
                ) {
                    if (user == null) { message = tr(R.string.imp_lastfm_connect); return@LinkRow }
                    if (reading != null || looking) return@LinkRow
                    message = null; preview = null; lastFmPeek = null; looking = true
                    scope.launch {
                        val result = imports.previewLastFm()
                        val peek = result.peek
                        looking = false
                        when {
                            peek == null -> message = result.error ?: tr(R.string.imp_lastfm_err_unreadable)
                            peek.isEmpty -> message = peek.since?.let { tr(R.string.imp_lastfm_nothing_new, day(it)) } ?: tr(R.string.imp_lastfm_none)
                            else -> lastFmPeek = peek
                        }
                    }
                }
            }
        }
        reading?.let { r ->
            Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    r.pages?.let { (done, all) -> tr(R.string.imp_reading_lastfm, count(done), count(all)) } ?: tr(R.string.imp_reading, count(r.plays)),
                    style = MaterialTheme.typography.bodyMedium,
                )
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (looking) CircularProgressIndicator(Modifier.padding(8.dp).size(28.dp))
        message?.let { m -> Text(m, Modifier.padding(horizontal = 8.dp).testTag(BringHistoryTags.MESSAGE), style = MaterialTheme.typography.bodyMedium) }
        lastFmPeek?.let { p ->
            Group(tr(R.string.imp_whats_in_it)) {
                Column(Modifier.testTag(BringHistoryTags.LASTFM_PEEK)) {
                    StateLine(
                        when {
                            p.since != null -> trp(R.plurals.imp_lastfm_new, p.total, count(p.total), day(p.since))
                            p.oldestAt != null -> trp(R.plurals.imp_lastfm_range, p.total, count(p.total), day(p.oldestAt), day(p.newestAt))
                            else -> trp(R.plurals.imp_lastfm_count, p.total, count(p.total))
                        },
                    )
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = { lastFmPeek = null; scope.launch { message = broughtMessage(runCatching { imports.bringLastFm() }.getOrNull()) } },
                            enabled = reading == null,
                            modifier = Modifier.testTag(BringHistoryTags.LASTFM_BRING),
                        ) { Text(tr(R.string.imp_bring_them)) }
                        TextButton(onClick = { lastFmPeek = null }) { Text(tr(R.string.cancel)) }
                    }
                }
            }
        }
        preview?.let { p ->
            Group(tr(R.string.imp_whats_in_it)) {
                Column(Modifier.testTag(BringHistoryTags.PREVIEW)) {
                    if (p.isRepeat) {
                        StateLine(trp(R.plurals.imp_new_plays_since, p.newPlays, count(p.newPlays), day(p.lastImportAt)))
                        val old = p.plays - p.newPlays
                        StateLine(if (old > 0) tr(R.string.imp_download_range, day(p.firstAt), day(p.lastAt), count(old)) else tr(R.string.imp_download_dates, day(p.firstAt), day(p.lastAt)))
                    } else if (p.plays > 0) {
                        StateLine(tr(R.string.imp_plays_range, count(p.plays), count(p.songs), day(p.firstAt), day(p.lastAt)))
                    }
                    libraryLine(p)?.let { StateLine(it) }
                    Row(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = {
                                val s = source ?: return@TextButton
                                val picked = files
                                preview = null; message = null
                                scope.launch { message = broughtMessage(runCatching { imports.bring(s, picked, p) }.getOrNull()) }
                            },
                            enabled = p.newPlays > 0 && reading == null,
                            modifier = Modifier.testTag(BringHistoryTags.BRING),
                        ) { Text(tr(R.string.imp_bring_them)) }
                        TextButton(onClick = { preview = null }, modifier = Modifier.testTag(BringHistoryTags.CANCEL)) { Text(tr(R.string.cancel)) }
                    }
                }
            }
        }
        val mine = summaries.mapNotNull { s -> ImportSource.of(s.origin)?.let { it to s } }.sortedBy { it.first.ordinal }
        if (mine.isNotEmpty()) Group(tr(R.string.imp_your_imports)) {
            mine.forEach { (src, s) ->
                val pct = if (s.plays > 0) s.matched * 100 / s.plays else 0
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(src.label, style = MaterialTheme.typography.bodyLarge)
                        Text(
                            tr(R.string.imp_source_line, count(s.plays), day(s.firstAt), day(s.lastAt), pct),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { removing = src }, modifier = Modifier.testTag(BringHistoryTags.remove(src))) { Text(tr(R.string.remove)) }
                }
            }
        }
        // "Count history from" (the phone's, on Recommendations & history there): Replay and Rewind count a history brought
        // in too while its switch is on. Only the sources with plays here have one; Prism's own plays always count.
        val countable = CountSources.rows(summaries, emptySet(), counted).filter { it.state == CountSources.State.COUNTABLE && !it.source.isLive }
        if (countable.isNotEmpty()) Group(tr(R.string.imp_count_history_from), info = tr(R.string.imp_count_history_info)) {
            Column(Modifier.testTag(BringHistoryTags.COUNT)) {
                countable.forEach { row ->
                    SwitchRow(
                        row.source.label, row.counted, Modifier.testTag(BringHistoryTags.count(row.source)), value = tr(R.string.imp_n_plays, count(row.plays)),
                    ) { imports.setCounted(row.source, it) }
                }
            }
        }
        if (statuses.isNotEmpty()) {
            val byStatus = statuses.associate { MatchStatus.of(it.status) to it.n }
            val found = (byStatus[MatchStatus.SURE] ?: 0) + (byStatus[MatchStatus.FIXED] ?: 0)
            val review = byStatus[MatchStatus.REVIEW] ?: 0
            Group(tr(R.string.imp_matching)) {
                StateLine(tr(R.string.imp_matching_line, count(found), count(byStatus[MatchStatus.PENDING] ?: 0), count(byStatus[MatchStatus.NONE] ?: 0)))
                matching?.let { (done, all) -> StateLine(tr(R.string.d_imp_matching_now, count(done), count(all))) }
                if (review > 0) LinkRow(
                    tr(R.string.imp_needs_a_look), Modifier.testTag(BringHistoryTags.REVIEW),
                    value = trp(R.plurals.imp_needs_a_look_count, review, count(review)),
                ) { reviewing = true }
            }
        }
    }
}

/** "Needs a look": each song Prism wasn't sure of, with its candidates; pick one, none, or the best for all. */
@Composable
private fun NeedsALookPage(imports: DesktopImports, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val review by imports.review.collectAsState(null)
    val withMatch by imports.reviewWithCandidates.collectAsState(0)
    var confirming by remember { mutableStateOf<Int?>(null) }
    var told by remember { mutableStateOf<String?>(null) }

    confirming?.let { n ->
        AlertDialog(
            onDismissRequest = { confirming = null },
            title = { Text(tr(R.string.imp_take_best_for_all_title)) },
            text = { Text(trp(R.plurals.imp_take_best_for_all_text, n, count(n))) },
            confirmButton = {
                TextButton(onClick = {
                    confirming = null
                    scope.launch {
                        val done = runCatching { imports.takeBestForAll() }.getOrDefault(0)
                        told = trp(R.plurals.imp_took_best, done, count(done))
                    }
                }, modifier = Modifier.testTag(BringHistoryTags.TAKE_ALL_YES)) { Text(tr(R.string.imp_take_them)) }
            },
            dismissButton = { TextButton(onClick = { confirming = null }) { Text(tr(R.string.cancel)) } },
        )
    }

    Column(Modifier.fillMaxSize().testTag(BringHistoryTags.REVIEW_PAGE)) {
        PageHeader(tr(R.string.imp_needs_a_look), tr(R.string.imp_needs_a_look_subtitle), onBack, BringHistoryTags.BACK)
        val list = review ?: return@Column
        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(start = 24.dp, end = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            told?.let { t -> item(key = "told") { Text(t, style = MaterialTheme.typography.bodyMedium) } }
            if (list.isEmpty()) {
                item(key = "empty") {
                    Column(Modifier.widthIn(max = 760.dp).padding(vertical = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(tr(R.string.imp_all_sorted), style = MaterialTheme.typography.titleMedium)
                        Text(tr(R.string.imp_all_sorted_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            } else {
                if (withMatch > 0) item(key = "takeAll") {
                    TextButton(onClick = { confirming = withMatch }, modifier = Modifier.testTag(BringHistoryTags.TAKE_ALL)) { Text(tr(R.string.imp_take_best_for_all)) }
                }
                items(list, key = { it.songKey }) { m -> Column(Modifier.widthIn(max = 760.dp)) { ReviewCard(imports, m) } }
            }
            item(key = "end") { Column(Modifier.padding(bottom = 24.dp)) {} }
        }
    }
}

@Composable
private fun ReviewCard(imports: DesktopImports, m: ReviewRow) {
    val scope = rememberCoroutineScope()
    val candidates by produceState(emptyList<Song>(), m.songKey) { value = runCatching { imports.candidatesFor(m.songKey) }.getOrDefault(emptyList()) }
    Group("${m.title} · ${m.artist}") {
        m.durationMs.takeIf { it > 0 }?.let { StateLine(tr(R.string.imp_length, clock(it / 1000))) }
        candidates.forEachIndexed { i, s ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(s.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(s.artistText, s.album?.title, s.durationSec.takeIf { it > 0 }?.let { clock(it.toLong()) }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
                TextButton(onClick = { scope.launch { imports.fix(m.songKey, s) } }, modifier = Modifier.testTag(BringHistoryTags.pick(m.songKey, i))) {
                    Text(tr(R.string.imp_this_one))
                }
            }
        }
        LinkRow(tr(R.string.imp_none_of_these), Modifier.testTag(BringHistoryTags.none(m.songKey)), icon = PrismIcons.Close, action = true) {
            scope.launch { imports.fix(m.songKey, null) }
        }
    }
}

private fun clock(sec: Long): String = "%d:%02d".format(sec / 60, sec % 60)

/** A page inside a settings page: back, its title and subtitle, then its groups scrolling (as the Equalizer's). */
@Composable
internal fun SubPageFrame(
    title: String, subtitle: String, onBack: () -> Unit, tag: String, backTag: String = BringHistoryTags.BACK, content: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxSize().testTag(tag)) {
        PageHeader(title, subtitle, onBack, backTag)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) { content() }
        }
    }
}

@Composable
private fun PageHeader(title: String, subtitle: String, onBack: () -> Unit, backTag: String) {
    Row(
        Modifier.widthIn(max = 808.dp).fillMaxWidth().padding(start = 20.dp, end = 24.dp, top = 16.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack, modifier = Modifier.testTag(backTag)) {
            Icon(PrismIcons.ArrowBack, tr(R.string.back), Modifier.size(20.dp))
        }
        Column(Modifier.weight(1f).padding(start = 4.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Windows' open dialog for a data download (a zip or its JSON files, several at once); empty when cancelled. */
fun openImportFiles(title: String): List<File> = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
    dialog.isMultipleMode = true
    dialog.setFilenameFilter { _, name -> name.lowercase().let { it.endsWith(".zip") || it.endsWith(".json") } }
    dialog.file = "*.zip;*.json"
    dialog.isVisible = true
    dialog.files.toList().filter { it.isFile }
}.getOrDefault(emptyList())
