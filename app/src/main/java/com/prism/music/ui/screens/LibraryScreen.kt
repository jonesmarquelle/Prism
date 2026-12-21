package com.prism.music.ui.screens

import com.prism.music.R
import com.prism.music.tr
import com.prism.music.trp
import androidx.compose.foundation.border
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.data.friendlyMessage
import com.prism.music.data.prefs.LibraryTile
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import com.prism.music.ui.components.pane
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prism.music.data.LibraryRepository
import com.prism.music.data.LibraryDownloaded
import com.prism.music.data.SyncState
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.SongItem
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Routes
import com.prism.music.ui.components.EmptyState
import com.prism.music.ui.components.ItemCard
import com.prism.music.ui.components.LocatePlayingRow
import com.prism.music.ui.components.locatePulse
import com.prism.music.ui.components.PagerChips
import com.prism.music.ui.components.keepsTouchRoom
import com.prism.music.ui.components.SortBar
import com.prism.music.ui.components.SongRow
import com.prism.music.ui.components.featureInk
import com.prism.music.ui.components.featurePane
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.contentDescription

// The phone's own music files have their own page (Local files, from Playlists), with Songs, Artists and Albums.
// Tags (1.8.3) last, and only once there's a tag: the other tabs keep their places.
internal enum class LibTab(val label: String) { PLAYLISTS(tr(R.string.playlists)), SONGS(tr(R.string.songs)), ALBUMS(tr(R.string.albums)), ARTISTS(tr(R.string.artists)), HISTORY(tr(R.string.history)), DOWNLOADS(tr(R.string.downloads)), TAGS(tr(R.string.tags)) }

/** I167 (#711): the tabs shown in Library's chip row. Playlists always shows; Tags only when there is at least one tag. */
internal fun visibleLibraryTabs(hiddenTabs: Set<String>, hasTags: Boolean): List<LibTab> =
    LibTab.entries.filter { tab ->
        when (tab) {
            LibTab.PLAYLISTS -> true
            LibTab.TAGS -> hasTags
            else -> tab.name !in hiddenTabs
        }
    }

internal const val LIBRARY_START_LAST = "LAST"

/** I167 (#711), I285 (#799): the initial page index in [tabs] for [startTab] (or [last] when "LAST"), falling back to Playlists (0) if hidden or unknown. */
internal fun libraryStartPage(tabs: List<LibTab>, startTab: String, last: String = "PLAYLISTS"): Int {
    val wanted = if (startTab == LIBRARY_START_LAST) last else startTab
    return tabs.indexOfFirst { it.name == wanted && it != LibTab.TAGS }.coerceAtLeast(0)
}

/** I285 (#799): each Library tab's last scroll position (index, offset) kept while the app runs. */
internal object LibraryScrollMemory {
    private val positions = java.util.concurrent.ConcurrentHashMap<LibTab, Pair<Int, Int>>()

    fun get(tab: LibTab): Pair<Int, Int> = positions[tab] ?: (0 to 0)

    fun save(tab: LibTab, index: Int, offset: Int) {
        positions[tab] = index.coerceAtLeast(0) to offset.coerceAtLeast(0)
    }

    fun clear() = positions.clear()
}

/**
 * U1 (1.9.0 check): the saved place can be put back once the grid holds the saved item (headers count as items, so "any items" is too
 * early on a slow tab and the jump would clamp). After [timedOut] (the list got shorter than it was) any item is enough.
 */
internal fun libraryRestoreReady(savedIndex: Int, totalItems: Int, timedOut: Boolean): Boolean =
    totalItems > savedIndex.coerceAtLeast(0) || (timedOut && totalItems > 0)

/** The jump is made only while the grid still sits at its start and nobody is scrolling it. */
internal fun libraryRestoreShouldJump(firstIndex: Int, firstOffset: Int, scrolling: Boolean): Boolean =
    firstIndex == 0 && firstOffset == 0 && !scrolling

/** One row of History (#118): a play, or a run of plays of the same song one after another. */
private data class HistoryEntry(val song: com.prism.music.data.model.Song, val at: Long, val times: Int, val ids: List<Long> = emptyList())

/** Plays on this phone under day headings (Today, Yesterday, the weekday, then the date), repeats in a row folded into one. */
private fun historyByDay(rows: List<com.prism.music.data.db.HistoryRow>, now: Long = System.currentTimeMillis()): List<Pair<String, List<HistoryEntry>>> {
    val entries = mutableListOf<HistoryEntry>()
    for (r in rows) {
        val last = entries.lastOrNull()
        if (last != null && last.song.id == r.song.id && dayStart(last.at) == dayStart(r.playedAt)) entries[entries.lastIndex] = last.copy(times = last.times + 1, ids = last.ids + r.eventId)
        else entries += HistoryEntry(r.song.toSong(), r.playedAt, 1, listOf(r.eventId))
    }
    val today = dayStart(now)
    val dayMs = 86_400_000L
    val dateFormat = java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), tr(R.string.eeedmmmyyyy)), java.util.Locale.getDefault())
    val weekday = java.text.SimpleDateFormat("EEEE", java.util.Locale.getDefault())
    return entries.groupBy { dayStart(it.at) }.map { (day, list) ->
        val title = when {
            day >= today -> tr(R.string.today)
            day >= today - dayMs -> tr(R.string.yesterday)
            day > today - 7 * dayMs -> weekday.format(java.util.Date(day))
            else -> dateFormat.format(java.util.Date(day))
        }
        title to list
    }
}

private fun dayStart(at: Long): Long = java.util.Calendar.getInstance().apply {
    timeInMillis = at
    set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
}.timeInMillis

/**
 * "Removed from history" with Undo (#469), as the look's Undo bar shows it (the same bar, glass or plain), for five
 * seconds (or the longer time to act the listener set in Android's accessibility settings): Undo puts the same plays
 * back. TalkBack reads it out when it comes.
 */
@Composable
internal fun HistoryUndoBar(
    removed: com.prism.music.data.HistoryRemoval.Removed?, modifier: Modifier, onGone: () -> Unit,
    onUndo: (com.prism.music.data.HistoryRemoval.Removed) -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var shown by remember { mutableStateOf(removed) }
    if (removed != null) shown = removed
    LaunchedEffect(removed) { if (removed != null) { kotlinx.coroutines.delay(com.prism.music.ui.components.undoBarMillis(context)); onGone() } }
    androidx.compose.animation.AnimatedVisibility(
        removed != null, modifier,
        enter = androidx.compose.animation.fadeIn() + androidx.compose.animation.slideInVertically { it / 2 }, exit = androidx.compose.animation.fadeOut(),
    ) {
        val r = shown ?: return@AnimatedVisibility
        val glass = LocalAppSettings.current.glassEverywhere
        val (ink, action) = com.prism.music.ui.components.barInk(glass)
        com.prism.music.ui.components.BarSurface(glass, androidx.compose.foundation.shape.RoundedCornerShape(50), Modifier.widthIn(max = 520.dp)) {
            Row(
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag(HISTORY_UNDO_TAG)
                    .padding(start = 18.dp, end = 6.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tr(R.string.removed_from_history), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, color = ink, maxLines = 1)
                Spacer(Modifier.width(8.dp))
                PrismTextButton({ onUndo(r) }) {
                    androidx.compose.material3.Icon(PrismIcons.Undo, null, Modifier.size(16.dp), tint = action)
                    Spacer(Modifier.width(6.dp))
                    Text(tr(R.string.undo), color = action)
                }
            }
        }
    }
}

internal const val HISTORY_UNDO_TAG = "library.history.undo"

