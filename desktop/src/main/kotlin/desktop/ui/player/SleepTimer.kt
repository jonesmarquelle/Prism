package desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.tr
import com.prism.music.ui.theme.PrismIcons
import desktop.player.PlayerController
import desktop.player.PlayerState
import kotlinx.coroutines.delay

/** What the sleep timer's pieces ask of the player (the phone's PlayerConnection.setSleepTimer and setSleepEndOfSong). */
class SleepTimerActions(
    /** Pause in this many minutes; 0 turns the timer off. */
    val setMinutes: (Int) -> Unit,
    /** Pause when the song playing ends ([Boolean] false: not any more). */
    val setEndOfSong: (Boolean) -> Unit,
) {
    fun off() { setMinutes(0); setEndOfSong(false) }

    companion object {
        fun of(player: PlayerController) = SleepTimerActions(player::setSleepTimer, player::setSleepEndOfSong)
    }
}

/** The sleep timer's rules, as the phone has them (ui/player/PlayerSheets.kt). */
object SleepTimer {
    /** The ready-made choices, in minutes. */
    val MINUTES = listOf(5, 10, 15, 30, 45, 60, 90)
    const val MAX_HOURS = 12
    const val MAX_MINUTES = MAX_HOURS * 60

    /** Whether a timer is set ([PlayerState.sleepAtMs] or End of song). */
    fun isSet(s: PlayerState): Boolean = s.sleepAtMs > 0 || s.sleepEndOfSong

    /** Whole minutes left, rounded up as the phone shows them ("Stops in 1 min" for the last seconds). */
    fun minutesLeft(sleepAtMs: Long, now: Long): Long = ((sleepAtMs - now) / 60_000).coerceAtLeast(0) + 1

    /** The badge's words: "Song end" or "12 min"; null with no timer. */
    fun shortLabel(s: PlayerState, now: Long): String? = when {
        s.sleepEndOfSong -> tr(R.string.song_end)
        s.sleepAtMs > 0 -> tr(R.string.min, minutesLeft(s.sleepAtMs, now))
        else -> null
    }

    /** The dialog's line: "Stops when this song ends" or "Stops in 12 min"; null with no timer. */
    fun stateLine(s: PlayerState, now: Long): String? = when {
        s.sleepEndOfSong -> tr(R.string.stops_when_this_song_ends)
        s.sleepAtMs > 0 -> tr(R.string.stops_in_min, minutesLeft(s.sleepAtMs, now))
        else -> null
    }

    /** A custom time's hours and minutes, kept in range (12 hours at most: then no minutes on top). */
    fun clampCustom(hours: Int, minutes: Int): Pair<Int, Int> {
        val h = hours.coerceIn(0, MAX_HOURS)
        return h to if (h >= MAX_HOURS) 0 else minutes.coerceIn(0, 59)
    }
}

/** Tags for tests. */
object SleepTimerTags {
    const val DIALOG = "sleep_dialog"
    const val STATE = "sleep_state"
    const val END_OF_SONG = "sleep_end_of_song"
    const val CUSTOM = "sleep_custom"
    const val START = "sleep_start"
    const val OFF = "sleep_off"
    const val BADGE = "sleep_badge"
    const val HOURS = "sleep_hours_input"
    const val MINUTES = "sleep_minutes_input"
    fun minutes(m: Int) = "sleep_min_$m"
}

/** The wall clock, ticking every [everyMs] while a timer runs (the time left counts down on screen). */
@Composable
private fun rememberNow(running: Boolean, everyMs: Long = 15_000): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(running) {
        now = System.currentTimeMillis()
        while (running) { delay(everyMs); now = System.currentTimeMillis() }
    }
    return now
}

