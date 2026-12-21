package desktop.ui.settings.pages

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.looks.BuiltInLooks
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.looks.LookSchedule
import com.prism.music.data.looks.LookGallery
import com.prism.music.data.looks.LookStore
import com.prism.music.data.looks.Seasons
import com.prism.music.data.looks.SunClock
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.screens.settings.ChoiceRow
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.PickListRow
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.theme.PrismIcons
import desktop.ui.settings.DesktopWords
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import desktop.ui.settings.StateLine
import kotlinx.coroutines.launch

/** Tags for tests. */
object LooksTags {
    const val NOW = "settings_looks_now"
    const val COPY = "settings_looks_copy"
    const val SAVE = "settings_looks_save"
    const val PASTE = "settings_looks_paste"
    const val USE = "settings_looks_use"
    const val RESET = "settings_looks_reset"
    const val RESET_CONFIRM = "settings_looks_reset_confirm"
    const val NAME = "settings_looks_name"
    const val NEXT = "settings_looks_next"
    fun card(id: String) = "settings_look_$id"
}

/** Every half hour of the day, for "Day starts at" and "Night starts at". */
private val halfHours: List<Int> = (0 until 48).map { it * 30 }

/** A moment's time of day, as this computer writes it ("8:42 PM"). */
private fun timeAt(at: java.time.Instant): String =
    at.atZone(java.time.ZoneId.systemDefault()).toLocalTime().format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))

private fun timeText(minutes: Int): String =
    java.time.LocalTime.of(minutes / 60, minutes % 60).format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))

/**
 * Settings → Looks, as on the phone: which Look is on (save it, copy its code) · the season's Look in its month · Prism's
 * Looks · Your Looks · Community (the gallery, Add your Look) · Get a Look (paste a code, open a Look file) · Day and
 * night · History and editing, and Reset everything. A Look's card is its page drawn in its colors. A Look's QR code
 * waits for a camera on the desktop.
 */
object LooksPage : PageSpec {
    override val keys: List<String> = emptyList()

    override fun value(s: AppSettings): String = ""

