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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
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
import desktop.offline.LocalLibrary
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.SongActions
import desktop.ui.components.TrackRow
import desktop.ui.theme.PrismDesktopTheme
import java.io.File

/** Tags for tests. */
object LocalFilesTags {
    const val SCREEN = "screen_local_files"
    const val ADD = "local_add_folder"
    const val RESCAN = "local_rescan"
    const val PLAY = "local_play"
    const val SHUFFLE = "local_shuffle"
    const val EMPTY = "local_empty"
    const val LIST = "local_list"
    fun folder(path: String) = "local_folder_$path"
    fun removeFolder(path: String) = "local_remove_folder_$path"
    fun song(id: String) = "local_song_$id"
}

/**
 * Library → Local files (B25, the phone's Local files for a window): the music folders you picked (Add a folder, or take
 * one away: the files stay where they are), the songs in them by album artist, album and track, to play or shuffle, and
 * Scan again. The folders are watched, so new files show by themselves.
 */
@Composable
fun LocalFilesScreen(
    library: LocalLibrary,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onPlayTapped: ((List<Song>, Int) -> Unit)? = null,
    onShuffleSongs: ((List<Song>) -> Unit)? = null,
    songActions: SongActions = SongActions.None,
    pickFolder: () -> File? = { pickFolder(tr(R.string.d_offline_pick_music_folder)) },
    /** Reads the folders again (off the UI thread). */
    rescan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val folders by library.folders.collectAsState()
    val tracks by library.tracks.collectAsState()
    val scanning by library.scanning.collectAsState()
    val songs = remember(tracks) { tracks.map { it.song } }
    val tap = onPlayTapped ?: onPlaySongs

    Column(modifier.fillMaxSize().padding(horizontal = spacing.xl, vertical = spacing.md).testTag(LocalFilesTags.SCREEN)) {
        Text(tr(R.string.local_files), style = MaterialTheme.typography.displaySmall, color = colors.material.onSurface)
        if (songs.isNotEmpty()) Text(trp(R.plurals.n_songs, songs.size, songs.size), style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant)
        // The folders read.
        folders.forEach { path ->
            Row(Modifier.fillMaxWidth().testTag(LocalFilesTags.folder(path)), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (File(path).isDirectory) path else "$path · ${tr(R.string.this_folder_is_gone)}",
                    style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false),
                )
                IconButton(onClick = { library.removeFolder(path) }, modifier = Modifier.testTag(LocalFilesTags.removeFolder(path))) {
                    Icon(PrismIcons.Close, contentDescription = tr(R.string.d_offline_remove_folder), tint = colors.material.onSurfaceVariant)
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { pickFolder()?.let(library::addFolder) }, modifier = Modifier.testTag(LocalFilesTags.ADD)) { Text(tr(R.string.d_offline_add_folder)) }
            if (folders.isNotEmpty()) TextButton(onClick = rescan, enabled = !scanning, modifier = Modifier.testTag(LocalFilesTags.RESCAN)) {
                Text(tr(R.string.scan_your_song_files_again))
            }
        }
        if (scanning) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 4.dp))
        if (songs.isEmpty()) {
            if (!scanning) ScreenEmptyState(title = tr(R.string.local_files), subtitle = tr(R.string.d_offline_local_empty), tag = LocalFilesTags.EMPTY, modifier = Modifier.weight(1f))
            return@Column
        }
        Spacer(Modifier.height(spacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            PrimaryActionButton(
                label = tr(R.string.widget_play), icon = PrismIcons.Play, onClick = { onPlaySongs(songs, 0) }, tag = LocalFilesTags.PLAY,
                outlined = PrismDesktopTheme.settings.shapes.playOutlined,
            )
            SecondaryActionButton(
                label = tr(R.string.shuffle), icon = PrismIcons.Shuffle,
                onClick = { onShuffleSongs?.invoke(songs) ?: onPlaySongs(songs.shuffled(), 0) }, tag = LocalFilesTags.SHUFFLE,
            )
            Spacer(Modifier.width(8.dp))
        }
        Spacer(Modifier.height(spacing.md))
        // Lazy: only the rows on screen are made, so tens of thousands of songs scroll as easily as ten.
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag(LocalFilesTags.LIST), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(songs.size, key = { songs[it].id }) { i ->
                val song = songs[i]
                TrackRow(
                    index = i, song = song, showIndex = false, showCover = true,
                    onClick = { tap(songs, i) },
                    songActions = songActions,
                    modifier = Modifier.fillMaxWidth().testTag(LocalFilesTags.song(song.id)),
                )
            }
            item { Spacer(Modifier.height(spacing.lg)) }
        }
    }
}
