package desktop.ui.offline

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.ui.theme.PrismIcons
import desktop.offline.DesktopDownloads
import desktop.offline.DownloadState
import desktop.offline.LocalOffline
import desktop.ui.components.SecondaryActionButton

/**
 * A song menu's Download, or Remove download once it's here or on its way (nothing where it can't download). For one of
 * your own files (B27): Save lyrics into the file, where its kind takes them (FLAC, MP3, M4A).
 */
@Composable
fun DownloadMenuItem(song: Song, close: () -> Unit) {
    val offline = LocalOffline.current ?: return
    if (song.isLocal) {
        val file = offline.lyricsFileOf(song)?.takeIf { desktop.offline.FileLyrics.canWrite(it) } ?: return
        DropdownMenuItem(
            text = { Text(tr(R.string.save_lyrics_into_the_file)) },
            onClick = { close(); offline.saveLyricsIntoFile(song, file) },
            modifier = Modifier.testTag("song_menu_lyrics_into_file"),
        )
        return
    }
    if (!DesktopDownloads.canDownload(song)) return
    val all by offline.downloads.downloads.collectAsState()
    val have = all[song.id]
    val remove = have != null && have.state != DownloadState.FAILED
    DropdownMenuItem(
        text = { Text(tr(if (remove) R.string.remove_download else R.string.download)) },
        onClick = {
            close()
            if (remove) offline.downloads.remove(song.id) else offline.downloads.download(song)
        },
        modifier = Modifier.testTag("song_menu_download"),
    )
}

/**
 * An album's or playlist's Download (the phone's Download all): every song on it but those marked to skip. Once all of
 * them are here it reads Remove downloads. A playlist ([playlistId]) is kept downloaded from then on (B23).
 */
@Composable
fun DownloadListButton(songs: List<Song>, playlistId: String?, tag: String) {
    val offline = LocalOffline.current ?: return
    val wanted = songs.filter(DesktopDownloads::canDownload)
    if (wanted.isEmpty()) return
    val all by offline.downloads.downloads.collectAsState()
    val skips by offline.downloads.skips.collectAsState()
    val allHere = com.prism.music.download.PlaylistDownloads.allDownloaded(wanted, skips, emptyMap()) { all[it]?.state == DownloadState.DONE }
    SecondaryActionButton(
        label = tr(if (allHere) R.string.remove_downloads else R.string.download),
        icon = PrismIcons.named("Download", filled = allHere),
        onClick = {
            if (allHere) {
                offline.downloads.removeMany(wanted.map { it.id })
                playlistId?.let { offline.keepPlaylist(it, false) }
            } else {
                offline.downloads.downloadAll(wanted)
                playlistId?.let { offline.keepPlaylist(it, true) }
            }
        },
        tag = tag,
    )
}
