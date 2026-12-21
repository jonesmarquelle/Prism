package desktop.ui.settings.pages

import kotlinx.coroutines.flow.first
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.looks.GalleryLook
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookGallery
import com.prism.music.data.looks.LookStore
import com.prism.music.data.looks.Season
import com.prism.music.data.looks.SeasonPrompt
import com.prism.music.data.looks.Seasons
import com.prism.music.tr
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Tags for tests. */
object CommunityTags {
    const val OPEN = "settings_looks_community"
    const val DIALOG = "community_looks"
    const val SEARCH = "community_search"
    const val STATE = "community_state"
    const val REFRESH = "community_refresh"
    const val ADD = "settings_looks_add_yours"
    const val SEASON = "settings_looks_season"
    const val SEASON_USE = "settings_looks_season_use"
    const val HOLIDAY = "holiday_mode"
    const val HOLIDAY_ON = "holiday_mode_on"
    const val HOLIDAY_NO = "holiday_mode_no"
    const val OPEN_FILE = "settings_looks_open_file"
}

/** The search box shows once the gallery has more Looks than this (the phone's). */
const val COMMUNITY_SEARCH_FROM = 8

/** What the community gallery shows: loading, its Looks, or why it couldn't load. */
sealed interface CommunityGallery {
    data object Loading : CommunityGallery
    data class Shown(val looks: List<GalleryLook>) : CommunityGallery
    data class Failed(val why: String) : CommunityGallery
}

/** Kept while Prism runs, so the list isn't downloaded again each time it's opened (the phone's). */
internal val communityGallery = mutableStateOf<CommunityGallery>(CommunityGallery.Loading)

/**
 * What the gallery lists (the phone's communityLooksShown): newest first (the index adds a Look at its end), and with
 * [query], only the Looks whose name, author or note holds each of its words.
 */
fun communityLooksShown(looks: List<GalleryLook>, query: String): List<GalleryLook> {
    val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return looks.asReversed().filter { g ->
        val hay = (g.look.name + " " + g.entry.by + " " + g.entry.note).lowercase()
        words.all { it in hay }
    }
}

