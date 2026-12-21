package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LibraryTile
import com.prism.music.data.prefs.LibraryView
import com.prism.music.tr
import com.prism.music.trp
import desktop.data.LibraryData
import desktop.data.ListeningData
import desktop.data.MusicSource
import desktop.data.mergeLikedVideos
import desktop.library.OwnLibrary
import desktop.ui.components.CoverArt
import desktop.ui.components.FilterPill
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import desktop.ui.components.openBrowseItem
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import com.prism.music.ui.theme.PrismIcons as PhoneIcons

/**
 * Library's tabs, as the phone's (its LibTab): Playlists always; the rest can be hidden (Settings → Home & library →
 * Library tabs). Downloads waits for downloads on the desktop, so it never shows here.
 */
internal enum class LibraryTab(private val labelId: Int) {
    PLAYLISTS(R.string.playlists),
    SONGS(R.string.songs),
    ALBUMS(R.string.albums),
    ARTISTS(R.string.artists),
    TAGS(R.string.tags),
    HISTORY(R.string.history);

    val label: String get() = tr(labelId)
}

/** The tabs shown: Playlists always, Tags when the listener has tags, the others unless hidden. */
internal fun visibleLibraryTabs(hidden: Set<String>, hasTags: Boolean = false): List<LibraryTab> =
    LibraryTab.entries.filter {
        when (it) {
            LibraryTab.PLAYLISTS -> true
            LibraryTab.TAGS -> hasTags && it.name !in hidden
            else -> it.name !in hidden
        }
    }

/** The tab Library opens on ("Open Library on"): Playlists when that one is hidden or unknown. */
internal fun libraryStartTab(tabs: List<LibraryTab>, start: String): LibraryTab = tabs.firstOrNull { it.name == start } ?: LibraryTab.PLAYLISTS

/** Whether [tab] shows as a list (else a grid): its own view, else the one for every tab. */
internal fun libraryAsList(s: AppSettings, tab: LibraryTab): Boolean = (s.library.views[tab.name] ?: s.library.view) == LibraryView.LIST

/** The Library tiles the desktop has something behind (Downloads, local files, Listen together and others wait). */
private val desktopTiles = setOf(LibraryTile.LIKED, LibraryTile.REPLAY, LibraryTile.HISTORY, LibraryTile.PODCASTS, LibraryTile.BLEND, LibraryTile.NEW_PLAYLIST, LibraryTile.ARTISTS, LibraryTile.UPLOADS,
    // desktop/offline (B22, B25): Downloads and your music folders, where this run has them.
    LibraryTile.DOWNLOADS, LibraryTile.LOCAL)

private sealed interface LibraryUiState {
    data object Loading : LibraryUiState
    data class Ready(val data: LibraryData) : LibraryUiState
    data class Error(val message: String) : LibraryUiState
}

/**
 * Library: signed out, what Prism keeps here without an account (playlists from a paired phone among it), else a prompt;
 * signed in, the account's playlists, liked songs, albums and artists and this
 * computer's history, in the phone's tabs, each laid out by Settings → Home & library (grid or list, covers across,
 * details, the tiles above the playlists and where the playlists go).
 */
