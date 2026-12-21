package desktop.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.looks.LookStore
import com.prism.music.data.prefs.PerformancePart
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.tr
import com.prism.music.ui.components.SearchField
import com.prism.music.ui.screens.ShowOption
import com.prism.music.ui.screens.settings.ShowChipsRow
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.PrismTokens
import desktop.ui.settings.pages.pageSpec

/**
 * Settings in the window (milestone 3): the phone's root on the left (search, Performance mode, then the pages in
 * their five groups) and the chosen page on the right, both always in view. A page's rows are the phone's kit, shared
 * (SettingsRows.kt, PickSheet.kt); picks open as a dialog. [page] is the page shown; [onPage] opens another.
 */
@Composable
fun SettingsScreen(
    prefs: SettingsRepository,
    page: SettingsPage,
    onPage: (SettingsPage) -> Unit,
    looks: LookStore? = null,
    actions: SettingsActions = SettingsActions(),
    modifier: Modifier = Modifier,
) {
    val s by prefs.flow.collectAsState()
    var query by remember { mutableStateOf("") }
    var find by remember { mutableStateOf<String?>(null) }
    val ctx = PageContext(s, prefs, looks, actions)
    Row(modifier.fillMaxSize().testTag(SettingsScreenTags.SCREEN)) {
        // The root.
        Column(
            Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 12.dp, top = 22.dp, bottom = 24.dp).testTag(SettingsScreenTags.ROOT),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(tr(R.string.settings), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(start = 6.dp))
            SearchField(query, tr(R.string.search_settings), { query = it }, Modifier.testTag(SettingsScreenTags.SEARCH))
            Group(null) {
                SwitchRow(
                    tr(R.string.performance_mode), s.performanceMode,
                    value = if (s.performanceMode) tr(R.string.on_prism_is_drawn_lightly) else tr(R.string.d_override_perf_mode_subtitle),
                    info = tr(R.string.pauses_every_feature_still_works_and, desktopPauses().joinToString(", ") { it.label }.lowercase()),
                    changed = s.performanceMode,
                ) { prefs.setPerformanceMode(it) }
                // What it pauses, on a computer: the parts the desktop has (no lock screen here).
                if (s.performanceMode) ShowChipsRow(
                    tr(R.string.performance_mode_pauses),
                    desktopPauses().map { part -> ShowOption(part.label, part !in s.behavior.performanceKeeps) { paused -> prefs.setPerformanceKeeps(part, !paused) } },
                    info = tr(R.string.performance_mode_pauses_info),
                    changed = s.behavior.performanceKeeps.isNotEmpty(),
                )
            }
            SettingsRootGroup.entries.forEachIndexed { i, group ->
                val pages = SettingsPage.onDesktop.filter { it.group == group }
                if (pages.isEmpty()) return@forEachIndexed
                val tile = PrismTokens.spectrumAt(i / (SettingsRootGroup.entries.size - 1).toFloat())
                Group(group.title) {
                    pages.forEach { p ->
                        RootEntry(p, pageSpec(p).value(s), tile, selected = p == page && query.isBlank()) {
                            query = ""; find = null; onPage(p)
                        }
                    }
                }
            }
        }
        // The page, or the search's results.
        Box(Modifier.weight(1f).fillMaxHeight()) {
            if (query.isNotBlank()) SearchResults(query) { result ->
                query = ""; find = result.group; onPage(result.page)
            } else key(page) {
                FindingGroup(find) { pageSpec(page).Content(ctx) }
            }
        }
    }
}

/** The parts Performance mode pauses that a computer has (the phone's list without the lock screen). */
internal fun desktopPauses(): List<PerformancePart> = listOf(PerformancePart.CANVAS, PerformancePart.BACKGROUNDS, PerformancePart.GLASS, PerformancePart.VISUALIZER)

/** A page on the root: its mark in the group's stop of the light, its name and its state in a few words. */
@Composable
private fun RootEntry(page: SettingsPage, value: String, tile: androidx.compose.ui.graphics.Color, selected: Boolean, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ui = LocalUi.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .then(if (selected) Modifier.background(scheme.onSurface.copy(alpha = 0.08f)) else Modifier)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp).testTag(SettingsScreenTags.entry(page)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).clip(ui.shape(9.dp)).background(tile.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
            Icon(page.icon, null, Modifier.size(18.dp), tint = scheme.onSurface)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(page.title, style = MaterialTheme.typography.titleSmall, color = scheme.onSurface)
            if (value.isNotBlank()) Text(value, style = MaterialTheme.typography.bodySmall, color = scheme.onSurface.copy(alpha = 0.65f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Settings' search: every row and group of every page shown here, by its name and the words it's looked for by. */
@Composable
private fun SearchResults(query: String, onOpen: (SettingsSearch.Entry) -> Unit) {
    val found = remember(query) { SettingsSearch.find(query) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 22.dp).testTag(SettingsScreenTags.RESULTS),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(tr(R.string.search_settings), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 10.dp))
        if (found.isEmpty()) Text(tr(R.string.nothing_found), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        found.forEach { e ->
            Column(
                Modifier.fillMaxWidth().clip(LocalUi.current.shape(12.dp)).clickable { onOpen(e) }
                    .padding(horizontal = 14.dp, vertical = 10.dp).testTag(SettingsScreenTags.RESULT),
            ) {
                Text(e.title, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(e.page.title, e.group).joinToString(" › "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * What Settings' search looks in: every titled row and group of the pages shown on this computer, read from the pages'
 * own code when Prism is built (desktop/build.gradle.kts, `genSettingsIndex`), so a new row is found without a list
 * to keep. A word matches a row by its title, its group or its page.
 */
object SettingsSearch {
    class Entry(val page: SettingsPage, val group: String?, val title: String)

    val all: List<Entry> by lazy {
        SettingsIndexData.entries().mapNotNull { (key, group, title) -> SettingsPage.of(key)?.takeIf { it.shown }?.let { Entry(it, group, title) } }
    }

    fun find(query: String): List<Entry> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        fun hay(e: Entry) = listOfNotNull(e.title, e.group, e.page.title).joinToString(" ").lowercase()
        return all.filter { e -> words.all { it in hay(e) } }
            .sortedBy { e -> if (words.all { it in e.title.lowercase() }) 0 else 1 }
            .distinctBy { it.page to it.title }
    }
}
