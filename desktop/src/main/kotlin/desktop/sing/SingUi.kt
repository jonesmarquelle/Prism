package desktop.sing

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.playback.sing.Separation
import com.prism.music.tr
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.launch

/** Sing and its download, for the player's screens (null: Sing isn't offered, as in tests that don't give it). */
class SingParts(val sing: DesktopSing, val model: SingModel)

val LocalSing = compositionLocalOf<SingParts?> { null }

/** Test tags of Sing's dialog. */
object SingTags {
    const val DIALOG = "sing_dialog"
    const val SWITCH = "sing_switch"
    const val DOWNLOAD = "sing_download"
    const val SIZE = "sing_size"
    const val LEVEL = "sing_level"
    const val KEY_DOWN = "sing_key_down"
    const val KEY_UP = "sing_key_up"
    const val KEY = "sing_key"
    const val STATUS = "sing_status"
    const val BUTTON = "sing_button"
}

/** "Voice 62%", or "Voice none" at the bottom. */
fun voiceWord(level: Float) = if (level <= 0.005f) tr(R.string.voice_none) else tr(R.string.voice, (level * 100).toInt())

/** The words for what Sing has for a song (the phone's Status.words). */
fun DesktopSing.Status.words(): String = when (this) {
    is DesktopSing.Status.Starting -> tr(R.string.sing_taking_voice_out, (done * 100).toInt())
    is DesktopSing.Status.QuickWhileOwn -> tr(R.string.sing_quick_then_full, (done * 100).toInt())
    DesktopSing.Status.Quick -> tr(R.string.tv_voice_quick)
    DesktopSing.Status.Out -> tr(R.string.tv_vocals_out)
}

/**
 * Sing's window (the phone's Sing sheet): the one-time download with its size shown first, Sing on or off, how much of
 * the lead voice stays in, and the key moved for your range; with how far the song's vocals are worked out, and why if
 * they can't be.
 */
@Composable
fun SingDialog(parts: SingParts, song: Song, onDismiss: () -> Unit) {
    val sing = parts.sing
    val scope = rememberCoroutineScope()
    val on by sing.on.collectAsState()
    val level by sing.level.collectAsState()
    val semitones by sing.semitones.collectAsState()
    val progress by sing.progress.collectAsState()
    val problem by sing.problem.collectAsState()
    val modelState by parts.model.state.collectAsState()
    val method by sing.method.collectAsState()
    val ready = sing.engineReady()
    val singable = sing.canSing(song)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.width(440.dp).testTag(SingTags.DIALOG),
        icon = { Icon(PrismIcons.named("Mic"), null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary) },
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr(R.string.sing))
                    Text(tr(R.string.the_song_s_own_music_with), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (ready && singable) Switch(on, { sing.setOn(it) }, Modifier.testTag(SingTags.SWITCH))
            }
        },
        text = {
            Column(Modifier.fillMaxWidth()) {
                when {
                    !ready -> {
                        Text(tr(R.string.d_sing_separates_each_song_s_voice, parts.model.sizeText()), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag(SingTags.SIZE))
                        Spacer(Modifier.height(10.dp))
                        when (val m = modelState) {
                            is SingModel.State.Downloading -> Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                Spacer(Modifier.width(10.dp))
                                Text(tr(R.string.downloading_5, (m.fraction * 100).toInt()), style = MaterialTheme.typography.bodyMedium)
                            }
                            else -> {
                                if (m is SingModel.State.Failed) Text(tr(R.string.couldn_t_download_it, m.message), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                Spacer(Modifier.height(4.dp))
                                Button(
                                    onClick = { scope.launch { if (sing.downloadModel(parts.model)) sing.setOn(true) } },
                                    modifier = Modifier.fillMaxWidth().testTag(SingTags.DOWNLOAD),
                                ) { Text(if (m is SingModel.State.Failed) tr(R.string.try_again) else tr(R.string.download_and_turn_on)) }
                            }
                        }
                    }
                    !singable -> Text(tr(R.string.sing_works_with_songs_not_live), style = MaterialTheme.typography.bodyMedium)
                    else -> {
                        // Read again as the separation moves along.
                        progress.size
                        val now = sing.status(song.id)
                        val status = when {
                            !on -> tr(R.string.off_the_song_plays_as_it)
                            now == DesktopSing.Status.Out -> tr(R.string.ready_the_voice_is_out)
                            now is DesktopSing.Status.Starting && problem != null -> problem!!
                            else -> now.words()
                        }
                        Text(status, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(SingTags.STATUS))
                        if (method == Separation.QUICK) {
                            Spacer(Modifier.height(8.dp))
                            Text(tr(R.string.d_sing_quick_slow), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Spacer(Modifier.height(14.dp))
                        Row {
                            Text(tr(R.string.lead_voice), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            Text(if (level <= 0.005f) tr(R.string.none) else "${(level * 100).toInt()}%", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                        Slider(level, { sing.setLevel(it) }, enabled = on, valueRange = 0f..1f, modifier = Modifier.testTag(SingTags.LEVEL))
                        Text(tr(R.string.keep_a_little_of_it_in), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(14.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(tr(R.string.key), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            TextButton(onClick = { sing.setSemitones(semitones - 1) }, enabled = on && semitones > -6, modifier = Modifier.testTag(SingTags.KEY_DOWN)) {
                                Text("−", style = MaterialTheme.typography.titleLarge)
                            }
                            Text(
                                if (semitones == 0) tr(R.string.original) else "%+d".format(semitones), Modifier.width(72.dp).testTag(SingTags.KEY),
                                style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
                            )
                            TextButton(onClick = { sing.setSemitones(semitones + 1) }, enabled = on && semitones < 6, modifier = Modifier.testTag(SingTags.KEY_UP)) {
                                Text("+", style = MaterialTheme.typography.titleLarge)
                            }
                        }
                        Text(tr(R.string.moves_the_song_up_or_down), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(tr(R.string.close)) } },
    )
}

/** Sing's round button under the open lyrics (the phone's SingButton, without its hold-to-slide): opens Sing's window. */
@Composable
fun SingLyricsButton(on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    androidx.compose.foundation.layout.Box(
        modifier.size(44.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(if (on) scheme.primary else androidx.compose.ui.graphics.Color.White.copy(alpha = 0.14f))
            .clickable(onClick = onClick).testTag(SingTags.BUTTON),
        contentAlignment = Alignment.Center,
    ) {
        Icon(PrismIcons.named("Mic"), tr(R.string.sing), tint = if (on) scheme.onPrimary else androidx.compose.ui.graphics.Color.White, modifier = Modifier.size(22.dp))
    }
}