@Composable
fun LibraryScreen(
    isLoggedIn: Boolean,
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    onSignIn: () -> Unit = {},
    songActions: SongActions = SongActions.None,
    playlistsVersion: Int = 0,
    onNewPlaylist: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** This computer's plays (the History tab). */
    listening: ListeningData = ListeningData.None,
    /** A song clicked (Settings → Playback, "Clicking a song"); null: [onPlaySongs]. */
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    /** Liked songs' Shuffle button; null: [onPlaySongs] with the songs shuffled. */
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    /** Spotify's playlists (listed after the account's) and the Uploads tile; none by default. */
    extras: LibraryExtras = LibraryExtras.None,
    /** Local smart playlists and tags on the desktop database (B11); null hides them. */
    ownLibrary: OwnLibrary? = null,
    /** Opens the smart playlist editor; null hides the button. */
    onNewSmartPlaylist: (() -> Unit)? = null,
    /** Opens the Podcasts hub; null hides the button. */
    onOpenPodcasts: (() -> Unit)? = null,
    /** Opens Blend (B42); null hides the button. */
    onOpenBlend: (() -> Unit)? = null,
) {
    val tap = onPlayTapped ?: onPlaySongs
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val settings = PrismDesktopTheme.settings

    val smartLists by remember(ownLibrary) { ownLibrary?.smartLists ?: kotlinx.coroutines.flow.flowOf(emptyList()) }.collectAsState(emptyList())
    val tagSummaries by remember(ownLibrary) { ownLibrary?.tags ?: kotlinx.coroutines.flow.flowOf(emptyList()) }.collectAsState(emptyList())

    // Prism's own playlists and saved albums, from this computer or a paired phone; signed out, its liked songs too.
    val own by remember(ownLibrary, isLoggedIn) { ownLibrary?.kept(liked = !isLoggedIn) ?: kotlinx.coroutines.flow.flowOf(LibraryData()) }.collectAsState(LibraryData())
    val showsOwn = !isLoggedIn && !own.isEmpty

    val tabs = visibleLibraryTabs(settings.library.hiddenTabs, hasTags = tagSummaries.isNotEmpty())
    var picked by remember { mutableStateOf<LibraryTab?>(null) }
    // Opens on the chosen tab; a tab hidden while it was open goes back to it.
    val selectedTab = picked?.takeIf { it in tabs } ?: libraryStartTab(tabs, settings.library.startTab)
    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember(isLoggedIn, musicSource) { mutableStateOf<LibraryUiState>(LibraryUiState.Loading) }

    LaunchedEffect(isLoggedIn, musicSource, retryTick, playlistsVersion) {
        if (!isLoggedIn) return@LaunchedEffect
        uiState = LibraryUiState.Loading
        uiState = runCatching { musicSource.library() }
            .fold(
                onSuccess = { LibraryUiState.Ready(it) },
                onFailure = { LibraryUiState.Error(it.message ?: tr(R.string.d_library_error)) },
            )
    }
    // Spotify's playlists while "Your playlists" is on (B6), and whether this account has uploads (B9: the tile).
    val spotifyShown by (extras.spotify?.shown ?: remember { kotlinx.coroutines.flow.MutableStateFlow(emptyList()) }).collectAsState()
    val spotifyItems = remember(spotifyShown) { spotifyShown.map { it.item } }
    val hasUploads by (extras.uploads?.has ?: remember { kotlinx.coroutines.flow.MutableStateFlow(false) }).collectAsState()
    LaunchedEffect(isLoggedIn, extras.uploads) { if (isLoggedIn) extras.uploads?.check() }
    val history by produceState(emptyList<desktop.data.Played>(), listening, selectedTab) {
        if (selectedTab == LibraryTab.HISTORY) value = runCatching { listening.plays() }.getOrDefault(emptyList()).sortedByDescending { it.at }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_library"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(text = tr(R.string.library), style = MaterialTheme.typography.displaySmall, color = colors.material.onSurface)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (onOpenPodcasts != null) {
                    SecondaryActionButton(label = tr(R.string.podcasts), icon = PhoneIcons.named("Podcasts"), onClick = onOpenPodcasts, tag = "library_podcasts")
                }
                if (onOpenBlend != null) {
                    SecondaryActionButton(label = tr(R.string.blend), icon = PhoneIcons.named("Blend"), onClick = onOpenBlend, tag = "library_blend")
                }
                if (onNewSmartPlaylist != null) {
                    SecondaryActionButton(label = tr(R.string.new_smart_playlist), icon = PrismIcons.Plus, onClick = onNewSmartPlaylist, tag = "library_new_smart")
                }
                if (showsOwn) {
                    SecondaryActionButton(label = tr(R.string.sign_in), icon = PhoneIcons.named("Person"), onClick = onSignIn, tag = "library_sign_in")
                }
                if (isLoggedIn && onNewPlaylist != null) {
                    SecondaryActionButton(label = tr(R.string.new_playlist), icon = PrismIcons.Plus, onClick = onNewPlaylist, tag = "library_new_playlist")
                }
            }
        }

        if (!isLoggedIn && !showsOwn) {
            if (smartLists.isNotEmpty() || tagSummaries.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    smartLists.forEach { smart ->
                        FilterPill(
                            label = smart.title,
                            active = false,
                            onClick = { onNavigate(Route.SmartPlaylist(smart.id, smart.title)) },
                            tag = "library_smart_${smart.id}",
                        )
                    }
                    tagSummaries.forEach { t ->
                        FilterPill(
                            label = "${t.tag} (${t.songs})",
                            active = false,
                            onClick = { onNavigate(Route.TagPage(t.tag)) },
                            tag = "library_tag_${t.tag}",
                        )
                    }
                }
            }
            ScreenEmptyState(
                title = tr(R.string.d_library_sign_in_title),
                subtitle = tr(R.string.d_library_sign_in_subtitle),
                tag = "library_signed_out",
                actionLabel = tr(R.string.sign_in),
                onAction = onSignIn,
                actionTag = "library_sign_in",
                modifier = Modifier.weight(1f),
            )
            return@Column
        }

        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.horizontalScroll(rememberScrollState())) {
            tabs.forEach { tab ->
                FilterPill(label = tab.label, active = selectedTab == tab, onClick = { picked = tab }, tag = "library_tab_${tab.name.lowercase()}")
            }
        }
        Spacer(Modifier.height(spacing.md))

        when (val state = if (isLoggedIn) uiState else LibraryUiState.Ready(LibraryData())) {
            LibraryUiState.Loading -> ScreenLoadingState(label = tr(R.string.d_library_loading), tag = "library_loading", modifier = Modifier.weight(1f))
            is LibraryUiState.Error -> ScreenErrorState(
                title = tr(R.string.d_library_error), message = state.message, onRetry = { retryTick++ },
                tag = "library_error", retryTag = "library_retry", modifier = Modifier.weight(1f),
            )
            is LibraryUiState.Ready -> {
                val data = remember(state.data, own, isLoggedIn) { if (isLoggedIn) state.data.withOwn(own) else own }
                // The list is read once; an unlike here shows at once: a song seen liked here and no longer is left out.
                // (One the account has and this computer hasn't synced yet still shows.)
                val likedIds = songActions.likedIds
                val seenLiked = remember(state.data, isLoggedIn) { HashSet<String>() }
                seenLiked += likedIds
                val likedSongs = remember(data, likedIds, settings.mergeLikedVideos) {
                    val shown = if (!songActions.enabled) data.likedSongs else data.likedSongs.filter { it.id in likedIds || it.id !in seenLiked }
                    mergeLikedVideos(shown, settings.mergeLikedVideos)
                }
                val empty = when (selectedTab) {
                    LibraryTab.PLAYLISTS -> data.isEmpty && spotifyItems.isEmpty() && !(isLoggedIn && hasUploads) && smartLists.isEmpty()
                    LibraryTab.SONGS -> likedSongs.isEmpty()
                    LibraryTab.ALBUMS -> data.albums.isEmpty()
                    LibraryTab.ARTISTS -> data.artists.isEmpty()
                    LibraryTab.TAGS -> tagSummaries.isEmpty()
                    LibraryTab.HISTORY -> history.isEmpty()
                }
                if (empty && selectedTab == LibraryTab.PLAYLISTS) {
                    ScreenEmptyState(
                        title = tr(R.string.d_library_empty_title), subtitle = tr(R.string.d_library_empty_subtitle),
                        tag = "library_empty", modifier = Modifier.weight(1f),
                    )
                } else if (empty) {
                    ScreenEmptyState(
                        title = tr(R.string.d_library_tab_empty, selectedTab.label.lowercase()), tag = "library_empty", modifier = Modifier.weight(1f),
                    )
                } else if (selectedTab == LibraryTab.SONGS) {
                    LikedSongsList(likedSongs, onPlaySongs, tap, onShuffleSongs, onNavigate, songActions, Modifier.weight(1f).fillMaxWidth().testTag("library_songs"))
                } else {
                    Column(
                        modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).testTag("library_${selectedTab.name.lowercase()}"),
                        verticalArrangement = Arrangement.spacedBy(spacing.md),
                    ) {
                        when (selectedTab) {
                            LibraryTab.PLAYLISTS -> {
                                val asList = libraryAsList(settings, LibraryTab.PLAYLISTS)
                                val tiles = libraryTiles(settings, tabs, data, likedSongs.size, onNavigate, onNewPlaylist.takeIf { isLoggedIn }, isLoggedIn && hasUploads, desktop.offline.LocalOffline.current != null) { picked = it }
                                val shownPlaylists = data.playlists + spotifyItems
                                val playlists = @Composable {
                                    if (smartLists.isNotEmpty()) {
                                        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("library_smart_playlists")) {
                                            Text(tr(R.string.smart_playlist), style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface)
                                            smartLists.forEach { smart ->
                                                ListRow(
                                                    title = smart.title,
                                                    subtitle = trp(R.plurals.n_songs, smart.songs.size),
                                                    tag = "library_smart_${smart.id}",
                                                    onClick = { onNavigate(Route.SmartPlaylist(smart.id, smart.title)) },
                                                ) {
                                                    Box(Modifier.size(52.dp).clip(PrismDesktopTheme.shapes.smallArt).background(colors.tileSurface), contentAlignment = Alignment.Center) {
                                                        Icon(PhoneIcons.named("AutoAwesome"), null, Modifier.size(22.dp), tint = colors.material.primary)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    if (shownPlaylists.isNotEmpty()) ItemsView(shownPlaylists, asList, "library_playlists", tap, onNavigate)
                                }
                                val tilesView = @Composable { if (tiles.isNotEmpty()) TilesView(tiles, asList) }
                                if (settings.library.playlistsFirst) { playlists(); tilesView() } else { tilesView(); playlists() }
                            }
                            LibraryTab.SONGS -> Unit // above: a list that builds only its rows on screen
                            LibraryTab.ALBUMS -> ItemsView(data.albums, libraryAsList(settings, LibraryTab.ALBUMS), "library_albums", tap, onNavigate)
                            LibraryTab.ARTISTS -> ItemsView(data.artists, libraryAsList(settings, LibraryTab.ARTISTS), "library_artists", tap, onNavigate)
                            LibraryTab.TAGS -> {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("library_tags_list")) {
                                    tagSummaries.forEach { summary ->
                                        ListRow(
                                            title = summary.tag,
                                            subtitle = trp(R.plurals.n_songs, summary.songs),
                                            tag = "library_tag_${summary.tag}",
                                            onClick = { onNavigate(Route.TagPage(summary.tag)) },
                                        ) {
                                            Box(Modifier.size(52.dp).clip(PrismDesktopTheme.shapes.smallArt).background(colors.tileSurface), contentAlignment = Alignment.Center) {
                                                Icon(PhoneIcons.named("Tag"), null, Modifier.size(22.dp), tint = colors.material.primary)
                                            }
                                        }
                                    }
                                }
                            }
                            LibraryTab.HISTORY -> {
                                val songs = remember(history) { history.map { it.song } }
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    history.forEachIndexed { idx, p ->
                                        TrackRow(
                                            index = idx, song = p.song, showIndex = false, showCover = true,
                                            onClick = { tap(songs.filter { !it.unavailable }, songs.filter { !it.unavailable }.indexOfFirst { it.id == p.song.id }.coerceAtLeast(0)) },
                                            songActions = songActions,
                                            modifier = Modifier.testTag("library_history_$idx"),
                                        )
                                    }
                                }
                            }
                        }
                        Spacer(Modifier.height(spacing.lg))
                    }
                }
            }
        }
    }
}