@Composable
private fun HistoryHeading(title: String) {
    Text(
        title, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

private enum class SongSort(val label: String) { RECENT(tr(R.string.recently_liked)), TITLE(tr(R.string.title)), ARTIST(tr(R.string.artist)), ALBUM(tr(R.string.album)) }
/** DOWNLOADED (Reddit 1.7): albums with the most downloaded songs first, the rest after in library order. */
/** Library → Albums' filter (Reddit, 1.7.9.1): by the kind YouTube gives first in a release's subtitle ("Single • …"). */
private enum class AlbumKind {
    ALL, ALBUMS, SINGLES;

    fun shows(a: com.prism.music.data.model.BrowseItem): Boolean {
        val single = a.subtitle.split(" • ").firstOrNull()?.trim().let { it == "Single" || it == "EP" || it == tr(R.string.single) }
        return when (this) { ALL -> true; ALBUMS -> !single; SINGLES -> single }
    }
}

/**
 * Saved by name ("library:albums" in [com.prism.music.data.LibraryRepository.sortOf]): new ones are added at the end and
 * none is renamed. ADDED (1.8.4, D56): newest in the library first, by [com.prism.music.data.AlbumFirstSeen].
 */
internal enum class AlbumSort(val label: String) {
    LIBRARY(tr(R.string.library_order)), DOWNLOADED(tr(R.string.downloaded_first)), MOST(tr(R.string.most_songs)), TITLE(tr(R.string.title)), ARTIST(tr(R.string.artist)),
    ADDED(tr(R.string.recently_added));

    companion object {
        /** The sort a saved name stands for; Library order for none, or for one this version doesn't know. */
        fun of(stored: String?): AlbumSort = entries.firstOrNull { it.name == stored } ?: LIBRARY
    }
}

/**
 * Library → Albums by "Recently added": albums saved on the phone by when they were saved ([saved]), the account's by
 * when Prism first saw them ([seen]), newest first; the rest (and ties) in library order.
 */
internal fun <T : com.prism.music.data.model.BrowseItem> albumsRecentlyAdded(albums: List<T>, saved: Map<String, Long>, seen: Map<String, Long>): List<T> =
    com.prism.music.data.AlbumFirstSeen.newestFirst(albums) { saved[it.id] ?: seen[it.id] }
private enum class ArtistSort(val label: String) { LIBRARY(tr(R.string.library_order)), MOST(tr(R.string.most_songs)), NAME(tr(R.string.name)) }
/** Saved by name ([com.prism.music.data.LibraryRepository.playlistSort]); CUSTOM is the listener's own order. */
private enum class PlaylistSort(val label: String) { CUSTOM(tr(R.string.your_order)), LIBRARY(tr(R.string.recent_activity)), TITLE(tr(R.string.title)) }

/** I283 (#801): Library → Playlists source filter. Saved by name under [KEY] like [AlbumKind]. */
internal enum class PlaylistKind {
    ALL, YOURS, SAVED, SPOTIFY;

    companion object {
        const val KEY = "library:playlists:kind"
        fun of(stored: String?): PlaylistKind = entries.firstOrNull { it.name == stored } ?: ALL
    }
}

/** I283 (#801): which source filter a playlist belongs to. */
internal fun playlistKindOf(item: com.prism.music.data.model.BrowseItem, spotifyIds: Set<String>): PlaylistKind = when {
    item.id in spotifyIds -> PlaylistKind.SPOTIFY
    (item as? com.prism.music.data.model.PlaylistItem)?.owned == true -> PlaylistKind.YOURS
    else -> PlaylistKind.SAVED
}

@Composable
fun LibraryScreen(bottomPadding: Dp) {
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val settings = LocalAppSettings.current
    val playlists by c.library.playlists.collectAsState()
    val remoteAlbums by c.library.albums.collectAsState()
    val remoteArtists by c.library.artists.collectAsState()
    val liked by c.library.likedShown.collectAsState()
    val sync by c.library.syncState.collectAsState()
    val dls by c.downloadState.collectAsState()
    val thumbs by c.library.artistThumbs.collectAsState()
    val favorites by c.artistPrefs.favorites.collectAsState()
    // Playlists and albums kept on the phone (without an account, the only ones there are).
    val prismLists by c.prismLibrary.lists.collectAsState()
    val savedAlbums by c.prismLibrary.albums.collectAsState()
    val scope = rememberCoroutineScope()
    var creating by remember { mutableStateOf(false) }
    var newSmart by remember { mutableStateOf(false) }
    if (newSmart) com.prism.music.ui.components.SmartEditorSheet(null) { newSmart = false }
    val tagList by c.tags.summaries.collectAsState()
    val tabs = remember(settings.library.hiddenTabs, tagList.isNotEmpty()) { visibleLibraryTabs(settings.library.hiddenTabs, tagList.isNotEmpty()) }
    val startPage = remember { libraryStartPage(tabs, settings.library.startTab, settings.library.lastTab) }
    val pager = rememberPagerState(initialPage = startPage) { tabs.size }
    // The tab, not its place (I167): hiding tabs while Library waits in the back stack moves the places. Back to that tab,
    // or to Playlists when it is hidden now.
    var activeTab by rememberSaveable { mutableStateOf(tabs.getOrNull(startPage)?.name ?: LibTab.PLAYLISTS.name) }
    LaunchedEffect(tabs) {
        val target = tabs.indexOfFirst { it.name == activeTab }.coerceAtLeast(0)
        if (pager.currentPage != target) pager.scrollToPage(target)
        androidx.compose.runtime.snapshotFlow { pager.settledPage }.collect { page ->
            tabs.getOrNull(page)?.let { tab ->
                activeTab = tab.name
                if (tab != LibTab.TAGS && c.settings.current.library.lastTab != tab.name) c.settings.setLibraryLastTab(tab.name)
            }
        }
    }
    // Each of Playlists, Albums and Artists can be a list or a grid of its own (1.7.6).
    fun listFor(tab: LibTab) = (settings.library.views[tab.name] ?: settings.library.view) == com.prism.music.data.prefs.LibraryView.LIST
    val viewTab = tabs.getOrNull(pager.currentPage)?.takeIf { it == LibTab.PLAYLISTS || it == LibTab.ALBUMS || it == LibTab.ARTISTS }
    val asList = listFor(viewTab ?: LibTab.PLAYLISTS)
    val pinned by c.library.pinned.collectAsState()
    val folders by c.prismLibrary.folders.collectAsState()
    // Without the details (1.7.6): titles only under Library's covers and rows.
    fun shown(item: com.prism.music.data.model.BrowseItem): com.prism.music.data.model.BrowseItem =
        if (settings.library.subtitles) item else when (item) {
            is com.prism.music.data.model.PlaylistItem -> item.copy(subtitle = "")
            is com.prism.music.data.model.AlbumItem -> item.copy(subtitle = "")
            is ArtistItem -> item.copy(subtitle = "")
            else -> item
        }
    /** Pinned ones first (newest pin on top), then the rest as sorted. */
    fun <T : com.prism.music.data.model.BrowseItem> pinnedFirst(list: List<T>): List<T> {
        if (pinned.isEmpty()) return list
        val rank = pinned.withIndex().associate { (i, id) -> id.removePrefix("VL") to i }
        val (top, rest) = list.partition { it.id.removePrefix("VL") in rank }
        return top.sortedBy { rank[it.id.removePrefix("VL")] } + rest
    }
    var itemMenu by remember { mutableStateOf<com.prism.music.data.model.BrowseItem?>(null) }
    var foldering by remember { mutableStateOf<com.prism.music.data.model.BrowseItem?>(null) }
    var newFolder by remember { mutableStateOf(false) }
    foldering?.let { p -> MoveToFolderSheet(p) { foldering = null } }
    if (newFolder) FolderNameDialog(tr(R.string.new_folder), "", { newFolder = false }) { c.prismLibrary.createFolder(it); newFolder = false }
    val onSong: (SongItem) -> Unit = { c.player.playTappedSingle(it.song) }
    // A long press on a playlist offers play / shuffle / delete; the one it asked to delete.
    var menuFor by remember { mutableStateOf<com.prism.music.data.model.BrowseItem?>(null) }
    var deleting by remember { mutableStateOf<com.prism.music.data.model.BrowseItem?>(null) }
    val menu = com.prism.music.ui.components.rememberPlayMenu()
    var editingTiles by remember { mutableStateOf(false) }
    if (editingTiles) LibraryTilesSheet { editingTiles = false }
    // History's "Remove from history" (#469): the plays taken out, until Undo or the bar goes.
    var historyUndo by remember { mutableStateOf<com.prism.music.data.HistoryRemoval.Removed?>(null) }
    fun removePlays(ids: List<Long>) {
        if (ids.isEmpty()) return
        scope.launch {
            val removed = runCatching { com.prism.music.data.HistoryRemoval.remove(c.db, ids) }.getOrNull() ?: return@launch
            // Home's Replay card keeps its year a few minutes: read again. (A finished year's kept Rewind stays as it was.)
            forgetYearSoFar()
            historyUndo = removed
        }
    }

    // #537: what's downloaded (a video row downloaded as its song counts, #315), for the tabs' "Downloaded" chips.
    val standIns by c.downloadStandIns.collectAsState()
    val doneIds = remember(dls) { dls.filterValues { it.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED }.keys }
    val songDone: (String) -> Boolean = { id -> id in doneIds || standIns[id] in doneIds }
    val anyDownloads = doneIds.isNotEmpty()
    // The account's saved albums / artists first, then the ones your liked and downloaded songs come from.
    val mine = remember(liked, dls) {
        (liked + dls.values.filter { it.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED }.mapNotNull { it.song }).distinctBy { it.id }
    }
    // Signed in, Albums is the account's saved albums (and ones saved in Prism), as in YouTube Music (#191: 56 saved
    // showed as many more, singles too, since the albums of every liked and downloaded song were added). Without an
    // account, those songs' albums are all there is to show. Downloaded albums are on the Downloads page either way.
    val signedIn = settings.isLoggedIn
    val albums = remember(remoteAlbums, mine, savedAlbums, signedIn) {
        (savedAlbums.map { it.item() } + remoteAlbums + if (signedIn) emptyList() else LibraryRepository.albumsFrom(mine)).distinctBy { it.id }
    }
    // Starred artists lead, marked as favourites.
    val artists = remember(remoteArtists, mine, thumbs, favorites) {
        val starred = favorites.map { f -> ArtistItem(f.id, f.name, tr(R.string.favorite), f.thumbnail) }
        (starred + remoteArtists + LibraryRepository.artistsFrom(mine)).distinctBy { it.id }.map { a ->
            // Your own photo of them (1.7.6) first.
            val own = c.covers.custom(c.covers.artistKey(a.id))
            if (a is ArtistItem && own != null) a.copy(thumbnail = own)
            else if (a.thumbnail == null && a is ArtistItem) a.copy(thumbnail = thumbs[a.id]) else a
        }
    }

    // ---- Sorting (each tab remembers its own, kept between visits)
    var songSort by remember { mutableStateOf(SongSort.entries.firstOrNull { it.name == c.library.sortOf("library:songs") } ?: SongSort.RECENT) }
    var songQuery by rememberSaveable { mutableStateOf("") }
    // What's typed in each tab's search (#357), as the Songs tab has had since #184.
    var playlistQuery by rememberSaveable { mutableStateOf("") }
    var albumQuery by rememberSaveable { mutableStateOf("") }
    var artistQuery by rememberSaveable { mutableStateOf("") }
    var albumSort by remember { mutableStateOf(AlbumSort.of(c.library.sortOf("library:albums"))) }
    val albumsSeen by c.library.albumsSeen.times.collectAsState()
    var artistSort by remember { mutableStateOf(ArtistSort.entries.firstOrNull { it.name == c.library.sortOf("library:artists") } ?: ArtistSort.LIBRARY) }
    // Songs "From" (1.8.3, #382): liked songs and the songs of playlists the listener picks, once each. Prism's own
    // lists are read as they are now; YouTube's are loaded whole once per session.
    var songsFrom by remember { mutableStateOf(com.prism.music.data.SongsFrom.decode(c.library.sortOf(com.prism.music.data.SongsFrom.KEY))) }
    val fromLoaded by androidx.compose.runtime.produceState(emptyMap<String, List<com.prism.music.data.model.Song>>(), songsFrom.playlists) {
        songsFrom.playlists.filter { !com.prism.music.data.PrismLibrary.isPrismList(it) }.forEach { id ->
            c.playlistSongs.songs(id)?.let { value = value + (id to it) }
        }
    }
    val fromLoading = songsFrom.playlists.any { !com.prism.music.data.PrismLibrary.isPrismList(it) && it !in fromLoaded }
    val songsBase = remember(liked, songsFrom, prismLists, fromLoaded) {
        if (songsFrom.isDefault) liked
        else com.prism.music.data.SongsFrom.merge(liked, songsFrom.playlists.map { id -> prismLists.firstOrNull { it.id == id }?.songs ?: fromLoaded[id].orEmpty() }, songsFrom)
    }
    var choosingFrom by remember { mutableStateOf(false) }
    val sortedSongs = remember(songsBase, songSort) {
        when (songSort) {
            SongSort.RECENT -> songsBase
            SongSort.TITLE -> songsBase.sortedBy { it.title.lowercase() }
            SongSort.ARTIST -> songsBase.sortedWith(compareBy<com.prism.music.data.model.Song> { it.primaryArtist.lowercase() }.thenBy { it.album?.title?.lowercase() ?: "" })
            SongSort.ALBUM -> songsBase.sortedWith(compareBy<com.prism.music.data.model.Song> { it.album?.title?.lowercase() ?: "\uFFFF" }.thenBy { it.title.lowercase() })
        }
    }
    // #537: Songs' "Downloaded" chip.
    var songsDownloaded by rememberSaveable { mutableStateOf(false) }
    val onlyDownloadedSongs = songsDownloaded && anyDownloads
    val shownSongs = remember(sortedSongs, songQuery, onlyDownloadedSongs, doneIds, standIns) {
        val base = if (onlyDownloadedSongs) LibraryDownloaded.songs(sortedSongs, songDone) else sortedSongs
        if (songQuery.isBlank()) base else base.filter { s -> libraryMatches(songQuery, s.title, s.artistText, s.album?.title.orEmpty()) }
    }
    val albumSongs = remember(mine) { mine.filter { it.album?.id != null }.groupBy { it.album!!.id!! } }
    // Downloaded songs per album: by the album's id, and by its title for albums YouTube lists under another edition's id.
    val downloadedPerAlbum = remember(dls) {
        val done = dls.values.filter { it.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED }.mapNotNull { it.song }
        done.mapNotNull { s -> s.album?.id?.let { it to s } }.groupingBy { it.first }.eachCount() to
            done.mapNotNull { s -> s.album?.title?.lowercase()?.let { it to s } }.groupingBy { it.first }.eachCount()
    }
    fun artistOf(a: com.prism.music.data.model.BrowseItem) = albumSongs[a.id]?.first()?.primaryArtist ?: a.subtitle.split(" • ").firstOrNull { it != "Album" && it != "Single" && it != "EP" } ?: ""
    val sortedAlbums = remember(albums, albumSort, albumSongs, downloadedPerAlbum, albumsSeen, savedAlbums) {
        fun downloaded(a: com.prism.music.data.model.BrowseItem) = downloadedPerAlbum.first[a.id] ?: downloadedPerAlbum.second[a.title.lowercase()] ?: 0
        when (albumSort) {
            AlbumSort.LIBRARY -> albums
            AlbumSort.DOWNLOADED -> albums.sortedByDescending { downloaded(it) }
            AlbumSort.MOST -> albums.sortedByDescending { albumSongs[it.id]?.size ?: 0 }
            AlbumSort.TITLE -> albums.sortedBy { it.title.lowercase() }
            AlbumSort.ARTIST -> albums.sortedWith(compareBy<com.prism.music.data.model.BrowseItem> { artistOf(it).lowercase() }.thenBy { it.title.lowercase() })
            AlbumSort.ADDED -> albumsRecentlyAdded(albums, savedAlbums.associate { it.id to it.savedAt }, albumsSeen)
        }
    }
    var albumKind by remember { mutableStateOf(AlbumKind.entries.firstOrNull { it.name == c.library.sortOf("library:albums:kind") } ?: AlbumKind.ALL) }
    val albumKinds = remember(albums) { albums.map { AlbumKind.ALBUMS.shows(it) }.toSet() }
    // #537: Albums' "Downloaded" chip: albums with at least one downloaded song.
    var albumsDownloaded by rememberSaveable { mutableStateOf(false) }
    val onlyDownloadedAlbums = albumsDownloaded && anyDownloads
    val shownAlbums = remember(sortedAlbums, albumKind, albumQuery, pinned, onlyDownloadedAlbums, downloadedPerAlbum) {
        val single = tr(R.string.single)
        val base = if (onlyDownloadedAlbums) LibraryDownloaded.albums(sortedAlbums, downloadedPerAlbum.first, downloadedPerAlbum.second) else sortedAlbums
        pinnedFirst(base.filter { a -> albumKind.shows(a) && (albumQuery.isBlank() || libraryMatches(albumQuery, a.title, *albumNames(a.subtitle, single).toTypedArray())) })
    }
    val artistSongs = remember(mine) { mine.flatMap { s -> s.artists.mapNotNull { it.id } }.groupingBy { it }.eachCount() }
    val sortedArtists = remember(artists, artistSort, artistSongs, favorites) {
        val fav = favorites.map { it.id }.toSet()
        when (artistSort) {
            ArtistSort.LIBRARY -> artists
            ArtistSort.MOST -> artists.sortedWith(compareByDescending<com.prism.music.data.model.BrowseItem> { it.id in fav }.thenByDescending { artistSongs[it.id] ?: 0 })
            ArtistSort.NAME -> sortArtistsByName(artists, { it.id in fav }, { it.title })
        }
    }
    val shownArtists = remember(sortedArtists, artistQuery, pinned) {
        pinnedFirst(if (artistQuery.isBlank()) sortedArtists else sortedArtists.filter { libraryMatches(artistQuery, it.title) })
    }
    // Playlists: YouTube Music's order, by title, or the listener's own (arranged in Rearrange mode).
    val playlistOrder by c.library.playlistOrder.collectAsState()
    val playlistSortName by c.library.playlistSort.collectAsState()
    val playlistSort = PlaylistSort.entries.firstOrNull { it.name == playlistSortName }
        ?: if (playlistOrder.isEmpty()) PlaylistSort.LIBRARY else PlaylistSort.CUSTOM
    // Signed out, YouTube playlists saved on the phone (H7) sit with Prism's own.
    val savedPlaylists by c.prismLibrary.playlists.collectAsState()
    // #653: kept copies brought over from YouTube Music stay hidden while the original is in the signed-in account.
    val accountProfile by c.account.profile.collectAsState()
    val shadowedCopies = remember(accountProfile, playlists, settings.isLoggedIn) {
        com.prism.music.data.PrismAccount.shadowedCopies(
            accountProfile?.brought.orEmpty(),
            playlists.mapTo(HashSet()) { it.id },
            settings.isLoggedIn,
        )
    }
    // Which playlists are Spotify's and which are still being matched: Library follows both by itself (no refresh).
    val spotifyMirrored by c.spotify.mirroredPlaylists.collectAsState()
    val spotifyOptions by c.spotify.options.collectAsState()
    val spotifyIds = remember(spotifyMirrored, spotifyOptions.playlists) {
        if (spotifyOptions.playlists) spotifyMirrored else emptySet()
    }
    val spotifyFilling by c.spotify.playlistFilling.collectAsState()
    val spotifyBringing by c.spotify.followedBringing.collectAsState()
    val myPlaylists = remember(playlists, prismLists, savedPlaylists, shadowedCopies, settings.isLoggedIn, spotifyMirrored, spotifyFilling) {
        // A Spotify playlist (1.8.1) says so where Prism's own say "Prism playlist"; one still being matched says how far.
        prismLists.filterNot { it.id in shadowedCopies }.map { l -> l.item().let {
            if (!c.spotify.isSpotifyPlaylist(l.id)) it
            else it.copy(subtitle = spotifyFilling[l.id]?.let { f -> tr(R.string.spot_playlist_syncing, f.done, f.total) }
                ?: tr(R.string.spot_playlist_subtitle, com.prism.music.data.model.songCount(l.songs.size)))
        } } + (if (settings.isLoggedIn) emptyList() else savedPlaylists.map { it.item() }) + playlists.filter { it.id != "LM" }
    }
    // #666: drop playlist ids from Songs "From" that no longer exist in the listener's library once loaded.
    val knownPlaylistIds = remember(myPlaylists) { myPlaylists.mapTo(HashSet()) { it.id } }
    val syncState by c.library.syncState.collectAsState()
    LaunchedEffect(songsFrom, knownPlaylistIds, syncState) {
        // Saved only once a sync has read the library this run and its lists are in: offline, or before they load, an
        // empty or partial list would throw away every pick (review of #666).
        com.prism.music.data.SongsFrom.prunedToSave(songsFrom, knownPlaylistIds, syncState == com.prism.music.data.SyncState.DONE)?.let { pruned ->
            songsFrom = pruned
            c.library.setSort(com.prism.music.data.SongsFrom.KEY, if (pruned.isDefault) null else pruned.encode())
        }
    }
    val activeSongsFrom = remember(songsFrom, knownPlaylistIds, syncState) {
        if (knownPlaylistIds.isNotEmpty()) songsFrom.onlyIn(knownPlaylistIds) else songsFrom
    }
    if (choosingFrom) SongsFromSheet(activeSongsFrom, myPlaylists, { choosingFrom = false }) { chosen ->
        // Opened again: a YouTube playlist picked anew is read afresh.
        chosen.playlists.filter { it !in activeSongsFrom.playlists }.forEach { c.playlistSongs.refresh(it) }
        songsFrom = chosen
        c.library.setSort(com.prism.music.data.SongsFrom.KEY, if (chosen.isDefault || (!chosen.liked && chosen.playlists.isEmpty())) null else chosen.encode())
    }
    // Spotify playlists the listener follows or saved (1.8.1): named after the playlists, greyed, their songs not shared.
    val spotifyFollowed by c.spotify.followedShown.collectAsState()
    // Songs matched since the last look are in their Spotify playlists (and liked) by the time Library shows.
    androidx.compose.runtime.LaunchedEffect(Unit) { c.spotify.placeMatched() }
    var followedOpen by remember { mutableStateOf<com.prism.music.data.spotify.SpotifyPlaylist?>(null) }
    followedOpen?.let { p -> SpotifyFollowedSheet(p) { followedOpen = null } }
    var openingLink by remember { mutableStateOf(false) }
    if (openingLink) OpenPlaylistLinkDialog({ openingLink = false }) { id -> openingLink = false; nav.go(Routes.playlist(id)) }
    // L7 (1.8.8.5): playlists hidden from here, and whether the Hidden chip shows them (and only them) instead.
    val hidden by c.library.hiddenPlaylists.collectAsState()
    var showingHidden by rememberSaveable { mutableStateOf(false) }
    val hiddenCount = remember(myPlaylists, hidden) { LibraryRepository.shownOf(myPlaylists, hidden, onlyHidden = true).size }
    // #537 (1.8.8.5): Playlists' "Downloaded" chip: only the playlists with downloads (the ones in folders too), in
    // their usual order. Kept playlists' saved pages are read (from the phone) only while it's on.
    var showingDownloaded by rememberSaveable { mutableStateOf(false) }
    val onlyDownloadedLists = showingDownloaded && anyDownloads && !(showingHidden && hiddenCount > 0)
    val keptPages by androidx.compose.runtime.produceState(emptyMap<String, List<com.prism.music.data.model.Song>>(), onlyDownloadedLists) {
        if (onlyDownloadedLists) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { c.offline.pages().associate { (id, p) -> com.prism.music.download.PlaylistDownloads.keepKey(id) to p.songs } }.getOrDefault(emptyMap())
        }
    }
    // L4 (#415, #475): the Folders chip shows only folders; a pinned folder sits at the very top, above the tiles.
    var showingFolders by rememberSaveable { mutableStateOf(false) }
    val onlyFolders = showingFolders && folders.isNotEmpty() && !(showingHidden && hiddenCount > 0) && !onlyDownloadedLists
    val (topFolders, otherFolders) = remember(folders, pinned) { LibraryRepository.pinnedFolders(folders, pinned) }
    var folderMenu by remember { mutableStateOf<com.prism.music.data.PlaylistFolder?>(null) }
    // One folder action at a time (I170): a new tap replaces the one still loading; leaving the screen stops it.
    var folderJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { folderJob?.cancel() } }
    val onlyHidden = showingHidden && hiddenCount > 0
    // I283 (#801): source filter chips (All / Yours / Saved / From Spotify), shown only when > 1 kind exists.
    var playlistKind by remember { mutableStateOf(PlaylistKind.of(c.library.sortOf(PlaylistKind.KEY))) }
    val availableKinds = remember(myPlaylists, hidden, spotifyIds, spotifyFollowed) {
        val visible = LibraryRepository.shownOf(myPlaylists, hidden, onlyHidden = false)
        buildSet {
            for (p in visible) add(playlistKindOf(p, spotifyIds))
            if (spotifyFollowed.isNotEmpty()) add(PlaylistKind.SPOTIFY)
        }
    }
    val showingKindFilter = !onlyHidden && !onlyFolders && !onlyDownloadedLists
    val activePlaylistKind = if (showingKindFilter && availableKinds.size > 1 && playlistKind in availableKinds) playlistKind else PlaylistKind.ALL
    // 1.8.8.5 check: a view whose last playlist, folder or download goes ends, so it doesn't come back by itself later.
    EndWhenEmptied(hiddenCount) { showingHidden = false }
    EndWhenEmptied(folders.size) { showingFolders = false }
    EndWhenEmptied(doneIds.size) { showingDownloaded = false }
    val listed = remember(myPlaylists, hidden, onlyHidden) { LibraryRepository.shownOf(myPlaylists, hidden, onlyHidden) }
    // Playlists in a folder (1.7.6) show in it, not in the list; pinned ones lead.
    val inFolders = remember(folders) { folders.flatMap { f -> f.playlists.map { it.removePrefix("VL") } }.toSet() }
    val sortedPlaylists = remember(listed, playlistOrder, playlistSort, pinned, inFolders, onlyHidden, onlyDownloadedLists, activePlaylistKind, spotifyIds, keptPages, prismLists, doneIds, standIns) {
        val ordered = pinnedFirst(when (playlistSort) {
            PlaylistSort.CUSTOM -> LibraryRepository.inOrder(listed, playlistOrder)
            PlaylistSort.LIBRARY -> listed
            PlaylistSort.TITLE -> listed.sortedBy { it.title.lowercase() }
        })
        when {
            onlyDownloadedLists -> LibraryDownloaded.playlists(ordered, settings.behavior.keptPlaylists, { id ->
                prismLists.firstOrNull { it.id == id }?.songs ?: keptPages[com.prism.music.download.PlaylistDownloads.keepKey(id)]
            }, songDone)
            activePlaylistKind != PlaylistKind.ALL -> ordered.filter { playlistKindOf(it, spotifyIds) == activePlaylistKind }
            else -> ordered.filterNot { !onlyHidden && it.id.removePrefix("VL") in inFolders }
        }
    }
    var rearranging by rememberSaveable { mutableStateOf(false) }
    // A search goes through every playlist, the ones in folders too, and the folders by name.
    val searchingPlaylists = playlistQuery.isNotBlank() && !rearranging
    val foundFolders = remember(folders, playlistQuery, onlyHidden, onlyFolders, topFolders, otherFolders, onlyDownloadedLists, activePlaylistKind) {
        when {
            onlyHidden || onlyDownloadedLists || activePlaylistKind != PlaylistKind.ALL -> emptyList()
            playlistQuery.isNotBlank() -> folders.filter { libraryMatches(playlistQuery, it.name) }
            onlyFolders -> topFolders + otherFolders
            // The pinned ones are at the top already.
            else -> otherFolders
        }
    }
    val foundPlaylists = remember(listed, sortedPlaylists, playlistQuery, pinned, onlyFolders, onlyDownloadedLists, activePlaylistKind) {
        if (onlyFolders) emptyList()
        else if (playlistQuery.isBlank()) sortedPlaylists
        // The downloaded and kind-filtered ones are all in the list already (the ones in folders too).
        else if (onlyDownloadedLists || activePlaylistKind != PlaylistKind.ALL) sortedPlaylists.filter { libraryMatches(playlistQuery, it.title) }
        else {
            val inList = sortedPlaylists.map { it.id }.toSet()
            pinnedFirst(sortedPlaylists + listed.filter { it.id !in inList }).filter { libraryMatches(playlistQuery, it.title) }
        }
    }
    val foundFollowed = remember(spotifyFollowed, playlistQuery, onlyHidden, onlyFolders, onlyDownloadedLists, activePlaylistKind) {
        if (onlyHidden || onlyFolders || onlyDownloadedLists || (activePlaylistKind != PlaylistKind.ALL && activePlaylistKind != PlaylistKind.SPOTIFY)) emptyList()
        else if (playlistQuery.isBlank()) spotifyFollowed
        else spotifyFollowed.filter { libraryMatches(playlistQuery, it.name) }
    }
    // Moving one (or starting to) saves the whole order as shown, and switches to it.
    fun saveOrder(list: List<com.prism.music.data.model.BrowseItem>) {
        c.library.setPlaylistOrder(list.map { it.id })
        c.library.setPlaylistSort(PlaylistSort.CUSTOM.name)
    }
    val localTracks by c.localMusic.tracks.collectAsState()

    val onArtistsTab = tabs.getOrNull(pager.currentPage) == LibTab.ARTISTS
    LaunchedEffect(onArtistsTab, artists.size) {
        if (onArtistsTab) c.library.loadArtistThumbs(artists.filter { it.thumbnail == null }.take(60).map { it.id })
    }

    LaunchedEffect(settings.isLoggedIn) {
        // Once per session (Prism also syncs at launch); the refresh button forces another.
        if (settings.isLoggedIn && (playlists.isEmpty() || sync == SyncState.IDLE)) c.library.sync()
    }
    // Whether the account has uploads (#332): one request every few hours, whatever comes of it.
    val hasUploads by c.uploads.has.collectAsState()
    LaunchedEffect(settings.isLoggedIn, settings.dataSyncId) { c.uploads.check() }

    Column(Modifier.fillMaxSize()) {
        com.prism.music.ui.components.ScreenHeader(tr(R.string.library)) {
            // All of the library at once, with filters (1.8.3).
            com.prism.music.ui.components.RoundAction(PrismIcons.Search, tr(R.string.search_your_library), Modifier.testTag("librarySearch")) { nav.go(Routes.librarySearch()) }
            if (settings.isLoggedIn) {
                if (sync == SyncState.SYNCING) Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) { com.prism.music.ui.components.PrismSpinner(Modifier.size(22.dp), stroke = 2.dp) }
                else com.prism.music.ui.components.RoundAction(PrismIcons.Sync, tr(R.string.sync_with_youtube_music)) { scope.launch { c.library.sync() } }
            }
            // Pick and order the Playlists tab's tiles (it was a tile of its own at the end of them until 1.7.5).
            com.prism.music.ui.components.RoundAction(PrismIcons.Edit, tr(R.string.edit_tiles)) { editingTiles = true }
            // This tab's own view (1.7.6); the others keep theirs.
            if (viewTab != null) com.prism.music.ui.components.RoundAction(
                if (asList) PrismIcons.Customize else PrismIcons.Queue,
                if (asList) tr(R.string.show_as_grid) else tr(R.string.show_as_list),
            ) { c.settings.setLibraryTabView(viewTab.name, if (asList) com.prism.music.data.prefs.LibraryView.GRID else com.prism.music.data.prefs.LibraryView.LIST) }
            if (com.prism.music.data.prefs.NavTab.SETTINGS !in settings.navTabs) com.prism.music.ui.components.RoundAction(PrismIcons.SettingsFilled, tr(R.string.settings)) { nav.go(Routes.SETTINGS) }
        }
        PagerChips(tabs.map { it.label }, pager)

        HorizontalPager(pager, Modifier.weight(1f), beyondViewportPageCount = 1, key = { tabs.getOrNull(it)?.name ?: it }) { page ->
            val tab = tabs.getOrElse(page) { LibTab.PLAYLISTS }
            @Suppress("NAME_SHADOWING") val asList = listFor(tab)
            val savedScroll = remember(tab) { LibraryScrollMemory.get(tab) }
            val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState(
                initialFirstVisibleItemIndex = savedScroll.first,
                initialFirstVisibleItemScrollOffset = savedScroll.second,
            )
            // A tab whose rows load a moment later (History, the account's lists) draws empty first: the place is put back once
            // rows are there, and nothing is remembered before that, so the empty first frame can't wipe it (Neon read, I285).
            var placeBack by remember(tab) { mutableStateOf(savedScroll.first > 0 || savedScroll.second > 0) }
            androidx.compose.runtime.DisposableEffect(tab, gridState) {
                onDispose { if (!placeBack) LibraryScrollMemory.save(tab, gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset) }
            }
            LaunchedEffect(tab, gridState) {
                // Wait until the saved item exists (a late list would clamp the jump); a list that got shorter stops the wait after a while.
                val reached = kotlinx.coroutines.withTimeoutOrNull(2500) {
                    androidx.compose.runtime.snapshotFlow { gridState.layoutInfo.totalItemsCount }.first { libraryRestoreReady(savedScroll.first, it, false) }
                }
                if (reached == null) androidx.compose.runtime.snapshotFlow { gridState.layoutInfo.totalItemsCount }.first { libraryRestoreReady(savedScroll.first, it, true) }
                // The count can arrive inside a layout pass: the jump waits for the next frame (a scroll during measure throws).
                androidx.compose.runtime.withFrameNanos { }
                if (placeBack) {
                    if (libraryRestoreShouldJump(gridState.firstVisibleItemIndex, gridState.firstVisibleItemScrollOffset, gridState.isScrollInProgress)) gridState.scrollToItem(savedScroll.first, savedScroll.second)
                    placeBack = false
                }
                androidx.compose.runtime.snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
                    .collect { (index, offset) -> LibraryScrollMemory.save(tab, index, offset) }
            }
            // Swapping playlists and tiles: back to the top, or the list would stay on the tile it showed and hide what moved above.
            if (tab == LibTab.PLAYLISTS) {
                var lastPlaylistsFirst by remember { mutableStateOf(settings.library.playlistsFirst) }
                LaunchedEffect(settings.library.playlistsFirst) {
                    if (settings.library.playlistsFirst != lastPlaylistsFirst) {
                        lastPlaylistsFirst = settings.library.playlistsFirst
                        gridState.scrollToItem(0)
                    }
                }
            }
            // History (#118): this phone's plays, or the account's (YouTube Music's own history: the app and the web too).
            var fromAccount by rememberSaveable { mutableStateOf(false) }
            var historyLimit by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(300) }
            // #469: a search through the whole of it (not only the plays shown so far), a moment after the typing pauses.
            var historyQuery by rememberSaveable { mutableStateOf("") }
            val phoneHistory = if (tab == LibTab.HISTORY) {
                val rows by remember(historyLimit) { c.db.plays().historyFlow(historyLimit, 0) /* #263: every kept play (how long one takes is the listener's pick) */ }.collectAsState(null)
                val searcher = remember { com.prism.music.data.HistorySearch.Searcher(c.db.plays()) }
                // Observe matched songs' plays live so removing a play (or Undo) updates immediately even for older plays (I161);
                // read again as the history changes, so a song played for the first time joins the search.
                val found by androidx.compose.runtime.produceState<List<com.prism.music.data.db.HistoryRow>?>(null, historyQuery, historyLimit, rows) {
                    if (historyQuery.isBlank()) { value = null; return@produceState }
                    kotlinx.coroutines.delay(200)
                    val ids = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { searcher.matchIds(historyQuery, rows) }.getOrNull() } ?: return@produceState
                    com.prism.music.data.HistorySearch.rowsFlow(c.db.plays(), ids, historyLimit).collect { value = it }
                }
                val shownRows = if (historyQuery.isBlank()) rows else found ?: rows
                remember(shownRows) { shownRows?.let { it.size to historyByDay(it) } }
            } else null
            var accountReload by remember { androidx.compose.runtime.mutableIntStateOf(0) }
            val accountHistory = if (tab == LibTab.HISTORY) {
                androidx.compose.runtime.produceState<Result<List<Pair<String, List<com.prism.music.data.model.Song>>>>?>(null, fromAccount, settings.isLoggedIn, accountReload) {
                    value = null
                    if (fromAccount && settings.isLoggedIn) value = runCatching { c.ytm.historySections() }
                }.value
            } else null
            val fromAccountShown = fromAccount && settings.isLoggedIn
            // "Go to the playing song" (D54) on Songs: its place among the songs shown (-1: not one of them).
            val locate = remember { com.prism.music.ui.components.LocateState() }
            val playingId = if (tab == LibTab.SONGS) c.player.currentSong.collectAsState().value?.id else null
            // A music video row played as its song (Songs in radios) counts too: the queue knows the pair.
            val playingVideo = playingId?.let { c.queue.counterparts[it] }
            val playingAt = remember(shownSongs, playingId, playingVideo) { com.prism.music.ui.components.LocatePlaying.indexIn(shownSongs, playingId, playingVideo) }
            val playingRowId = com.prism.music.ui.components.LocatePlaying.rowId(shownSongs, playingAt, playingId)
            /** The search at the top of a tab; once typed in, it stays whatever's left of the list. */
            fun androidx.compose.foundation.lazy.grid.LazyGridScope.findField(query: String, hint: String, count: Int, onChange: (String) -> Unit) {
                if (query.isEmpty() && count < LIBRARY_SEARCH_FROM) return
                item(key = "find", span = { GridItemSpan(maxLineSpan) }) {
                    com.prism.music.ui.components.SearchField(query, hint, onChange, Modifier.padding(horizontal = if (asList) 16.dp else 4.dp, vertical = 4.dp))
                }
            }
            fun androidx.compose.foundation.lazy.grid.LazyGridScope.nothingFound(tabName: String, query: String) {
                item(key = "none", span = { GridItemSpan(maxLineSpan) }) {
                    EmptyState(PrismIcons.Search, tr(R.string.no_matches), tr(R.string.nothing_in_matches, tabName, query.trim()) + ".")
                }
            }
            // What the slider's bubble says for each row (#376): the letter when the list goes by name, else its place.
            val rowMarks = remember(tab, shownSongs, shownAlbums, shownArtists, foundPlaylists, songSort, albumSort, artistSort, playlistSort) {
                lazy {
                    when (tab) {
                        LibTab.PLAYLISTS -> scrollMarks(foundPlaylists, { "p" + it.id }) { p -> p.title.takeIf { playlistSort == PlaylistSort.TITLE } }
                        LibTab.SONGS -> scrollMarks(shownSongs, { "s" + it.id }) { s ->
                            when (songSort) { SongSort.RECENT -> null; SongSort.TITLE -> s.title; SongSort.ARTIST -> s.primaryArtist; SongSort.ALBUM -> s.album?.title }
                        }
                        LibTab.ALBUMS -> scrollMarks(shownAlbums, { "a" + it.id }) { a ->
                            when (albumSort) { AlbumSort.TITLE -> a.title; AlbumSort.ARTIST -> artistOf(a); else -> null }
                        }
                        LibTab.ARTISTS -> scrollMarks(shownArtists, { "r" + it.id }) { a -> artistSortKey(a.title).takeIf { artistSort == ArtistSort.NAME } }
                        else -> emptyMap()
                    }
                }
            }
            Box(Modifier.fillMaxSize()) {
            // Select many (1.8.3): the songs shown on Songs or History are what "All" picks; another tab ends the picking.
            val pickList = remember(tab, shownSongs, fromAccountShown, accountHistory, phoneHistory) {
                when (tab) {
                    LibTab.SONGS -> shownSongs
                    LibTab.HISTORY -> if (fromAccountShown) accountHistory?.getOrNull().orEmpty().flatMap { it.second }.distinctBy { it.id }
                        else phoneHistory?.second.orEmpty().flatMap { day -> day.second.map { it.song } }.distinctBy { it.id }
                    else -> emptyList()
                }
            }
            // The page showing, not this page's own tab (fixed for it, and the next page stays composed beside it).
            // On this phone's History, picked songs' plays shown (the search's, when searching) come out together (#469).
            val historyRemover = if (tab == LibTab.HISTORY && !fromAccountShown) com.prism.music.ui.components.SelectionRemover(
                tr(R.string.history), asks = false, label = tr(R.string.remove_from_history),
            ) { picked ->
                val ids = picked.map { it.id }.toSet()
                removePlays(phoneHistory?.second.orEmpty().flatMap { day -> day.second.filter { it.song.id in ids }.flatMap { it.ids } })
            } else null
            com.prism.music.ui.components.SelectableSongs(pickList, remover = historyRemover, resetKey = pager.settledPage to fromAccountShown) {
            LazyVerticalGrid(
                when {
                    asList -> GridCells.Fixed(1)
                    settings.library.columns.count > 0 -> GridCells.Fixed(settings.library.columns.count)
                    else -> GridCells.Adaptive(160.dp)
                },
                Modifier.fillMaxSize().testTag("libraryGrid:${tab.name}"),
                state = gridState,
                contentPadding = PaddingValues(start = if (asList) 0.dp else 12.dp, end = if (asList) 0.dp else 12.dp, top = 4.dp, bottom = bottomPadding + 16.dp),
            ) {
                val empty = when (tab) {
                    LibTab.ALBUMS -> albums.isEmpty()
                    LibTab.ARTISTS -> artists.isEmpty()
                    LibTab.SONGS -> songsBase.isEmpty() && songsFrom.isDefault
                    else -> false
                }
                if (empty) item(span = { GridItemSpan(maxLineSpan) }) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        if (!settings.isLoggedIn) {
                            // Without an account the library is still the listener's own, kept on the phone.
                            when (tab) {
                                LibTab.SONGS -> EmptyState(PrismIcons.HeartFilled, tr(R.string.no_liked_songs_yet), tr(R.string.tap_the_heart_on_the_player))
                                LibTab.ALBUMS -> EmptyState(PrismIcons.Album, tr(R.string.no_albums_yet), tr(R.string.tap_the_bookmark_on_an_album))
                                else -> EmptyState(PrismIcons.Person, tr(R.string.no_artists_yet), tr(R.string.star_an_artist_on_their_page))
                            }
                            PrismTextButton(onClick = { nav.go(Routes.LOGIN) }) { Text(tr(R.string.or_sign_in_to_sync_your)) }
                        } else {
                            EmptyState(PrismIcons.LibraryFilled, tr(R.string.nothing_here_yet), tr(R.string.like_or_download_songs_or_star))
                        }
                    }
                }
                when (tab) {
                    LibTab.PLAYLISTS -> {
                      // The tiles picked and ordered with the edit button at the top (Settings → Library & Replay too).
                      val tilesPart: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit = {
                        settings.library.tiles.forEach { t ->
                            when (t) {
                                LibraryTile.LIKED -> item(key = "tile-liked") { ShortcutTile(tr(R.string.liked_songs), com.prism.music.data.model.songCount(liked.size), PrismIcons.HeartFilled, asList, art = c.covers.custom("liked"), onLongClick = { menu(com.prism.music.ui.components.Playable.Liked) }) { nav.go(Routes.liked()) } }
                                LibraryTile.DOWNLOADS -> item(key = "tile-downloads") { ShortcutTile(tr(R.string.downloads), com.prism.music.data.model.songCount(dls.values.count { it.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED }), PrismIcons.DownloadDone, asList, onLongClick = { menu(com.prism.music.ui.components.Playable.Downloads) }) { nav.go(Routes.DOWNLOADS) } }
                                LibraryTile.LOCAL -> item(key = "tile-local") {
                                    ShortcutTile(
                                        tr(R.string.local_files), if (localTracks.isEmpty()) tr(R.string.music_files_on_this_phone) else com.prism.music.data.model.songCount(localTracks.size),
                                        PrismIcons.Phone, asList,
                                    ) { nav.go(Routes.LOCAL) }
                                }
                                LibraryTile.REPLAY -> item(key = "tile-replay") { ShortcutTile(tr(R.string.replay_2), tr(R.string.your_listening_recap), if (LibraryTile.HISTORY in settings.library.tiles) PrismIcons.Replay else PrismIcons.History, asList) { nav.go(Routes.REPLAY) } }
                                // Replay keeps its clock unless History's tile is there too, which takes it (Replay gets its chart).
                                LibraryTile.HISTORY -> {
                                    val historyIdx = tabs.indexOf(LibTab.HISTORY)
                                    if (historyIdx >= 0) item(key = "tile-history") {
                                        ShortcutTile(tr(R.string.history), tr(R.string.everything_you_ve_played), PrismIcons.History, asList) {
                                            scope.launch { pager.animateScrollToPage(historyIdx) }
                                        }
                                    }
                                }
                                // Home's Podcasts button turned off (#28): Podcasts lives here instead.
                                LibraryTile.PODCASTS -> if (!settings.home.podcastsButton) item(key = "tile-podcasts") { ShortcutTile(tr(R.string.podcasts), tr(R.string.shows_and_episodes), PrismIcons.Podcasts, asList) { nav.go(Routes.PODCASTS) } }
                                LibraryTile.TOGETHER -> item(key = "tile-together") { ShortcutTile(tr(R.string.listen_together), tr(R.string.with_friends_on_the_same_wi), PrismIcons.Groups, asList) { nav.go(Routes.TOGETHER) } }
                                LibraryTile.BLEND -> item(key = "tile-blend") { ShortcutTile(tr(R.string.blend), tr(R.string.a_playlist_of_two_tastes), PrismIcons.Blend, asList) { nav.go(Routes.BLENDS) } }
                                LibraryTile.RECOGNIZED -> item(key = "tile-recognized") { ShortcutTile(tr(R.string.recognized), tr(R.string.songs_found_by_listening), PrismIcons.Recognize, asList) { nav.go(Routes.RECOGNIZED) } }
                                LibraryTile.NEW_PLAYLIST -> item(key = "tile-new") { ShortcutTile(tr(R.string.new_playlist), if (settings.isLoggedIn) tr(R.string.make_one_on_youtube_music) else tr(R.string.kept_on_this_phone), PrismIcons.Add, asList) { creating = true } }
                                LibraryTile.IMPORT -> item(key = "tile-import") { ShortcutTile(tr(R.string.import_playlists), tr(R.string.from_spotify_apple_music), PrismIcons.PlaylistAdd, asList) { nav.go(Routes.IMPORT) } }
                                // Only for an account with uploads (#332): for anyone else there's nothing behind it.
                                LibraryTile.UPLOADS -> if (settings.isLoggedIn && hasUploads) item(key = "tile-uploads") { ShortcutTile(tr(R.string.uploads), tr(R.string.uploads_tile_subtitle), PrismIcons.Upload, asList) { nav.go(Routes.UPLOADS) } }
                                // #565: the Artists tab from the top of Library, only while there are artists.
                                LibraryTile.ARTISTS -> {
                                    val artistsIdx = tabs.indexOf(LibTab.ARTISTS)
                                    if (artists.isNotEmpty() && artistsIdx >= 0) item(key = "tile-artists") {
                                        Box(Modifier.testTag("tile-artists")) {
                                            ShortcutTile(
                                                tr(R.string.your_artists), if (settings.library.subtitles) trp(R.plurals.n_artists, artists.size) else "",
                                                PrismIcons.Person, asList,
                                            ) { scope.launch { pager.animateScrollToPage(artistsIdx) } }
                                        }
                                    }
                                }
                                LibraryTile.SAVED -> item(key = "tile-saved") { ShortcutTile(tr(R.string.saved_while_playing), tr(R.string.saved_while_playing_tile), PrismIcons.DownloadDone, asList) { nav.go(Routes.SAVED) } }
                            }
                        }
                      }
                      val folderTile: @Composable (com.prism.music.data.PlaylistFolder) -> Unit = { f ->
                            val first = f.playlists.firstNotNullOfOrNull { id -> myPlaylists.firstOrNull { com.prism.music.data.PrismLibrary.samePlaylist(it.id, id) } }
                            Box(Modifier.testTag("folder:${f.id}")) {
                                ShortcutTile(
                                    f.name, if (!settings.library.subtitles) "" else trp(R.plurals.folder_n_playlists, f.playlists.size),
                                    PrismIcons.Folder, asList, art = first?.let { c.covers.art(it) }, onLongClick = { folderMenu = f },
                                ) { nav.go(Routes.folder(f.id)) }
                            }
                      }
                      val playlistRows: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit = {
                            // Folders first (1.7.6) or last (I168); pinned folders stay on top via topFolders.
                            if (!settings.library.foldersLast) items(foundFolders, key = { "f" + it.id }) { f -> folderTile(f) }
                            items(foundPlaylists, key = { "p" + it.id }) { p ->
                                LibraryItem(shown(p), asList, onLongClick = { menuFor = p }) { nav.open(p, onSong) }
                            }
                            items(foundFollowed, key = { "sf" + it.id }) { p ->
                                // With the sign-in a followed playlist can be brought in (a tap away), so it isn't dimmed.
                                val bring = c.spotify.canBringFollowed
                                val item = com.prism.music.data.model.PlaylistItem(
                                    "spotify-followed:${p.id}", p.name,
                                    tr(when { !bring -> R.string.spot_followed_subtitle; p.id in spotifyBringing -> R.string.spot_session_followed_bringing; else -> R.string.spot_session_followed_subtitle }, p.ownerName.ifBlank { tr(R.string.spotify) }), p.image,
                                )
                                Box(Modifier.alpha(if (bring) 1f else 0.6f)) { LibraryItem(item, asList) { followedOpen = p } }
                            }
                            if (settings.library.foldersLast) items(foundFolders, key = { "f" + it.id }) { f -> folderTile(f) }
                      }
                      val playlistsPart: androidx.compose.foundation.lazy.grid.LazyGridScope.() -> Unit = {
                        // Signed out: playlists made here are kept on the phone; signing in brings YouTube Music's too.
                        if (!settings.isLoggedIn && myPlaylists.isEmpty() && spotifyFollowed.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                EmptyState(PrismIcons.QueueMusic, tr(R.string.your_playlists), tr(R.string.make_one_with_new_playlist_or))
                                PrismTextButton(onClick = { nav.go(Routes.LOGIN) }) { Text(tr(R.string.or_sign_in_to_bring_your)) }
                            }
                        }
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            // The count and sort on a line of their own: beside the two buttons, on a 448 dp phone, the
                            // count was squeezed into a column a letter wide. I218 (#749): no padding at the end, so the chip row
                            // scrolls to the screen's edge like the tab chips above it; in a list, where the grid adds no margin,
                            // 8 dp more at the start, so the count and "Open a link" line up with the rows (16 dp) instead of
                            // sitting 8 dp from the edge.
                            Column(Modifier.padding(start = if (asList) 8.dp else 0.dp)) {
                            if (rearranging) Text(
                                tr(R.string.hold_and_drag_or_the_grip), style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp, top = 4.dp, bottom = 4.dp),
                            ) else if (myPlaylists.size > 1 || (folders.isNotEmpty() && myPlaylists.isNotEmpty())) SortBar(
                                trp(R.plurals.n_playlists, if (activePlaylistKind == PlaylistKind.ALL) myPlaylists.size else foundPlaylists.size + foundFollowed.size), PlaylistSort.entries, playlistSort, { it.label },
                                // The sort keeps its 8 dp from the edge; only the chip row scrolls to it.
                                modifier = Modifier.padding(end = 8.dp).testTag("playlistSortBar"),
                                extra = if (folders.isEmpty()) null else ({ close ->
                                    listOf(false to R.string.folders_first, true to R.string.folders_last).forEach { (last, labelId) ->
                                        val selected = settings.library.foldersLast == last
                                        androidx.compose.material3.DropdownMenuItem(
                                            text = { Text(tr(labelId), fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Medium else androidx.compose.ui.text.font.FontWeight.Normal) },
                                            onClick = { c.settings.setLibraryFoldersLast(last); close() },
                                            trailingIcon = if (selected) ({ Icon(PrismIcons.Check, null, tint = MaterialTheme.colorScheme.primary) }) else null,
                                        )
                                    }
                                }),
                            ) {
                                c.library.setPlaylistSort(it.name)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("playlistChipRow").keepsTouchRoom().fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(start = 8.dp, top = 4.dp, bottom = 4.dp)) {
                                val hideButtons = settings.library.hideButtons
                                // A playlist from a link (H7), without YouTube's share menu.
                                if (!rearranging && "LINK" !in hideButtons) com.prism.music.ui.components.PrismChip(false, { openingLink = true }, tr(R.string.open_a_link), icon = PrismIcons.Link)
                                // A folder with nothing in it yet: until now one could only be made while moving a playlist.
                                if (!rearranging && "FOLDER" !in hideButtons) com.prism.music.ui.components.PrismChip(false, { newFolder = true }, tr(R.string.new_folder), icon = PrismIcons.Folder)
                                // 1.8.3: a playlist made of rules, kept up to date by itself.
                                if (!rearranging && "SMART" !in hideButtons) com.prism.music.ui.components.PrismChip(false, { newSmart = true }, tr(R.string.smart_playlist), Modifier.testTag("newSmart"), icon = PrismIcons.SmartShuffle)
                                if (LibraryViews.mayRearrange(myPlaylists.size, onlyHidden, onlyFolders, onlyDownloadedLists, activePlaylistKind != PlaylistKind.ALL)) com.prism.music.ui.components.PrismChip(
                                    rearranging,
                                    {
                                        if (!rearranging) saveOrder(sortedPlaylists)
                                        rearranging = !rearranging
                                    },
                                    if (rearranging) tr(R.string.done) else tr(R.string.rearrange),
                                    icon = if (rearranging) PrismIcons.Check else PrismIcons.SwapVertical,
                                )
                                // I283 (#801): source filter chips, shown only when more than one kind exists.
                                if (!rearranging && availableKinds.size > 1) {
                                    val kindChips = listOf(
                                        PlaylistKind.ALL to tr(R.string.all),
                                        PlaylistKind.YOURS to tr(R.string.yours),
                                        PlaylistKind.SAVED to tr(R.string.saved_2),
                                        PlaylistKind.SPOTIFY to tr(R.string.from_spotify),
                                    ).filter { (k, _) -> k == PlaylistKind.ALL || k in availableKinds }
                                    for ((kind, label) in kindChips) {
                                        com.prism.music.ui.components.PrismChip(
                                            showingKindFilter && activePlaylistKind == kind,
                                            {
                                                playlistKind = kind
                                                c.library.setSort(PlaylistKind.KEY, kind.name)
                                                showingHidden = false
                                                showingFolders = false
                                                showingDownloaded = false
                                            },
                                            label,
                                            Modifier.testTag("playlistKind:${kind.name}"),
                                        )
                                    }
                                }
                                // L4: only the folders.
                                if (!rearranging && folders.isNotEmpty()) com.prism.music.ui.components.PrismChip(
                                    onlyFolders, { showingFolders = !onlyFolders; showingHidden = false; showingDownloaded = false }, tr(R.string.folders),
                                    Modifier.testTag("onlyFolders"), icon = PrismIcons.Folder,
                                )
                                // #537: only the playlists with downloads.
                                if (!rearranging && anyDownloads) com.prism.music.ui.components.PrismChip(
                                    onlyDownloadedLists, { showingDownloaded = !onlyDownloadedLists; showingHidden = false; showingFolders = false }, tr(R.string.downloaded),
                                    Modifier.testTag("downloadedPlaylists"), icon = PrismIcons.DownloadDone,
                                )
                                // L7: last, and only while something is hidden.
                                if (!rearranging && hiddenCount > 0) com.prism.music.ui.components.PrismChip(
                                    onlyHidden, { showingHidden = !onlyHidden; showingFolders = false; showingDownloaded = false }, tr(R.string.hidden_n, hiddenCount),
                                    Modifier.testTag("hiddenPlaylists"), icon = PrismIcons.Hidden,
                                )
                            }
                            }
                        }
                        if (rearranging) item(span = { GridItemSpan(maxLineSpan) }) {
                            RearrangePlaylists(sortedPlaylists, ::saveOrder)
                        } else playlistRows()
                      }
                      if (!rearranging) findField(playlistQuery, tr(R.string.search_playlists), myPlaylists.size + spotifyFollowed.size + folders.size) { playlistQuery = it }
                      // L4: pinned folders lead, above the tiles, however the playlists are sorted.
                      if (!searchingPlaylists && !rearranging && !onlyHidden && !onlyFolders && !onlyDownloadedLists && activePlaylistKind == PlaylistKind.ALL) items(topFolders, key = { "pf" + it.id }) { f -> folderTile(f) }
                      if (searchingPlaylists) {
                          // Only what matches: the tiles, the sort and the buttons are back when the search is cleared.
                          playlistRows()
                          if (foundFolders.isEmpty() && foundPlaylists.isEmpty() && foundFollowed.isEmpty()) nothingFound(tr(R.string.playlists), playlistQuery)
                      } else
                      // Playlists above the tiles, or below them as Prism ships (Edit tiles → "Playlists first").
                      if (settings.library.playlistsFirst && myPlaylists.isNotEmpty()) {
                          playlistsPart()
                          item(key = "tiles-gap", span = { GridItemSpan(maxLineSpan) }) { Spacer(Modifier.height(8.dp)) }
                          tilesPart()
                      } else {
                          tilesPart()
                          playlistsPart()
                      }
                    }
                    LibTab.SONGS -> {
                        // As the Liked songs page has them (#184: the tab had no search, Shuffle or Play): a search through
                        // your liked songs, and Shuffle / Play for what's shown.
                        val source = com.prism.music.playback.QueueSource(com.prism.music.playback.QueueKind.LIBRARY, if (songsFrom.isDefault) tr(R.string.liked_songs) else tr(R.string.songs))
                        // Where the songs come from (1.8.3, #382): liked songs, and playlists of the listener's choosing.
                        item(span = { GridItemSpan(maxLineSpan) }, key = "songsFrom") {
                            Row(Modifier.keepsTouchRoom().padding(horizontal = 12.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                com.prism.music.ui.components.PrismChip(
                                    !activeSongsFrom.isDefault, { choosingFrom = true }, songsFromLabel(activeSongsFrom),
                                    Modifier.testTag("songsFrom"), icon = PrismIcons.QueueMusic,
                                )
                                // #537: only the downloaded ones, in the same order.
                                if (anyDownloads) {
                                    Spacer(Modifier.width(8.dp))
                                    com.prism.music.ui.components.PrismChip(
                                        onlyDownloadedSongs, { songsDownloaded = !onlyDownloadedSongs }, tr(R.string.downloaded),
                                        Modifier.testTag("downloadedSongs"), icon = PrismIcons.DownloadDone,
                                    )
                                }
                                if (fromLoading) {
                                    Spacer(Modifier.width(10.dp))
                                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                }
                            }
                        }
                        if (songsBase.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                com.prism.music.ui.components.SearchField(songQuery, if (songsFrom.isDefault) tr(R.string.search_liked_songs) else tr(R.string.search_these_songs), { q -> songQuery = q }, Modifier.weight(1f))
                                // D54: the tab has no ⋯ menu, so it's a button here, only while the playing song is one of the songs shown.
                                locate.go?.let { go ->
                                    Spacer(Modifier.width(8.dp))
                                    com.prism.music.ui.components.RoundAction(PrismIcons.Song, tr(R.string.go_to_the_playing_song)) { go() }
                                }
                                Spacer(Modifier.width(8.dp))
                                com.prism.music.ui.components.RoundAction(PrismIcons.Shuffle, tr(R.string.shuffle)) { if (shownSongs.isNotEmpty()) c.player.playQueue(shownSongs, 0, source, shuffle = true) }
                                Spacer(Modifier.width(8.dp))
                                com.prism.music.ui.components.RoundAction(PrismIcons.Play, tr(R.string.widget_play)) { if (shownSongs.isNotEmpty()) c.player.playQueue(shownSongs, 0, source) }
                            }
                        }
                        if (songsBase.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            // With playlists' songs too, the first order is liked songs, then each playlist's own order.
                            SortBar(com.prism.music.data.model.songCount(shownSongs.size), SongSort.entries, songSort, {
                                if (it == SongSort.RECENT && !songsFrom.isDefault) tr(R.string.original_order) else it.label
                            }) { songSort = it; c.library.setSort("library:songs", it.name) }
                        }
                        items(shownSongs.size, key = { "s" + shownSongs[it].id }, span = { GridItemSpan(maxLineSpan) }) { i ->
                            val s = shownSongs[i]
                            SongRow(s, Modifier.locatePulse(locate, s.id), position = i) { c.player.playTapped(shownSongs, i, source) }
                        }
                        if (songsBase.isNotEmpty() && shownSongs.isEmpty() && songQuery.isNotBlank()) nothingFound(tr(R.string.songs), songQuery)
                    }
                    LibTab.ALBUMS -> {
                        findField(albumQuery, tr(R.string.search_albums), albums.size) { albumQuery = it }
                        if (albums.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            SortBar(trp(R.plurals.n_albums, if (albumQuery.isBlank() && !onlyDownloadedAlbums) albums.size else shownAlbums.size), AlbumSort.entries, albumSort, { it.label }) { albumSort = it; c.library.setSort("library:albums", it.name) }
                        }
                        // Albums or singles and EPs (Reddit, 1.7.9.1: YouTube's library fills with singles), when there are
                        // both; and (#537) only the albums with downloads, when anything is downloaded.
                        if (albums.isNotEmpty() && (albumKinds.size > 1 || anyDownloads)) item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(Modifier.keepsTouchRoom().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (albumKinds.size > 1) for ((kind, label) in listOf(AlbumKind.ALL to tr(R.string.all), AlbumKind.ALBUMS to tr(R.string.albums), AlbumKind.SINGLES to tr(R.string.singles_eps))) {
                                    com.prism.music.ui.components.PrismChip(albumKind == kind, { albumKind = kind; c.library.setSort("library:albums:kind", kind.name) }, label)
                                }
                                if (anyDownloads) com.prism.music.ui.components.PrismChip(
                                    onlyDownloadedAlbums, { albumsDownloaded = !onlyDownloadedAlbums }, tr(R.string.downloaded),
                                    Modifier.testTag("downloadedAlbums"), icon = PrismIcons.DownloadDone,
                                )
                            }
                        }
                        items(shownAlbums, key = { "a" + it.id }) { a -> LibraryItem(shown(a), asList, onLongClick = { itemMenu = a }) { nav.open(a, onSong) } }
                        if (albums.isNotEmpty() && shownAlbums.isEmpty() && albumQuery.isNotBlank()) nothingFound(tr(R.string.albums), albumQuery)
                    }
                    LibTab.ARTISTS -> {
                        findField(artistQuery, tr(R.string.search_artists), artists.size) { artistQuery = it }
                        if (artists.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                            SortBar(trp(R.plurals.n_artists, if (artistQuery.isBlank()) artists.size else shownArtists.size), ArtistSort.entries, artistSort, { it.label }) { artistSort = it; c.library.setSort("library:artists", it.name) }
                        }
                        items(shownArtists, key = { "r" + it.id }) { a -> LibraryItem(shown(a), asList, onLongClick = { itemMenu = a }) { nav.open(a, onSong) } }
                        if (artists.isNotEmpty() && shownArtists.isEmpty() && artistQuery.isNotBlank()) nothingFound(tr(R.string.artists), artistQuery)
                    }
                    LibTab.HISTORY -> {
                        if (settings.isLoggedIn) item(span = { GridItemSpan(maxLineSpan) }) {
                            Row(Modifier.keepsTouchRoom().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                com.prism.music.ui.components.PrismChip(!fromAccount, { fromAccount = false }, tr(R.string.on_this_phone), icon = PrismIcons.Phone)
                                com.prism.music.ui.components.PrismChip(fromAccount, { fromAccount = true }, tr(R.string.your_account), icon = PrismIcons.Person)
                            }
                        }
                        // #469: the same search for both; the account's is only what's been read of it (no more requests).
                        val historyCount = if (fromAccountShown) accountHistory?.getOrNull().orEmpty().sumOf { it.second.size } else phoneHistory?.first ?: 0
                        // u/JaguarOld648 (1.8.8.5): shuffle what History lists (the search's songs, when searching).
                        if (pickList.isNotEmpty() || historyQuery.isNotEmpty()) item(key = "find", span = { GridItemSpan(maxLineSpan) }) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = if (asList) 16.dp else 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (historyQuery.isNotEmpty() || historyCount >= LIBRARY_SEARCH_FROM) {
                                    com.prism.music.ui.components.SearchField(historyQuery, tr(R.string.search_history), { historyQuery = it }, Modifier.weight(1f))
                                    Spacer(Modifier.width(8.dp))
                                } else Spacer(Modifier.weight(1f))
                                com.prism.music.ui.components.RoundAction(PrismIcons.Shuffle, tr(R.string.shuffle), Modifier.testTag("historyShuffle")) {
                                    if (pickList.isNotEmpty()) c.player.playQueue(pickList, 0, com.prism.music.playback.QueueSource(com.prism.music.playback.QueueKind.LIBRARY, tr(R.string.history)), shuffle = true)
                                }
                            }
                        }
                        if (fromAccountShown) {
                            val result = accountHistory
                            val sections = result?.getOrNull()?.let { all ->
                                if (historyQuery.isBlank()) all
                                else all.map { (t, songs) -> t to songs.filter { s -> libraryMatches(historyQuery, s.title, s.artistText, s.album?.title.orEmpty()) } }.filter { it.second.isNotEmpty() }
                            }
                            when {
                                sections != null && sections.isEmpty() && historyQuery.isNotBlank() -> nothingFound(tr(R.string.history), historyQuery)
                                result == null -> item(span = { GridItemSpan(maxLineSpan) }) {
                                    Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) { com.prism.music.ui.components.PrismSpinner(Modifier.size(28.dp)) }
                                }
                                sections == null -> item(span = { GridItemSpan(maxLineSpan) }) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        EmptyState(PrismIcons.History, tr(R.string.couldn_t_load_your_history), result.exceptionOrNull()?.friendlyMessage() ?: tr(R.string.try_again_in_a_moment))
                                        PrismTextButton(onClick = { accountReload++ }) { Text(tr(R.string.try_again)) }
                                    }
                                }
                                sections.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }) {
                                    EmptyState(PrismIcons.History, tr(R.string.no_history_on_your_account), tr(R.string.songs_you_play_on_youtube_music))
                                }
                                else -> sections.forEachIndexed { si, (title, songs) ->
                                    if (title.isNotBlank()) item(key = "ah$si", span = { GridItemSpan(maxLineSpan) }) { HistoryHeading(title) }
                                    items(songs.size, key = { "a$si-$it" }, span = { GridItemSpan(maxLineSpan) }) { i ->
                                        SongRow(songs[i], position = i) { c.player.playTappedSingle(songs[i]) }
                                    }
                                }
                            }
                        } else {
                            val (count, days) = phoneHistory ?: (0 to emptyList())
                            if (phoneHistory != null && days.isEmpty() && historyQuery.isNotBlank()) nothingFound(tr(R.string.history), historyQuery)
                            else if (phoneHistory != null && days.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                                EmptyState(PrismIcons.History, tr(R.string.nothing_played_yet), tr(R.string.songs_you_play_in_prism_show))
                            }
                            val time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                            days.forEachIndexed { di, (title, entries) ->
                                item(key = "ph$di", span = { GridItemSpan(maxLineSpan) }) { HistoryHeading(title) }
                                // Plays brought in from elsewhere (an import, by the second) can share a time.
                                val keys = com.prism.music.ui.components.rowKeys(entries) { "p$di-${it.at}" }
                                items(entries.size, key = { keys[it] }, span = { GridItemSpan(maxLineSpan) }) { i ->
                                    val e = entries[i]
                                    val at = time.format(java.util.Date(e.at))
                                    // #469: the row's own plays out (a run of the same song is one row), not the song's others.
                                    SongRow(
                                        e.song, trailingInfo = if (e.times > 1) "$at · ${e.times}×" else at,
                                        extraActions = listOf(com.prism.music.ui.components.SheetItem(PrismIcons.Delete, tr(R.string.remove_from_history)) { removePlays(e.ids) }),
                                        position = i,
                                    ) { c.player.playTappedSingle(e.song) }
                                }
                            }
                            if (count >= historyLimit) item(span = { GridItemSpan(maxLineSpan) }) {
                                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                                    PrismTextButton(onClick = { historyLimit += 300 }) { Text(tr(R.string.show_more)) }
                                }
                            }
                        }
                    }
                    LibTab.DOWNLOADS -> item(span = { GridItemSpan(maxLineSpan) }) { DownloadsSummary() }
                    // 1.8.3: the listener's tags, each opening its songs (to play, shuffle, rename or delete).
                    LibTab.TAGS -> {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Text(
                                trp(R.plurals.n_tags, tagList.size), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(start = if (asList) 16.dp else 8.dp, top = 4.dp, bottom = 4.dp),
                            )
                        }
                        items(tagList, key = { "t" + it.tag }) { t ->
                            ShortcutTile(
                                t.tag, if (settings.library.subtitles) com.prism.music.data.model.songCount(t.songs) else "", PrismIcons.Tag, asList, art = t.thumbnail,
                            ) { nav.go(Routes.tag(t.tag)) }
                        }
                    }
                }
            }
            }
            // #376: a thumb a finger can hold on Library's long lists. Only its own grip takes touches, and only while it's
            // showing, so it needs no switch: the rows along the edge and the swipes between tabs are all still there.
            if (tab != LibTab.HISTORY && tab != LibTab.DOWNLOADS && !rearranging) com.prism.music.ui.components.FastScroller(
                gridState, Modifier.align(Alignment.CenterEnd).padding(bottom = bottomPadding),
                description = tr(R.string.scroll_through_the_list), thumbOnly = true,
            ) { _ -> gridState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { rowMarks.value[it.key as? String] } }
            // D54. Above the songs: where they're from, then (with any songs) the search and the sort.
            if (tab == LibTab.SONGS) LocatePlayingRow(locate, gridState, inList = playingAt >= 0, songId = playingRowId, bottomPadding = bottomPadding) {
                playingAt + 1 + (if (songsBase.isNotEmpty()) 2 else 0)
            }
            if (tab == LibTab.HISTORY) HistoryUndoBar(
                historyUndo, Modifier.align(Alignment.BottomCenter).padding(horizontal = 16.dp).padding(bottom = bottomPadding + 8.dp),
                onGone = { historyUndo = null },
            ) { removed ->
                historyUndo = null
                scope.launch { runCatching { com.prism.music.data.HistoryRemoval.restore(c.db, removed) }; forgetYearSoFar() }
            }
            }
        }
    }

    if (creating) {
        val context = androidx.compose.ui.platform.LocalContext.current
        com.prism.music.ui.components.NewPlaylistDialog(onDismiss = { creating = false }, local = !settings.isLoggedIn) { name, privacy ->
            creating = false
            if (!settings.isLoggedIn) { nav.go(Routes.playlist(c.prismLibrary.create(name))); return@NewPlaylistDialog }
            scope.launch {
                val id = runCatching { c.ytm.createPlaylist(name, emptyList(), privacy = privacy) }.getOrNull()
                if (id == null) android.widget.Toast.makeText(context, tr(R.string.couldn_t_make_the_playlist), android.widget.Toast.LENGTH_SHORT).show()
                else {
                    c.library.created(id, name)
                    nav.go(Routes.playlist(id))
                }
            }
        }
    }

    fun pinItem(p: com.prism.music.data.model.BrowseItem): com.prism.music.ui.components.SheetItem {
        val on = pinned.any { it.removePrefix("VL") == p.id.removePrefix("VL") }
        return com.prism.music.ui.components.SheetItem(if (on) PrismIcons.PinFilled else PrismIcons.Pin, if (on) tr(R.string.unpin) else tr(R.string.pin_to_the_top)) {
            c.library.setPinned(pinned.firstOrNull { it.removePrefix("VL") == p.id.removePrefix("VL") } ?: p.id, !on)
        }
    }
    menuFor?.let { p ->
        // A playlist kept on the phone without an account is only a bookmark: it comes out of the library, not deleted.
        val deletable = com.prism.music.data.PrismLibrary.isPrismList(p.id) || settings.isLoggedIn
        com.prism.music.ui.components.PlayActionsSheet(
            com.prism.music.ui.components.Playable.Of(p),
            extra = listOfNotNull(
                pinItem(p),
                com.prism.music.ui.components.SheetItem(PrismIcons.Folder, tr(R.string.move_to_a_folder)) { foldering = p },
                if (!LibraryViews.mayRearrange(myPlaylists.size, onlyHidden, onlyFolders, onlyDownloadedLists, activePlaylistKind != PlaylistKind.ALL)) null else com.prism.music.ui.components.SheetItem(PrismIcons.SwapVertical, tr(R.string.rearrange_playlists)) { saveOrder(sortedPlaylists); rearranging = true },
                // L7: out of this list without deleting it; the Hidden chip brings it back.
                if (p.id.removePrefix("VL") in hidden) com.prism.music.ui.components.SheetItem(PrismIcons.Hidden, tr(R.string.show_in_library)) { c.library.setHidden(p.id, false) }
                else com.prism.music.ui.components.SheetItem(PrismIcons.Hidden, tr(R.string.hide_from_library)) { c.library.setHidden(p.id, true) },
                if (deletable) com.prism.music.ui.components.SheetItem(PrismIcons.Delete, tr(R.string.delete_playlist_2), danger = true) { deleting = p } else null,
            ),
        ) { menuFor = null }
    }
    // L4 (#415) + I170 (#713): a folder's long press: open, play, shuffle, queue, or pin it to the top of Library.
    folderMenu?.let { f ->
        val context = androidx.compose.ui.platform.LocalContext.current
        val key = LibraryRepository.folderPin(f.id)
        val on = key in pinned
        val inside = f.playlists.mapNotNull { pid -> myPlaylists.firstOrNull { com.prism.music.data.PrismLibrary.samePlaylist(it.id, pid) } }
        fun runFolder(action: (List<com.prism.music.data.model.Song>, com.prism.music.playback.QueueSource) -> Unit) {
            folderJob?.cancel()
            folderJob = scope.launch {
                val songs = loadFolderSongs(inside) { pid -> c.prismLibrary.list(pid)?.songs ?: c.playlistSongs.songs(pid) }
                if (songs.isEmpty()) android.widget.Toast.makeText(context, tr(R.string.nothing_to_play_in, f.name), android.widget.Toast.LENGTH_SHORT).show()
                else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) { action(songs, com.prism.music.playback.QueueSource(com.prism.music.playback.QueueKind.PLAYLIST, f.name)) }
            }
        }
        com.prism.music.ui.components.PrismSheet(onDismiss = { folderMenu = null }) { close ->
            Text(
                f.name, style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            )
            com.prism.music.ui.components.SheetAction(PrismIcons.Folder, tr(R.string.open)) { close { nav.go(Routes.folder(f.id)) } }
            if (inside.isNotEmpty()) {
                com.prism.music.ui.components.SheetAction(PrismIcons.Play, tr(R.string.widget_play)) { close { runFolder { songs, source -> c.player.playQueue(songs, 0, source) } } }
                com.prism.music.ui.components.SheetAction(PrismIcons.Shuffle, tr(R.string.shuffle)) { close { runFolder { songs, source -> c.player.playQueue(songs, 0, source, shuffle = true) } } }
                com.prism.music.ui.components.SheetAction(PrismIcons.QueueMusic, tr(R.string.add_folder_to_queue)) { close { runFolder { songs, source -> c.player.addToQueue(songs, source) } } }
            }
            com.prism.music.ui.components.SheetAction(if (on) PrismIcons.PinFilled else PrismIcons.Pin, if (on) tr(R.string.unpin) else tr(R.string.pin_to_the_top)) {
                close { c.library.setPinned(key, !on) }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
    itemMenu?.let { a ->
        com.prism.music.ui.components.PlayActionsSheet(com.prism.music.ui.components.Playable.Of(a), extra = listOf(pinItem(a))) { itemMenu = null }
    }

    deleting?.let { p ->
        val context = androidx.compose.ui.platform.LocalContext.current
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(tr(R.string.delete_playlist)) },
            text = {
                Text(
                    if (com.prism.music.data.PrismLibrary.isPrismList(p.id)) tr(R.string.will_be_deleted_from_this_phone, p.title)
                    else tr(R.string.will_be_deleted_from_your_youtube_2, p.title),
                )
            },
            confirmButton = {
                PrismTextButton(onClick = {
                    deleting = null
                    if (com.prism.music.data.PrismLibrary.isPrismList(p.id)) { c.prismLibrary.delete(p.id); return@PrismTextButton }
                    scope.launch {
                        c.library.deletePlaylist(p).onFailure {
                            android.widget.Toast.makeText(context, tr(R.string.couldn_t_delete, p.title, it.friendlyMessage()), android.widget.Toast.LENGTH_LONG).show()
                        }
                    }
                }) { Text(tr(R.string.delete), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { PrismTextButton(onClick = { deleting = null }) { Text(tr(R.string.cancel)) } },
        )
    }
}
/**
 * The playlists as a list to put in order: hold and drag a row, or drag its grip (which also carries TalkBack's moves and
 * the D-pad / keyboard's; 1.8.4: the up / down arrows went).
 */
@Composable
private fun RearrangePlaylists(playlists: List<com.prism.music.data.model.BrowseItem>, onReorder: (List<com.prism.music.data.model.BrowseItem>) -> Unit) {
    val c = LocalContainer.current
    val ui = com.prism.music.ui.theme.LocalUi.current
    com.prism.music.ui.components.ReorderList(
        playlists, { it.id }, onReorder,
        Modifier.padding(horizontal = 8.dp).pane(ui.card).padding(vertical = 6.dp),
    ) { p, _, _, drag ->
        Row(
            drag.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            com.prism.music.ui.components.Artwork(
                c.covers.art(p), Modifier.size(44.dp), ui.albumArt, size = 226,
                placeholderIcon = PrismIcons.QueueMusic,
            )
            Spacer(Modifier.width(12.dp))
            Text(
                p.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            // The grip moves the playlist at once; the rest of the row after a hold.
            com.prism.music.ui.components.DragGrip(Modifier.dragHandle().padding(end = 8.dp), tr(R.string.drag, p.title))
        }
    }
}

/** An album, artist or playlist as a card (grid view) or a row (list view). */
@Composable
private fun LibraryItem(item: com.prism.music.data.model.BrowseItem, asList: Boolean, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    if (asList) ResultRow(item, onLongClick, onClick = onClick) else ItemCard(item, width = 400.dp, onLongClick = onLongClick, onClick = onClick)
}

/** Which of the spectrum's hues a Library page's tile takes, so they run red to violet down the list. */
private fun shortcutHue(icon: ImageVector): Int = when (icon) {
    PrismIcons.DownloadDone, PrismIcons.Download -> 0
    PrismIcons.Phone -> 1
    PrismIcons.History -> 2
    PrismIcons.Groups -> 3
    PrismIcons.Blend -> 4
    PrismIcons.Recognize -> 5
    PrismIcons.Upload -> 1
    else -> 6
}

@Composable
private fun ShortcutTile(title: String, subtitle: String, icon: ImageVector, asList: Boolean, art: String? = null, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val ui = com.prism.music.ui.theme.LocalUi.current
    @Composable
    fun Cover(modifier: Modifier, shape: androidx.compose.ui.graphics.Shape, iconSize: Dp) {
        // A picture the listener chose (Liked songs can have one too).
        if (art != null) com.prism.music.ui.components.Artwork(art, modifier, shape, size = 544)
        // Liked songs wears the whole prism; the other pages take one of its hues each, in the spectrum's order.
        else Box(
            modifier.clip(shape).background(
                if (icon == PrismIcons.HeartFilled) com.prism.music.ui.theme.PrismTokens.spectrumRing()
                else androidx.compose.ui.graphics.SolidColor(com.prism.music.ui.theme.PrismTokens.hue(shortcutHue(icon))),
            ),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, Modifier.size(iconSize), tint = androidx.compose.ui.graphics.Color.White) }
    }
    if (asList) {
        Row(
            Modifier.fillMaxWidth().combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(horizontal = 16.dp, vertical = ui.gap(7.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Cover(Modifier.size(56.dp), ui.smallArt, 26.dp)
            Spacer(Modifier.width(14.dp))
            Column {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
            }
        }
        return
    }
    Column(Modifier.padding(4.dp).clip(ui.tile).combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(4.dp)) {
        Cover(Modifier.fillMaxWidth().aspectRatio(1f), ui.art, 56.dp)
        Spacer(Modifier.height(8.dp))
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
    }
}

/**
 * Edit Library's tiles (Reddit 1.7): tick the ones to show and move them up or down. Changes show at once in Library
 * behind the sheet. Opened from the edit button at the top of Library and from Settings → Library & Replay.
 */
@Composable
fun LibraryTilesSheet(onDismiss: () -> Unit) {
    val s = com.prism.music.ui.theme.LocalAppSettings.current
    val prefs = LocalContainer.current.settings
    val tiles = s.library.tiles
    val offered = LibraryTile.offered(LocalContainer.current.uploads.has.collectAsState().value)
    com.prism.music.ui.components.PrismSheet(onDismiss) { _ ->
        Column(Modifier.fillMaxWidth().verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 24.dp)) {
            Text(tr(R.string.library_tiles), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 20.dp))
            Text(
                tr(R.string.tick_the_tiles_to_show_at),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp),
            )
            @Composable
            // The grip moves a shown tile (drag, TalkBack's moves, D-pad / keyboard; 1.8.4: the up / down arrows went).
            fun TileRow(t: LibraryTile, modifier: Modifier, grip: Modifier?) {
                val on = t in tiles
                Row(modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    PrismCheck(on, label = t.label) { v -> prefs.setLibraryTiles(if (v) tiles + t else tiles - t) }
                    Text(
                        t.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge,
                        color = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (grip != null) com.prism.music.ui.components.DragGrip(grip.padding(horizontal = 4.dp), tr(R.string.drag, t.label))
                }
            }
            com.prism.music.ui.components.ReorderList(tiles, { it }, { prefs.setLibraryTiles(it) }) { t, _, _, mod -> TileRow(t, mod, Modifier.dragHandle()) }
            offered.filter { it !in tiles }.forEach { t -> TileRow(t, Modifier, null) }
            PrismTextButton({ prefs.setLibraryTiles(offered) }, Modifier.padding(start = 12.dp, top = 8.dp)) { Text(tr(R.string.show_all_in_prism_s_order)) }
            Text(
                tr(R.string.where_your_playlists_go), style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp),
            )
            ChoiceCards(
                listOf(false, true), s.library.playlistsFirst,
                title = { if (it) tr(R.string.playlists_first) else tr(R.string.tiles_first) },
                detail = { if (it) tr(R.string.your_playlists_at_the_top_the) else tr(R.string.the_tiles_at_the_top_your) },
                onSelect = { prefs.setLibraryPlaylistsFirst(it) },
            ) { first -> LibraryOrderSample(first) }
        }
    }
}

/** A small Library page: a row of tiles and a few playlist rows, playlists on top when [playlistsFirst]. */
@Composable
private fun LibraryOrderSample(playlistsFirst: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp)
    val tiles: @Composable () -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(PrismIcons.HeartFilled, PrismIcons.DownloadDone, PrismIcons.Phone).forEach { icon ->
                Box(
                    Modifier.weight(1f).height(22.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(6.dp)).background(scheme.onSurface.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center,
                ) { Icon(icon, null, Modifier.size(12.dp), tint = scheme.onSurfaceVariant) }
            }
        }
    }
    val playlists: @Composable () -> Unit = {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            listOf(Color(0xFFE0735A), Color(0xFF5A8BFF)).forEach { col ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(16.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(4.dp)).background(col))
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.weight(1f).height(6.dp).clip(androidx.compose.foundation.shape.CircleShape).background(scheme.onSurface.copy(alpha = 0.22f)))
                }
            }
        }
    }
    Column(
        Modifier.fillMaxWidth().height(96.dp).clip(shape).background(scheme.background).then(Modifier.border(1.dp, scheme.onSurface.copy(alpha = 0.1f), shape)).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (playlistsFirst) { playlists(); tiles() } else { tiles(); playlists() }
    }
}

