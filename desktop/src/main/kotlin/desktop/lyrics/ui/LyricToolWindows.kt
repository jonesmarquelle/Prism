package desktop.lyrics.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindow
import androidx.compose.ui.window.rememberDialogState
import com.prism.music.R
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.lyrics.LrclibPayload
import desktop.lyrics.LrclibPublisher
import desktop.replay.ui.SharePicture
import desktop.ui.theme.PrismWindowLocals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** The sync editor in a window of its own (the phone's full-screen sheet), so its keys never reach the player's. */
@Composable
fun LyricsSyncWindow(
    song: Song,
    sourceLines: List<LyricLine>,
    player: SyncPlayer,
    onSave: suspend (String) -> Boolean,
    onPublish: (suspend (LrclibPayload, (LrclibPublisher.Step) -> Unit) -> LrclibPublisher.Result)?,
    startOnAdjust: Boolean,
    onClose: () -> Unit,
) {
    val asks = remember { CloseAsks() }
    DialogWindow(
        onCloseRequest = { asks.handler() },
        state = rememberDialogState(size = DpSize(780.dp, 820.dp)),
        title = tr(R.string.sync_lyrics_title),
        icon = desktop.app.AppIcon.painter,
    ) {
        PrismWindowLocals {
            LyricsSyncEditor(song, sourceLines, player, onSave, onPublish, onClose, startOnAdjust = startOnAdjust, closeAsks = asks)
        }
    }
}

/** "Share to LRCLIB" for lyrics synced earlier (the ⋯ menu), in a window of its own. */
@Composable
fun LrclibWindow(
    payload: LrclibPayload,
    onPublish: suspend (LrclibPayload, (LrclibPublisher.Step) -> Unit) -> LrclibPublisher.Result,
    onClose: () -> Unit,
) {
    DialogWindow(
        onCloseRequest = onClose,
        state = rememberDialogState(size = DpSize(620.dp, 720.dp)),
        title = tr(R.string.share_to_lrclib),
        icon = desktop.app.AppIcon.painter,
    ) {
        PrismWindowLocals { LrclibShareContent(payload, justSaved = false, onPublish = onPublish, onClose = onClose) }
    }
}

/** Test tags of the song's share dialog. */
object SongShareTags {
    const val DIALOG = "song_share"
    const val CARD = "song_share_card"
    const val COPY_LINK = "song_share_copy_link"
    const val SAVE = "song_share_save"
    const val COPY_PICTURE = "song_share_copy_picture"
    const val DONE = "song_share_done"
}

/** The story card for [song] (the phone's `Song.shareTarget()`): Song, Video or Episode; where to listen. */
fun songCardOf(song: Song, youtubeLinks: Boolean): SongCard = SongCard(
    kind = when { song.isEpisode -> tr(R.string.episode); song.isVideo -> tr(R.string.video); else -> tr(R.string.song) },
    title = song.title,
    subtitle = song.artistText,
    footer = if (youtubeLinks) tr(R.string.listen_on_youtube) else tr(R.string.listen_on_youtube_music),
)

/**
 * Sharing a song (the player's Share button): its story card as it will look, then Copy link, Save as a picture… or
 * Copy the picture (the phone's ShareSheet; a computer has no share sheet to send through). [link] is the song's link
 * in the listener's kind; [cover] fetches the cover's bytes so the picture can be drawn off screen.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SongShareDialog(
    song: Song,
    link: String,
    youtubeLinks: Boolean,
    cover: suspend (String) -> ByteArray?,
    onCopyLink: (String) -> Unit,
    onDismiss: () -> Unit,
    /** Where pictures go (Replay's: Windows' save dialog, the clipboard); tests give their own. */
    save: (ByteArray, String) -> String? = { png, title -> SharePicture.saveAs(png, title)?.name },
    copy: (ByteArray) -> Unit = SharePicture::copy,
) {
    val card = remember(song.id, youtubeLinks) { songCardOf(song, youtubeLinks) }
    val art by produceState<ImageBitmap?>(null, song.thumbnail) {
        value = null
        value = song.thumbnail?.let {
            ShareCards.decode(runCatching { cover(it) }.onFailure { e -> if (e is CancellationException) throw e }.getOrNull())
        }
    }
    var done by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(done) { if (done != null) { delay(3_000); done = null } }
    val title = listOf(song.title, song.artistText).filter { it.isNotBlank() }.joinToString(" - ")
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(SongShareTags.DIALOG),
        title = { Text(tr(R.string.share_2, card.kind.lowercase())) },
        text = {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Box(
                    Modifier.size(ShareCards.SONG_WIDTH_DP.dp, ShareCards.SONG_HEIGHT_DP.dp).shadow(18.dp, RoundedCornerShape(22.dp))
                        .clip(RoundedCornerShape(22.dp)).testTag(SongShareTags.CARD),
                ) { SongStoryCard(card, art) }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = { onCopyLink(link); done = tr(R.string.link_copied) }, modifier = Modifier.testTag(SongShareTags.COPY_LINK)) { Text(tr(R.string.copy_link)) }
                    OutlinedButton(onClick = {
                        done = runCatching { save(ShareCards.songPng(card, art), title)?.let { tr(R.string.d_share_saved, it) } }.getOrElse { tr(R.string.d_share_failed) }
                    }, modifier = Modifier.testTag(SongShareTags.SAVE)) { Text(tr(R.string.d_share_save)) }
                    OutlinedButton(onClick = {
                        done = runCatching { copy(ShareCards.songPng(card, art)); tr(R.string.d_share_copied) }.getOrElse { tr(R.string.d_share_failed) }
                    }, modifier = Modifier.testTag(SongShareTags.COPY_PICTURE)) { Text(tr(R.string.d_share_copy)) }
                }
                done?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag(SongShareTags.DONE)) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.close)) } },
    )
}