@Composable
private fun LikedSongsList(
    likedSongs: List<Song>, onPlaySongs: (List<Song>, Int) -> Unit, onPlayTapped: (List<Song>, Int) -> Unit,
    onShuffleSongs: ((List<Song>) -> Unit)?, onNavigate: (Route) -> Unit, songActions: SongActions, modifier: Modifier) {
    val colors = PrismDesktopTheme.colors
    val playableLiked = remember(likedSongs) { likedSongs.filter { !it.unavailable } }
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item { Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(tr(R.string.liked_songs), style = MaterialTheme.typography.headlineSmall, color = colors.material.onSurface)
            if (playableLiked.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryActionButton(label = tr(R.string.widget_play), icon = PrismIcons.Play, onClick = { onPlaySongs(playableLiked, 0) }, tag = "library_liked_play", outlined = PrismDesktopTheme.settings.shapes.playOutlined)
                SecondaryActionButton(label = tr(R.string.shuffle), icon = PrismIcons.Shuffle, onClick = { onShuffleSongs?.invoke(playableLiked) ?: onPlaySongs(playableLiked.shuffled(), 0) }, tag = "library_liked_shuffle")
            }
        } }
        itemsIndexed(likedSongs) { idx, song ->
            TrackRow(
                index = idx, song = song, showIndex = true, showCover = true,
                onClick = {
                    val playIdx = playableLiked.indexOfFirst { it.id == song.id }
                    if (playIdx >= 0) onPlayTapped(playableLiked, playIdx)
                },
                onArtistClick = { ref -> ref.id?.takeIf { it.isNotBlank() }?.let { aid -> onNavigate(Route.Artist(aid, ref.name)) } },
                songActions = songActions,
                modifier = Modifier.testTag("library_song_${song.id}"),
            )
        }
        item { Spacer(Modifier.height(PrismDesktopTheme.spacing.lg)) }
    }
}