@Composable
private fun DownloadsSummary() {
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val dls by c.downloadState.collectAsState()
    val done = dls.values.filter { it.state == androidx.media3.exoplayer.offline.Download.STATE_COMPLETED }
    val active = dls.values.filter { it.state != androidx.media3.exoplayer.offline.Download.STATE_COMPLETED }
    val waiting by c.downloads.waitingForNetwork.collectAsState()
    // Only what's actually moving: ones waiting for Wi-Fi, paused or failed are counted under the card, with what to do.
    val running = active.count {
        when (it.state) {
            androidx.media3.exoplayer.offline.Download.STATE_DOWNLOADING, androidx.media3.exoplayer.offline.Download.STATE_RESTARTING -> true
            androidx.media3.exoplayer.offline.Download.STATE_QUEUED -> !waiting
            else -> false
        }
    }
    val ink = featureInk()
    Column(Modifier.padding(8.dp)) {
        Box(
            Modifier.fillMaxWidth().featurePane(com.prism.music.ui.theme.LocalUi.current.card)
                .clickable { nav.go(Routes.DOWNLOADS) }.padding(20.dp),
        ) {
            Column {
                Text(tr(R.string.offline, com.prism.music.data.model.songCount(done.size)), style = MaterialTheme.typography.titleLarge, color = ink)
                Text(
                    tr(R.string.t_1f_mb_used).format(done.sumOf { it.bytes } / 1_048_576.0) + if (running > 0) tr(R.string.in_progress, running) else "",
                    style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = 0.8f),
                )
                Text(tr(R.string.open_downloads), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp))
            }
        }
        if (active.isNotEmpty()) com.prism.music.ui.screens.DownloadQueueStatus(active)
        active.forEach { d ->
            d.song?.let { s ->
                Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(s.title, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                    Text(com.prism.music.ui.screens.downloadStateText(d, waiting), style = MaterialTheme.typography.labelMedium, color = Color.Gray)
                }
            }
        }
    }
}


