package desktop.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.DragData
import androidx.compose.ui.draganddrop.dragData
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.ui.theme.PrismIcons
import desktop.data.DesktopUploads
import desktop.ui.components.CoverArt
import desktop.ui.components.FilterPill
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenErrorState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.launch
import java.io.File

/** Tags for tests. */
object UploadsTags {
    const val SCREEN = "screen_uploads"
    const val UPLOAD = "uploads_upload"
    const val REFRESH = "uploads_refresh"
    const val MESSAGE = "uploads_message"
    const val PLAY = "uploads_play"
    const val DELETE_YES = "uploads_delete_yes"
    fun tab(t: UploadsTab) = "uploads_tab_${t.name.lowercase()}"
    fun song(id: String) = "uploads_song_$id"
    fun delete(id: String) = "uploads_delete_$id"
    fun item(id: String) = "uploads_item_$id"
}

enum class UploadsTab(private val labelId: Int) {
    SONGS(R.string.songs), ALBUMS(R.string.albums), ARTISTS(R.string.artists);
    val label: String get() = tr(labelId)
}

/**
 * Library → Uploads (B9, the phone's UploadsScreen): the music the listener uploaded to YouTube Music, in three tabs, each
 * song playable as any other. "Upload a song" picks a file (or one is dropped on the page) and sends it to the account;
 * a song is deleted from the account only after the listener says yes. Signed out, a prompt.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun UploadsScreen(
    uploads: DesktopUploads,
    isLoggedIn: Boolean,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    /** Asks for a music file (a file dialog); null when none was picked. */
    pickFile: () -> File?,
    onSignIn: () -> Unit = {},
    songActions: SongActions = SongActions.None,
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val tap = onPlayTapped ?: onPlaySongs
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val scope = rememberCoroutineScope()
    val lists by uploads.lists.collectAsState()
    val state by uploads.state.collectAsState()
    val uploading by uploads.uploading.collectAsState()
    var tab by remember { mutableStateOf(UploadsTab.SONGS) }
    var message by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<Song?>(null) }

    LaunchedEffect(isLoggedIn, state) {
        if (!isLoggedIn) {
            deleting = null
            message = null
        } else if (state is DesktopUploads.State.Idle) {
            // In the screen's scope, not this effect's: the load's own Loading / Ready restarts the effect, which would
            // cancel it after the songs' first page, before the albums, artists and later pages came.
            scope.launch { uploads.load() }
        }
    }

    fun send(file: File) {
        if (uploads.uploading.value != null) return
        message = null
        scope.launch {
            message = uploads.upload(file).fold(
                onSuccess = { tr(R.string.uploaded_s_it_shows_up_here, it) },
                onFailure = { tr(R.string.couldn_t_upload_it_s, it.message ?: it.javaClass.simpleName) },
            )
        }
    }

    if (isLoggedIn) deleting?.let { song ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(tr(R.string.delete_s_from_youtube_music, song.title)) },
            text = { Text(tr(R.string.it_goes_from_your_uploads_for_good)) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        message = uploads.delete(song).fold(
                            onSuccess = { tr(R.string.deleted_from_your_uploads) },
                            onFailure = { tr(R.string.couldn_t_delete_it_s, it.message ?: it.javaClass.simpleName) },
                        )
                    }
                }, modifier = Modifier.testTag(UploadsTags.DELETE_YES)) { Text(tr(R.string.delete)) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(tr(R.string.cancel)) } },
        )
    }

    val currentSend by androidx.compose.runtime.rememberUpdatedState(::send)
    val dropTarget = remember(uploads) {
        object : DragAndDropTarget {
            override fun onDrop(event: DragAndDropEvent): Boolean {
                val files = (event.dragData() as? DragData.FilesList)?.readFiles().orEmpty()
                val file = files.firstNotNullOfOrNull { runCatching { File(java.net.URI(it)) }.getOrNull() } ?: return false
                currentSend(file)
                return true
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = spacing.xl, vertical = spacing.md)
            .dragAndDropTarget(shouldStartDragAndDrop = { isLoggedIn && it.dragData() is DragData.FilesList }, target = dropTarget)
            .testTag(UploadsTags.SCREEN),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Text(tr(R.string.uploads), style = MaterialTheme.typography.displaySmall, color = colors.material.onSurface)
            if (isLoggedIn) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryActionButton(
                    label = tr(R.string.refresh_uploads), icon = PrismIcons.Refresh,
                    onClick = { message = null; scope.launch { uploads.load(force = true) } }, tag = UploadsTags.REFRESH,
                )
                PrimaryActionButton(
                    label = tr(R.string.upload_a_song), icon = PrismIcons.named("Upload"), enabled = uploading == null,
                    onClick = { pickFile()?.let(::send) }, tag = UploadsTags.UPLOAD,
                )
            }
        }
        if (!isLoggedIn) {
            ScreenEmptyState(
                title = tr(R.string.uploads), subtitle = tr(R.string.uploads_sign_in_body), tag = "uploads_signed_out",
                actionLabel = tr(R.string.sign_in), onAction = onSignIn, actionTag = "uploads_sign_in", modifier = Modifier.weight(1f),
            )
            return@Column
        }
        Text(tr(R.string.d_uploads_drop), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant)
        uploading?.let { name ->
            Spacer(Modifier.height(8.dp))
            Text(tr(R.string.uploading_s, name), style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurface)
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }
        message?.let { m ->
            Spacer(Modifier.height(8.dp))
            Text(m, Modifier.testTag(UploadsTags.MESSAGE), style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurface)
        }
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            UploadsTab.entries.forEach { t -> FilterPill(label = t.label, active = tab == t, onClick = { tab = t }, tag = UploadsTags.tab(t)) }
        }
        Spacer(Modifier.height(spacing.md))

        val empty = lists.songs.isEmpty() && lists.albums.isEmpty() && lists.artists.isEmpty()
        when (val s = state) {
            DesktopUploads.State.Idle, DesktopUploads.State.Loading -> if (empty) {
                ScreenLoadingState(label = tr(R.string.uploads), tag = "uploads_loading", modifier = Modifier.weight(1f))
                return@Column
            }
            is DesktopUploads.State.Failed -> if (empty) {
                ScreenErrorState(
                    title = tr(R.string.uploads_couldn_t_load), message = s.message, onRetry = { scope.launch { uploads.load(force = true) } },
                    tag = "uploads_error", retryTag = "uploads_retry", modifier = Modifier.weight(1f),
                )
                return@Column
            }
            is DesktopUploads.State.Ready -> if (empty && !s.more) {
                ScreenEmptyState(title = tr(R.string.uploads_none_title), subtitle = tr(R.string.uploads_none_body), tag = "uploads_empty", modifier = Modifier.weight(1f))
                return@Column
            }
        }

        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (tab) {
                UploadsTab.SONGS -> {
                    val playable = remember(lists.songs) { lists.songs.filter { !it.unavailable } }
                    if (playable.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 6.dp)) {
                        PrimaryActionButton(
                            label = tr(R.string.widget_play), icon = PrismIcons.Play, onClick = { onPlaySongs(playable, 0) }, tag = UploadsTags.PLAY,
                            outlined = PrismDesktopTheme.settings.shapes.playOutlined,
                        )
                        SecondaryActionButton(
                            label = tr(R.string.shuffle), icon = PrismIcons.Shuffle,
                            onClick = { onShuffleSongs?.invoke(playable) ?: onPlaySongs(playable.shuffled(), 0) }, tag = "uploads_shuffle",
                        )
                    }
                    lists.songs.forEachIndexed { i, song ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TrackRow(
                                index = i, song = song, showIndex = false, showCover = true,
                                onClick = { playable.indexOfFirst { it.id == song.id }.takeIf { it >= 0 }?.let { tap(playable, it) } },
                                onArtistClick = { ref -> ref.id?.takeIf { it.isNotBlank() }?.let { onNavigate(Route.Artist(it, ref.name)) } },
                                songActions = songActions,
                                modifier = Modifier.weight(1f).testTag(UploadsTags.song(song.id)),
                            )
                            IconButton(onClick = { deleting = song }, modifier = Modifier.testTag(UploadsTags.delete(song.id))) {
                                Icon(PrismIcons.Delete, contentDescription = tr(R.string.delete_from_your_uploads), tint = colors.material.onSurfaceVariant)
                            }
                        }
                    }
                }
                UploadsTab.ALBUMS -> Items(lists.albums) { onNavigate(Route.Album(it.id, it.title)) }
                UploadsTab.ARTISTS -> Items(lists.artists) { onNavigate(Route.Artist(it.id, it.title)) }
            }
            Spacer(Modifier.height(spacing.lg))
        }
    }
}

