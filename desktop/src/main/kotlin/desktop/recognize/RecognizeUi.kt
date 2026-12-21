package desktop.recognize

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.db.RecognitionEntity
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** Song recognition and what it does, for the window (null: not offered, as in tests that don't give it). */
class RecognizeParts(
    val recognizer: DesktopRecognizer,
    /** Songs found so far (newest first), or none without a database. */
    val history: () -> Flow<List<RecognitionEntity>> = { flowOf(emptyList()) },
    /** Plays [song] from [startMs] (where the song was heard, carried on). */
    val play: (song: Song, startMs: Long) -> Unit,
    /** A found song by its YouTube id (from the history), played from its start. */
    val playId: (videoId: String, title: String, artist: String) -> Unit = { _, _, _ -> },
    /** Opens Windows' microphone privacy page (Prism changes nothing there). */
    val openMicSettings: () -> Unit = {},
)

val LocalRecognize = compositionLocalOf<RecognizeParts?> { null }

object RecognizeTags {
    const val BUTTON = "recognize_button"
    const val DIALOG = "recognize_dialog"
    const val LISTENING = "recognize_listening"
    const val STOP = "recognize_stop"
    const val FOUND = "recognize_found"
    const val PLAY = "recognize_play"
    const val SEARCH = "recognize_search"
    const val AGAIN = "recognize_again"
    const val MESSAGE = "recognize_message"
    const val MIC_SETTINGS = "recognize_mic_settings"
    const val HISTORY = "recognize_history"
}

/**
 * The microphone button by the search box: opens Recognize, which starts listening at once. Nothing shows without
 * [LocalRecognize]. [onSearch] searches Prism for a found song.
 */
@Composable
fun RecognizeButton(tint: Color, onSearch: (String) -> Unit) {
    val parts = LocalRecognize.current ?: return
    var open by remember { mutableStateOf(false) }
    val hint = tr(R.string.d_recognize_hint)
    Box(
        Modifier.size(22.dp).clip(CircleShape).clickable { open = true }.semantics { contentDescription = hint }.testTag(RecognizeTags.BUTTON),
        contentAlignment = Alignment.Center,
    ) { Icon(PrismIcons.named("Mic"), null, tint = tint, modifier = Modifier.size(16.dp)) }
    if (open) RecognizeDialog(parts, onSearch = { open = false; onSearch(it) }) { parts.recognizer.cancel(); open = false }
}

/**
 * Recognize (the phone's Recognize screen, as a window's dialog): listening with how loud it hears, then the song found
 * (play it from where it was heard, or search for it), or why not; and the songs found before.
 */
@Composable
fun RecognizeDialog(parts: RecognizeParts, onSearch: (String) -> Unit, onDismiss: () -> Unit) {
    val r = parts.recognizer
    val state by r.state.collectAsState()
    val history by remember(parts) { parts.history() }.collectAsState(emptyList())
    LaunchedEffect(Unit) {
        r.reset()
        r.start(pausePrism = true)
        runCatching { r.lookUpPending() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.width(460.dp).testTag(RecognizeTags.DIALOG),
        icon = { Icon(PrismIcons.named("Mic"), null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary) },
        title = { Text(tr(R.string.recognize)) },
        text = {
            Column(Modifier.fillMaxWidth()) {
                when (val s = state) {
                    DesktopRecognizer.State.Idle -> Column {
                        Text(tr(R.string.prism_listens_for_up_to_12), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { r.start(pausePrism = true) }, modifier = Modifier.testTag(RecognizeTags.AGAIN)) { Text(tr(R.string.listen)) }
                    }
                    is DesktopRecognizer.State.Listening -> Column(Modifier.testTag(RecognizeTags.LISTENING)) {
                        val heard = s.heardMs
                        Text(tr(R.string.listening_s, heard / 1000), style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { s.level },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(tr(R.string.prism_listens_for_up_to_12), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { r.cancel() }, modifier = Modifier.testTag(RecognizeTags.STOP)) { Text(tr(R.string.stop_listening)) }
                    }
                    is DesktopRecognizer.State.Found -> Column(Modifier.testTag(RecognizeTags.FOUND)) {
                        Text(tr(R.string.found_it), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(4.dp))
                        Text(s.recognition.title.orEmpty(), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            listOfNotNull(s.recognition.artist, s.recognition.album).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            val song = s.song
                            if (song != null) Button(onClick = { parts.play(song, s.startAt(System.currentTimeMillis())); onDismiss() }, modifier = Modifier.testTag(RecognizeTags.PLAY)) {
                                Text(tr(R.string.widget_play))
                            } else Text(tr(R.string.not_found_in_prism_music), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            OutlinedButton(onClick = { onSearch("${s.recognition.title.orEmpty()} ${s.recognition.artist.orEmpty()}".trim()) }, modifier = Modifier.testTag(RecognizeTags.SEARCH)) {
                                Text(tr(R.string.search_for_it))
                            }
                        }
                    }
                    else -> Column {
                        val (title, body) = when (s) {
                            DesktopRecognizer.State.NotFound -> tr(R.string.couldn_t_recognize_that_one) to tr(R.string.try_again_closer_to_the_music)
                            DesktopRecognizer.State.RateLimited -> tr(R.string.shazam_asks_to_wait_a_little) to tr(R.string.try_again_in_a_minute)
                            DesktopRecognizer.State.Saved -> tr(R.string.you_re_offline_so_prism_kept) to tr(R.string.d_recognize_kept)
                            is DesktopRecognizer.State.Failed -> tr(R.string.couldn_t_listen) to s.message
                            else -> "" to ""
                        }
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(RecognizeTags.MESSAGE))
                        if (s is DesktopRecognizer.State.Failed && s.blocked) {
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(onClick = parts.openMicSettings, modifier = Modifier.testTag(RecognizeTags.MIC_SETTINGS)) { Text(tr(R.string.d_open_mic_settings)) }
                        }
                    }
                }
                val past = history.filter { it.status == "found" }.take(20)
                if (past.isNotEmpty()) {
                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider()
                    Spacer(Modifier.height(8.dp))
                    Text(tr(R.string.recognized), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 200.dp).testTag(RecognizeTags.HISTORY)) {
                        items(past, key = { it.id }) { h ->
                            Column(
                                Modifier.fillMaxWidth().clickable {
                                    val id = h.videoId
                                    if (id != null) { parts.playId(id, h.title.orEmpty(), h.artist.orEmpty()); onDismiss() }
                                    else onSearch("${h.title.orEmpty()} ${h.artist.orEmpty()}".trim())
                                }.padding(vertical = 6.dp),
                            ) {
                                Text(h.title.orEmpty(), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(h.artist.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            val listening = state is DesktopRecognizer.State.Listening || state == DesktopRecognizer.State.Idle
            if (!listening) TextButton(onClick = { r.reset(); r.start(pausePrism = true) }, modifier = Modifier.testTag(RecognizeTags.AGAIN)) { Text(tr(R.string.listen_again)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.close)) } },
    )
}