/**
 * The sleep timer (the phone's SleepTimerDialog, for a window): what's set now, End of song and the minutes as chips, a
 * time of your own (hours and minutes, up to 12 hours), and Turn off while one is set.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SleepTimerDialog(state: PlayerState, actions: SleepTimerActions, onDismiss: () -> Unit) {
    var customOpen by remember { mutableStateOf(false) }
    var hours by remember { mutableIntStateOf(0) }
    var minutes by remember { mutableIntStateOf(30) }
    val total = hours * 60 + minutes
    val now = rememberNow(state.sleepAtMs > 0)
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag(SleepTimerTags.DIALOG),
        title = { Text(tr(R.string.sleep_timer)) },
        text = {
            if (!customOpen) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SleepTimer.stateLine(state, now)?.let {
                    Text(it, color = MaterialTheme.colorScheme.primary, modifier = Modifier.testTag(SleepTimerTags.STATE))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        state.sleepEndOfSong, { actions.setEndOfSong(true); onDismiss() }, { Text(tr(R.string.end_of_song)) },
                        modifier = Modifier.testTag(SleepTimerTags.END_OF_SONG),
                    )
                    SleepTimer.MINUTES.forEach { m ->
                        FilterChip(false, { actions.setMinutes(m); onDismiss() }, { Text(tr(R.string.min, m)) }, modifier = Modifier.testTag(SleepTimerTags.minutes(m)))
                    }
                    FilterChip(false, { customOpen = true }, { Text(tr(R.string.custom)) }, modifier = Modifier.testTag(SleepTimerTags.CUSTOM))
                }
            } else Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                DurationColumn(tr(R.string.sleep_timer_hours), hours, 0..SleepTimer.MAX_HOURS, SleepTimerTags.HOURS) { h ->
                    val (nh, nm) = SleepTimer.clampCustom(h, minutes); hours = nh; minutes = nm
                }
                Text(":", Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                DurationColumn(tr(R.string.sleep_timer_minutes), minutes, if (hours >= SleepTimer.MAX_HOURS) 0..0 else 0..59, SleepTimerTags.MINUTES) { m ->
                    minutes = SleepTimer.clampCustom(hours, m).second
                }
            }
        },
        confirmButton = {
            if (!customOpen) TextButton(onClick = onDismiss) { Text(tr(R.string.close)) }
            else TextButton(
                onClick = { actions.setMinutes(total); onDismiss() }, enabled = total in 1..SleepTimer.MAX_MINUTES,
                modifier = Modifier.testTag(SleepTimerTags.START),
            ) { Text(tr(R.string.start)) }
        },
        dismissButton = when {
            customOpen -> ({ TextButton(onClick = { customOpen = false }) { Text(tr(R.string.back)) } })
            SleepTimer.isSet(state) -> ({
                TextButton(onClick = { actions.off(); onDismiss() }, modifier = Modifier.testTag(SleepTimerTags.OFF)) { Text(tr(R.string.turn_off)) }
            })
            else -> null
        },
    )
}

/** One column of the custom time: its name, up, the number (typed or stepped), down. */
@Composable
private fun DurationColumn(label: String, value: Int, range: IntRange, fieldTag: String, onChange: (Int) -> Unit) {
    var text by remember { mutableStateOf(value.toString()) }
    LaunchedEffect(value) { if (text.toIntOrNull() != value && !(text.isEmpty() && value == 0)) text = value.toString() }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        IconButton(onClick = { onChange((value + 1).coerceIn(range)) }, enabled = value < range.last, modifier = Modifier.testTag("${fieldTag}_up")) {
            Icon(PrismIcons.named("ChevronUp"), "${tr(R.string.sleep_timer_increase)}: $label")
        }
        Box(
            Modifier.width(76.dp).height(54.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center,
        ) {
            BasicTextField(
                value = text,
                onValueChange = { raw ->
                    val digits = raw.filter(Char::isDigit).take(2)
                    if (digits.isEmpty()) { text = ""; onChange(0) }
                    else { val v = digits.toInt().coerceIn(range); text = v.toString(); onChange(v) }
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.headlineMedium.copy(color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = label }.testTag(fieldTag),
            )
        }
        IconButton(onClick = { onChange((value - 1).coerceIn(range)) }, enabled = value > range.first, modifier = Modifier.testTag("${fieldTag}_down")) {
            Icon(PrismIcons.ChevronDown, "${tr(R.string.sleep_timer_decrease)}: $label")
        }
    }
}

/**
 * While a sleep timer is set: a small moon and the time left ("12 min", "Song end"), so it's plain the music will stop
 * (the phone's SleepBadge). A click opens the timer to change or turn it off. Nothing when none is set.
 */
@Composable
fun SleepBadge(state: PlayerState, onClick: () -> Unit, modifier: Modifier = Modifier, ink: Color = MaterialTheme.colorScheme.onSurface) {
    if (!SleepTimer.isSet(state)) return
    val now = rememberNow(state.sleepAtMs > 0)
    val left = SleepTimer.shortLabel(state, now) ?: return
    Row(
        modifier.clip(CircleShape).background(ink.copy(alpha = 0.10f)).clickable(onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 3.dp)
            .semantics(mergeDescendants = true) { contentDescription = tr(R.string.sleep_timer_tap_to_change_it, left) }
            .testTag(SleepTimerTags.BADGE),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(PrismIcons.named("Moon"), null, Modifier.size(13.dp), tint = ink.copy(alpha = 0.85f))
        Spacer(Modifier.width(5.dp))
        Text(left, style = MaterialTheme.typography.labelMedium, color = ink.copy(alpha = 0.85f), maxLines = 1)
    }
}
