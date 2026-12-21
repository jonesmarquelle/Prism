package desktop.ui.settings.pages

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.spotify.SpotifyGuard
import com.prism.music.data.spotify.SpotifyOAuth
import com.prism.music.tr
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.spotify.DesktopSpotify
import desktop.ui.settings.Group
import desktop.ui.settings.StateLine
import kotlinx.coroutines.launch

/** Tags for tests. */
object SpotifyPageTags {
    const val ROW = "spotify_row"
    const val PAGE = "spotify_page"
    const val CLIENT_ID = "spotify_client_id"
    const val CONNECT = "spotify_connect"
    const val CANCEL = "spotify_cancel"
    const val COPY_REDIRECT = "spotify_copy_redirect"
    const val PLAYLISTS = "spotify_playlists"
    const val KEEP_IN_STEP = "spotify_keep_in_step"
    const val REFRESH = "spotify_refresh"
    const val DISCONNECT = "spotify_disconnect"
    const val DISCONNECT_YES = "spotify_disconnect_yes"
    const val MESSAGE = "spotify_message"
    // desktop/spotify-web (B7)
    const val SIGN_IN = "spotify_sign_in"
    const val SIGN_IN_GO = "spotify_sign_in_go"
    const val SIGN_IN_NOT_NOW = "spotify_sign_in_not_now"
    const val SIGN_IN_CANCEL = "spotify_sign_in_cancel"
    const val SIGN_IN_MESSAGE = "spotify_sign_in_message"
    const val LIKES = "spotify_likes"
    const val FOLLOWED_TOO = "spotify_followed_too"
    const val CANVAS = "spotify_canvas_first"
}

/** What Accounts & sharing's Spotify row says: who is connected, or how the connection stands. */
internal fun spotifyRowValue(c: DesktopSpotify.Connection): String = when (c) {
    is DesktopSpotify.Connection.Connected -> tr(R.string.spot_connected_as, c.name)
    DesktopSpotify.Connection.Waiting -> tr(R.string.spot_waiting)
    DesktopSpotify.Connection.SigningIn -> tr(R.string.spot_signin_connecting)
    DesktopSpotify.Connection.Revoked -> tr(R.string.spot_reconnect)
    else -> tr(R.string.cn_not_connected)
}

/**
 * Spotify with the listener's own developer app, as the phone's Accounts & sharing has it: not connected (or the access
 * taken back), the steps to make the app in Spotify's dashboard with the redirect address to copy, the Client ID and
 * Connect; connected, "Your playlists" and Keep in step, Refresh now, and Disconnect.
 */
@Composable
fun SpotifyPage(spotify: DesktopSpotify, copy: (String) -> Unit, openLink: (String) -> Boolean, onBack: () -> Unit) {
    val connection by spotify.connection.collectAsState()
    // The web-player sign-in isn't Spotify's official access: its own line (desktop/spotify-web).
    val subtitle = if (spotify.bySession) tr(R.string.d_spot_session_subtitle) else tr(R.string.spot_official)
    SubPageFrame(tr(R.string.spotify), subtitle, onBack, SpotifyPageTags.PAGE) {
        when (val c = connection) {
            is DesktopSpotify.Connection.Connected -> Connected(spotify, c.name)
            else -> {
                if (spotify.web != null) SignIn(spotify, c)
                SetUp(spotify, c, copy, openLink)
            }
        }
    }
}