/** A tile at the top of Playlists: its name, a line under it (when details are on) and where it goes. */
private class LibraryTileItem(val key: String, val title: String, val subtitle: String, val icon: ImageVector, val onClick: () -> Unit)

/** Library tiles (Settings → Home & library → Library tiles), in their order, as far as the desktop has them. */
private fun libraryTiles(
    s: AppSettings, tabs: List<LibraryTab>, data: LibraryData, likedCount: Int,
    onNavigate: (Route) -> Unit, onNewPlaylist: (() -> Unit)?, hasUploads: Boolean, offline: Boolean, openTab: (LibraryTab) -> Unit,
): List<LibraryTileItem> {
    val details = s.library.subtitles
    fun sub(text: String) = if (details) text else ""
    return s.library.tiles.filter { it in desktopTiles }.mapNotNull { t ->
        when (t) {
            LibraryTile.LIKED -> LibraryTileItem("library_tile_liked", tr(R.string.liked_songs), sub(trp(R.plurals.n_songs, likedCount)), PhoneIcons.named("Heart")) {
                if (LibraryTab.SONGS in tabs) openTab(LibraryTab.SONGS) else openTab(LibraryTab.PLAYLISTS)
            }
            LibraryTile.REPLAY -> LibraryTileItem("library_tile_replay", tr(R.string.replay_2), sub(tr(R.string.your_listening_recap)), PhoneIcons.named("Replay")) { onNavigate(Route.Replay) }
            LibraryTile.HISTORY -> if (LibraryTab.HISTORY !in tabs) null else
                LibraryTileItem("library_tile_history", tr(R.string.history), sub(tr(R.string.everything_you_ve_played)), PhoneIcons.History) { openTab(LibraryTab.HISTORY) }
            LibraryTile.PODCASTS -> LibraryTileItem("library_tile_podcasts", tr(R.string.podcasts), sub(tr(R.string.shows_and_episodes)), PhoneIcons.named("Podcasts")) { onNavigate(Route.Podcasts) }
            LibraryTile.BLEND -> LibraryTileItem("library_tile_blend", tr(R.string.blend), sub(tr(R.string.a_playlist_of_two_tastes)), PhoneIcons.named("Blend")) { onNavigate(Route.Blend) }
            LibraryTile.NEW_PLAYLIST -> onNewPlaylist?.let {
                LibraryTileItem("library_tile_new_playlist", tr(R.string.new_playlist), sub(tr(R.string.make_one_on_youtube_music)), PhoneIcons.named("Add"), it)
            }
            // Only for an account with uploads (#332): for anyone else there's nothing behind it.
            LibraryTile.UPLOADS -> if (!hasUploads) null else
                LibraryTileItem("library_tile_uploads", tr(R.string.uploads), sub(tr(R.string.uploads_tile_subtitle)), PhoneIcons.named("Upload")) { onNavigate(Route.Uploads) }
            LibraryTile.ARTISTS -> if (data.artists.isEmpty() || LibraryTab.ARTISTS !in tabs) null else
                LibraryTileItem("library_tile_artists", tr(R.string.your_artists), sub(trp(R.plurals.n_artists, data.artists.size)), PhoneIcons.named("Person")) { openTab(LibraryTab.ARTISTS) }
            // desktop/offline: the songs on this computer, and your music folders.
            LibraryTile.DOWNLOADS -> if (!offline) null else
                LibraryTileItem("library_tile_downloads", tr(R.string.downloads), sub(tr(R.string.d_offline_tile_downloads)), PhoneIcons.named("Download")) { onNavigate(Route.Downloads) }
            LibraryTile.LOCAL -> if (!offline) null else
                LibraryTileItem("library_tile_local", tr(R.string.local_files), sub(tr(R.string.d_offline_tile_local)), PhoneIcons.named("Folder")) { onNavigate(Route.LocalFiles) }
            else -> null
        }
    }
}