/** A playlist id in a pasted YouTube or YouTube Music link ("…?list=PL…"), or null. */
internal fun playlistIdIn(text: String): String? =
    Regex("""https?://\S*(?:youtube\.com|youtu\.be)\S*[?&]list=([A-Za-z0-9_-]+)""", RegexOption.IGNORE_CASE).find(text)?.groupValues?.get(1)

/** Library → Playlists → Open a link (H7): paste a playlist's link, and it opens (to play, keep or copy). */
@Composable
private fun OpenPlaylistLinkDialog(onDismiss: () -> Unit, onOpen: (String) -> Unit) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    var text by remember { mutableStateOf(clipboard.getText()?.text?.takeIf { playlistIdIn(it) != null } ?: "") }
    val id = playlistIdIn(text)
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(tr(R.string.open_a_playlist_link)) },
        text = {
            com.prism.music.ui.components.PrismTextField(
                text, { text = it }, Modifier.fillMaxWidth(), singleLine = true,
                placeholder = { Text(tr(R.string.youtube_com_playlist_list)) },
                supportingText = if (text.isNotBlank() && id == null) ({ Text(tr(R.string.that_isn_t_a_playlist_s)) }) else null,
                isError = text.isNotBlank() && id == null,
            )
        },
        confirmButton = { PrismTextButton(onClick = { id?.let(onOpen) }, enabled = id != null) { Text(tr(R.string.open)) } },
        dismissButton = { PrismTextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) } },
    )
}