@Composable
private fun SetUp(spotify: DesktopSpotify, connection: DesktopSpotify.Connection, copy: (String) -> Unit, openLink: (String) -> Boolean) {
    var clientId by remember { mutableStateOf(spotify.store.clientId) }
    val valid = SpotifyOAuth.validClientId(clientId)
    val reconnect = connection == DesktopSpotify.Connection.Revoked && !spotify.bySession
    Group(tr(R.string.spot_set_up), info = tr(R.string.spot_set_up_info) + "\n\n" + tr(R.string.d_spot_about)) {
        Column(Modifier.fillMaxWidth()) {
            if (reconnect) StateLine(tr(R.string.spot_revoked)) else {
                StateLine(tr(R.string.spot_intro))
                StateLine(tr(R.string.spot_premium_note))
            }
            StateLine(tr(R.string.spot_step_1))
            LinkRow(tr(R.string.spot_open_dashboard), value = DASHBOARD.removePrefix("https://"), external = true) { openLink(DASHBOARD) }
            StateLine(tr(R.string.d_spot_step_2))
            StateLine(tr(R.string.d_spot_step_3))
            LinkRow(
                tr(R.string.spot_redirect_uri), Modifier.testTag(SpotifyPageTags.COPY_REDIRECT), value = SpotifyOAuth.REDIRECT_TO_REGISTER, action = true,
            ) { copy(SpotifyOAuth.REDIRECT_TO_REGISTER) }
            StateLine(tr(R.string.d_spot_step_4))
            StateLine(tr(R.string.spot_step_5))
            StateLine(tr(R.string.d_spot_step_6))
            OutlinedTextField(
                clientId, { clientId = it.trim() }, singleLine = true,
                label = { Text(tr(R.string.spot_client_id)) },
                isError = clientId.isNotEmpty() && !valid,
                supportingText = if (clientId.isNotEmpty() && !valid) ({ Text(tr(R.string.spot_client_id_invalid)) }) else null,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag(SpotifyPageTags.CLIENT_ID),
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (connection == DesktopSpotify.Connection.Waiting) {
                    Text(tr(R.string.spot_waiting), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { spotify.cancelConnect() }, modifier = Modifier.testTag(SpotifyPageTags.CANCEL)) { Text(tr(R.string.cancel)) }
                } else {
                    Button(onClick = { spotify.connect(clientId) }, enabled = valid, modifier = Modifier.testTag(SpotifyPageTags.CONNECT)) {
                        Text(if (reconnect) tr(R.string.spot_reconnect) else tr(R.string.spot_connect))
                    }
                }
            }
            (connection as? DesktopSpotify.Connection.Failed)?.takeIf { !it.signIn }?.let { f ->
                Text(
                    f.message, Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag(SpotifyPageTags.MESSAGE),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/**
 * "Sign in to Spotify" (B7): what it gives, then "Before you sign in" (the phone's words: unofficial, against Spotify's
 * terms, read only, the sign-in kept on this computer) before Spotify's page opens in a window of its own.
 */
@Composable
private fun SignIn(spotify: DesktopSpotify, connection: DesktopSpotify.Connection) {
    var before by remember { mutableStateOf(false) }
    val ended = connection == DesktopSpotify.Connection.Revoked && spotify.bySession
    if (before) AlertDialog(
        onDismissRequest = { before = false },
        title = { Text(tr(R.string.spot_signin_before_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(
                    R.string.spot_signin_terms, R.string.spot_signin_risk, R.string.spot_signin_reads_only,
                    R.string.d_spot_signin_on_computer, R.string.d_spot_signin_window,
                ).forEach { Text(tr(it)) }
            }
        },
        confirmButton = {
            TextButton(onClick = { before = false; spotify.signIn() }, modifier = Modifier.testTag(SpotifyPageTags.SIGN_IN_GO)) { Text(tr(R.string.sign_in)) }
        },
        dismissButton = {
            TextButton(onClick = { before = false }, modifier = Modifier.testTag(SpotifyPageTags.SIGN_IN_NOT_NOW)) { Text(tr(R.string.not_now)) }
        },
    )
    Group(tr(R.string.spot_session_sign_in), info = tr(R.string.d_spot_signin_window) + "\n\n" + tr(R.string.d_spot_signin_on_computer)) {
        Column(Modifier.fillMaxWidth()) {
            if (ended) {
                StateLine(tr(R.string.spot_session_signed_out))
                StateLine(tr(R.string.spot_session_signed_out_info))
            } else {
                StateLine(tr(R.string.spot_session_sign_in_1))
                StateLine(tr(R.string.spot_session_sign_in_2))
                StateLine(tr(R.string.spot_session_sign_in_3))
            }
            if (!spotify.canSignIn) StateLine(tr(R.string.d_spot_signin_no_browser))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (connection == DesktopSpotify.Connection.SigningIn) {
                    Text(tr(R.string.d_spot_signin_waiting), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    OutlinedButton(onClick = { spotify.cancelConnect() }, modifier = Modifier.testTag(SpotifyPageTags.SIGN_IN_CANCEL)) { Text(tr(R.string.cancel)) }
                } else {
                    Button(
                        onClick = { before = true }, enabled = spotify.canSignIn && connection != DesktopSpotify.Connection.Waiting,
                        modifier = Modifier.testTag(SpotifyPageTags.SIGN_IN),
                    ) { Text(if (ended) tr(R.string.spot_session_sign_in_again) else tr(R.string.spot_session_sign_in)) }
                }
            }
            (connection as? DesktopSpotify.Connection.Failed)?.takeIf { it.signIn }?.let { f ->
                Text(
                    f.message, Modifier.padding(horizontal = 16.dp, vertical = 6.dp).testTag(SpotifyPageTags.SIGN_IN_MESSAGE),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun Connected(spotify: DesktopSpotify, name: String) {
    val o by spotify.options.collectAsState()
    val guard by spotify.guard.state.collectAsState()
    val shown by spotify.shown.collectAsState()
    val refreshing by spotify.refreshing.collectAsState()
    val scope = rememberCoroutineScope()
    var disconnecting by remember { mutableStateOf(false) }
    var forgetClientId by remember { mutableStateOf(false) }

    if (disconnecting) AlertDialog(
        onDismissRequest = { disconnecting = false },
        title = { Text(tr(R.string.spot_disconnect_title)) },
        text = {
            Column {
                Text(tr(R.string.spot_disconnect_text))
                // A Client ID exists only for your own developer app.
                if (!spotify.bySession || spotify.store.clientId.isNotBlank()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(forgetClientId, { forgetClientId = it })
                    Text(tr(R.string.spot_forget_client_id))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { disconnecting = false; scope.launch { spotify.disconnect(forgetClientId) } },
                modifier = Modifier.testTag(SpotifyPageTags.DISCONNECT_YES),
            ) { Text(tr(R.string.disconnect)) }
        },
        dismissButton = { TextButton(onClick = { disconnecting = false }) { Text(tr(R.string.cancel)) } },
    )

    Group(tr(R.string.spotify)) {
        StateLine(tr(R.string.spot_connected_as, name))
        val status = when (guard) {
            SpotifyGuard.State.OK -> if (o.playlists && shown.isNotEmpty()) tr(R.string.spot_playlists_count, shown.size) else null
            SpotifyGuard.State.NOT_ANSWERING -> tr(R.string.spot_not_answering)
            SpotifyGuard.State.PAUSED -> tr(R.string.spot_paused)
        }
        val session = spotify.bySession
        val notYours = if (o.playlists && !session) spotify.notYours else 0
        val followed = if (notYours > 0) {
            "\n\n" + tr(R.string.spot_playlists_not_yours, notYours) + "\n" + tr(R.string.spot_followed_why) + "\n" + tr(R.string.spot_followed_steps)
        } else ""
        SwitchRow(
            tr(R.string.spot_playlists), o.playlists, Modifier.testTag(SpotifyPageTags.PLAYLISTS),
            value = status ?: tr(R.string.spot_playlists_sub),
            info = if (session) tr(R.string.d_spot_session_playlists_info) else tr(R.string.spot_playlists_info) + followed,
        ) { spotify.setPlaylists(it) }
        if (session) {
            if (o.playlists) SwitchRow(
                tr(R.string.spot_session_followed_all), o.followedToo, Modifier.testTag(SpotifyPageTags.FOLLOWED_TOO),
                info = tr(R.string.d_spot_session_followed_info),
            ) { spotify.setFollowedToo(it) }
            SwitchRow(
                tr(R.string.spot_session_likes), o.likes, Modifier.testTag(SpotifyPageTags.LIKES), info = tr(R.string.d_spot_session_likes_info),
            ) { spotify.setLikes(it) }
            // Spotify's canvas (B31) is under Canvas now (Settings, Player, Canvas), as on the phone.
        }
        if (o.playlists || (session && o.likes)) {
            SwitchRow(
                tr(R.string.spot_keep_in_step), o.keepInStep, Modifier.testTag(SpotifyPageTags.KEEP_IN_STEP),
                value = tr(R.string.d_spot_keep_in_step_sub), info = tr(R.string.d_spot_keep_in_step_info),
            ) { spotify.setKeepInStep(it) }
            LinkRow(
                if (refreshing) tr(R.string.spot_refreshing) else tr(R.string.spot_refresh_now), Modifier.testTag(SpotifyPageTags.REFRESH),
                action = true, enabled = !refreshing,
            ) { spotify.refreshNow() }
        }
        if (session) {
            StateLine(tr(R.string.d_spot_session_about))
            StateLine(tr(R.string.d_spot_session_later))
        } else StateLine(tr(R.string.d_spot_later))
    }
    Group(tr(R.string.spot_connection)) {
        LinkRow(
            tr(R.string.cn_disconnect_spotify), Modifier.testTag(SpotifyPageTags.DISCONNECT), value = tr(R.string.spot_disconnect_sub), action = true,
        ) { disconnecting = true }
    }
}

/** Spotify's developer dashboard, where the listener makes their app (the phone's Spotify.DASHBOARD). */
private const val DASHBOARD = "https://developer.spotify.com/dashboard"
