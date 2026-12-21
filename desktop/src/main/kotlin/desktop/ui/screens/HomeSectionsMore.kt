package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.model.MoodItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.seasonal.HolidayMixes
import com.prism.music.tr
import desktop.data.ListeningData
import desktop.data.MusicSource
import desktop.data.Played
import desktop.foryou.HomeExtras
import desktop.ui.components.CoverArt
import desktop.ui.components.MoodTile
import desktop.ui.components.ShelfSection
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.launch
import java.time.LocalDate
import com.prism.music.ui.theme.PrismIcons as PhoneIcons

/** A section's strapline and title; with [onOpen], the title opens the section's own page. */
@Composable
internal fun SectionTitle(title: String, strapline: String?, onOpen: (() -> Unit)? = null, tag: String? = null) {
    val colors = PrismDesktopTheme.colors
    if (!strapline.isNullOrBlank()) {
        Text(strapline.uppercase(), style = MaterialTheme.typography.labelSmall, color = colors.sectionEyebrow, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(2.dp))
    }
    Row(
        Modifier.then(if (onOpen != null) Modifier.clip(PrismDesktopTheme.shapes.rounded(8.dp)).clickable(onClick = onOpen) else Modifier)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.headlineSmall, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (onOpen != null) Icon(PhoneIcons.ChevronRight, null, Modifier.padding(start = 4.dp).size(20.dp), tint = colors.material.onSurfaceVariant)
    }
    Spacer(Modifier.height(12.dp))
}

/** A row of song cards under a title and its strapline (and the title's way to the section's page). */
@Composable
internal fun SongShelf(
    title: String, strapline: String?, songs: List<Song>, tag: String, onPlaySongs: (List<Song>, Int) -> Unit, onNavigate: (Route) -> Unit,
    onOpen: (() -> Unit)? = null,
) {
    if (songs.isEmpty()) return
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        SectionTitle(title, strapline, onOpen, "${tag}_title")
        ShelfSection(Shelf("", items = songs.map(::SongItem)), tagPrefix = "${tag}_row", onPlaySongs = onPlaySongs, onNavigate = onNavigate)
    }
}

/** On repeat, Repeat rewind and Forgotten favorites, from this computer's plays (the phone's lines under their names). */
@Composable
internal fun YoursSection(block: HomeBlock.Yours, lists: YourLists.Lists, onPlaySongs: (List<Song>, Int) -> Unit, onNavigate: (Route) -> Unit) {
    val (songs, strapline) = when (block.key) {
        HomeSections.ON_REPEAT -> lists.onRepeat to tr(R.string.your_most_played_this_month)
        HomeSections.REPEAT_REWIND -> lists.repeatRewind to tr(R.string.what_you_used_to_play_on)
        else -> lists.forgotten to tr(R.string.favorites_you_haven_t_played_in)
    }
    SongShelf(block.title, strapline, songs, "home_${block.key.removePrefix("local:")}", onPlaySongs, onNavigate)
}

/** New from your artists: what's come out lately from the artists played here and in the library (desktop.foryou.NewReleases). */
@Composable
internal fun NewReleasesSection(title: String, extras: HomeExtras, onPlaySongs: (List<Song>, Int) -> Unit, onNavigate: (Route) -> Unit) {
    val releases by extras.releases.collectAsState()
    if (releases.isEmpty()) return
    Column(Modifier.fillMaxWidth().testTag("home_new_releases")) {
        SectionTitle(title, tr(R.string.from_artists_you_listen_to))
        ShelfSection(Shelf("", items = releases.take(15).map { it.asItem() }), tagPrefix = "home_new_releases_row", onPlaySongs = onPlaySongs, onNavigate = onNavigate)
    }
}

/**
 * Prism's holiday mixes (the phone's HolidaySection): each mix a card of its own drawn cover, in its season only. While
 * the row shows, the mixes are made ahead one at a time, so opening one is quick.
 */
