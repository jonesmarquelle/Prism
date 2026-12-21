package desktop.ui.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.prism.music.R
import com.prism.music.connect.RemoteKey
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.connect.CastState
import desktop.connect.DesktopConnect
import desktop.connect.LocalConnect
import desktop.connect.NearbyPrism
import desktop.connect.DesktopTogether
import desktop.connect.NearbySession
import desktop.connect.TogetherState
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable

/**
 * Settings → Speakers & TVs (desktop/devices, F3 and B35-B40): what the phone's page has that a computer can do.
 * - Play on a speaker or TV: speakers and TVs found on the home network (UPnP / DLNA, Sonos, Google Cast), and other
 *   Prisms (move what's playing there, bring it here, a TV's remote). Nothing is looked for until "Find" is pressed.
 * - Listen together (B41): host a session or join one, phones and computers alike.
 * Pairing codes and notices show over any screen (desktop.ui.connect.ConnectOverlays, from Main.kt).
 * - Control from a browser (`web_remote`) and Available for handoff (`handoff_available`), the phone's switches, off by
 *   default; on, they listen on the home network card only.
 * - Sync (plan-sync.md): the phones this computer syncs with, Sync now, Pair a device (its QR) and "Keep look and
 *   settings the same" (`sync_look_settings`, on by default per D3).
 */
object SpeakersTvsBrowserPage : PageSpec {
    override val keys = listOf("web_remote", "handoff_available", "sync_look_settings")

    override fun value(s: AppSettings): String =
        listOfNotNull(if (s.webRemote) tr(R.string.browser_remote_on) else null, if (s.handoffAvailable) tr(R.string.root_handoff_on) else null)
            .joinToString(" · ").ifEmpty { tr(R.string.root_connect_short) }

    @Composable
    override fun Content(ctx: PageContext) {
        val connect = LocalConnect.current
        SettingsPageFrame(SettingsPage.SPEAKERS_TVS_BROWSER, ctx, keys) {
            if (connect != null) Devices(connect)
            if (connect != null) Together(connect)
            Group(tr(R.string.cn_browser_remote)) {
                SwitchRow(
                    tr(R.string.control_from_a_browser), ctx.s.webRemote, info = tr(R.string.play_search_and_see_the_queue),
                    changed = ctx.s.webRemote != ctx.d.webRemote,
                ) { ctx.prefs.setWebRemote(it) }
                if (ctx.s.webRemote && connect != null) BrowserRemote(connect)
            }
            Group(tr(R.string.handoff)) {
                SwitchRow(
                    tr(R.string.available_for_handoff), ctx.s.handoffAvailable, info = tr(R.string.other_devices_with_prism_on_this),
                    changed = ctx.s.handoffAvailable != ctx.d.handoffAvailable,
                ) { ctx.prefs.setHandoffAvailable(it) }
            }
            // Phone/desktop sync (plan-sync.md section Q): the phones synced with, Sync now, Pair a device, D3's switch.
            desktop.ui.sync.SyncGroup(ctx.actions.sync, ctx.s, ctx.d) { ctx.prefs.setSyncLookSettings(it) }
        }
    }
}

