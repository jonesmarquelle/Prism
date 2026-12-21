package desktop.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.SmartField
import com.prism.music.data.SmartMatch
import com.prism.music.data.SmartResult
import com.prism.music.data.SmartRule
import com.prism.music.data.SmartRules
import com.prism.music.data.SmartSort
import com.prism.music.data.TagStore
import com.prism.music.data.db.SongTraitsEntity
import com.prism.music.data.model.Song
import com.prism.music.playback.MusicKey
import com.prism.music.tr
import com.prism.music.trp
import desktop.library.OwnLibrary
import desktop.ui.components.FilterPill
import desktop.ui.components.PlaylistNameDialog
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt
import com.prism.music.ui.theme.PrismIcons as PhoneIcons

/** All 24 Camelot keys with readable names ("8A · A minor"). */
private val CAMELOT_KEYS: List<Pair<String, String>> = (0 until 12)
    .flatMap { t -> listOf(true, false).map { MusicKey(t, it) } }
    .sortedWith(compareBy({ it.camelotNumber }, { !it.minor }))
    .map { it.camelot to it.name }

fun smartFieldLabel(f: SmartField): String = when (f) {
    SmartField.BPM -> tr(R.string.rule_bpm)
    SmartField.KEY -> tr(R.string.key)
    SmartField.GOES_WITH -> tr(R.string.rule_goes_with)
    SmartField.ENERGY -> tr(R.string.rule_energy)
    SmartField.LOUDNESS -> tr(R.string.rule_loudness)
    SmartField.LIKED -> tr(R.string.liked)
    SmartField.DOWNLOADED -> tr(R.string.downloaded)
    SmartField.ON_PHONE -> tr(R.string.rule_on_phone)
    SmartField.TAG -> tr(R.string.rule_tag)
    SmartField.GENRE -> tr(R.string.genre)
    SmartField.ARTIST -> tr(R.string.artist)
    SmartField.ALBUM -> tr(R.string.album)
    SmartField.PLAYS -> tr(R.string.rule_times_played)
    SmartField.LAST_PLAYED -> tr(R.string.rule_last_played)
    SmartField.ADDED -> tr(R.string.rule_added)
    SmartField.NEVER_PLAYED -> tr(R.string.rule_never_played)
}

fun smartSortLabel(s: SmartSort): String = when (s) {
    SmartSort.MOST_PLAYED -> tr(R.string.sort_most_played)
    SmartSort.RECENTLY_ADDED -> tr(R.string.recently_added)
    SmartSort.RECENTLY_PLAYED -> tr(R.string.recently_played)
    SmartSort.LEAST_RECENTLY_PLAYED -> tr(R.string.sort_not_played_lately)
    SmartSort.BPM -> tr(R.string.rule_bpm)
    SmartSort.ENERGY -> tr(R.string.rule_energy)
    SmartSort.TITLE -> tr(R.string.title)
    SmartSort.RANDOM -> tr(R.string.sort_random)
}

fun defaultSmartRule(f: SmartField): SmartRule = when (f) {
    SmartField.BPM -> SmartRule(f, min = 100.0, max = 130.0)
    SmartField.ENERGY -> SmartRule(f, min = 0.6)
    SmartField.LOUDNESS -> SmartRule(f, min = -10.0)
    SmartField.KEY, SmartField.GOES_WITH -> SmartRule(f, text = "8A")
    SmartField.PLAYS -> SmartRule(f, min = 5.0)
    SmartField.LAST_PLAYED, SmartField.ADDED -> SmartRule(f, min = 30.0)
    else -> SmartRule(f)
}

