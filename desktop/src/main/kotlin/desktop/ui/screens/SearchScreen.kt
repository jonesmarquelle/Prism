package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.model.formatDuration
import desktop.ui.components.CoverArt
import desktop.ui.components.SongActions
import desktop.ui.components.SongMenuButton
import desktop.ui.components.onSecondaryClick
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import com.prism.music.R
import com.prism.music.tr
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme

internal enum class SearchTab(private val labelId: Int) {
    ALL(R.string.all),
    SONGS(R.string.songs),
    ALBUMS(R.string.albums),
    ARTISTS(R.string.artists),
    PLAYLISTS(R.string.playlists);

    val label: String get() = tr(labelId)
}

private sealed interface SearchUiState {
    data object Idle : SearchUiState
    data object Loading : SearchUiState
    data class Ready(val sections: SearchSections) : SearchUiState
    data class Error(val message: String) : SearchUiState
}

/** Search's results as shown: without explicit songs when "Hide them" is set (#216, the phone's ExplicitFilter.items). */
internal fun searchShown(sections: SearchSections, explicit: com.prism.music.data.prefs.ExplicitContent): SearchSections =
    sections.copy(songs = com.prism.music.data.ExplicitFilter.shown(explicit, sections.songs))

/** Live Search screen backed by [SearchSource] (Prism's `YouTubeMusic.search` in production). */
@Composable
fun SearchScreen(
    query: String,
    searchSource: SearchSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit = {},
    songActions: SongActions = SongActions.None,
    modifier: Modifier = Modifier,
    /** Moods & genres and your artists for the page before you type (Settings → Home & library → Arrange Search). */
    musicSource: desktop.data.MusicSource = desktop.data.EmptyMusicSource,
    listening: desktop.data.ListeningData = desktop.data.ListeningData.None,
    signedIn: Boolean = false,
    /** Recent searches (kept as the phone keeps them), shown before you type; null shows none. */
    recentSearches: desktop.data.RecentSearches? = null,
    /** A recent search clicked: search for it again (the search box takes it too). */
    onSearchFor: (String) -> Unit = {},
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing
    val settings = PrismDesktopTheme.settings

    // The filters in the listener's order (Search chips); Search opens on the first one.
    val tabs = remember(settings.searchChips) { searchTabOrder(settings.searchChips) }
    var selectedTab by remember(tabs) { mutableStateOf(tabs.first()) }
    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember { mutableStateOf<SearchUiState>(SearchUiState.Idle) }
    // A search is kept once something it found is played or opened (the box searches as you type, so not each letter);
    // Enter in the box keeps it too (the shell). Not while history is paused.
    val paused = com.prism.music.data.HistoryPause.paused(settings.behavior)
    fun keep() { recentSearches?.add(query, paused) }
    val playKept: (List<Song>, Int) -> Unit = { list, i -> keep(); onPlaySongs(list, i) }
    val openKept: (Route) -> Unit = { r -> keep(); onNavigate(r) }

    LaunchedEffect(query, retryTick) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            uiState = SearchUiState.Idle
            return@LaunchedEffect
        }
        uiState = SearchUiState.Loading
        uiState = runCatching { searchSource.search(trimmed) }
            .fold(
                onSuccess = { SearchUiState.Ready(it) },
                onFailure = { SearchUiState.Error(it.message ?: tr(R.string.d_search_unreachable)) },
            )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_search"),
    ) {
        Text(
            text = if (query.isBlank()) tr(R.string.search) else tr(R.string.d_search_results_for, query),
            style = MaterialTheme.typography.headlineMedium,
            color = colors.material.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))

        // Filter pills
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.horizontalScroll(rememberScrollState()),
        ) {
            tabs.forEach { tab ->
                val active = selectedTab == tab
                Box(
                    modifier = Modifier
                        .clip(shapes.pill)
                        .then(
                            if (active) Modifier.background(colors.chipActiveBg)
                            else Modifier.border(1.dp, colors.chipBorder, shapes.pill)
                        )
                        .clickable { selectedTab = tab }
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                        .testTag("search_tab_${tab.name.lowercase()}"),
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (active) colors.chipActiveText else colors.navText,
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        when (val state = uiState) {
            SearchUiState.Idle -> SearchLanding(musicSource, listening, signedIn, onNavigate, recentSearches, paused, onSearchFor)

            SearchUiState.Loading -> {
                Box(Modifier.fillMaxSize().testTag("search_loading"), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(color = colors.material.primary)
                        Text(
                            text = tr(R.string.d_search_searching),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.material.onSurfaceVariant,
                        )
                    }
                }
            }

            is SearchUiState.Error -> {
                Box(Modifier.fillMaxSize().testTag("search_error"), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = tr(R.string.d_search_failed),
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.material.onSurface,
                        )
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.material.onSurfaceVariant,
                        )
                        Button(onClick = { retryTick++ }, modifier = Modifier.testTag("search_retry")) {
                            Text(tr(R.string.d_retry))
                        }
                    }
                }
            }

            is SearchUiState.Ready -> {
                // #216: "Hide them" leaves explicit songs out of the results (albums, artists and playlists stay).
                val explicit = settings.behavior.explicitContent
                val sections = remember(state.sections, explicit) { searchShown(state.sections, explicit) }
                if (sections.isEmpty) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text(
                            text = tr(R.string.d_search_no_results),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.material.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val showSongs = (selectedTab == SearchTab.ALL || selectedTab == SearchTab.SONGS) && sections.songs.isNotEmpty()
                        val showAlbums = (selectedTab == SearchTab.ALL || selectedTab == SearchTab.ALBUMS) && sections.albums.isNotEmpty()
                        val showArtists = (selectedTab == SearchTab.ALL || selectedTab == SearchTab.ARTISTS) && sections.artists.isNotEmpty()
                        val showPlaylists = (selectedTab == SearchTab.ALL || selectedTab == SearchTab.PLAYLISTS) && sections.playlists.isNotEmpty()

                        if (showSongs) {
                            item("hdr_songs") {
                                SectionHeading(tr(R.string.songs))
                            }
                            val visibleSongs = if (selectedTab == SearchTab.ALL) sections.songs.take(8) else sections.songs
                            itemsIndexed(visibleSongs, key = { idx, s -> "song_${s.id}_$idx" }) { idx, song ->
                                SearchSongRow(
                                    song = song,
                                    onClick = { playKept(sections.songs, idx) },
                                    songActions = songActions,
                                    modifier = Modifier.testTag("search_song_${song.id}"),
                                )
                            }
                        }

                        if (showAlbums) {
                            item("hdr_albums") {
                                Spacer(Modifier.height(8.dp))
                                SectionHeading(tr(R.string.albums))
                                BrowseCardsRow(sections.albums, circular = false, onNavigate = openKept)
                            }
                        }

                        if (showArtists) {
                            item("hdr_artists") {
                                Spacer(Modifier.height(8.dp))
                                SectionHeading(tr(R.string.artists))
                                BrowseCardsRow(sections.artists, circular = true, onNavigate = openKept)
                            }
                        }

                        if (showPlaylists) {
                            item("hdr_playlists") {
                                Spacer(Modifier.height(8.dp))
                                SectionHeading(tr(R.string.playlists))
                                BrowseCardsRow(sections.playlists, circular = false, onNavigate = openKept)
                            }
                        }

                        item("bottom_pad") { Spacer(Modifier.height(24.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleLarge,
        color = PrismDesktopTheme.colors.material.onSurface,
        modifier = Modifier.padding(vertical = 4.dp),
    )
}

@Composable
private fun SearchSongRow(
    song: Song,
    onClick: () -> Unit,
    songActions: SongActions = SongActions.None,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    var menuExpanded by remember(song.id) { mutableStateOf(false) }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shapes.rounded(12.dp))
            .background(colors.tileSurface)
            .clickable(onClick = onClick)
            .then(
                if (songActions.enabled && !song.unavailable) {
                    Modifier.onSecondaryClick { menuExpanded = true }
                } else Modifier,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        CoverArt(
            thumbnail = song.thumbnail,
            seedKey = song.id,
            shape = shapes.smallArt,
            modifier = Modifier.size(46.dp),
            contentDescription = song.title,
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.material.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(song.artistText, song.album?.title?.takeIf { it.isNotBlank() }).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = colors.material.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val dur = formatDuration(song.durationSec)
        if (dur.isNotEmpty()) {
            Text(
                text = dur,
                style = MaterialTheme.typography.labelMedium,
                color = colors.material.onSurfaceVariant,
            )
        }
        if (songActions.enabled && !song.unavailable) {
            SongMenuButton(
                song = song,
                actions = songActions,
                expanded = menuExpanded,
                onExpandedChange = { menuExpanded = it },
            )
        }
    }
}

@Composable
private fun BrowseCardsRow(
    items: List<BrowseItem>,
    circular: Boolean,
    onNavigate: (Route) -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val artShape = if (circular) shapes.pill else shapes.art
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        items.take(12).forEach { item ->
            Column(
                modifier = Modifier
                    .width(140.dp)
                    .clickable {
                        when (item) {
                            is AlbumItem -> onNavigate(Route.Album(item.id, item.title))
                            is ArtistItem -> onNavigate(Route.Artist(item.id, item.title))
                            is PlaylistItem -> onNavigate(Route.PlaylistPage(item.id, item.title))
                            else -> Unit
                        }
                    },
            ) {
                CoverArt(
                    thumbnail = item.thumbnail,
                    seedKey = item.id,
                    shape = artShape,
                    modifier = Modifier.size(140.dp),
                    contentDescription = item.title,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.material.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (item.subtitle.isNotBlank()) {
                    Text(
                        text = item.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * The desktop's filters in the order of Search chips (the phone's filter names: Top results is All; community and
 * featured playlists are Playlists; Videos, podcasts and the rest have no filter of their own here and are left out).
 */
internal fun searchTabOrder(saved: List<String>): List<SearchTab> {
    val names = com.prism.music.data.innertube.SearchFilter.entries.map { it.name }
    val order = saved.filter { it in names }.distinct().let { it + names.filter { n -> n !in it } }
    return order.mapNotNull { n ->
        when (n) {
            "TOP" -> SearchTab.ALL
            "SONGS" -> SearchTab.SONGS
            "ALBUMS" -> SearchTab.ALBUMS
            "ARTISTS" -> SearchTab.ARTISTS
            "PLAYLISTS", "FEATURED_PLAYLISTS" -> SearchTab.PLAYLISTS
            else -> null
        }
    }.distinct()
}

/**
 * What Search shows before you type, in the order of Arrange Search, the ones left out hidden: your recent searches, your
 * artists, Moods & genres and the line to Explore. (Recently opened, the phone's other half of Recent, waits for the
 * desktop to keep what was opened.)
 */
@Composable
private fun SearchLanding(
    musicSource: desktop.data.MusicSource, listening: desktop.data.ListeningData, signedIn: Boolean, onNavigate: (Route) -> Unit,
    recentSearches: desktop.data.RecentSearches?, paused: Boolean, onSearchFor: (String) -> Unit,
) {
    val settings = PrismDesktopTheme.settings
    val colors = PrismDesktopTheme.colors
    val sections = settings.searchSections
    val artists by androidx.compose.runtime.produceState(emptyList<ArtistItem>(), musicSource, listening, signedIn, sections) {
        if (com.prism.music.data.prefs.SearchSection.ARTISTS !in sections) return@produceState
        val fromLibrary = if (signedIn) runCatching { musicSource.library().artists }.getOrDefault(emptyList()) else emptyList()
        // The artists played most here, then the library's.
        val played = runCatching { desktop.data.playCounts(listening.plays()) }.getOrDefault(emptyList())
            .mapNotNull { (song, _) -> song.artists.firstOrNull { !it.id.isNullOrBlank() }?.let { ArtistItem(it.id!!, it.name, "", song.thumbnail) } }
        value = (played + fromLibrary).distinctBy { it.id }.take(20)
    }
    val moods by androidx.compose.runtime.produceState(emptyList<com.prism.music.data.model.MoodItem>(), musicSource, sections) {
        if (com.prism.music.data.prefs.SearchSection.MOODS !in sections) return@produceState
        value = runCatching { musicSource.moodsAndGenres() }.getOrDefault(emptyList()).flatMap { it.items }
            .filterIsInstance<com.prism.music.data.model.MoodItem>().take(24)
    }
    LazyColumn(Modifier.fillMaxSize().testTag("search_landing"), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        sections.forEach { section ->
            when (section) {
                com.prism.music.data.prefs.SearchSection.ARTISTS -> if (artists.isNotEmpty()) item("artists") {
                    Column(Modifier.testTag("search_landing_artists")) {
                        SectionHeading(tr(R.string.your_artists))
                        BrowseCardsRow(artists, circular = true, onNavigate = onNavigate)
                    }
                }
                com.prism.music.data.prefs.SearchSection.MOODS -> if (moods.isNotEmpty()) item("moods") {
                    Column(Modifier.testTag("search_landing_moods")) {
                        SectionHeading(tr(R.string.moods_genres))
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            moods.forEach { m -> desktop.ui.components.MoodTile(m, onClick = { onNavigate(Route.Mood(m.id, m.params, m.title)) }) }
                        }
                    }
                }
                com.prism.music.data.prefs.SearchSection.EXPLORE -> item("explore") {
                    Column(
                        Modifier.fillMaxWidth().clickable { onNavigate(Route.Explore) }.padding(vertical = 4.dp).testTag("search_landing_explore"),
                    ) {
                        SectionHeading(tr(R.string.explore))
                        Text(tr(R.string.explore_strapline), style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant)
                    }
                }
                com.prism.music.data.prefs.SearchSection.RECENT -> if (recentSearches != null) item("recent") {
                    val kept by recentSearches.items.collectAsState()
                    val shown = if (paused) emptyList() else kept
                    if (shown.isNotEmpty()) Column(Modifier.testTag("search_landing_recent")) {
                        SectionHeading(tr(R.string.recent_searches))
                        RecentSearchChips(shown, onPick = { q -> recentSearches.add(q, paused); onSearchFor(q) }, onRemove = recentSearches::remove, onClearAll = recentSearches::clear)
                    }
                }
            }
        }
        item("hint") {
            Text(tr(R.string.d_search_hint), style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/**
 * Recent searches as chips (the phone's RecentSearchChips, #477): the newest [desktop.data.RecentSearches.SHOWN] first,
 * the rest behind "Show all"; each chip's × (or a right-click) takes it away, "Clear all" every one.
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun RecentSearchChips(recents: List<String>, onPick: (String) -> Unit, onRemove: (String) -> Unit, onClearAll: () -> Unit) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    var all by remember { mutableStateOf(false) }
    Column {
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            (if (all) recents else recents.take(desktop.data.RecentSearches.SHOWN)).forEach { r ->
                Row(
                    Modifier.clip(shapes.pill).border(1.dp, colors.chipBorder, shapes.pill).clickable { onPick(r) }
                        .onSecondaryClick { onRemove(r) }
                        .padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp).testTag("search_recent:$r"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    androidx.compose.material3.Icon(com.prism.music.ui.theme.PrismIcons.History, null, Modifier.size(15.dp), tint = colors.material.onSurfaceVariant)
                    Spacer(Modifier.width(6.dp))
                    Text(r, style = MaterialTheme.typography.labelLarge, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.width(2.dp))
                    Box(
                        Modifier.size(22.dp).clip(androidx.compose.foundation.shape.CircleShape).clickable { onRemove(r) }.testTag("search_recent_remove:$r"),
                        contentAlignment = Alignment.Center,
                    ) {
                        androidx.compose.material3.Icon(com.prism.music.ui.theme.PrismIcons.Close, tr(R.string.remove), Modifier.size(13.dp), tint = colors.material.onSurfaceVariant)
                    }
                }
            }
        }
        Row(Modifier.padding(top = 4.dp)) {
            if (!all && recents.size > desktop.data.RecentSearches.SHOWN) androidx.compose.material3.TextButton({ all = true }, Modifier.testTag("search_recent_show_all")) { Text(tr(R.string.show_all)) }
            androidx.compose.material3.TextButton(onClearAll, Modifier.testTag("search_recent_clear")) { Text(tr(R.string.clear_all)) }
        }
    }
}