    @OptIn(ExperimentalLayoutApi::class)
    @Composable
    override fun Content(ctx: PageContext) {
        val looks = ctx.looks
        val scope = rememberCoroutineScope()
        var pending by remember { mutableStateOf<Look?>(null) }
        var notALook by remember { mutableStateOf(false) }
        var resetting by remember { mutableStateOf(false) }
        var fileProblem by remember { mutableStateOf<String?>(null) }
        SettingsPageFrame(SettingsPage.LOOKS, ctx, keys) {
            if (looks != null) LooksBody(ctx, looks) { pending = it }
            Group(tr(R.string.get_a_look), info = tr(R.string.you_see_a_look_first_and)) {
                LinkRow(
                    tr(R.string.paste_a_look_code), androidx.compose.ui.Modifier.testTag(LooksTags.PASTE),
                    value = if (notALook) tr(R.string.that_isn_t_a_prism_look) else tr(R.string.a_code_someone_sent_you),
                    icon = PrismIcons.Copy, action = true,
                ) {
                    val text = ctx.actions.paste()
                    val look = text?.let { t ->
                        LookCode.decode(t, ctx.prefs.lookKinds)
                            ?: t.lastIndexOf(LookCode.PREFIX).takeIf { it > 0 }?.let { LookCode.decode(t.substring(it), ctx.prefs.lookKinds) }
                    }
                    notALook = look == null
                    pending = look
                }
                // A .prismlook file, with its photos and font (the phone's Open a Look file), from Windows' file dialog.
                if (looks != null) LinkRow(
                    tr(R.string.open_a_look_file), androidx.compose.ui.Modifier.testTag(CommunityTags.OPEN_FILE),
                    value = fileProblem ?: tr(R.string.a_prismlook_file_with_its_photos), icon = PrismIcons.named("Photo"), action = true,
                ) {
                    scope.launch {
                        val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { pickLookFile() } ?: return@launch
                        val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { file.inputStream().use { looks.readFile(it) } }
                        }
                        fileProblem = if (r.isSuccess) null else r.exceptionOrNull()?.message ?: tr(R.string.that_file_isn_t_a_prism)
                        r.getOrNull()?.let { pending = it }
                    }
                }
            }
            Group(null) {
                LinkRow(tr(R.string.tl_reset_everything), androidx.compose.ui.Modifier.testTag(LooksTags.RESET), icon = PrismIcons.Refresh, action = true) { resetting = true }
            }
        }
        pending?.let { look ->
            AlertDialog(
                onDismissRequest = { pending = null },
                title = { Text(look.name) },
                text = { Text(tr(R.string.you_see_a_look_first_and)) },
                confirmButton = {
                    TextButton(onClick = {
                        pending = null
                        scope.launch { if (looks != null) looks.apply(look) else ctx.prefs.applyLook(look.values) }
                    }, modifier = Modifier.testTag(LooksTags.USE)) { Text(tr(R.string.use_this_look)) }
                },
                dismissButton = {
                    Row {
                        if (looks != null) TextButton(onClick = { pending = null; scope.launch { looks.keep(look) } }) { Text(tr(R.string.keep_it)) }
                        TextButton(onClick = { pending = null }) { Text(tr(R.string.cancel)) }
                    }
                },
            )
        }
        if (resetting) AlertDialog(
            onDismissRequest = { resetting = false },
            title = { Text(tr(R.string.reset_look_layout)) },
            text = { Text(tr(R.string.font_text_size_corners_spacing_navigation)) },
            confirmButton = {
                TextButton(onClick = { ctx.prefs.resetLook(); resetting = false }, modifier = Modifier.testTag(LooksTags.RESET_CONFIRM)) { Text(tr(R.string.reset)) }
            },
            dismissButton = { TextButton(onClick = { resetting = false }) { Text(tr(R.string.cancel)) } },
        )
    }
}

