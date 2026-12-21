package desktop.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import desktop.data.ListeningData
import desktop.data.MusicSource
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.toSize
import com.prism.music.data.prefs.FullWidthPictures
import desktop.ui.components.FilterPill
import kotlinx.coroutines.launch
import desktop.ui.components.CoverArt
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.ShelfSection
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons

private sealed interface CollectionUiState {
    data object Loading : CollectionUiState
    data class Ready(val page: CollectionPage) : CollectionUiState
    data class Error(val message: String) : CollectionUiState
}

@Composable
fun AlbumScreen(
    albumId: String,
    initialTitle: String = "",
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    songActions: SongActions = SongActions.None,
    /** The song playing (the button to find it in the list). */
    playingId: String? = null,
    /** This computer's music: the songs' genres for the genre chips. */
    listening: ListeningData = ListeningData.None,
    modifier: Modifier = Modifier,
    /** A song clicked in the list (Settings → Playback, "Clicking a song"); null: [onPlaySongs]. */
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    /** The Shuffle button; null: [onPlaySongs] with the songs shuffled. */
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    /** Saves Home's sections (Pin to Home); null hides the button. */
    onSetHomeLayout: ((List<com.prism.music.data.prefs.HomeSectionConfig>) -> Unit)? = null,
) {
    CollectionDetailScreen(
        kind = CollectionKind.ALBUM,
        id = albumId,
        initialTitle = initialTitle,
        tagPrefix = "album",
        load = { musicSource.album(albumId) },
        musicSource = musicSource,
        onPlaySongs = onPlaySongs,
        onPlayTapped = onPlayTapped,
        onShuffleSongs = onShuffleSongs,
        onNavigate = onNavigate,
        songActions = songActions,
        playingId = playingId,
        listening = listening,
        modifier = modifier,
        onSetHomeLayout = onSetHomeLayout,
    )
}

@Composable
fun PlaylistScreen(
    playlistId: String,
    initialTitle: String = "",
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    songActions: SongActions = SongActions.None,
    playlistsVersion: Int = 0,
    onRemoveFromPlaylist: ((playlistId: String, song: Song, setVideoId: String?, onRemoved: () -> Unit) -> Unit)? = null,
    onRenamePlaylist: ((playlistId: String, currentTitle: String) -> Unit)? = null,
    onDeletePlaylist: ((playlistId: String, currentTitle: String) -> Unit)? = null,
    /** The song playing (the button to find it in the list). */
    playingId: String? = null,
    /** This computer's music: the songs' genres for the genre chips. */
    listening: ListeningData = ListeningData.None,
    modifier: Modifier = Modifier,
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    /** Opened on one genre's songs (a genre card on Home); the chips can show them all again. */
    initialGenre: String? = null,
    /** Saves Home's sections (Pin to Home); null hides the button. */
    onSetHomeLayout: ((List<com.prism.music.data.prefs.HomeSectionConfig>) -> Unit)? = null,
) {
    CollectionDetailScreen(
        kind = CollectionKind.PLAYLIST,
        id = playlistId,
        initialTitle = initialTitle,
        tagPrefix = "playlist",
        load = { musicSource.playlist(playlistId) },
        musicSource = musicSource,
        onPlaySongs = onPlaySongs,
        onPlayTapped = onPlayTapped,
        onShuffleSongs = onShuffleSongs,
        onNavigate = onNavigate,
        songActions = songActions,
        playlistsVersion = playlistsVersion,
        onRemoveFromPlaylist = onRemoveFromPlaylist,
        onRenamePlaylist = onRenamePlaylist,
        onDeletePlaylist = onDeletePlaylist,
        playingId = playingId,
        listening = listening,
        modifier = modifier,
        initialGenre = initialGenre,
        onSetHomeLayout = onSetHomeLayout,
    )
}

/**
 * A playlist kept on this computer (Spotify's, B6, on its shelf): the playlist page as any other, its songs from [load]
 * and read again when [version] changes; nothing to rename, delete or remove (Spotify's own copy rules it).
 */