/**
 * Community Looks (the phone's 1.8.9.5 screen, I239), in a window's dialog: the gallery downloaded from Prism's GitHub
 * when it's opened, newest first, a search box past [COMMUNITY_SEARCH_FROM] Looks, Refresh, and "Add your Look". A
 * click downloads the Look's photos (if it has a file) and hands it to [onPick], which shows it before it's applied.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CommunityLooksDialog(gallery: LookGallery, looks: LookStore, current: String?, openLink: (String) -> Unit, onPick: (Look) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var shown by communityGallery
    var opening by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var loadJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // One load at a time: Refresh during a load replaces it, so an older answer can't land over a newer one.
    fun load(refresh: Boolean) {
        loadJob?.cancel()
        loadJob = scope.launch {
            shown = CommunityGallery.Loading
            val result = runCatching { gallery.looks(refresh) }
            ensureActive()
            shown = result.fold(
                { CommunityGallery.Shown(it) },
                { CommunityGallery.Failed(if (it is java.net.UnknownHostException) tr(R.string.you_re_offline) else it.message ?: tr(R.string.couldn_t_reach_github)) },
            )
        }
    }
    LaunchedEffect(Unit) { if (shown !is CommunityGallery.Shown) load(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = 560.dp, max = 760.dp).testTag(CommunityTags.DIALOG),
        title = {
            Column {
                Text(tr(R.string.community_looks), style = MaterialTheme.typography.titleLarge)
                Text(tr(R.string.looks_people_shared_on_github), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (val g = shown) {
                    CommunityGallery.Loading -> Row(Modifier.fillMaxWidth().padding(24.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator(Modifier.size(28.dp)) }
                    is CommunityGallery.Failed -> CommunityState(tr(R.string.couldn_t_load_the_gallery) + " · " + g.why)
                    is CommunityGallery.Shown -> {
                        if (g.looks.isEmpty()) CommunityState(tr(R.string.no_community_looks_yet_yours_could))
                        else {
                            if (g.looks.size > COMMUNITY_SEARCH_FROM) OutlinedTextField(
                                query, { query = it.take(60) }, singleLine = true, label = { Text(tr(R.string.search_community_looks)) },
                                modifier = Modifier.fillMaxWidth().testTag(CommunityTags.SEARCH),
                            )
                            val list = communityLooksShown(g.looks, query)
                            if (list.isEmpty()) CommunityState(tr(R.string.no_matches))
                            else FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                list.forEach { picked ->
                                    LookCard(looks, picked.look, picked.look.id == current, onPick = {
                                        // Marked before the launch, so a second click doesn't start a second download.
                                        if (opening == null) {
                                            opening = picked.entry.id
                                            problem = null
                                            scope.launch {
                                                try {
                                                    val look = gallery.fetch(picked, looks)
                                                    ensureActive()
                                                    onPick(look)
                                                } catch (e: kotlinx.coroutines.CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    problem = e.message ?: tr(R.string.couldn_t_download_that_look)
                                                } finally {
                                                    opening = null
                                                }
                                            }
                                        }
                                    })
                                }
                            }
                            if (opening != null) CommunityState(tr(R.string.downloading_its_photos))
                            problem?.let { CommunityState(it) }
                        }
                    }
                }
                Text(tr(R.string.the_list_is_downloaded_from_prism), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.close)) } },
        dismissButton = {
            Row {
                TextButton(onClick = { load(true) }, modifier = Modifier.testTag(CommunityTags.REFRESH)) { Text(tr(R.string.refresh_the_list)) }
                TextButton(onClick = { openLink(LookGallery.ADD_YOURS) }) { Text(tr(R.string.add_your_look)) }
            }
        },
    )
}

@Composable
private fun CommunityState(text: String) = Text(
    text, Modifier.fillMaxWidth().padding(vertical = 10.dp).testTag(CommunityTags.STATE),
    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
)

/** The season's Look in its month, on a card of its own above Prism's (the phone's SeasonCard): its page drawn in its colors. */
@Composable
fun SeasonCard(looks: LookStore, look: Look, onUse: () -> Unit) {
    val s = remember(look) { looks.preview(look) }
    val colors = rememberColors(s, com.prism.music.ui.theme.isAppDark(s))
    Surface(shape = RoundedCornerShape(20.dp), tonalElevation = 1.dp, modifier = Modifier.fillMaxWidth().testTag(CommunityTags.SEASON)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            PageSample(colors, Modifier.width(120.dp).height(76.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(tr(R.string.for_the_season, look.name), style = MaterialTheme.typography.titleSmall)
                if (look.note.isNotBlank()) Text(look.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(tr(R.string.season_info), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(10.dp))
            Button(onClick = onUse, modifier = Modifier.testTag(CommunityTags.SEASON_USE)) { Text(tr(R.string.use_it)) }
        }
    }
}

/**
 * Holiday Mode (the phone's 1.8.0 question): asked once a season, the first time Prism opens in its month after
 * setting up ([SeasonPrompt]). The season's background, small and moving, and what it changes. [onAnswer]: true turns
 * it on; false for No thanks or closing it (asked either way).
 */
@Composable
fun HolidayModeDialog(season: Season, onAnswer: (Boolean) -> Unit) {
    val s = desktop.ui.theme.PrismDesktopTheme.settings
    val style = com.prism.music.ui.theme.Backdrop.entries.first { it.name == season.backdrop }
    AlertDialog(
        onDismissRequest = { onAnswer(false) },
        modifier = Modifier.widthIn(max = 480.dp).testTag(CommunityTags.HOLIDAY),
        title = { Text(tr(R.string.holiday_mode)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.fillMaxWidth().height(150.dp).clip(RoundedCornerShape(16.dp))) {
                    com.prism.music.ui.theme.BackdropLayer(style, null, 0f, s.backdropMotion && !s.reduceMotion, Modifier.fillMaxSize())
                }
                Text(tr(if (season == Season.HARVEST) R.string.holiday_mode_harvest else R.string.holiday_mode_holiday), style = MaterialTheme.typography.bodyMedium)
            }
        },
        confirmButton = { TextButton(onClick = { onAnswer(true) }, modifier = Modifier.testTag(CommunityTags.HOLIDAY_ON)) { Text(tr(R.string.turn_on)) } },
        dismissButton = { TextButton(onClick = { onAnswer(false) }, modifier = Modifier.testTag(CommunityTags.HOLIDAY_NO)) { Text(tr(R.string.no_thanks)) } },
    )
}

/**
 * The once-a-season question, where the main window shows: a moment after Prism opens in a seasonal month, unless it
 * was asked this season, Prism isn't set up yet, or the season's Look is already on; never over the tour. Kept in the phone's "prompts"
 * preferences (beside the Looks).
 */
@Composable
fun HolidayModeQuestion(looks: LookStore, prompts: android.content.Context, onboarded: Boolean, today: () -> LocalDate = { Seasons.today() }) {
    var ask by remember { mutableStateOf<Season?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(onboarded) {
        if (!onboarded) return@LaunchedEffect
        kotlinx.coroutines.delay(1_500)
        // Not over the first-run tour: the question waits until it ends, then a moment more.
        if (desktop.ui.tour.DesktopCoach.run != null) {
            androidx.compose.runtime.snapshotFlow { desktop.ui.tour.DesktopCoach.run }.first { it == null }
            kotlinx.coroutines.delay(1_500)
        }
        val date = today()
        val onLook = Seasons.current(date)?.let { com.prism.music.data.looks.BuiltInLooks.of(it.lookId) }
            ?.takeIf { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { looks.isOn(it) } }?.id
        ask = SeasonPrompt.due(date, SeasonPrompt.asked(prompts), onboarded, onLook)
    }
    ask?.let { season ->
        HolidayModeDialog(season) { yes ->
            SeasonPrompt.markAsked(prompts, season, today())
            ask = null
            if (yes) com.prism.music.data.looks.BuiltInLooks.of(season.lookId)?.let { look -> scope.launch { looks.apply(look) } }
        }
    }
}

/** Windows' file dialog for a Look file (`.prismlook`). Null when the listener cancels. */
fun pickLookFile(): java.io.File? = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, tr(R.string.open_a_look_file), java.awt.FileDialog.LOAD)
    try {
        dialog.file = "*.${LookStore.FILE_EXTENSION}"
        dialog.isVisible = true
        val name = dialog.file ?: return null
        java.io.File(dialog.directory, name)
    } finally {
        dialog.dispose()
    }
}.getOrNull()