/** Songs' "From" chip and picker summary: "Liked songs", "Liked songs + 2 playlists", "3 playlists", or "None chosen". */
internal fun songsFromLabel(from: com.prism.music.data.SongsFrom): String = listOfNotNull(
    tr(R.string.liked_songs).takeIf { from.liked },
    from.playlists.size.takeIf { it > 0 }?.let { trp(R.plurals.n_playlists, it) },
).joinToString(" + ").ifEmpty { tr(R.string.none_chosen) }

/** Library → Songs → From (1.8.3, #382; 1.8.9.5, #736): search, A to Z, scroll bar, Select all / none. Only a view. */
@Composable
internal fun SongsFromSheet(
    current: com.prism.music.data.SongsFrom,
    playlists: List<com.prism.music.data.model.BrowseItem>,
    onDismiss: () -> Unit,
    onDone: (com.prism.music.data.SongsFrom) -> Unit,
) {
    val validIds = remember(playlists) { playlists.mapTo(HashSet()) { it.id } }
    val byNorm = remember(playlists) { playlists.associateBy { it.id.removePrefix("VL") } }
    val clean = remember(current, validIds) { current.onlyIn(validIds) }
    var liked by remember(clean) { mutableStateOf(clean.liked) }
    val initialPicked = remember(clean, validIds, byNorm) {
        clean.playlists.mapNotNull { id -> if (id in validIds) id else byNorm[id.removePrefix("VL")]?.id }.distinct()
    }
    val picked = remember(initialPicked) { androidx.compose.runtime.mutableStateListOf<String>().apply { addAll(initialPicked) } }
    var query by rememberSaveable { mutableStateOf("") }
    var sortAZ by rememberSaveable { mutableStateOf(false) }
    val likedLabel = tr(R.string.liked_songs)
    val showLiked = query.isBlank() || libraryMatches(query, likedLabel)
    val shownPlaylists = remember(playlists, query, sortAZ) {
        val filtered = if (query.isBlank()) playlists else playlists.filter { libraryMatches(query, it.title, it.subtitle) }
        if (sortAZ) sortByNameAZ(filtered, { it.title }) else filtered
    }
    val anyShownTicked = (showLiked && liked) || shownPlaylists.any { it.id in picked }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val marks = remember(shownPlaylists, sortAZ) { scrollMarks(shownPlaylists, { it.id }) { p -> nameSortKey(p.title).takeIf { sortAZ } } }
    @Composable
    fun Tick(label: String, sub: String?, on: Boolean, tag: String, toggle: () -> Unit) = Row(
        // One checkbox node named by its row text; the box inside is drawn only (C47, 1.8.9.5: it read as nothing).
        Modifier.fillMaxWidth().toggleable(on, role = androidx.compose.ui.semantics.Role.Checkbox, onValueChange = { toggle() }).padding(horizontal = 12.dp, vertical = 6.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Checkbox(on, { toggle() }, Modifier.clearAndSetSemantics { })
        Column(Modifier.weight(1f).padding(start = 6.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            if (!sub.isNullOrBlank()) Text(sub, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        }
    }
    com.prism.music.ui.components.PrismSheet(onDismiss = onDismiss) {
        Column(Modifier.padding(bottom = 16.dp).testTag("songsFromSheet")) {
            Text(tr(R.string.songs_from), style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, modifier = Modifier.padding(horizontal = 20.dp))
            Text(tr(R.string.your_likes_stay_as_they_are), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp, bottom = 8.dp))
            if (playlists.isNotEmpty()) {
                com.prism.music.ui.components.SearchField(
                    query, tr(R.string.search_playlists), { query = it },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("fromSearch"),
                    fieldName = tr(R.string.search_playlists),
                )
                Row(
                    Modifier.fillMaxWidth().keepsTouchRoom().horizontalScroll(androidx.compose.foundation.rememberScrollState()).padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    com.prism.music.ui.components.PrismChip(
                        sortAZ, { sortAZ = !sortAZ }, tr(R.string.a_to_z),
                        Modifier.testTag("fromSortAZ"), icon = PrismIcons.Sort,
                    )
                    com.prism.music.ui.components.PrismChip(
                        false,
                        {
                            if (showLiked) liked = true
                            shownPlaylists.forEach { if (it.id !in picked) picked.add(it.id) }
                        },
                        tr(R.string.select_all),
                        Modifier.testTag("fromSelectAll"),
                    )
                    if (anyShownTicked) com.prism.music.ui.components.PrismChip(
                        false,
                        {
                            if (showLiked) liked = false
                            val shownIds = shownPlaylists.mapTo(HashSet()) { it.id }
                            picked.removeAll { it in shownIds }
                            onDone(com.prism.music.data.SongsFrom(liked, picked.toList()))
                        },
                        tr(R.string.select_none),
                        Modifier.testTag("fromSelectNone"),
                    )
                }
            }
            Box(Modifier.weight(1f, fill = false)) {
                androidx.compose.foundation.lazy.LazyColumn(state = listState) {
                    if (showLiked) item(key = "liked") { Tick(likedLabel, null, liked, "from:liked") { liked = !liked } }
                    items(shownPlaylists.size, key = { shownPlaylists[it].id }) { i ->
                        val p = shownPlaylists[i]
                        Tick(p.title, p.subtitle, p.id in picked, "from:${p.id}") { if (p.id in picked) picked.remove(p.id) else picked.add(p.id) }
                    }
                    if (!showLiked && shownPlaylists.isEmpty() && query.isNotBlank()) item(key = "none") {
                        EmptyState(PrismIcons.Search, tr(R.string.no_matches), tr(R.string.nothing_in_matches, tr(R.string.playlists), query.trim()) + ".")
                    }
                }
                com.prism.music.ui.components.FastScroller(
                    listState, Modifier.align(Alignment.CenterEnd), minItems = 15,
                    description = tr(R.string.scroll_through_the_list), thumbOnly = true,
                ) { _ -> listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { marks[it.key as? String] } }
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    songsFromLabel(com.prism.music.data.SongsFrom(liked, picked.toList())),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 8.dp).testTag("fromSummary"),
                )
                PrismTextButton(onClick = onDismiss) { Text(tr(R.string.cancel)) }
                // Nothing ticked would be an empty tab: it needs one or the other.
                PrismTextButton(onClick = { onDone(com.prism.music.data.SongsFrom(liked, picked.toList())); onDismiss() }, enabled = liked || picked.isNotEmpty(), modifier = Modifier.testTag("fromDone")) {
                    Text(tr(R.string.done))
                }
            }
        }
    }
}

/** Calls [end] when [count] drops to none ([LibraryViews.emptied]). */
@Composable
private fun EndWhenEmptied(count: Int, end: () -> Unit) {
    val before = remember { intArrayOf(count) }
    LaunchedEffect(count) {
        if (LibraryViews.emptied(before[0], count)) end()
        before[0] = count
    }
}