@Composable
fun LocalPlaylistScreen(
    playlistId: String,
    initialTitle: String = "",
    load: suspend () -> CollectionPage,
    version: Int,
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    songActions: SongActions = SongActions.None,
    playingId: String? = null,
    listening: ListeningData = ListeningData.None,
    modifier: Modifier = Modifier,
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
) {
    CollectionDetailScreen(
        kind = CollectionKind.PLAYLIST, id = playlistId, initialTitle = initialTitle, tagPrefix = "playlist", load = load,
        musicSource = musicSource, onPlaySongs = onPlaySongs, onPlayTapped = onPlayTapped, onShuffleSongs = onShuffleSongs,
        onNavigate = onNavigate, songActions = songActions, playlistsVersion = version, playingId = playingId, listening = listening,
        modifier = modifier,
    )
}

@Composable
private fun CollectionDetailScreen(
    kind: CollectionKind,
    id: String,
    initialTitle: String,
    tagPrefix: String,
    load: suspend () -> CollectionPage,
    musicSource: MusicSource,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    songActions: SongActions = SongActions.None,
    playlistsVersion: Int = 0,
    onRemoveFromPlaylist: ((playlistId: String, song: Song, setVideoId: String?, onRemoved: () -> Unit) -> Unit)? = null,
    onRenamePlaylist: ((playlistId: String, currentTitle: String) -> Unit)? = null,
    onDeletePlaylist: ((playlistId: String, currentTitle: String) -> Unit)? = null,
    playingId: String? = null,
    listening: ListeningData = ListeningData.None,
    modifier: Modifier = Modifier,
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    initialGenre: String? = null,
    onSetHomeLayout: ((List<com.prism.music.data.prefs.HomeSectionConfig>) -> Unit)? = null,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val spacing = PrismDesktopTheme.spacing
    val settings = PrismDesktopTheme.settings
    var genreFilter by remember(id, initialGenre) { mutableStateOf(initialGenre) }
    var genres by remember(id) { mutableStateOf<Map<String, String>>(emptyMap()) }

    var retryTick by remember { mutableIntStateOf(0) }
    var uiState by remember(id, kind, musicSource) { mutableStateOf<CollectionUiState>(CollectionUiState.Loading) }

    LaunchedEffect(id, kind, musicSource, retryTick, playlistsVersion) {
        uiState = CollectionUiState.Loading
        uiState = runCatching { load() }
            .fold(
                onSuccess = { CollectionUiState.Ready(it) },
                onFailure = { CollectionUiState.Error(it.message ?: "Could not load ${kind.name.lowercase()}") },
            )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .testTag("screen_$tagPrefix"),
    ) {
        when (val state = uiState) {
            CollectionUiState.Loading -> {
                ScreenLoadingState(
                    label = if (initialTitle.isNotBlank()) com.prism.music.tr(com.prism.music.R.string.d_loading_named, initialTitle) else com.prism.music.tr(com.prism.music.R.string.d_loading),
                    tag = "${tagPrefix}_loading",
                    modifier = Modifier.weight(1f),
                )
            }

            is CollectionUiState.Error -> {
                ScreenErrorState(
                    title = if (kind == CollectionKind.ALBUM) com.prism.music.tr(com.prism.music.R.string.d_collection_album_error) else com.prism.music.tr(com.prism.music.R.string.d_collection_playlist_error),
                    message = state.message,
                    onRetry = { retryTick++ },
                    tag = "${tagPrefix}_error",
                    retryTag = "${tagPrefix}_retry",
                    modifier = Modifier.weight(1f),
                )
            }

            is CollectionUiState.Ready -> {
                val page = state.page
                val playable = remember(page.songs) { page.songs.filter { !it.unavailable } }

                if (page.songs.isEmpty() && page.title.isBlank()) {
                    ScreenEmptyState(
                        title = if (kind == CollectionKind.ALBUM) com.prism.music.tr(com.prism.music.R.string.d_collection_album_not_found) else com.prism.music.tr(com.prism.music.R.string.d_collection_playlist_empty),
                        tag = "${tagPrefix}_empty",
                        modifier = Modifier.weight(1f),
                    )
                    return@Column
                }

                val scroll = rememberScrollState()
                val locate = remember(id) { LocateState() }
                Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { locate.viewport = it.boundsInRoot() }) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(scroll),
                ) {
                    // Header: the cover beside the details, or across the whole width above them (Full-width pictures).
                    val hero = when (kind) {
                        CollectionKind.ALBUM -> settings.fullWidthPictures == FullWidthPictures.ALBUMS_AND_PLAYLISTS
                        CollectionKind.PLAYLIST -> settings.fullWidthPictures != FullWidthPictures.OFF
                    }
                    val details: @Composable (Modifier) -> Unit = { m ->
                        Column(
                            modifier = m,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val eyebrow = when (kind) {
                                CollectionKind.ALBUM -> (page.releaseKind ?: com.prism.music.tr(com.prism.music.R.string.album)).uppercase()
                                CollectionKind.PLAYLIST -> com.prism.music.tr(com.prism.music.R.string.playlist).uppercase()
                            }
                            Text(
                                text = eyebrow,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.sectionEyebrow,
                            )
                            Text(
                                text = page.title.ifBlank { initialTitle },
                                style = MaterialTheme.typography.displaySmall,
                                color = colors.material.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("${tagPrefix}_title"),
                            )

                            if (kind == CollectionKind.ALBUM && page.artists.isNotEmpty()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    page.artists.forEachIndexed { idx, artist ->
                                        val label = if (idx < page.artists.lastIndex) "${artist.name}," else artist.name
                                        val artistId = artist.id
                                        Text(
                                            text = label,
                                            style = MaterialTheme.typography.titleMedium,
                                            color = if (!artistId.isNullOrBlank()) colors.material.primary else colors.material.onSurfaceVariant,
                                            modifier = if (!artistId.isNullOrBlank()) {
                                                Modifier
                                                    .clickable { onNavigate(Route.Artist(artistId, artist.name)) }
                                                    .testTag("${tagPrefix}_artist_$artistId")
                                            } else Modifier,
                                        )
                                    }
                                }
                            } else if (page.subtitle.isNotBlank()) {
                                Text(
                                    text = page.subtitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.material.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            val metaParts = buildList {
                                if (page.secondSubtitle.isNotBlank()) add(page.secondSubtitle)
                                if (page.songs.isNotEmpty() && !page.secondSubtitle.contains("song", ignoreCase = true)) {
                                    add(com.prism.music.trp(com.prism.music.R.plurals.n_songs, page.songs.size))
                                }
                            }
                            if (metaParts.isNotEmpty()) {
                                Text(
                                    text = metaParts.joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.material.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            val description = page.description
                            if (!description.isNullOrBlank()) {
                                Text(
                                    text = description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.material.onSurfaceVariant,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }

                            Spacer(Modifier.height(6.dp))

                            Row(
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PrimaryActionButton(
                                    label = com.prism.music.tr(com.prism.music.R.string.widget_play),
                                    icon = PrismIcons.Play,
                                    enabled = playable.isNotEmpty(),
                                    onClick = { onPlaySongs(playable, 0) },
                                    tag = "${tagPrefix}_play",
                                    outlined = settings.shapes.playOutlined,
                                )
                                SecondaryActionButton(
                                    label = com.prism.music.tr(com.prism.music.R.string.shuffle),
                                    icon = PrismIcons.Shuffle,
                                    enabled = playable.isNotEmpty(),
                                    onClick = { onShuffleSongs?.invoke(playable) ?: onPlaySongs(playable.shuffled(), 0) },
                                    tag = "${tagPrefix}_shuffle",
                                )
                                // Change cover (#305 for an album, a playlist's own picture): beside Play and Shuffle.
                                val pageId = page.id.ifBlank { id }
                                desktop.ui.extras.ChangePictureButton(
                                    if (kind == CollectionKind.ALBUM) desktop.ui.extras.CoverTarget.album(pageId, page.title.ifBlank { initialTitle }, page.thumbnail)
                                    else desktop.ui.extras.CoverTarget.playlist(pageId, page.title.ifBlank { initialTitle }, page.thumbnail),
                                    songActions.onMessage,
                                )
                                // Download every song here (desktop/offline, B22); a playlist then stays downloaded (B23).
                                desktop.ui.offline.DownloadListButton(playable, if (kind == CollectionKind.PLAYLIST) pageId else null, "${tagPrefix}_download")
                                // Its own section on Home (the phone's Pin to Home, 1.7.6): its songs under its name.
                                if (onSetHomeLayout != null && (page.title.isNotBlank() || initialTitle.isNotBlank())) {
                                    val pin = OwnSections.pinFor(kind == CollectionKind.ALBUM, id, page.title.ifBlank { initialTitle }, page.thumbnail)
                                    val pinned = settings.home.layout.any { it.key == pin.key }
                                    SecondaryActionButton(
                                        label = com.prism.music.tr(if (pinned) com.prism.music.R.string.unpin_from_home else com.prism.music.R.string.pin_to_home),
                                        icon = com.prism.music.ui.theme.PrismIcons.named("Pin", filled = pinned),
                                        onClick = { onSetHomeLayout(OwnSections.togglePin(settings.home.layout, pin)) },
                                        tag = "${tagPrefix}_pin",
                                    )
                                }
                                if (kind == CollectionKind.PLAYLIST && page.owned && (onRenamePlaylist != null || onDeletePlaylist != null)) {
                                    var playlistMenuOpen by remember { mutableStateOf(false) }
                                    Box {
                                        Box(
                                            modifier = Modifier
                                                .size(38.dp)
                                                .clip(shapes.pill)
                                                .border(1.dp, colors.chipBorder, shapes.pill)
                                                .background(colors.tileSurface)
                                                .clickable { playlistMenuOpen = true }
                                                .testTag("playlist_menu"),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = PrismIcons.MoreVert,
                                                contentDescription = com.prism.music.tr(com.prism.music.R.string.d_playlist_options),
                                                tint = colors.material.onSurface,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = playlistMenuOpen,
                                            onDismissRequest = { playlistMenuOpen = false },
                                            modifier = Modifier.testTag("playlist_menu_popup"),
                                        ) {
                                            if (onRenamePlaylist != null) {
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(if (songActions.signedIn) com.prism.music.tr(com.prism.music.R.string.rename) else com.prism.music.tr(com.prism.music.R.string.d_playlist_sign_in_to_rename))
                                                    },
                                                    onClick = {
                                                        playlistMenuOpen = false
                                                        if (songActions.signedIn) {
                                                            onRenamePlaylist(page.id.ifBlank { id }, page.title.ifBlank { initialTitle })
                                                        } else {
                                                            songActions.onSignIn()
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("playlist_menu_rename"),
                                                )
                                            }
                                            if (onDeletePlaylist != null) {
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(if (songActions.signedIn) com.prism.music.tr(com.prism.music.R.string.delete) else com.prism.music.tr(com.prism.music.R.string.d_playlist_sign_in_to_delete))
                                                    },
                                                    onClick = {
                                                        playlistMenuOpen = false
                                                        if (songActions.signedIn) {
                                                            onDeletePlaylist(page.id.ifBlank { id }, page.title.ifBlank { initialTitle })
                                                        } else {
                                                            songActions.onSignIn()
                                                        }
                                                    },
                                                    modifier = Modifier.testTag("playlist_menu_delete"),
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    // The picture the listener picked for the album or playlist, else its own.
                    val ownPageArt = desktop.data.extras.OwnCovers.shared?.let { c ->
                        if (kind == CollectionKind.ALBUM) c.albumArt(page.id.ifBlank { id }, page.thumbnail) else c.playlistArt(page.id.ifBlank { id }, page.thumbnail)
                    } ?: page.thumbnail
                    if (hero) {
                        Box(Modifier.fillMaxWidth().height(300.dp).clip(shapes.card).testTag("${tagPrefix}_hero")) {
                            CoverArt(
                                thumbnail = ownPageArt,
                                seedKey = page.id.ifBlank { page.title },
                                shape = RectangleShape,
                                modifier = Modifier.fillMaxSize()
                                    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                                    .drawWithContent {
                                        drawContent()
                                        drawRect(Brush.verticalGradient(0.55f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
                                    },
                                contentDescription = page.title,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        details(Modifier.fillMaxWidth())
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(24.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            CoverArt(
                                thumbnail = ownPageArt,
                                seedKey = page.id.ifBlank { page.title },
                                shape = shapes.card,
                                modifier = Modifier.size(188.dp).testTag("${tagPrefix}_cover"),
                                contentDescription = page.title,
                            )
                            details(Modifier.weight(1f))
                        }
                    }

                    Spacer(Modifier.height(spacing.lg))

                    if (page.songs.isEmpty()) {
                        ScreenEmptyState(
                            title = if (kind == CollectionKind.ALBUM) com.prism.music.tr(com.prism.music.R.string.d_collection_album_no_tracks) else com.prism.music.tr(com.prism.music.R.string.d_collection_playlist_no_tracks),
                            tag = "${tagPrefix}_empty",
                            modifier = Modifier.fillMaxWidth().height(180.dp),
                        )
                    } else {
                        GenreChips(kind, page.songs, listening, genreFilter, tagPrefix, forced = initialGenre != null) { genreFilter = it.first; genres = it.second }
                        // #216: "Hide them" leaves explicit songs out of the list (they're never played either way).
                        val explicit = settings.behavior.explicitContent
                        val shownSongs = remember(page.songs, genreFilter, genres, explicit) {
                            (genreFilter?.let { g -> page.songs.filter { genres[it.id] == g } } ?: page.songs)
                                .filter { com.prism.music.data.ExplicitFilter.shows(explicit, it) }
                        }
                        // Theme & colors → "Playing song in the page's color": the playing row's title in the picture's color.
                        val pageMark = if (settings.view.playingInPageColor) desktop.ui.theme.rememberPageColor(page.thumbnail) else null
                        // desktop/sound (B21): Mix it yourself, between a playlist's songs as they stand in it.
                        val mixItYourself = desktop.ui.mix.LocalMixItYourself.current
                        var transitionOpen by remember { mutableStateOf<desktop.ui.mix.TransitionPair?>(null) }
                        if (mixItYourself != null) transitionOpen?.let { p -> desktop.ui.mix.TransitionEditorDialog(p, mixItYourself) { transitionOpen = null } }
                        // The playlist as the player knows it when it plays from here (its queue's source).
                        val transitionList = id.takeIf { it.isNotBlank() && kind == CollectionKind.PLAYLIST && mixItYourself != null }
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            shownSongs.forEachIndexed { idx, song ->
                                val removeAction: (() -> Unit)? =
                                    if (kind == CollectionKind.PLAYLIST && page.owned && onRemoveFromPlaylist != null) {
                                        {
                                            val targetPlaylistId = page.playlistId?.ifBlank { null } ?: page.id.ifBlank { id }
                                            onRemoveFromPlaylist(targetPlaylistId, song, page.setVideoIds[song.id]) {
                                                retryTick++
                                            }
                                        }
                                    } else null
                                TrackRow(
                                    index = idx,
                                    song = song,
                                    showIndex = true,
                                    showCover = kind == CollectionKind.PLAYLIST,
                                    onClick = {
                                        val playIdx = playable.indexOfFirst { it.id == song.id }
                                        if (playIdx >= 0) (onPlayTapped ?: onPlaySongs)(playable, playIdx)
                                    },
                                    onArtistClick = { ref ->
                                        ref.id?.takeIf { it.isNotBlank() }?.let { aid ->
                                            onNavigate(Route.Artist(aid, ref.name))
                                        }
                                    },
                                    songActions = songActions,
                                    onRemoveFromPlaylist = removeAction,
                                    onTransition = transitionList?.let { pid ->
                                        page.songs.getOrNull(page.songs.indexOf(song) + 1)?.takeIf { !it.isLive && !it.isEpisode && !song.isLive && !song.isEpisode }
                                            ?.let { next -> { transitionOpen = desktop.ui.mix.TransitionPair(pid, song, next) } }
                                    },
                                    playingMark = pageMark?.takeIf { song.id == playingId },
                                    modifier = Modifier.testTag("${tagPrefix}_track_${song.id}")
                                        .then(if (song.id == playingId) Modifier.onGloballyPositioned { locate.row = Rect(it.positionInRoot(), it.size.toSize()) } else Modifier),
                                )
                            }
                        }
                    }

                    if (page.otherVersions.isNotEmpty()) {
                        Spacer(Modifier.height(spacing.lg))
                        ShelfSection(
                            shelf = Shelf(title = com.prism.music.tr(com.prism.music.R.string.other_versions), items = page.otherVersions),
                            tagPrefix = "${tagPrefix}_other",
                            onPlaySongs = onPlaySongs,
                            onNavigate = onNavigate,
                        )
                    }

                    Spacer(Modifier.height(spacing.lg))
                }
                // "Go to the playing song" (Settings → Home & library → Button to find the playing song), while it's out of view.
                if (settings.behavior.locatePlaying && playingId != null && page.songs.any { it.id == playingId }) {
                    LocateButton(locate, scroll, Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp), tagPrefix)
                }
                }
            }
        }
    }
}

/**
 * Genre chips over a playlist's songs (Settings → Home & library → Show in lists: Genres), as on the phone: All, then
 * each genre with its count, most first; a chip shows only that genre's songs. Albums have none; nor does a list of one.
 */
@Composable
private fun GenreChips(
    kind: CollectionKind, songs: List<Song>, listening: ListeningData, picked: String?, tagPrefix: String,
    /** Opened on a genre (a genre card): the chips show whatever "Show in lists" says, so the filter can be seen and undone. */
    forced: Boolean = false,
    onChange: (Pair<String?, Map<String, String>>) -> Unit,
) {
    val on = kind == CollectionKind.PLAYLIST && (forced || songs.size > 1 && PrismDesktopTheme.settings.behavior.playlistGenres)
    var genres by remember(songs) { mutableStateOf<Map<String, String>>(emptyMap()) }
    LaunchedEffect(songs, on) {
        if (!on) { onChange(null to genres); return@LaunchedEffect }
        listening.genres(songs) { batch -> genres = genres + batch; onChange(picked to genres) }
    }
    if (!on) return
    val counts = remember(genres) { genres.values.groupingBy { it }.eachCount().entries.sortedByDescending { it.value } }
    if (counts.size < 2 && !(forced && picked != null)) return
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 12.dp).testTag("${tagPrefix}_genres"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterPill(label = com.prism.music.tr(com.prism.music.R.string.all), active = picked == null, onClick = { onChange(null to genres) }, tag = "${tagPrefix}_genre_all")
        counts.forEach { (g, n) ->
            FilterPill(
                label = "${com.prism.music.data.meta.Genres.shown(g)} · $n", active = picked == g,
                onClick = { onChange((if (picked == g) null else g) to genres) }, tag = "${tagPrefix}_genre_$g",
            )
        }
    }
}

/** Where the list is on screen and where the playing song's row is, for the button that finds it. */
internal class LocateState {
    var viewport by mutableStateOf(Rect.Zero)
    /** Not clipped to the view (where it really is, above or below). */
    var row by mutableStateOf<Rect?>(null)

    /** Above the view (-1), below it (1), or in it (0). */
    val side: Int get() {
        val r = row ?: return 0
        return when { r.bottom < viewport.top -> -1; r.top > viewport.bottom -> 1; else -> 0 }
    }
}

@Composable
private fun LocateButton(state: LocateState, scroll: ScrollState, modifier: Modifier, tagPrefix: String) {
    val side = state.side
    if (side == 0) return
    val colors = PrismDesktopTheme.colors
    val scope = rememberCoroutineScope()
    val label = com.prism.music.tr(com.prism.music.R.string.go_to_the_playing_song)
    Row(
        modifier.height(36.dp).clip(CircleShape).background(colors.tileSurface).border(1.dp, colors.chipBorder, CircleShape)
            .clickable(onClickLabel = label) {
                val r = state.row ?: return@clickable
                // A third of the way down the view, as on the phone.
                val target = scroll.value + (r.top - state.viewport.top - state.viewport.height / 3f).toInt()
                scope.launch { scroll.animateScrollTo(target.coerceIn(0, scroll.maxValue)) }
            }
            .padding(start = 12.dp, end = 8.dp)
            .testTag("${tagPrefix}_locate"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(com.prism.music.ui.theme.PrismIcons.Song, label, Modifier.size(18.dp), tint = colors.material.primary)
        Spacer(Modifier.width(2.dp))
        Icon(com.prism.music.ui.theme.PrismIcons.named(if (side < 0) "ChevronUp" else "ChevronDown"), null, Modifier.size(18.dp), tint = colors.material.onSurface)
    }
}
