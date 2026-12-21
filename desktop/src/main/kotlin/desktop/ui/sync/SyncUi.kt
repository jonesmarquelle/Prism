package desktop.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.sync.control.SyncControl
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.control.SyncState
import com.prism.music.tr
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.signin.SyncPanel
import desktop.ui.settings.Group
import desktop.ui.signin.Qr
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Test tags of the Sync group's content that isn't a kit row (the QR and its lines) and of the status card. */
object SyncTags {
    const val QR_PANEL = "sync_qr_panel"
    const val STATUS = "sync_status"
    const val TRY_AGAIN = "sync_try_again"
    const val CLOSE = "sync_close"
    const val SIGNED_OUT = "sync_signed_out"
    const val FIREWALL = "sync_firewall"
}

/**
 * The line the window shows for the first sync after a pairing (plan-sync.md section Q): "Bringing your Prism…" while it
 * runs, then that the phone's playlists, Looks and Replay are here, or the failure in plain words with Try again. Only
 * the first sync after a pairing shows here; later ones are quiet (Settings → Sync says how they went). Null: nothing.
 */
sealed interface SyncNote {
    val text: String
    data class Bringing(override val text: String) : SyncNote
    data class Here(override val text: String) : SyncNote
    data class Failed(override val text: String, val peer: SyncPeer?) : SyncNote
}

fun syncNote(state: SyncState, tooLong: Boolean = false): SyncNote? = when (state) {
    // Still "bringing" after [GIVE_UP_MS]: said as a failure, with Try again (the runner may still finish: it then shows).
    is SyncState.Syncing -> if (!state.first) null
        else if (tooLong) SyncNote.Failed(tr(R.string.d_sync_failed, tr(R.string.d_sync_too_long)), state.peer)
        else SyncNote.Bringing(tr(R.string.d_sync_bringing))
    is SyncState.Done -> if (state.first) SyncNote.Here(tr(R.string.d_sync_here)) else null
    is SyncState.Failed -> if (state.first) SyncNote.Failed(tr(R.string.d_sync_failed, state.reason), state.peer) else null
    SyncState.Idle -> null
}

/**
 * The first sync's state as a small card at the bottom of the window, over whatever is open: it never blocks the app
 * (no dialog, nothing to wait for), and Close puts it away in every state. "Here" goes by itself after a while; still
 * bringing after two minutes, it says so as a failure with Try again; a failure stays until Try again or Close.
 */
@Composable
fun SyncStatusOverlay(control: SyncControl, giveUpMs: Long = GIVE_UP_MS) {
    val state by control.state.collectAsState()
    var closed by remember { mutableStateOf<SyncState?>(null) }
    var tooLong by remember(state) { mutableStateOf(false) }
    if (state is SyncState.Syncing) LaunchedEffect(state) {
        delay(giveUpMs)
        tooLong = true
    }
    val note = syncNote(state, tooLong)?.takeIf { closed !== state } ?: return
    if (note is SyncNote.Here) LaunchedEffect(state) {
        delay(HERE_MS)
        closed = state
    }
    Popup(alignment = Alignment.BottomEnd, offset = IntOffset(-24, -120)) {
        Surface(
            Modifier.widthIn(max = 380.dp).testTag(SyncTags.STATUS), shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.inverseSurface, tonalElevation = 6.dp,
        ) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (note is SyncNote.Bringing) CircularProgressIndicator(Modifier.size(18.dp), color = MaterialTheme.colorScheme.inverseOnSurface, strokeWidth = 2.dp)
                Text(note.text, Modifier.weight(1f, fill = false), color = MaterialTheme.colorScheme.inverseOnSurface)
                if (note is SyncNote.Failed && note.peer != null) {
                    TextButton({ tooLong = false; control.firstSync(note.peer) }, Modifier.testTag(SyncTags.TRY_AGAIN)) {
                        Text(tr(R.string.try_again), color = MaterialTheme.colorScheme.inverseOnSurface)
                    }
                }
                TextButton({ closed = state }, Modifier.testTag(SyncTags.CLOSE)) { Text(tr(R.string.close), color = MaterialTheme.colorScheme.inverseOnSurface) }
            }
        }
    }
}

private const val HERE_MS = 8_000L
/** How long "Bringing your Prism…" shows before it's said as a failure with Try again. */
const val GIVE_UP_MS = 2 * 60_000L

/** "Last synced 14 Dec 2026, 18:05", or "Not synced yet". */
fun lastSyncedLine(at: Long?, zone: ZoneId = ZoneId.systemDefault()): String =
    if (at == null || at <= 0) tr(R.string.device_sync_not_yet)
    else tr(R.string.device_sync_last, DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).format(Instant.ofEpochMilli(at).atZone(zone)))

/** What "Sync now" says under it: syncing, or why the last sync failed; null for nothing. */
fun syncNowLine(state: SyncState): String? = when (state) {
    is SyncState.Syncing -> tr(R.string.syncing)
    is SyncState.Failed -> tr(R.string.device_sync_failed, state.reason)
    else -> null
}

