package desktop.ui.extras

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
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
import com.prism.music.data.SongVersions
import com.prism.music.data.innertube.SongFacts
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.data.extras.OwnCovers
import desktop.data.extras.SongExtras
import desktop.ui.components.CoverArt
import desktop.ui.theme.PrismDesktopTheme
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Tags for tests. */
object ExtrasTags {
    const val CREDITS = "extras_credits"
    const val DETAILS = "extras_details"
    const val VERSIONS = "extras_versions"
    const val VERSIONS_FILTER = "extras_versions_filter"
    const val VERSIONS_SEARCH = "extras_versions_search"
    const val VERSION_OWN = "extras_version_own"
    fun version(id: String) = "extras_version_$id"
    const val COVER = "extras_cover"
    const val COVER_PHOTO = "extras_cover_photo"
    const val COVER_RESET = "extras_cover_reset"
    const val OTHER_COVER = "extras_other_cover"
    const val BEST_PART = "extras_best_part"
    const val BEST_PART_SAVE = "extras_best_part_save"
    const val BEST_PART_FORGET = "extras_best_part_forget"
    const val BEST_PART_NOW = "extras_best_part_now"
    const val BEST_PART_TIME = "extras_best_part_time"
    const val STATE = "extras_state"
}

/** Which song extra a menu opened. */
enum class SongExtra { CREDITS, DETAILS, VERSIONS, COVER }

/** The dialog for [extra] of [song]; [onMessage] says what changed (the window's status line). */
@Composable
fun SongExtraDialog(extra: SongExtra, song: Song, extras: SongExtras, onMessage: (String) -> Unit, onDismiss: () -> Unit) {
    when (extra) {
        SongExtra.CREDITS -> SongCreditsDialog(song, extras, onDismiss)
        SongExtra.DETAILS -> SongDetailsDialog(song, extras, onDismiss)
        SongExtra.VERSIONS -> SongVersionsDialog(song, extras, onMessage, onDismiss)
        SongExtra.COVER -> ChangeCoverDialog(CoverTarget.of(song), extras, onMessage, onDismiss)
    }
}

/** A whole number as the computer's language writes it: "4,123,456,789". */
fun wholeNumber(n: Long, locale: Locale = Locale.getDefault()): String = java.text.NumberFormat.getIntegerInstance(locale).format(n)

/** A date as the computer's language writes it: "November 29, 2019". */
fun longDate(d: LocalDate, locale: Locale = Locale.getDefault()): String = d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale))

/** "3:41" for a point in a song. */
fun clock(ms: Long): String = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

@Composable
private fun ExtrasDialog(title: String, subtitle: String?, tag: String, onDismiss: () -> Unit, confirm: @Composable () -> Unit = {
    TextButton(onClick = onDismiss) { Text(tr(R.string.close)) }
}, dismiss: (@Composable () -> Unit)? = null, body: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.widthIn(min = 380.dp, max = 520.dp).testTag(tag),
        title = {
            Column {
                Text(title, style = MaterialTheme.typography.titleLarge)
                if (!subtitle.isNullOrBlank()) Text(
                    subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        },
        text = { Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) { body() } },
        confirmButton = confirm,
        dismissButton = dismiss,
    )
}

@Composable
internal fun Quiet(text: String) = Text(
    text, Modifier.testTag(ExtrasTags.STATE), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
)

@Composable
internal fun Spinner() = CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)