/** The groups that need the saved Looks (the phone's LookStore). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LooksBody(ctx: PageContext, looks: LookStore, onPending: (Look) -> Unit) {
    val scope = rememberCoroutineScope()
    val mine by looks.mine.collectAsState()
    val current by looks.currentId.collectAsState()
    val edited by looks.edited.collectAsState()
    val sch by looks.schedule.collectAsState()
    val steps by looks.steps.collectAsState()
    var saving by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<Look?>(null) }
    var clearing by remember { mutableStateOf(false) }
    val all = BuiltInLooks.all + mine
    val now = current?.let(looks::find)
    fun lookName(id: String) = all.firstOrNull { it.id == id }?.name ?: id
    fun copyCode(look: Look?) {
        val code = if (look != null) looks.code(look)
        else LookCode.encode(Look("", tr(R.string.my_look), ctx.prefs.lookValues.value, looks.currentIcons()))
        ctx.actions.copy(code)
    }

    // Which Look is on, and keeping it.
    Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth().testTag(LooksTags.NOW)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                when {
                    edited != null -> tr(R.string.you_re_on_with_changes, edited!!.name)
                    now != null -> tr(R.string.you_re_on, now.name)
                    else -> tr(R.string.you_re_on_your_own_mix)
                },
                style = MaterialTheme.typography.titleMedium,
            )
            Text(tr(R.string.d_override_look_keeps), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val e = edited
                if (e != null) {
                    Button(onClick = { scope.launch { looks.update(e) } }) { Text(tr(R.string.update)) }
                    OutlinedButton(onClick = { saving = true }, modifier = Modifier.testTag(LooksTags.SAVE)) { Text(tr(R.string.save_as_new)) }
                } else Button(onClick = { saving = true }, modifier = Modifier.testTag(LooksTags.SAVE)) { Text(tr(R.string.save_as_a_look)) }
                OutlinedButton(onClick = { copyCode(if (edited == null) now else null) }, modifier = Modifier.testTag(LooksTags.COPY)) {
                    Icon(PrismIcons.Copy, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(DesktopWords.COPY_LOOK_CODE)
                }
            }
            edited?.let { e -> TextButton(onClick = { scope.launch { looks.apply(e) } }) { Text(tr(R.string.go_back_to_as_saved, e.name), maxLines = 1, overflow = TextOverflow.Ellipsis) } }
        }
    }

    // The season's Look in its month (Holiday Mode, 1.8.0), on a card of its own above Prism's; out of its month it's out of
    // the grid, unless it's the one in use.
    val today = remember { Seasons.today() }
    val seasonLook = remember(today) { Seasons.current(today)?.let { BuiltInLooks.of(it.lookId) } }
    seasonLook?.let { look -> SeasonCard(looks, look) { scope.launch { looks.apply(look) } } }
    Group(tr(R.string.prism_s_looks)) {
        FlowRow(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BuiltInLooks.all.filter { (Seasons.shown(it.id, today) && it.id != seasonLook?.id) || it.id == current }.forEach { look ->
                LookCard(looks, look, look.id == current, onPick = { scope.launch { looks.apply(look) } })
            }
        }
    }
    Group(tr(R.string.your_looks)) {
        if (mine.isEmpty()) StateLine(tr(R.string.looks_you_save_show_here_save))
        else FlowRow(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            mine.forEach { look ->
                LookCard(looks, look, look.id == current, onPick = { scope.launch { looks.apply(look) } }) {
                    IconButton(onClick = { copyCode(look) }, Modifier.size(28.dp)) { Icon(PrismIcons.Copy, DesktopWords.COPY_LOOK_CODE, Modifier.size(16.dp)) }
                    IconButton(onClick = { renaming = look }, Modifier.size(28.dp)) { Icon(PrismIcons.Edit, tr(R.string.rename), Modifier.size(16.dp)) }
                    IconButton(onClick = { looks.delete(look.id) }, Modifier.size(28.dp).testTag("settings_look_delete_${look.id}")) {
                        Icon(PrismIcons.Delete, tr(R.string.delete), Modifier.size(16.dp))
                    }
                }
            }
        }
    }
    ctx.actions.gallery?.let { gallery ->
        var community by remember { mutableStateOf(false) }
        Group(tr(R.string.from_the_community)) {
            // I239: the gallery grows with every Look added, so it opens on its own.
            LinkRow(
                tr(R.string.community_looks), Modifier.testTag(CommunityTags.OPEN), value = tr(R.string.looks_people_shared_on_github),
                icon = PrismIcons.Globe, info = tr(R.string.the_list_is_downloaded_from_prism),
            ) { community = true }
            LinkRow(
                tr(R.string.add_your_look), Modifier.testTag(CommunityTags.ADD), value = tr(R.string.by_pull_request_on_github),
                icon = PrismIcons.OpenInNew, info = tr(R.string.save_your_look_share_it_as),
            ) { ctx.actions.openLink(LookGallery.ADD_YOURS) }
        }
        if (community) CommunityLooksDialog(gallery, looks, current, ctx.actions.openLink, onPick = { community = false; onPending(it) }) { community = false }
    }
    Group(tr(R.string.day_and_night)) {
        fun set(s: LookSchedule) = looks.setSchedule(s)
        // While it's on, the row says what comes next and when (the phone's).
        val next = if (!sch.on) null else remember(sch) { looks.nextTurn(sch) }.let { turn ->
            tr(R.string.next_at, lookName(if (turn.to == SunClock.Part.DAY) sch.day else sch.night), timeAt(turn.at))
        }
        SwitchRow(
            tr(R.string.day_and_night_looks), sch.on, Modifier.testTag(LooksTags.NEXT), value = next ?: tr(R.string.one_look_by_day_another_by),
            info = tr(R.string.like_theme_system_for_whole_looks), changed = sch.on,
        ) { set(sch.copy(on = it)) }
        if (sch.on) {
            val ids = all.map { it.id }
            PickListRow(tr(R.string.by_day), (ids + sch.day).distinct(), sch.day, ::lookName) { set(sch.copy(day = it)) }
            PickListRow(tr(R.string.by_night), (ids + sch.night).distinct(), sch.night, ::lookName) { set(sch.copy(night = it)) }
            ChoiceRow(tr(R.string.switch_text), listOf(true, false), sch.sun, { if (it) tr(R.string.sunrise_sunset) else tr(R.string.set_times) }) { set(sch.copy(sun = it)) }
            if (!sch.sun) {
                PickListRow(tr(R.string.day_starts_at), halfHours, sch.dayAt - sch.dayAt % 30, ::timeText, value = timeText(sch.dayAt)) { set(sch.copy(dayAt = it)) }
                PickListRow(tr(R.string.night_starts_at), halfHours, sch.nightAt - sch.nightAt % 30, ::timeText, value = timeText(sch.nightAt)) { set(sch.copy(nightAt = it)) }
            }
        }
    }
    Group(tr(R.string.tl_history_and_editing)) {
        if (steps.isEmpty()) StateLine(tr(R.string.your_last_changes_to_the_look, LookStore.MAX_STEPS))
        steps.forEachIndexed { i, step ->
            val at = java.time.Instant.ofEpochMilli(step.at).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
                .format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT))
            LinkRow(
                step.label, value = if (i == 0) tr(R.string.d_override_look_step_undo, at) else tr(R.string.d_override_look_step_go_back, at),
                icon = PrismIcons.Undo, action = true,
            ) { looks.goBack(i) }
        }
        if (steps.isNotEmpty()) LinkRow(tr(R.string.clear_history), value = tr(R.string.your_look_stays_as_it_is), icon = PrismIcons.Delete, action = true) { clearing = true }
    }

    if (saving) NameDialog(tr(R.string.save_as_a_look), tr(R.string.my_look), onDismiss = { saving = false }) { name ->
        saving = false
        scope.launch { looks.saveCurrent(name) }
    }
    renaming?.let { look -> NameDialog(tr(R.string.rename), look.name, onDismiss = { renaming = null }) { name -> renaming = null; looks.rename(look.id, name) } }
    if (clearing) AlertDialog(
        onDismissRequest = { clearing = false },
        title = { Text(tr(R.string.clear_the_look_s_history)) },
        text = { Text(tr(R.string.you_won_t_be_able_to)) },
        confirmButton = { TextButton(onClick = { looks.clearHistory(); clearing = false }) { Text(tr(R.string.clear)) } },
        dismissButton = { TextButton(onClick = { clearing = false }) { Text(tr(R.string.cancel)) } },
    )
}

/** A Look's card: its page drawn in its own colors (the theme's code on the Look's settings), its name, a ring when on. */
@Composable
internal fun LookCard(looks: LookStore, look: Look, on: Boolean, onPick: () -> Unit, actions: (@Composable () -> Unit)? = null) {
    val s = remember(look) { looks.preview(look) }
    val colors = rememberColors(s, com.prism.music.ui.theme.isAppDark(s))
    Surface(
        onClick = onPick, shape = RoundedCornerShape(16.dp),
        border = if (on) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.width(168.dp).testTag(LooksTags.card(look.id)),
    ) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PageSample(colors, Modifier.fillMaxWidth().height(96.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(look.name, Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                actions?.invoke()
            }
        }
    }
}

/** A name to type, for saving or renaming a Look. */
@Composable
private fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onDone: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true, label = { Text(tr(R.string.name)) }, modifier = Modifier.fillMaxWidth().testTag(LooksTags.NAME)) },
        confirmButton = { TextButton(onClick = { onDone(name) }) { Text(tr(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) } },
    )
}