/** "Settings → Speakers & TVs → Sync → Pair a device", in this language. */
fun syncPath(): String = listOf(
    tr(R.string.settings), desktop.ui.settings.SettingsPage.SPEAKERS_TVS_BROWSER.title, tr(R.string.device_sync), tr(R.string.device_sync_pair),
).joinToString(" → ")

/**
 * Settings → Speakers & TVs → Sync (desktop): the phones this computer syncs with (each with when it last
 * synced; a click shows "Forget this device"), Sync now, Pair a device (the QR a phone scans, with the address and code
 * to type when the camera can't read it; listening only while shown), and "Keep look and settings the same" (D3).
 * Signed in already, pairing here doesn't sign in again; away from home the browser sign-in works and this pairs later.
 */
@Composable
fun SyncGroup(panel: SyncPanel?, s: AppSettings, d: AppSettings, setLookSettings: (Boolean) -> Unit) {
    Group(tr(R.string.device_sync)) {
        if (panel != null) SyncRows(panel)
        SwitchRow(
            tr(R.string.device_sync_look), s.behavior.syncLookSettings, info = tr(R.string.device_sync_look_info),
            changed = s.behavior.syncLookSettings != d.behavior.syncLookSettings,
        ) { setLookSettings(it) }
    }
}

@Composable
private fun SyncRows(panel: SyncPanel) {
    val control = panel.control
    val peers by control.pairedPeers.collectAsState()
    val state by control.state.collectAsState()
    val suspended by panel.suspended.collectAsState()
    var open by remember { mutableStateOf<String?>(null) }
    for (p in peers) {
        // Read again as the state moves (a sync just finished).
        val last = remember(p, state) { control.lastSynced(p) }
        // Never synced yet: the phone may not have heard the pairing finish (its answer lost), so ask for it, not "synced".
        val value = when {
            p.id in suspended -> tr(R.string.device_sync_suspended)
            last == null || last <= 0 -> tr(R.string.d_sync_waiting)
            else -> lastSyncedLine(last)
        }
        LinkRow(p.name, value = value, action = true) { open = if (open == p.id) null else p.id }
        if (open == p.id) LinkRow(tr(R.string.device_sync_forget), value = tr(R.string.device_sync_forget_detail, p.name), action = true) {
            control.forget(p)
            open = null
        }
    }
    if (peers.isNotEmpty()) {
        LinkRow(
            tr(R.string.device_sync_now), value = syncNowLine(state), info = tr(R.string.device_sync_now_info),
            enabled = state !is SyncState.Syncing, action = true,
        ) { control.syncNow() }
    }
    var pairing by remember { mutableStateOf(false) }
    LinkRow(tr(R.string.device_sync_pair), value = if (peers.isEmpty()) tr(R.string.d_sync_scan) else null, action = true) { pairing = !pairing }
    if (pairing) PairPanel(panel) else FirewallNote(Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
}

/**
 * Windows asks once whether Prism may use the network (its firewall's prompt, at the first listen: the per-user
 * installer can't add a rule), and a network marked Public hides the phone: said in plain words where sync is set up.
 */
@Composable
private fun FirewallNote(modifier: Modifier = Modifier) {
    Text(
        tr(R.string.d_sync_firewall), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier.testTag(SyncTags.FIREWALL),
    )
}

/** The QR a phone's camera opens in Prism, and what to type instead. Listens only while it shows. */
@Composable
private fun PairPanel(panel: SyncPanel) {
    DisposableEffect(panel) {
        panel.open()
        onDispose { panel.close() }
    }
    val code by panel.code.collectAsState()
    // A phone just paired (its code is used up): a fresh one shortly, for another phone.
    LaunchedEffect(code) {
        if (code == null) {
            delay(1_500)
            panel.open()
        }
    }
    val link = remember(code) { panel.link() }
    val address = remember(code) { panel.typedAddress() }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag(SyncTags.QR_PANEL), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(tr(R.string.d_sync_scan), style = MaterialTheme.typography.bodyMedium)
        if (link != null) Qr(link, Modifier.padding(vertical = 8.dp))
        val c = code
        val signedOut by panel.signedOut.collectAsState()
        if (signedOut) {
            // Typing the code can't sign this computer in: only the QR can (it carries the phone's sign-in after it, when the
            // phone has one: a signed-out phone only pairs for sync, so the words promise the sign-in only if it's there).
            Text(tr(R.string.d_sync_scan_signed_out_2), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag(SyncTags.SIGNED_OUT))
        } else if (c != null && address != null) {
            Text(
                tr(R.string.d_sync_typed, tr(R.string.device_sync_type), address, "${c.take(3)} ${c.drop(3)}"),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (address == null) {
            Text(tr(R.string.connect_to_wi_fi_to_use), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val problem by panel.problem.collectAsState()
        problem?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        FirewallNote(Modifier.padding(top = 8.dp))
    }
}
