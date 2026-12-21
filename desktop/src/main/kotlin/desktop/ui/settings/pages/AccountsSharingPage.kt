package desktop.ui.settings.pages

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.lastfm.LastFm
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.PickCardsRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.services.DesktopLastFm
import desktop.services.DiscordStatus
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

private fun sharedLinkLabel(youtube: Boolean): String = if (youtube) tr(R.string.youtube) else tr(R.string.youtube_music_2)

/**
 * Settings → Accounts & sharing: the YouTube Music account (opens the sign-in page), Bring your history (Spotify's data
 * download and Google Takeout), Other services (Last.fm and the Discord status, as on the phone) and Links you share.
 * Spotify (own developer app) opens its own page; Prism's own account and the Spotify sign-in wait for the desktop.
 */
object AccountsSharingPage : PageSpec {
    override val keys = listOf("share_youtube_links", "discord_presence", "playlist_mirror")

    override fun value(s: AppSettings): String = sharedLinkLabel(s.shareYoutubeLinks)

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val a = ctx.actions
        // Bring your history, in this page's place (the phone's own screen, opened from its row here).
        var bringing by remember { mutableStateOf(false) }
        val imports = a.imports
        if (bringing && imports != null) {
            BringHistoryPage(imports, onBack = { bringing = false })
            return
        }
        // Spotify with your own developer app (B6), in this page's place as Bring your history is.
        var spotifyOpen by remember { mutableStateOf(false) }
        val spotify = a.spotify
        if (spotifyOpen && spotify != null) {
            SpotifyPage(spotify, a.copy, desktop.services.DesktopServices::browse, onBack = { spotifyOpen = false })
            return
        }
        SettingsPageFrame(SettingsPage.ACCOUNTS_SHARING, ctx, keys) {
            Group(tr(R.string.accounts)) {
                LinkRow(
                    tr(R.string.youtube_music_2),
                    value = if (a.signedIn) a.accountName?.takeIf { it.isNotBlank() }?.let { tr(R.string.cn_signed_in_as, it) } ?: tr(R.string.signed_in_2)
                    else tr(R.string.tv_not_signed_in),
                    info = if (a.signedIn) tr(R.string.cn_youtube_account_info) else tr(R.string.optional_your_library_history_and_recommendation),
                ) { a.openSignIn() }
                // Sync 1b: the phone's switch, the same key: Prism's playlists kept in the YouTube account.
                SwitchRow(
                    tr(R.string.mirror_title), s.library.mirror,
                    value = if (s.library.mirror && !a.signedIn) tr(R.string.mirror_signed_out) else null,
                    info = tr(R.string.mirror_info), changed = s.library.mirror != ctx.d.library.mirror,
                ) { ctx.prefs.setPlaylistMirror(it) }
                if (imports != null) LinkRow(
                    tr(R.string.imp_title), Modifier.testTag(BringHistoryTags.OPEN), value = tr(R.string.d_imp_row_detail), info = tr(R.string.d_imp_group_info),
                ) { bringing = true }
            }
            if (a.services != null || spotify != null) Group(tr(R.string.cn_other_services)) {
                a.services?.let { services ->
                    LastFmRows(services.lastFm)
                    DiscordRow(services.discord, s.discordPresence, changed = s.discordPresence != ctx.d.discordPresence) { ctx.prefs.setDiscordPresence(it) }
                }
                if (spotify != null) {
                    val connection by spotify.connection.collectAsState()
                    LinkRow(
                        tr(R.string.spotify), Modifier.testTag(SpotifyPageTags.ROW), value = spotifyRowValue(connection), info = tr(R.string.spot_summary),
                    ) { spotifyOpen = true }
                }
            }
            Group(tr(R.string.sharing_and_links)) {
                PickCardsRow(
                    tr(R.string.links_you_share), listOf(false, true), s.shareYoutubeLinks, { sharedLinkLabel(it) },
                    info = tr(R.string.albums_have_no_page_on_youtube), changed = s.shareYoutubeLinks != ctx.d.shareYoutubeLinks, exampleScale = 1f,
                    onPick = { ctx.prefs.setShareYoutubeLinks(it) },
                ) { youtube ->
                    Column {
                        Text(
                            if (youtube) tr(R.string.youtu_be_fj9ruzimczq) else tr(R.string.music_youtube_com_watch_v_fj9ruzimczq),
                            Modifier.fillMaxWidth().padding(vertical = 10.dp), style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        )
                        Text(
                            if (youtube) tr(R.string.opens_in_youtube) else tr(R.string.opens_in_youtube_music),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Last.fm's rows, as the phone's LastFmRows: in a build without Prism's Last.fm key, a row that says so; not connected,
 * Connect (Last.fm's own page in the browser, then waiting for it); connected, scrobbling's switch with who is connected
 * and what waits to be sent, the two options, and Disconnect.
 */
@Composable
internal fun LastFmRows(lastFm: DesktopLastFm?) {
    val name = tr(R.string.d_lastfm)
    if (lastFm == null || !lastFm.client.available) {
        LinkRow(name, value = tr(R.string.this_copy_of_prism_was_built), enabled = false) {}
        return
    }
    val client = lastFm.client
    val user by client.user.collectAsState()
    val options by client.options.collectAsState()
    val waiting by client.waiting.collectAsState()
    val connecting by lastFm.connecting.collectAsState()
    val about = tr(R.string.sends_what_you_listen_to_scrobbles_all)
    val d = LastFm.Options()
    val connected = user
    if (connected == null) {
        when (connecting) {
            DesktopLastFm.Connecting.WAITING -> LinkRow(name, value = tr(R.string.d_lastfm_waiting), info = about, action = true) { lastFm.cancel() }
            else -> LinkRow(
                name, value = if (connecting == DesktopLastFm.Connecting.FAILED) tr(R.string.d_lastfm_failed) else tr(R.string.cn_not_connected),
                info = about, external = true,
            ) { lastFm.connect() }
        }
        return
    }
    SwitchRow(
        tr(R.string.last_fm_scrobbling), options.scrobble,
        value = tr(R.string.connected_as, connected) + if (waiting > 0) " " + tr(R.string.waiting_to_send, waiting).trim() else "",
        info = about, changed = options.scrobble != d.scrobble,
    ) { client.setOptions(client.options.value.copy(scrobble = it)) }
    SwitchRow(
        tr(R.string.first_artist_only), options.firstArtistOnly,
        info = tr(R.string.a_b_c_goes_to_last) + ". " + tr(R.string.last_fm_matches_one_artist_per), changed = options.firstArtistOnly != d.firstArtistOnly,
    ) { client.setOptions(client.options.value.copy(firstArtistOnly = it)) }
    SwitchRow(
        tr(R.string.love_when_i_like_a_song), options.loveOnLike,
        info = tr(R.string.liking_here_loves_it_on_last) + ". " + tr(R.string.lastfm_love_needs_pro), changed = options.loveOnLike != d.loveOnLike,
    ) { client.setOptions(client.options.value.copy(loveOnLike = it)) }
    LinkRow(tr(R.string.cn_disconnect_lastfm), info = tr(R.string.stops_scrobbling_and_forgets_the_connection), action = true) { client.signOut() }
}

/** What the Discord switch's line says: off; on, how the Discord app on this computer is answering. */
internal fun discordValue(on: Boolean, state: DiscordStatus.State, user: String?): String = when {
    !on -> tr(R.string.off)
    state == DiscordStatus.State.CONNECTED -> user?.let { tr(R.string.on_as, it) } ?: tr(R.string.on_2)
    state == DiscordStatus.State.CONNECTING -> tr(R.string.connecting_to_discord)
    state == DiscordStatus.State.NO_DISCORD -> tr(R.string.d_discord_no_app)
    else -> tr(R.string.on_2)
}

/** The Discord status's switch (the phone's "Show what you're playing on Discord"), through the Discord app here. */
@Composable
internal fun DiscordRow(discord: DiscordStatus, on: Boolean, changed: Boolean, onChange: (Boolean) -> Unit) {
    val state by discord.state.collectAsState()
    val user by discord.userName.collectAsState()
    SwitchRow(
        tr(R.string.cn_discord_show), on, value = discordValue(on, state, user), info = tr(R.string.d_discord_info),
        changed = changed, onChange = onChange,
    )
}