@Composable
private fun Items(items: List<BrowseItem>, open: (BrowseItem) -> Unit) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    items.forEach { item ->
        Row(
            Modifier.fillMaxWidth().clickable { open(item) }.padding(vertical = 4.dp).testTag(UploadsTags.item(item.id)),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CoverArt(item.thumbnail, item.id, shape = if (item is ArtistItem) shapes.pill else shapes.smallArt, modifier = Modifier.size(52.dp), contentDescription = item.title)
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (item.subtitle.isNotBlank()) Text(
                    item.subtitle, style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** Windows' open dialog for a song to upload to YouTube Music (MP3, M4A, WMA, FLAC or OGG); null when cancelled. */
fun openUploadFile(title: String = tr(R.string.upload_a_song)): File? = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, title, java.awt.FileDialog.LOAD)
    try {
        dialog.setFilenameFilter { _, name -> name.substringAfterLast('.', "").lowercase() in DesktopUploads.UPLOAD_TYPES }
        dialog.file = DesktopUploads.UPLOAD_TYPES.joinToString(";") { "*.$it" }
        dialog.isVisible = true
        dialog.files.firstOrNull()?.takeIf { it.isFile }
    } finally {
        dialog.dispose()
    }
}.getOrNull()

/** What Library adds beside the account's library: Spotify's playlists (B6) and the Uploads tile (B9); none by default. */
class LibraryExtras(
    val spotify: desktop.spotify.DesktopSpotify? = null,
    val uploads: DesktopUploads? = null,
    /** Asks for a music file to upload (a file dialog); null when none was picked. */
    val pickUpload: () -> File? = { null },
) {
    companion object { val None = LibraryExtras() }
}
