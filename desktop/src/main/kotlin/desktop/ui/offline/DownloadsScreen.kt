package desktop.ui.offline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.theme.PrismIcons
import desktop.offline.DesktopDownloads
import desktop.offline.DownloadInfo
import desktop.offline.DownloadState
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import java.io.File

/** Tags for tests. */
object DownloadsTags {
    const val SCREEN = "screen_downloads"
    const val LIST = "downloads_list"
    const val PLAY = "downloads_play"
    const val SHUFFLE = "downloads_shuffle"
    const val RETRY = "downloads_retry"
    const val DELETE_ALL = "downloads_delete_all"
    const val DELETE_ALL_YES = "downloads_delete_all_yes"
    const val FOLDER = "downloads_folder"
    const val CHANGE_FOLDER = "downloads_change_folder"
    const val EMPTY = "downloads_empty"
    fun song(id: String) = "downloads_song_$id"
    fun remove(id: String) = "downloads_remove_$id"
    fun waiting(id: String) = "downloads_waiting_$id"
    fun failed(id: String) = "downloads_failed_$id"
}

/**
 * Library → Downloads (B22, the phone's Downloads screen for a window): the songs on this computer, newest first, to play
 * or shuffle; what is still coming down with its progress; failed downloads with why and Try again; where the files go
 * (Change picks another folder for new downloads); and Delete all downloads, after a yes.
 */
@Composable
fun DownloadsScreen(
    downloads: DesktopDownloads,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    songActions: SongActions = SongActions.None,
    /** Asks for a folder (Windows' folder dialog); null when none was picked. */
    pickFolder: () -> File? = ::pickDownloadFolder,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val all by downloads.downloads.collectAsState()
    val folder by downloads.folderPath.collectAsState()
    var confirmDeleteAll by remember { mutableStateOf(false) }
    val done = remember(all) { all.values.filter { it.state == DownloadState.DONE }.sortedByDescending { it.addedAt } }
    val waiting = remember(all) { all.values.filter { it.state == DownloadState.QUEUED || it.state == DownloadState.DOWNLOADING }.sortedBy { it.addedAt } }
    val failed = remember(all) { all.values.filter { it.state == DownloadState.FAILED }.sortedBy { it.addedAt } }
    val songs = remember(done) { done.map { it.song } }
    val tap = onPlayTapped ?: onPlaySongs

    if (confirmDeleteAll) AlertDialog(
        onDismissRequest = { confirmDeleteAll = false },
        title = { Text(tr(R.string.delete_all_downloads)) },
        text = { Text(trp(R.plurals.delete_all_n_downloads, all.size, all.size.toString(), sizeText(downloads.totalBytes))) },
        confirmButton = {
            TextButton(onClick = { confirmDeleteAll = false; downloads.removeAll() }, modifier = Modifier.testTag(DownloadsTags.DELETE_ALL_YES)) {
                Text(tr(R.string.delete))
            }
        },
        dismissButton = { TextButton(onClick = { confirmDeleteAll = false }) { Text(tr(R.string.cancel)) } },
    )

    Column(modifier.fillMaxSize().padding(horizontal = spacing.xl, vertical = spacing.md).testTag(DownloadsTags.SCREEN)) {
        Text(tr(R.string.downloads), style = MaterialTheme.typography.displaySmall, color = colors.material.onSurface)
        if (done.isNotEmpty()) Text(
            trp(R.plurals.n_songs, done.size, done.size) + " · " + sizeText(done.sumOf { it.bytes }),
            style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant,
        )
        // Where downloads go.
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                tr(R.string.d_offline_saved_in, folder), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).testTag(DownloadsTags.FOLDER),
            )
            TextButton(onClick = { pickFolder()?.let(downloads::setFolder) }, modifier = Modifier.testTag(DownloadsTags.CHANGE_FOLDER)) {
                Text(tr(R.string.change))
            }
        }
        if (all.isEmpty()) {
            ScreenEmptyState(title = tr(R.string.no_downloads_yet), subtitle = tr(R.string.d_offline_downloads_empty), tag = DownloadsTags.EMPTY, modifier = Modifier.weight(1f))
            return@Column
        }
        Spacer(Modifier.height(spacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (songs.isNotEmpty()) {
                PrimaryActionButton(
                    label = tr(R.string.widget_play), icon = PrismIcons.Play, onClick = { onPlaySongs(songs, 0) }, tag = DownloadsTags.PLAY,
                    outlined = PrismDesktopTheme.settings.shapes.playOutlined,
                )
                SecondaryActionButton(
                    label = tr(R.string.shuffle), icon = PrismIcons.Shuffle,
                    onClick = { onShuffleSongs?.invoke(songs) ?: onPlaySongs(songs.shuffled(), 0) }, tag = DownloadsTags.SHUFFLE,
                )
            }
            Spacer(Modifier.width(8.dp))
            TextButton(onClick = { confirmDeleteAll = true }, modifier = Modifier.testTag(DownloadsTags.DELETE_ALL)) { Text(tr(R.string.delete_all_downloads)) }
        }
        Spacer(Modifier.height(spacing.md))
        // Lazy: only the rows on screen are made, so thousands of downloads scroll as easily as ten.
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag(DownloadsTags.LIST), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (waiting.isNotEmpty()) {
                item(key = "waiting") {
                    Text(trp(R.plurals.downloading_n_songs, waiting.size, waiting.size.toString()), style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface)
                }
                items(waiting, key = { "w_" + it.song.id }) { d -> Waiting(d, onCancel = { downloads.remove(d.song.id) }) }
                item { Spacer(Modifier.height(spacing.sm)) }
            }
            if (failed.isNotEmpty()) {
                item(key = "failed") {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(trp(R.plurals.n_downloads_failed, failed.size, failed.size), style = MaterialTheme.typography.titleMedium, color = colors.material.onSurface, modifier = Modifier.weight(1f))
                        TextButton(onClick = { downloads.retryFailed() }, modifier = Modifier.testTag(DownloadsTags.RETRY)) { Text(tr(R.string.try_again)) }
                    }
                }
                items(failed, key = { "f_" + it.song.id }) { d -> Failed(d, onRemove = { downloads.remove(d.song.id) }) }
                item { Spacer(Modifier.height(spacing.sm)) }
            }
            items(songs.size, key = { "d_" + songs[it].id }) { i ->
                val song = songs[i]
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TrackRow(
                        index = i, song = song, showIndex = false, showCover = true,
                        onClick = { tap(songs, i) },
                        onArtistClick = { ref -> ref.id?.takeIf { it.isNotBlank() }?.let { onNavigate(Route.Artist(it, ref.name)) } },
                        songActions = songActions,
                        modifier = Modifier.weight(1f).testTag(DownloadsTags.song(song.id)),
                    )
                    IconButton(onClick = { downloads.remove(song.id) }, modifier = Modifier.testTag(DownloadsTags.remove(song.id))) {
                        Icon(PrismIcons.Delete, contentDescription = tr(R.string.remove_download), tint = colors.material.onSurfaceVariant)
                    }
                }
            }
            item { Spacer(Modifier.height(spacing.lg)) }
        }
    }
}