@Composable
private fun Devices(connect: DesktopConnect) {
    var looking by remember { mutableStateOf(false) }
    DisposableEffect(looking) {
        val look: Closeable? = if (looking) connect.look() else null
        onDispose { look?.close() }
    }
    val cast by connect.cast.state.collectAsState()
    val renderers by connect.cast.renderers.collectAsState()
    val prisms by connect.nearby.prisms.collectAsState()
    var open by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun inBackground(block: () -> Unit) { scope.launch { withContext(Dispatchers.IO) { block() } } }
    Group(tr(R.string.play_on_a_speaker_or_tv)) {
        when (val c = cast) {
            is CastState.Casting -> LinkRow(tr(R.string.stop_casting), value = c.renderer.name, action = true) { connect.cast.disconnect() }
            is CastState.Connecting -> LinkRow(c.renderer.name, value = tr(R.string.looking_on_this_network), action = true) { connect.cast.disconnect() }
            CastState.Idle -> Unit
        }
        if (!looking) {
            LinkRow(tr(R.string.d_find_devices), info = tr(R.string.d_find_devices_info), action = true) { looking = true }
        } else {
            if (renderers.isEmpty() && prisms.isEmpty()) LinkRow(tr(R.string.looking_on_this_network), action = true) {}
            for (r in renderers) {
                LinkRow(r.name, value = r.detail, action = true, enabled = (cast as? CastState.Casting)?.renderer?.id != r.id) { connect.cast.connect(r) }
            }
        }
    }
    if (looking && prisms.isNotEmpty()) Group(tr(R.string.prism_devices)) {
        for (d in prisms) {
            LinkRow(d.name, value = if (d.tv) tr(R.string.d_prism_tv) else null) { open = if (open == d.key) null else d.key }
            if (open == d.key) PrismActions(connect, d, ::inBackground)
        }
    }
}

@Composable
private fun PrismActions(connect: DesktopConnect, d: NearbyPrism, inBackground: (() -> Unit) -> Unit) {
    val busy by connect.handoff.busy.collectAsState()
    LinkRow(tr(R.string.d_move_to, d.name), value = busy, enabled = busy == null, action = true) { inBackground { connect.handoff.moveTo(d) } }
    LinkRow(tr(R.string.bring_here), enabled = busy == null, action = true) { inBackground { connect.handoff.bringFrom(d) } }
    if (d.tv) {
        LinkRow(tr(R.string.play_pause), action = true) { inBackground { connect.handoff.remote(d, RemoteKey.TOGGLE) } }
        LinkRow(tr(R.string.next_song), action = true) { inBackground { connect.handoff.remote(d, RemoteKey.NEXT) } }
        LinkRow(tr(R.string.previous_song), action = true) { inBackground { connect.handoff.remote(d, RemoteKey.PREVIOUS) } }
    }
}

@Composable
private fun BrowserRemote(connect: DesktopConnect) {
    val running by connect.webRemote.running.collectAsState()
    var tick by remember { mutableIntStateOf(0) }
    // A browser pairing (its code used, a new one made) or forgetting changes the auth: the rows follow it.
    LaunchedEffect(connect) {
        while (true) {
            delay(1_000)
            val c = connect.webRemote.auth.changes.get()
            if (c != tick) tick = c
        }
    }
    val address = connect.remoteAddress
    val line = address ?: if (running) tr(R.string.connect_to_wi_fi_to_use) else tr(R.string.couldn_t_start_try_switching_it)
    LinkRow(tr(R.string.address), value = line, action = true) { address?.let(::copy) }
    val code = remember(tick, running) { connect.webRemote.auth.code }
    LinkRow(tr(R.string.pairing_code), value = tr(R.string.one_browser_per_code, code.take(3), code.drop(3)), action = true) {
        connect.webRemote.auth.newCode(); tick = connect.webRemote.auth.changes.get()
    }
    val browsers = remember(tick, running) { connect.webRemote.auth.browsers() }
    if (browsers.isEmpty()) LinkRow(tr(R.string.cn_paired_browsers), value = tr(R.string.cn_no_browsers), action = true) {}
    for (b in browsers) LinkRow(tr(R.string.unpair, b.name), action = true) { connect.webRemote.auth.forget(b.id); tick = connect.webRemote.auth.changes.get() }
}

/**
 * Listen Together (B41): host a session phones and computers on the home network join with its code, or join one
 * (sessions show up here while "Find" looks; any can be joined by its address).
 */