@Composable
internal fun HolidaySection(title: String, extras: HomeExtras, onNavigate: (Route) -> Unit, today: LocalDate = LocalDate.now()) {
    val mixes = remember(today) { HolidayMixes.on(today) }
    if (mixes.isEmpty()) return
    LaunchedEffect(mixes, extras) { extras.holidays?.makeAhead(mixes) }
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Column(Modifier.fillMaxWidth().testTag("home_holiday")) {
        SectionTitle(title, tr(R.string.holiday_mixes_strapline))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            mixes.forEach { m ->
                Column(
                    Modifier.width(168.dp).clip(shapes.tile).clickable { onNavigate(Route.Mix(m.id, tr(m.name))) }.padding(4.dp)
                        .testTag("home_holiday_${m.key}"),
                ) {
                    com.prism.music.ui.screens.HolidayCover(m, Modifier.fillMaxWidth().aspectRatio(1f).clip(shapes.smallArt))
                    Spacer(Modifier.height(8.dp))
                    Text(tr(m.blurb), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** On this day: what was played here a year ago today. */
@Composable
internal fun OnThisDaySection(title: String, plays: List<Played>, onPlaySongs: (List<Song>, Int) -> Unit, onNavigate: (Route) -> Unit) {
    val today = remember { LocalDate.now() }
    val songs = remember(plays, today) { YourLists.onThisDay(plays, today) }
    if (songs.isEmpty()) return
    val day = remember(today) { today.minusYears(1).format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(com.prism.music.Strings.activeLocale())) }
    SongShelf(title, tr(R.string.on_this_day_line, day), songs, "home_on_this_day", onPlaySongs, onNavigate)
}

/** Your top genres, from your liked songs (the phone's TopGenresSection): colored tiles, each opening Liked songs on that genre. */
@Composable
internal fun GenresSection(title: String, liked: List<Song>, listening: ListeningData, onNavigate: (Route) -> Unit) {
    val genres by produceState(emptyList<Pair<String, Int>>(), liked, listening) {
        val sample = liked.take(150)
        if (sample.isEmpty()) return@produceState
        val found = HashMap<String, String>()
        runCatching { listening.genres(sample) { batch -> found.putAll(batch); value = topGenres(found) } }
        value = topGenres(found)
    }
    if (genres.isEmpty()) return
    val palette = listOf(0xFF7C5CFF, 0xFFFF3B5C, 0xFF00B4D8, 0xFF2EC27E, 0xFFFF6B35, 0xFFE056FD, 0xFFFFB627, 0xFF3A86FF)
    val shapes = PrismDesktopTheme.shapes
    Column(Modifier.fillMaxWidth().testTag("home_genres")) {
        SectionTitle(title, tr(R.string.from_your_liked_songs))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            genres.forEachIndexed { i, (g, n) ->
                val col = Color(palette[i % palette.size])
                Box(
                    Modifier.width(168.dp).height(64.dp).clip(shapes.tile).background(Brush.linearGradient(listOf(col, col.copy(alpha = 0.6f))))
                        .clickable { onNavigate(Route.PlaylistPage(desktop.ui.chrome.LIKED_PLAYLIST_ID, tr(R.string.liked_songs), genre = g)) }
                        .padding(12.dp).testTag("home_genre_$g"),
                ) {
                    Text(g, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.TopStart))
                    Text(com.prism.music.data.model.songCount(n), color = Color.White.copy(alpha = 0.8f), style = MaterialTheme.typography.labelSmall, modifier = Modifier.align(Alignment.BottomStart))
                }
            }
        }
    }
}

/** The eight genres most of [found] (song id → genre) are in. */
internal fun topGenres(found: Map<String, String>): List<Pair<String, Int>> =
    found.values.filter { it.isNotBlank() }.groupingBy { it }.eachCount().toList().sortedByDescending { it.second }.take(8)

/** YouTube Music's moods and genres, picked for you (the phone's Moods section on Home). */
@Composable
internal fun MoodsSection(title: String, musicSource: MusicSource, onNavigate: (Route) -> Unit) {
    val moods by produceState(emptyList<MoodItem>(), musicSource) {
        value = runCatching { musicSource.moodsAndGenres() }.getOrDefault(emptyList()).flatMap { it.items }.filterIsInstance<MoodItem>().take(12)
    }
    if (moods.isEmpty()) return
    Column(Modifier.fillMaxWidth().testTag("home_moods")) {
        SectionTitle(title, tr(R.string.picked_for_you), onOpen = { onNavigate(Route.Explore) })
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            moods.forEach { m -> MoodTile(m, onClick = { onNavigate(Route.Mood(m.id, m.params, m.title)) }) }
        }
    }
}

/**
 * A pinned album, playlist, artist or mix, or a rule section (the phone's own sections): its songs under its name (the
 * name opens its page), or, set to show as one tile, the cover, name and kind with Shuffle and Play.
 */
@Composable
internal fun OwnSection(block: HomeBlock.Own, sources: OwnSections.Sources, onPlaySongs: (List<Song>, Int) -> Unit, onNavigate: (Route) -> Unit) {
    val page = OwnSections.pageOf(block.key, block.title)
    val tag = "home_own_${block.key}"
    if (block.tile && page != null) {
        val scope = rememberCoroutineScope()
        fun start(shuffle: Boolean) = scope.launch {
            val songs = OwnSections.songs(block.key, sources).filter { !it.unavailable }
            if (songs.isNotEmpty()) onPlaySongs(if (shuffle) songs.shuffled() else songs, 0)
        }
        PinnedTile(block.title, OwnSections.kindOf(block.key), block.art, onOpen = { onNavigate(page) }, onPlay = { start(false) }, onShuffle = { start(true) }, tag = tag)
        return
    }
    val songs by produceState(emptyList<Song>(), block.key, sources) { value = OwnSections.songs(block.key, sources) }
    SongShelf(block.title, OwnSections.strapline(block.key), songs, tag, onPlaySongs, onNavigate, onOpen = page?.let { p -> { onNavigate(p) } })
}

/** A pinned album or playlist as one tile (the phone's PinnedTile): opens its page; Shuffle and Play load and play it. */
@Composable
internal fun PinnedTile(title: String, kind: String?, art: String?, onOpen: () -> Unit, onPlay: () -> Unit, onShuffle: () -> Unit, tag: String) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Row(
        Modifier.fillMaxWidth().clip(shapes.tile).background(colors.tileSurface).clickable(onClick = onOpen).padding(10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CoverArt(art, title, shape = shapes.smallArt, modifier = Modifier.size(84.dp), contentDescription = title)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, color = colors.material.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (kind != null) Text(kind, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant, maxLines = 1)
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(44.dp).clip(CircleShape).background(colors.material.secondaryContainer).clickable(onClick = onShuffle).testTag("${tag}_shuffle"),
            contentAlignment = Alignment.Center,
        ) { Icon(PhoneIcons.named("Shuffle"), tr(R.string.shuffle_2, title), Modifier.size(20.dp), tint = colors.material.onSecondaryContainer) }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier.size(48.dp).clip(CircleShape).background(colors.material.primary).clickable(onClick = onPlay).testTag("${tag}_play"),
            contentAlignment = Alignment.Center,
        ) { Icon(PhoneIcons.named("Play"), tr(R.string.play, title), Modifier.size(24.dp), tint = colors.material.onPrimary) }
    }
}