@Composable
private fun Waiting(d: DownloadInfo, onCancel: () -> Unit) {
    val colors = PrismDesktopTheme.colors
    Row(Modifier.fillMaxWidth().testTag(DownloadsTags.waiting(d.song.id)), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(d.song.title, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (d.state == DownloadState.DOWNLOADING) LinearProgressIndicator(progress = { d.percent / 100f }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            else Text(tr(R.string.queued), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant)
        }
        IconButton(onClick = onCancel) { Icon(PrismIcons.Delete, contentDescription = tr(R.string.remove_download), tint = colors.material.onSurfaceVariant) }
    }
}

@Composable
private fun Failed(d: DownloadInfo, onRemove: () -> Unit) {
    val colors = PrismDesktopTheme.colors
    Row(Modifier.fillMaxWidth().testTag(DownloadsTags.failed(d.song.id)), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(d.song.title, style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(d.failure ?: tr(R.string.download_failed), style = MaterialTheme.typography.bodySmall, color = colors.material.error, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = onRemove) { Icon(PrismIcons.Delete, contentDescription = tr(R.string.remove_download), tint = colors.material.onSurfaceVariant) }
    }
}

/** "48 MB", "1.2 GB" (the number in the language's own way, the unit through the strings). */
fun sizeText(bytes: Long): String = when {
    bytes >= 1L shl 30 -> tr(R.string.d_offline_size_gb, java.text.NumberFormat.getNumberInstance(com.prism.music.Strings.activeLocale()).apply {
        minimumFractionDigits = 1; maximumFractionDigits = 1
    }.format(bytes / 1073741824.0))
    else -> tr(R.string.d_offline_size_mb, java.text.NumberFormat.getIntegerInstance(com.prism.music.Strings.activeLocale()).format((bytes + (1 shl 19)) shr 20))
}

/** Windows' folder dialog (Swing's, folders only) for where downloads go; null when cancelled. */
fun pickDownloadFolder(): File? = pickFolder(tr(R.string.d_offline_pick_folder))

/** Windows' folder dialog (Swing's, folders only) titled [title]; null when cancelled. */
fun pickFolder(title: String): File? = runCatching {
    val chooser = javax.swing.JFileChooser().apply {
        fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
        dialogTitle = title
    }
    if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}.getOrNull()