@Composable
private fun Together(connect: DesktopConnect) {
    val together = connect.together
    val state by together.state.collectAsState()
    val nearby by together.nearby.collectAsState()
    var joining by remember { mutableStateOf<NearbySession?>(null) }
    var byAddress by remember { mutableStateOf(false) }
    Group(tr(R.string.listen_together)) {
        when (val s = state) {
            TogetherState.Idle -> {
                LinkRow(tr(R.string.start_a_session), info = tr(R.string.friends_on_this_wi_fi_join), action = true) { connect.inBackground { together.host() } }
                for (n in nearby) LinkRow(tr(R.string.join, n.name), value = tr(R.string.tap_to_join_with_their_code), action = true) { joining = n }
                LinkRow(tr(R.string.join_with_an_address), action = true) { byAddress = true }
            }
            is TogetherState.Joining -> LinkRow(tr(R.string.joining, s.hostName), action = true) {}
            is TogetherState.Hosting -> {
                LinkRow(tr(R.string.session_code), value = listOfNotNull(s.code, s.address).joinToString(" · "), action = true) { copy(s.code) }
                LinkRow(tr(R.string.listening_2, s.guests.size.toString()), value = s.guests.joinToString(", ").ifEmpty { tr(R.string.no_one_yet) }, action = true) {}
                SwitchRow(tr(R.string.guests_can_control_playback), s.guestsControl, info = tr(R.string.play_pause_and_skip_from_their)) { together.setGuestsControl(it) }
                LinkRow(tr(R.string.end_session), action = true) { connect.inBackground { together.leave() } }
            }
            is TogetherState.Guest -> {
                LinkRow(tr(R.string.s_session, s.hostName), value = s.now?.songs?.firstOrNull()?.title ?: tr(R.string.nothing_playing_yet), action = true) {}
                SwitchRow(tr(R.string.play_here_too), s.listenHere, info = tr(R.string.the_same_music_plays_on_this, s.hostName)) { together.setListenHere(it) }
                if (s.listenHere && !s.inSync) {
                    LinkRow(tr(R.string.out_of_step), value = tr(R.string.you_paused_or_played_something_else, s.hostName), action = true) { together.resync() }
                }
                if (s.now?.canControl == true) {
                    LinkRow(tr(R.string.play_pause), action = true) { together.control(if (s.now.playing) "pause" else "play") }
                    LinkRow(tr(R.string.next_song), action = true) { together.control("next") }
                    LinkRow(tr(R.string.previous_song), action = true) { together.control("previous") }
                }
                LinkRow(tr(R.string.leave), action = true) { connect.inBackground { together.leave() } }
            }
        }
    }
    if (joining != null || byAddress) {
        JoinDialog(together, joining) { joining = null; byAddress = false }
    }
}

@Composable
private fun JoinDialog(together: DesktopTogether, session: NearbySession?, done: () -> Unit) {
    var address by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val label = session?.name ?: tr(R.string.a_session)
    AlertDialog(
        onDismissRequest = done,
        title = { Text(if (session != null) tr(R.string.join, session.name) else tr(R.string.join_with_an_address)) },
        text = {
            Column {
                if (session == null) OutlinedTextField(address, { address = it.trim().take(60) }, label = { Text(tr(R.string.address_on_the_host_s_screen)) }, singleLine = true)
                OutlinedTextField(code, { v -> code = v.filter { it.isDigit() }.take(4) }, label = { Text(tr(R.string.session_code)) }, singleLine = true)
                problem?.let { Text(it) }
            }
        },
        confirmButton = {
            TextButton({
                val (host, port) = session?.let { it.host to it.port } ?: hostAndPort(address)
                busy = true
                scope.launch {
                    problem = together.join(host, port, code, label)
                    busy = false
                    if (problem == null) done()
                }
            }, enabled = !busy && code.length == 4 && (session != null || address.isNotBlank())) { Text(tr(R.string.join_2)) }
        },
        dismissButton = { TextButton(done) { Text(tr(R.string.cancel)) } },
    )
}

/** "192.168.1.5" or "192.168.1.5:47312", as a host's screen shows it. */
internal fun hostAndPort(typed: String): Pair<String, Int> {
    val t = typed.trim()
    val colon = t.lastIndexOf(':')
    val port = if (colon > 0) t.substring(colon + 1).toIntOrNull()?.takeIf { it in 1..65535 } else null
    return (if (port != null) t.substring(0, colon) else t) to (port ?: DesktopTogether.PORT)
}

private fun copy(text: String) {
    runCatching { java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null) }
}