/**
 * Smart playlist editor dialog (B11): starters (including tempo/key/energy lists), rule cards,
 * match all/any, sort, limit, and live count preview from [OwnLibrary].
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SmartEditorDialog(
    own: OwnLibrary,
    listId: String?,
    currentSongId: String?,
    onSaved: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val scope = rememberCoroutineScope()
    val existing = remember(listId) { listId?.let { own.playlists.list(it) } }
    var name by remember(listId) { mutableStateOf(existing?.title.orEmpty()) }
    var rules by remember(listId) { mutableStateOf(existing?.smart ?: SmartRules()) }
    var starterTick by remember { mutableIntStateOf(0) }
    var unmeasuredHint by remember { mutableStateOf(false) }

    val playingTraits by produceState<SongTraitsEntity?>(null, currentSongId, own) {
        value = currentSongId?.let { runCatching { own.traits(it) }.getOrNull() }
    }
    val preview by produceState<SmartResult?>(null, rules, own) {
        value = null
        if (rules.rules.isEmpty()) return@produceState
        delay(150)
        value = runCatching { own.run(rules) }.getOrNull()
    }
    val allTags by remember(own) { own.tags }.collectAsState(emptyList())

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("dialog_smart_editor"),
        title = {
            Text(
                text = if (existing == null) tr(R.string.new_smart_playlist) else tr(R.string.edit_rules),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(150) },
                    label = { Text(tr(R.string.name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("smart_name_input"),
                )

                if (existing == null) {
                    Text(tr(R.string.start_from), style = MaterialTheme.typography.labelLarge, color = colors.material.onSurfaceVariant)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterPill(
                            label = tr(R.string.smart_fast_and_liked),
                            active = false,
                            onClick = {
                                name = tr(R.string.smart_fast_and_liked)
                                rules = SmartRules(
                                    listOf(SmartRule(SmartField.BPM, min = 120.0), SmartRule(SmartField.LIKED)),
                                    SmartMatch.ALL,
                                    SmartSort.MOST_PLAYED,
                                    50,
                                )
                                unmeasuredHint = false
                                starterTick++
                            },
                            tag = "smart_starter_fast_liked",
                        )
                        FilterPill(
                            label = tr(R.string.smart_not_played_in_a_while),
                            active = false,
                            onClick = {
                                name = tr(R.string.smart_not_played_in_a_while)
                                rules = SmartRules(
                                    listOf(SmartRule(SmartField.LAST_PLAYED, not = true, min = 90.0), SmartRule(SmartField.PLAYS, min = 3.0)),
                                    SmartMatch.ALL,
                                    SmartSort.MOST_PLAYED,
                                    50,
                                )
                                unmeasuredHint = false
                                starterTick++
                            },
                            tag = "smart_starter_not_played",
                        )
                        FilterPill(
                            label = tr(R.string.smart_goes_with_what_s_playing),
                            active = false,
                            onClick = {
                                val camelot = playingTraits?.camelot
                                if (camelot == null) {
                                    unmeasuredHint = true
                                } else {
                                    val r = listOfNotNull(
                                        SmartRule(SmartField.GOES_WITH, text = camelot),
                                        playingTraits?.bpm?.let { SmartRule(SmartField.BPM, min = (it - 8).roundToInt().toDouble(), max = (it + 8).roundToInt().toDouble()) },
                                    )
                                    name = tr(R.string.smart_goes_with_what_s_playing)
                                    rules = SmartRules(r, SmartMatch.ALL, SmartSort.MOST_PLAYED, 50)
                                    unmeasuredHint = false
                                    starterTick++
                                }
                            },
                            tag = "smart_starter_goes_with",
                        )
                    }
                    if (unmeasuredHint) {
                        Text(
                            text = tr(R.string.the_song_playing_isn_t_measured_yet),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.material.error,
                            modifier = Modifier.testTag("smart_unmeasured_playing_hint"),
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterPill(
                        label = tr(R.string.match_all_rules),
                        active = rules.match == SmartMatch.ALL,
                        onClick = { rules = rules.copy(match = SmartMatch.ALL) },
                        tag = "smart_match_all",
                    )
                    FilterPill(
                        label = tr(R.string.match_any_rule),
                        active = rules.match == SmartMatch.ANY,
                        onClick = { rules = rules.copy(match = SmartMatch.ANY) },
                        tag = "smart_match_any",
                    )
                }

                rules.rules.forEachIndexed { idx, rule ->
                    key(starterTick, rules.rules.size, idx, rule.field) {
                        SmartRuleCard(
                            rule = rule,
                            index = idx,
                            tags = allTags.map { it.tag },
                            onChange = { updated ->
                                rules = rules.copy(rules = rules.rules.toMutableList().also { it[idx] = updated })
                            },
                            onRemove = {
                                rules = rules.copy(rules = rules.rules.toMutableList().also { it.removeAt(idx) })
                            },
                        )
                    }
                }

                AddSmartRuleButton { field ->
                    rules = rules.copy(rules = rules.rules + defaultSmartRule(field))
                }

                // Sort selector
                var sortMenu by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(tr(R.string.sort_by), style = MaterialTheme.typography.labelLarge)
                    Box {
                        FilterPill(
                            label = smartSortLabel(rules.sort),
                            active = true,
                            onClick = { sortMenu = true },
                            tag = "smart_sort_button",
                        )
                        DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                            SmartSort.entries.forEach { s ->
                                DropdownMenuItem(
                                    text = { Text(smartSortLabel(s)) },
                                    onClick = { rules = rules.copy(sort = s); sortMenu = false },
                                )
                            }
                        }
                    }
                }

                // Limit selector
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(tr(R.string.up_to), style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(25, 50, 100, null).forEach { n ->
                            FilterPill(
                                label = n?.toString() ?: tr(R.string.all),
                                active = rules.limit == n,
                                onClick = { rules = rules.copy(limit = n) },
                                tag = "smart_limit_${n ?: "all"}",
                            )
                        }
                    }
                }

                val summary = when {
                    rules.rules.isEmpty() -> tr(R.string.add_a_rule_to_begin)
                    preview == null -> ""
                    else -> tr(R.string.finds_n, trp(R.plurals.n_songs, preview!!.songs.size))
                }
                if (summary.isNotEmpty()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.material.onSurfaceVariant,
                        modifier = Modifier.testTag("smart_finds_count"),
                    )
                }
                val unmeasured = preview?.unmeasured ?: 0
                if (unmeasured > 0) {
                    Text(
                        text = tr(R.string.d_smart_unmeasured_note, unmeasured),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                        modifier = Modifier.testTag("smart_unmeasured_note"),
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val title = name.trim().ifBlank { tr(R.string.smart_playlist) }
                    scope.launch {
                        val id = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            if (existing != null) {
                                own.setSmart(existing.id, title, rules)
                                existing.id
                            } else {
                                own.createSmart(title, rules)
                            }
                        }
                        onSaved(id)
                    }
                },
                enabled = rules.rules.isNotEmpty(),
                modifier = Modifier.testTag("smart_save"),
            ) { Text(tr(R.string.save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) }
        },
    )
}

@Composable
private fun AddSmartRuleButton(onAdd: (SmartField) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        SecondaryActionButton(
            label = tr(R.string.add_a_rule),
            icon = PrismIcons.Plus,
            onClick = { open = true },
            tag = "smart_add_rule",
        )
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            val groups = listOf(
                tr(R.string.sound) to SmartField.entries.filter { it.sound },
                tr(R.string.library) to listOf(SmartField.LIKED, SmartField.TAG, SmartField.GENRE, SmartField.ARTIST, SmartField.ALBUM, SmartField.DOWNLOADED, SmartField.ON_PHONE),
                tr(R.string.your_listening) to listOf(SmartField.PLAYS, SmartField.LAST_PLAYED, SmartField.ADDED, SmartField.NEVER_PLAYED),
            )
            groups.forEachIndexed { gi, (groupLabel, fields) ->
                if (gi > 0) HorizontalDivider()
                Text(
                    text = groupLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = PrismDesktopTheme.colors.material.primary,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
                fields.forEach { f ->
                    DropdownMenuItem(
                        text = { Text(smartFieldLabel(f)) },
                        onClick = { onAdd(f); open = false },
                        modifier = Modifier.testTag("smart_field_${f.name}"),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SmartRuleCard(
    rule: SmartRule,
    index: Int,
    tags: List<String>,
    onChange: (SmartRule) -> Unit,
    onRemove: () -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes

    Surface(
        shape = shapes.rounded(12.dp),
        color = colors.tileSurface,
        modifier = Modifier.fillMaxWidth().testTag("smart_rule_$index"),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text(smartFieldLabel(rule.field), style = MaterialTheme.typography.titleSmall, color = colors.material.onSurface)
                IconButton(onClick = onRemove, modifier = Modifier.size(28.dp).testTag("smart_rule_remove_$index")) {
                    Icon(PrismIcons.Close, contentDescription = tr(R.string.remove), modifier = Modifier.size(16.dp))
                }
            }

            @Composable
            fun isOrNot() {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterPill(label = tr(R.string.rule_is), active = !rule.not, onClick = { onChange(rule.copy(not = false)) }, tag = "smart_rule_is_$index")
                    FilterPill(label = tr(R.string.rule_isn_t), active = rule.not, onClick = { onChange(rule.copy(not = true)) }, tag = "smart_rule_not_$index")
                }
            }

            when (rule.field) {
                SmartField.BPM -> RangeInputs(rule, tr(R.string.rule_from), tr(R.string.rule_to), index, onChange)
                SmartField.LOUDNESS -> RangeInputs(rule, tr(R.string.rule_from), tr(R.string.rule_to), index, onChange)
                SmartField.ENERGY -> RangeInputs(rule, tr(R.string.rule_from), tr(R.string.rule_to), index, onChange, scale = 100.0)
                SmartField.PLAYS -> RangeInputs(rule, tr(R.string.rule_at_least), tr(R.string.rule_at_most), index, onChange, whole = true)
                SmartField.KEY, SmartField.GOES_WITH -> {
                    if (rule.field == SmartField.KEY) isOrNot()
                    var open by remember { mutableStateOf(false) }
                    val currentLabel = CAMELOT_KEYS.firstOrNull { it.first == rule.text }?.let { "${it.first} · ${it.second}" } ?: rule.text.orEmpty()
                    Box {
                        FilterPill(label = currentLabel, active = true, onClick = { open = true }, tag = "smart_key_pick_$index")
                        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            CAMELOT_KEYS.forEach { (code, keyName) ->
                                DropdownMenuItem(
                                    text = { Text("$code · $keyName") },
                                    onClick = { onChange(rule.copy(text = code)); open = false },
                                )
                            }
                        }
                    }
                }
                SmartField.TAG -> {
                    isOrNot()
                    if (tags.isEmpty()) {
                        Text(tr(R.string.tags_are_your_own_labels), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant)
                    } else {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            tags.forEach { t ->
                                FilterPill(
                                    label = t,
                                    active = rule.text.equals(t, ignoreCase = true),
                                    onClick = { onChange(rule.copy(text = t)) },
                                    tag = "smart_tag_chip_$t",
                                )
                            }
                        }
                    }
                }
                SmartField.GENRE, SmartField.ARTIST, SmartField.ALBUM -> {
                    isOrNot()
                    var text by remember(index, rule.field) { mutableStateOf(rule.text.orEmpty()) }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { v -> text = v.take(100); onChange(rule.copy(text = text)) },
                        singleLine = true,
                        placeholder = { Text(if (rule.field == SmartField.GENRE) tr(R.string.genre_example) else smartFieldLabel(rule.field)) },
                        modifier = Modifier.fillMaxWidth().testTag("smart_rule_text_$index"),
                    )
                }
                SmartField.LIKED, SmartField.DOWNLOADED, SmartField.ON_PHONE, SmartField.NEVER_PLAYED -> isOrNot()
                SmartField.LAST_PLAYED, SmartField.ADDED -> {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterPill(label = tr(R.string.rule_within), active = !rule.not, onClick = { onChange(rule.copy(not = false)) }, tag = "smart_rule_within_$index")
                        FilterPill(label = tr(R.string.rule_not_within), active = rule.not, onClick = { onChange(rule.copy(not = true)) }, tag = "smart_rule_not_within_$index")
                    }
                    var days by remember(index, rule.field) { mutableStateOf(rule.min?.roundToInt()?.toString().orEmpty()) }
                    OutlinedTextField(
                        value = days,
                        onValueChange = { v ->
                            val clean = v.filter { it.isDigit() }.take(4)
                            days = clean
                            onChange(rule.copy(min = clean.toDoubleOrNull()))
                        },
                        singleLine = true,
                        label = { Text(tr(R.string.d_smart_days)) },
                        modifier = Modifier.fillMaxWidth().testTag("smart_rule_days_$index"),
                    )
                }
            }
        }
    }
}

@Composable
private fun RangeInputs(
    rule: SmartRule,
    minLabel: String,
    maxLabel: String,
    index: Int,
    onChange: (SmartRule) -> Unit,
    scale: Double = 1.0,
    whole: Boolean = false,
) {
    fun fmt(v: Double?): String = v?.let {
        val scaled = it * scale
        if (whole || scaled == scaled.roundToInt().toDouble()) scaled.roundToInt().toString() else scaled.toString()
    }.orEmpty()

    var minText by remember(index, rule.field) { mutableStateOf(fmt(rule.min)) }
    var maxText by remember(index, rule.field) { mutableStateOf(fmt(rule.max)) }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = minText,
            onValueChange = { v ->
                minText = v.take(8)
                onChange(rule.copy(min = minText.toDoubleOrNull()?.div(scale)))
            },
            singleLine = true,
            label = { Text(minLabel) },
            modifier = Modifier.weight(1f).testTag("smart_rule_min_$index"),
        )
        OutlinedTextField(
            value = maxText,
            onValueChange = { v ->
                maxText = v.take(8)
                onChange(rule.copy(max = maxText.toDoubleOrNull()?.div(scale)))
            },
            singleLine = true,
            label = { Text(maxLabel) },
            modifier = Modifier.weight(1f).testTag("smart_rule_max_$index"),
        )
    }
}

/** Smart playlist viewer page: runs the stored rules on the desktop DB, allows editing rules or deleting. */
@Composable
fun SmartPlaylistScreen(
    listId: String,
    initialTitle: String,
    own: OwnLibrary,
    currentSongId: String?,
    songActions: SongActions,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    onNavigate: (Route) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tap = onPlayTapped ?: onPlaySongs
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val scope = rememberCoroutineScope()
    val lists by own.lists.collectAsState()
    val list = lists.firstOrNull { it.id == listId }

    var editing by remember(listId) { mutableStateOf(false) }
    var confirmDelete by remember(listId) { mutableStateOf(false) }
    var result by remember(listId) { mutableStateOf<SmartResult?>(null) }

    LaunchedEffect(listId, list?.smart, list?.updatedAt) {
        result = runCatching { own.open(listId) }.getOrNull()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_smart_playlist"),
    ) {
        if (list == null) {
            ScreenEmptyState(
                title = tr(R.string.nothing_found),
                tag = "smart_playlist_missing",
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        // One made in Prism (here, or on a paired phone) has no rules: its songs are the ones it holds now.
        val plain = list.smart == null
        val songs = if (plain) list.songs else result?.songs ?: list.songs
        val unmeasured = result?.unmeasured ?: 0
        val playable = remember(songs) { songs.filter { !it.unavailable } }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = list.title.ifBlank { initialTitle },
                    style = MaterialTheme.typography.displaySmall,
                    color = colors.material.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = if (plain) list.item().subtitle else tr(R.string.smart_playlist) + " · " + trp(R.plurals.n_songs, songs.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.material.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playable.isNotEmpty()) {
                    PrimaryActionButton(
                        label = tr(R.string.widget_play),
                        icon = PrismIcons.Play,
                        onClick = { onPlaySongs(playable, 0) },
                        tag = "smart_play",
                        outlined = PrismDesktopTheme.settings.shapes.playOutlined,
                    )
                    SecondaryActionButton(
                        label = tr(R.string.shuffle),
                        icon = PrismIcons.Shuffle,
                        onClick = { onShuffleSongs?.invoke(playable) ?: onPlaySongs(playable.shuffled(), 0) },
                        tag = "smart_shuffle",
                    )
                }
                // Deleting one made on the phone would take it off the phone too: that's done there.
                if (!plain) SecondaryActionButton(
                    label = tr(R.string.edit_rules),
                    icon = PrismIcons.Plus,
                    onClick = { editing = true },
                    tag = "smart_edit_rules",
                )
                if (!plain) SecondaryActionButton(
                    label = tr(R.string.delete),
                    icon = PrismIcons.Close,
                    onClick = { confirmDelete = true },
                    tag = "smart_delete",
                )
            }
        }

        if (unmeasured > 0) {
            Spacer(Modifier.height(8.dp))
            Text(
                text = tr(R.string.d_smart_unmeasured_note, unmeasured),
                style = MaterialTheme.typography.bodySmall,
                color = colors.material.onSurfaceVariant,
                modifier = Modifier.testTag("smart_playlist_unmeasured"),
            )
        }

        Spacer(Modifier.height(spacing.md))

        if (!plain && result == null && songs.isEmpty()) {
            ScreenLoadingState(label = tr(R.string.d_library_loading), tag = "smart_loading", modifier = Modifier.weight(1f))
        } else if (songs.isEmpty()) {
            ScreenEmptyState(
                title = tr(R.string.nothing_found),
                tag = "smart_empty",
                modifier = Modifier.weight(1f),
            )
        } else {
            // Only the rows on screen: a phone's playlist can hold thousands.
            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("smart_songs"),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                itemsIndexed(songs) { idx, song ->
                    TrackRow(
                        index = idx,
                        song = song,
                        showIndex = true,
                        showCover = true,
                        onClick = {
                            val playIdx = playable.indexOfFirst { it.id == song.id }
                            if (playIdx >= 0) tap(playable, playIdx)
                        },
                        onArtistClick = { ref -> ref.id?.takeIf { it.isNotBlank() }?.let { onNavigate(Route.Artist(it, ref.name)) } },
                        songActions = songActions,
                        modifier = Modifier.testTag("smart_song_${song.id}"),
                    )
                }
                item { Spacer(Modifier.height(spacing.lg)) }
            }
        }
    }

    if (editing) {
        SmartEditorDialog(
            own = own,
            listId = listId,
            currentSongId = currentSongId,
            onSaved = { editing = false },
            onDismiss = { editing = false },
        )
    }

    if (confirmDelete && list != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr(R.string.delete_playlist)) },
            text = { Text(tr(R.string.d_playlist_delete_confirm, list.title)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { own.delete(listId) }
                            onBack()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.material.error,
                        contentColor = colors.material.onError,
                    ),
                    modifier = Modifier.testTag("smart_delete_confirm"),
                ) { Text(tr(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
}

/** Tag picker dialog invoked from SongMenu: create new tags and toggle existing tags on [songs]. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TagPickerDialog(
    own: OwnLibrary,
    songs: List<Song>,
    title: String?,
    onDismiss: () -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val scope = rememberCoroutineScope()
    val taggable = remember(songs) { songs.filter(TagStore::taggable).distinctBy { it.id } }
    val ids = remember(taggable) { taggable.map { it.id } }
    val allTags by remember(own) { own.tags }.collectAsState(emptyList())
    var tick by remember { mutableIntStateOf(0) }
    val holds by produceState(emptyMap<String, Int>(), ids, tick, allTags) {
        value = if (ids.isEmpty()) emptyMap() else own.holds(ids)
    }
    var typed by remember { mutableStateOf("") }

    fun addTyped() {
        val cleaned = TagStore.clean(typed) ?: return
        typed = ""
        scope.launch {
            own.tag(cleaned, taggable)
            tick++
        }
    }

    fun toggle(tag: String) {
        scope.launch {
            if ((holds[tag] ?: 0) >= ids.size) own.untag(tag, ids) else own.tag(tag, taggable)
            tick++
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("dialog_tag_picker"),
        title = { Text(tr(R.string.tags), style = MaterialTheme.typography.titleLarge) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!title.isNullOrBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = typed,
                        onValueChange = { typed = it.take(TagStore.MAX_LENGTH) },
                        placeholder = { Text(tr(R.string.new_tag)) },
                        singleLine = true,
                        modifier = Modifier.weight(1f).testTag("tag_new_input"),
                    )
                    Button(
                        onClick = ::addTyped,
                        enabled = TagStore.clean(typed) != null && taggable.isNotEmpty(),
                        modifier = Modifier.testTag("tag_add_confirm"),
                    ) { Text(tr(R.string.add)) }
                }
                if (allTags.isEmpty()) {
                    Text(
                        text = tr(R.string.tags_are_your_own_labels),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                    )
                } else {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        allTags.forEach { summary ->
                            val has = holds[summary.tag] ?: 0
                            val active = ids.isNotEmpty() && has >= ids.size
                            FilterPill(
                                label = summary.tag,
                                active = active,
                                onClick = { toggle(summary.tag) },
                                tag = "tag_chip_${summary.tag}",
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(tr(R.string.close)) }
        },
    )
}

/** Tag detail page: lists songs with [tag], lets you play, shuffle, rename, or delete the tag. */
@Composable
fun TagScreen(
    tag: String,
    own: OwnLibrary,
    songActions: SongActions,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    onNavigate: (Route) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tap = onPlayTapped ?: onPlaySongs
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val scope = rememberCoroutineScope()

    var currentTag by remember(tag) { mutableStateOf(tag) }
    val songs by remember(own, currentTag) { own.tagSongs(currentTag) }.collectAsState(emptyList())
    val playable = remember(songs) { songs.filter { !it.unavailable } }
    var renaming by remember(tag) { mutableStateOf(false) }
    var confirmDelete by remember(tag) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_tag"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = currentTag,
                    style = MaterialTheme.typography.displaySmall,
                    color = colors.material.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = trp(R.plurals.n_songs, songs.size),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.material.onSurfaceVariant,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (playable.isNotEmpty()) {
                    PrimaryActionButton(
                        label = tr(R.string.widget_play),
                        icon = PrismIcons.Play,
                        onClick = { onPlaySongs(playable, 0) },
                        tag = "tag_play",
                        outlined = PrismDesktopTheme.settings.shapes.playOutlined,
                    )
                    SecondaryActionButton(
                        label = tr(R.string.shuffle),
                        icon = PrismIcons.Shuffle,
                        onClick = { onShuffleSongs?.invoke(playable) ?: onPlaySongs(playable.shuffled(), 0) },
                        tag = "tag_shuffle",
                    )
                }
                SecondaryActionButton(
                    label = tr(R.string.rename),
                    icon = PrismIcons.Plus,
                    onClick = { renaming = true },
                    tag = "tag_rename",
                )
                SecondaryActionButton(
                    label = tr(R.string.delete),
                    icon = PrismIcons.Close,
                    onClick = { confirmDelete = true },
                    tag = "tag_delete",
                )
            }
        }

        Spacer(Modifier.height(spacing.md))
        if (songs.isEmpty()) {
            ScreenEmptyState(
                title = tr(R.string.nothing_found),
                tag = "tag_empty",
                modifier = Modifier.weight(1f),
            )
        } else {
            Column(
                modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                songs.forEachIndexed { idx, song ->
                    TrackRow(
                        index = idx,
                        song = song,
                        showIndex = true,
                        showCover = true,
                        onClick = {
                            val playIdx = playable.indexOfFirst { it.id == song.id }
                            if (playIdx >= 0) tap(playable, playIdx)
                        },
                        onArtistClick = { ref -> ref.id?.takeIf { it.isNotBlank() }?.let { onNavigate(Route.Artist(it, ref.name)) } },
                        songActions = songActions,
                        modifier = Modifier.testTag("tag_song_${song.id}"),
                    )
                }
                Spacer(Modifier.height(spacing.lg))
            }
        }
    }

    if (renaming) {
        PlaylistNameDialog(
            title = tr(R.string.rename),
            confirmLabel = tr(R.string.save),
            initialName = currentTag,
            onConfirm = { newName ->
                renaming = false
                scope.launch {
                    val renamed = own.renameTag(currentTag, newName)
                    if (renamed != null) currentTag = renamed
                }
            },
            onDismiss = { renaming = false },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text(tr(R.string.delete)) },
            text = { Text(tr(R.string.d_tag_delete_confirm, currentTag)) },
            confirmButton = {
                Button(
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            own.deleteTag(currentTag)
                            onBack()
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.material.error,
                        contentColor = colors.material.onError,
                    ),
                    modifier = Modifier.testTag("tag_delete_confirm"),
                ) { Text(tr(R.string.delete)) }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text(tr(R.string.cancel)) }
            },
        )
    }
}