/** How many covers across: the chosen number, or as many as fit (Auto). */
@Composable
private fun rememberAcross(maxWidthDp: Float): Int {
    val columns = PrismDesktopTheme.settings.library.columns.count
    return if (columns > 0) columns else (maxWidthDp / 176f).toInt().coerceAtLeast(2)
}

@Composable
private fun TilesView(tiles: List<LibraryTileItem>, asList: Boolean) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    if (asList) {
        Column(Modifier.testTag("library_tiles"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            tiles.forEach { t ->
                ListRow(t.title, t.subtitle, t.key, onClick = t.onClick) {
                    Box(Modifier.size(52.dp).clip(shapes.smallArt).background(colors.tileSurface), contentAlignment = Alignment.Center) {
                        Icon(t.icon, null, Modifier.size(22.dp), tint = colors.material.primary)
                    }
                }
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("library_tiles")) {
        val across = rememberAcross(maxWidth.value)
        GridRows(tiles, across) { t ->
            Column(Modifier.fillMaxWidth().clickable(onClick = t.onClick).testTag(t.key)) {
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shapes.tile).background(colors.tileSurface), contentAlignment = Alignment.Center) {
                    Icon(t.icon, null, Modifier.size(40.dp), tint = colors.material.primary)
                }
                Spacer(Modifier.height(8.dp))
                Text(t.title, style = MaterialTheme.typography.titleSmall, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (t.subtitle.isNotBlank()) Text(t.subtitle, style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Playlists, albums or artists as a grid of covers (Covers across) or a list of rows, with details under each or not. */
@Composable
private fun ItemsView(items: List<BrowseItem>, asList: Boolean, tagPrefix: String, onPlaySongs: (List<Song>, Int) -> Unit, onNavigate: (Route) -> Unit) {
    val settings = PrismDesktopTheme.settings
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val details = settings.library.subtitles
    val open: (BrowseItem) -> Unit = { openBrowseItem(it, emptyList(), onPlaySongs, onNavigate) }
    if (asList) {
        Column(Modifier.testTag("${tagPrefix}_list"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items.forEach { item ->
                ListRow(item.title, if (details) item.subtitle else "", "${tagPrefix}_item_${item.id}", onClick = { open(item) }) {
                    CoverArt(item.thumbnail, item.id.ifBlank { item.title }, shape = if (item is ArtistItem) shapes.pill else shapes.smallArt, modifier = Modifier.size(52.dp), contentDescription = item.title)
                }
            }
        }
        return
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("${tagPrefix}_grid")) {
        val across = rememberAcross(maxWidth.value)
        GridRows(items, across) { item ->
            val artist = item is ArtistItem
            Column(
                Modifier.fillMaxWidth().clickable { open(item) }.testTag("${tagPrefix}_item_${item.id}"),
                horizontalAlignment = if (artist) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                CoverArt(item.thumbnail, item.id.ifBlank { item.title }, shape = if (artist) shapes.pill else shapes.tile, modifier = Modifier.fillMaxWidth().aspectRatio(1f), contentDescription = item.title)
                Spacer(Modifier.height(8.dp))
                Text(item.title, style = MaterialTheme.typography.titleSmall, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (details && item.subtitle.isNotBlank()) Text(
                    item.subtitle, style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("${tagPrefix}_subtitle_${item.id}"),
                )
            }
        }
    }
}

@Composable
private fun <T> GridRows(items: List<T>, across: Int, cell: @Composable (T) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        items.chunked(across).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                row.forEach { Box(Modifier.weight(1f)) { cell(it) } }
                repeat(across - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun ListRow(title: String, subtitle: String, tag: String, onClick: () -> Unit, art: @Composable () -> Unit) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    Row(
        Modifier.fillMaxWidth().clip(shapes.rounded(12.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        art()
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