@Composable
internal fun Fact(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun byline(song: Song) = listOf(song.title, song.artistText).filter { it.isNotBlank() }.joinToString(" · ")

/** A song's credits (Reddit 1.7): who performed, wrote and produced it, as YouTube Music lists them. */
@Composable
fun SongCreditsDialog(song: Song, extras: SongExtras, onDismiss: () -> Unit) {
    ExtrasDialog(tr(R.string.song_credits), byline(song), ExtrasTags.CREDITS, onDismiss) {
        CreditsBody(song, extras)
    }
}

/** The credits themselves (also in the full player's About). */
@Composable
internal fun CreditsBody(song: Song, extras: SongExtras) {
    // null while loading; an empty list when YouTube has none.
    val credits by produceState<Result<List<Pair<String, List<String>>>>?>(null, song.id) {
        value = withContext(Dispatchers.IO) { runCatching { extras.credits(song) } }
    }
    val r = credits
    when {
        r == null -> Spinner()
        r.isFailure -> Quiet(tr(R.string.couldn_t_load_the_credits_check))
        r.getOrThrow().isEmpty() -> Quiet(if (song.isVideo) tr(R.string.music_videos_don_t_come_with) else tr(R.string.youtube_music_has_no_credits_for))
        else -> r.getOrThrow().forEach { (title, names) -> Fact(title, names.joinToString("\n")) }
    }
}

/** A song's plays and dates (#211), and this computer's plays of it: only what's known has a row. */
@Composable
fun SongDetailsDialog(song: Song, extras: SongExtras, onDismiss: () -> Unit) {
    val shown = SongVersions.shownOf(song)
    ExtrasDialog(tr(R.string.song_details), byline(shown), ExtrasTags.DETAILS, onDismiss) {
        DetailsBody(song, extras)
    }
}

/** The details themselves (also in the full player's About). */
@Composable
internal fun DetailsBody(song: Song, extras: SongExtras) {
    val picks by extras.versions.picks.collectAsState()
    val pickedId = picks[song.id]?.id
    val shown = SongVersions.shownOf(song)
    val facts by produceState<Result<SongFacts>?>(null, song.id, pickedId) {
        value = null
        value = withContext(Dispatchers.IO) { runCatching { extras.facts(song) } }
    }
    val mine by produceState(0, song.id) {
        value = withContext(Dispatchers.IO) { runCatching { extras.plays(song.id) }.getOrDefault(0) }
    }
    val r = facts
    val f = r?.getOrNull()
    if (r == null) Spinner()
    f?.count?.let { Fact(if (shown.isVideo) tr(R.string.song_details_views) else tr(R.string.song_details_plays), wholeNumber(it)) }
    f?.releasedOn?.let { Fact(tr(R.string.song_details_released), longDate(it)) }
    // When the upload went up isn't when the song came out, so it isn't called that.
    if (f?.releasedOn == null) f?.publishedOn?.let { Fact(tr(R.string.song_details_on_youtube_since), longDate(it)) }
    if (mine > 0) Fact(tr(R.string.song_details_your_plays), wholeNumber(mine.toLong()))
    if (r?.isFailure == true && mine == 0) Quiet(tr(R.string.song_details_couldnt_load))
    else if (f?.isEmpty == true && mine == 0) Quiet(tr(R.string.song_details_none))
}

/**
 * "Play a different version" (1.7.9, #328, #393): the other recordings YouTube has of the song's title, with their
 * album and length, narrowed by typed words (and YouTube searched for them when nothing listed fits). The one picked
 * plays in the song's place from now on; Original goes back to it.
 */
@Composable
fun SongVersionsDialog(song: Song, extras: SongExtras, onMessage: (String) -> Unit, onDismiss: () -> Unit) {
    var query by remember(song.id) { mutableStateOf("") }
    var searchFor by remember(song.id) { mutableStateOf<String?>(null) }
    fun choose(pick: SongVersions.Pick?) {
        extras.pickVersion(song, pick)
        onMessage(if (pick == null) tr(R.string.plays_as_itself_again) else tr(R.string.plays_as_this_version_from_now))
        onDismiss()
    }
    ExtrasDialog(tr(R.string.play_a_different_version), tr(R.string.the_one_you_pick_plays_for), ExtrasTags.VERSIONS, onDismiss) {
        // Asked from inside the dialog, whose content composes apart from this: an answer can't arrive before what shows
        // it is watching for it (the phone's sheets found the same under test).
        val picks by extras.versions.picks.collectAsState()
        val picked = picks[song.id]?.id
        val found by produceState<Result<List<Song>>?>(null, song.id) {
            value = withContext(Dispatchers.IO) { runCatching { extras.otherVersions(song) } }
        }
        val searched by produceState<Result<List<Song>>?>(null, song.id, searchFor) {
            val words = searchFor ?: run { value = null; return@produceState }
            value = null
            value = withContext(Dispatchers.IO) { runCatching { extras.searched(song, words) } }
        }
        OutlinedTextField(
            query, { query = it; if (searchFor != null && it.trim() != searchFor) searchFor = null },
            label = { Text(tr(R.string.versions_filter)) }, singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag(ExtrasTags.VERSIONS_FILTER),
        )
        val filtering = query.isNotBlank()
        VersionRow(song, tr(R.string.version_original), picked == null, Modifier.testTag(ExtrasTags.VERSION_OWN)) { choose(null) }
        val r = found
        val listed = r?.getOrNull()?.let { SongVersions.matching(it, query) }
        when {
            r == null -> Spinner()
            r.isFailure -> if (!filtering) Quiet(tr(R.string.couldn_t_look_for_other_versions))
            r.getOrThrow().isEmpty() -> if (!filtering) Quiet(tr(R.string.youtube_has_no_other_version_of))
            else -> listed.orEmpty().forEach { v ->
                VersionRow(v, if (SongVersions.sameRecording(song, v)) tr(R.string.another_upload) else null, picked == v.id, Modifier.testTag(ExtrasTags.version(v.id))) {
                    choose(SongVersions.Pick(v.id, SongExtras.versionLabel(v), v))
                }
            }
        }
        if (filtering && r != null && listed.isNullOrEmpty()) {
            val words = query.trim()
            if (searchFor != words) Row(
                Modifier.fillMaxWidth().clickable { searchFor = words }.padding(vertical = 8.dp).testTag(ExtrasTags.VERSIONS_SEARCH),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(PrismIcons.Search, null, Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(tr(R.string.versions_search_youtube, words), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else {
                val s = searched
                when {
                    s == null -> Spinner()
                    s.isFailure -> Quiet(tr(R.string.couldn_t_look_for_other_versions))
                    s.getOrThrow().isEmpty() -> Quiet(tr(R.string.no_matches))
                    else -> s.getOrThrow().forEach { v ->
                        VersionRow(v, null, picked == v.id, Modifier.testTag(ExtrasTags.version(v.id))) { choose(SongVersions.Pick(v.id, SongExtras.versionLabel(v), v)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionRow(v: Song, tag: String?, current: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        CoverArt(v.thumbnail, v.id, PrismDesktopTheme.shapes.rounded(6.dp), Modifier.size(44.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(v.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                listOfNotNull(tag, SongExtras.versionLabel(v).takeIf { it.isNotBlank() }).distinct().joinToString(" · "),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        if (current) Icon(PrismIcons.Check, tr(R.string.playing_this_one), Modifier.padding(start = 8.dp).size(18.dp))
    }
}

/**
 * What a picture is picked for (#305, 1.7.6): a song, an album (whose songs show it too), an artist's photo or a
 * playlist's cover. [original] is its own picture; [song] lets "Change cover" offer other versions' covers.
 */
data class CoverTarget(val key: String, val title: String, val original: String?, val song: Song? = null, val photo: Boolean = false) {
    companion object {
        fun of(song: Song) = CoverTarget(OwnCovers.songKey(song.id), song.title, song.thumbnail, song)
        fun album(id: String, title: String, thumbnail: String?) = CoverTarget(OwnCovers.albumKey(id), title, thumbnail)
        fun artist(id: String, name: String, thumbnail: String?) = CoverTarget(OwnCovers.artistKey(id), name, thumbnail, photo = true)
        fun playlist(id: String, title: String, thumbnail: String?) = CoverTarget(id, title, thumbnail)
    }
}

/**
 * Change a song's, an album's or a playlist's cover, or an artist's photo: a picture from this computer (Windows' file
 * dialog; kept as a square in Prism's folder), another version's cover (a song), or back to its own.
 */
@Composable
fun ChangeCoverDialog(
    target: CoverTarget, extras: SongExtras, onMessage: (String) -> Unit, onDismiss: () -> Unit,
    /** Windows' file dialog for a picture (tests answer it). */
    pickFile: () -> java.io.File? = { desktop.ui.settings.pages.pickImageFile() },
) {
    val scope = rememberCoroutineScope()
    val own = extras.covers.custom(target.key)
    val shapes = PrismDesktopTheme.shapes
    val shape = if (target.photo) androidx.compose.foundation.shape.CircleShape else shapes.rounded(8.dp)
    ExtrasDialog(
        if (target.photo) tr(R.string.change_picture) else tr(R.string.change_cover), target.title, ExtrasTags.COVER, onDismiss,
        confirm = {
            Button(onClick = {
                scope.launch {
                    val file = withContext(Dispatchers.IO) { pickFile() } ?: return@launch
                    val prepared = withContext(Dispatchers.IO) { extras.covers.preparePhoto(target.key, file) }
                    val ok = prepared != null
                    if (prepared != null) extras.covers.commitPhoto(target.key, prepared)
                    onMessage(if (ok) tr(R.string.cover_changed) else tr(R.string.couldn_t_use_that_picture))
                    if (ok) onDismiss()
                }
            }, modifier = Modifier.testTag(ExtrasTags.COVER_PHOTO)) { Text(tr(R.string.choose_a_photo)) }
        },
        dismiss = {
            Row {
                if (own != null) TextButton(onClick = {
                    extras.covers.reset(target.key)
                    onMessage(tr(R.string.its_own_cover_again))
                    onDismiss()
                }, modifier = Modifier.testTag(ExtrasTags.COVER_RESET)) { Text(tr(R.string.use_the_original)) }
                TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) }
            }
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CoverArt(target.original, target.key, shape, Modifier.size(84.dp))
                Text(tr(R.string.its_own_cover), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (own != null) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CoverArt(own, target.key + "#own", shape, Modifier.size(84.dp))
                Text(tr(R.string.yours), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val others by produceState<List<String>?>(null, target.key) {
            val song = target.song?.takeIf { !it.isLocal && !it.isEpisode } ?: run { value = emptyList(); return@produceState }
            value = withContext(Dispatchers.IO) { runCatching { extras.otherCovers(song) }.getOrDefault(emptyList()) }
        }
        val list = others
        if (target.song != null && list == null) Spinner()
        if (!list.isNullOrEmpty()) {
            Text(tr(R.string.covers_of_other_versions), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                list.forEach { url ->
                    CoverArt(
                        url, url, shapes.rounded(8.dp),
                        Modifier.size(76.dp).testTag(ExtrasTags.OTHER_COVER)
                            .then(if (url == own) Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, shapes.rounded(8.dp)) else Modifier)
                            .clickable {
                                extras.covers.useImage(target.key, url)
                                onMessage(tr(R.string.cover_changed))
                                onDismiss()
                            },
                    )
                }
            }
        }
    }
}

/** Keeps a best part inside the song: at least a second before its end. */
internal fun clampBestPartMs(ms: Long, durationMs: Long): Long = ms.coerceIn(0L, (durationMs - 1_000L).coerceAtLeast(0L))

/**
 * "Your best part" (the phone's BestPartSheet): where Best part takes you in this song. Starts at the listener's own,
 * else the one Prism found ([automatic]), else where the song is; ±5 s, Now, and a bar to pick a moment; "Listen from
 * here" tries it; Save keeps it; "Forget my best part" goes back to Prism's.
 */
@Composable
fun BestPartDialog(
    song: Song, durationMs: Long, automatic: Long?, positionNow: () -> Long, onListen: (Long) -> Unit,
    extras: SongExtras, onMessage: (String) -> Unit, onDismiss: () -> Unit,
) {
    val duration = durationMs.takeIf { it > 0 } ?: (song.durationSec * 1000L).takeIf { it > 0 } ?: 1L
    val mine = remember(song.id) { extras.bestParts.mine(song.id) }
    var at by remember(song.id) { mutableStateOf(clampBestPartMs(mine ?: automatic ?: positionNow(), duration)) }
    fun set(ms: Long) { at = clampBestPartMs(ms, duration) }
    ExtrasDialog(
        tr(R.string.your_best_part), tr(R.string.where_best_part_takes_you_in), ExtrasTags.BEST_PART, onDismiss,
        confirm = {
            Button(onClick = { extras.bestParts.set(song.id, at); onDismiss() }, modifier = Modifier.testTag(ExtrasTags.BEST_PART_SAVE)) { Text(tr(R.string.save)) }
        },
        dismiss = {
            Row {
                TextButton(onClick = { onListen(at) }) { Text(tr(R.string.listen_from_here)) }
                if (mine != null) TextButton(onClick = { extras.bestParts.set(song.id, null); onDismiss() }, modifier = Modifier.testTag(ExtrasTags.BEST_PART_FORGET)) {
                    Text(tr(R.string.forget_my_best_part))
                }
                TextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) }
            }
        },
    ) {
        Text(clock(at), style = MaterialTheme.typography.displaySmall, modifier = Modifier.align(Alignment.CenterHorizontally).testTag(ExtrasTags.BEST_PART_TIME))
        Text(
            when {
                automatic != null && kotlin.math.abs(at - automatic) < 1_000 -> tr(R.string.the_part_people_replay_most)
                mine != null && at == mine -> tr(R.string.your_pick)
                else -> tr(R.string.pick_a_moment_on_the_bar)
            },
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Slider(at.toFloat() / duration, { set((it * duration).toLong()) })
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { set(at - 5_000) }) { Text("−5 s") }
            TextButton(onClick = { set(at + 5_000) }) { Text("+5 s") }
            TextButton(onClick = { set(positionNow()) }, modifier = Modifier.testTag(ExtrasTags.BEST_PART_NOW)) { Text(tr(R.string.now, clock(positionNow()))) }
        }
    }
}
