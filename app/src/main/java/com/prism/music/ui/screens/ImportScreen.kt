package com.prism.music.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.prism.music.R
import com.prism.music.data.SyncState
import com.prism.music.data.imports.LibraryNews
import com.prism.music.data.imports.MatchStatus
import com.prism.music.data.imports.SpotifyLink
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Routes
import com.prism.music.ui.components.Artwork
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismOutlinedButton
import com.prism.music.ui.components.PrismSpinner
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.components.PrismTextField
import com.prism.music.ui.components.SubPage
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.text.NumberFormat

private const val TMM = "https://www.tunemymusic.com/transfer"

private fun formatCount(n: Int): String = NumberFormat.getIntegerInstance().format(n)

/** Message shown after a link-imported playlist is queued for matching. */
internal fun linkBroughtMessage(news: LibraryNews): String {
    val parts = listOfNotNull(
        news.playlists.takeIf { it > 0 }?.let { trp(R.plurals.imp_n_new_playlists, it) },
        news.playlistSongs.takeIf { it > 0 }?.let { trp(R.plurals.imp_n_playlist_songs, it) },
    )
    return when {
        parts.isEmpty() -> tr(R.string.imp_link_already_here)
        parts.size == 1 -> tr(R.string.imp_added, parts[0])
        else -> tr(R.string.imp_added, tr(R.string.imp_and, parts[0], parts[1]))
    }
}

private fun linkErrorMessage(error: SpotifyLink.Outcome.Error): String = when (error) {
    SpotifyLink.Outcome.Error.BadLink -> tr(R.string.imp_link_bad)
    is SpotifyLink.Outcome.Error.NotFoundOrPrivate -> tr(R.string.imp_link_private)
    SpotifyLink.Outcome.Error.Empty -> tr(R.string.imp_link_empty)
    is SpotifyLink.Outcome.Error.Network -> tr(R.string.imp_link_failed)
}

/**
 * Library → Import playlist. Brings public Spotify playlists straight into Prism from a link (no sign-in needed),
 * and when signed into YouTube Music also hands off to TuneMyMusic for other services.
 */
@Composable
fun ImportScreen(bottomPadding: Dp) {
    val c = LocalContainer.current
    val nav = LocalNavigator.current
    val settings = LocalAppSettings.current
    val uri = LocalUriHandler.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val scheme = MaterialTheme.colorScheme
    val sync by c.library.syncState.collectAsState()
    val statuses by c.imports.statuses.collectAsState(emptyList())
    val mobile by c.imports.matchOnMobile.collectAsState()
    val pendingLink by c.imports.pendingLink.collectAsState()

    // Public Spotify link import state.
    var linkText by rememberSaveable { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var bringing by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf<SpotifyLink.Outcome.Loaded?>(null) }
    var news by remember { mutableStateOf<LibraryNews?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var fetchJob by remember { mutableStateOf<Job?>(null) }

    fun load(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        fetchJob?.cancel()
        loaded = null
        news = null
        error = null
        message = null
        loading = true
        fetchJob = scope.launch {
            val outcome = c.imports.fetchSpotifyLink(trimmed)
            loading = false
            when (outcome) {
                is SpotifyLink.Outcome.Loaded -> {
                    loaded = outcome
                    news = c.imports.previewPlaylistLink(outcome.playlist)
                }
                is SpotifyLink.Outcome.Error -> error = linkErrorMessage(outcome)
            }
        }
    }

    // A Spotify playlist link shared to Prism from another app: pre-fill and load it once.
    LaunchedEffect(pendingLink) {
        val incoming = pendingLink ?: return@LaunchedEffect
        c.imports.pendingLink.value = null
        linkText = incoming
        load(incoming)
    }

    // Set once TuneMyMusic was opened, so coming back to Prism pulls in the new playlists.
    var opened by remember { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME && opened) { opened = false; scope.launch { c.library.sync() } }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun open(path: String) { opened = true; uri.openUri("$TMM$path") }

    SubPage(
        tr(R.string.import_playlist),
        bottomPadding,
        subtitle = tr(R.string.from_spotify_apple_music_and_more),
        horizontalPadding = 16.dp,
        spacing = 22.dp,
    ) {
        item(key = "spotify-link") {
            Group(tr(R.string.imp_link_group), info = tr(R.string.imp_link_info)) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PrismTextField(
                        value = linkText,
                        onValueChange = { linkText = it; error = null },
                        modifier = Modifier.fillMaxWidth().testTag("import-link-field"),
                        enabled = !loading && !bringing,
                        singleLine = true,
                        placeholder = { Text(tr(R.string.imp_link_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingIcon = { Icon(PrismIcons.Link, null, Modifier.size(20.dp)) },
                        trailingIcon = if (linkText.isNotEmpty() && !loading && !bringing) {
                            {
                                IconButton(onClick = { linkText = ""; loaded = null; news = null; error = null }) {
                                    Icon(PrismIcons.Close, tr(R.string.clear), Modifier.size(18.dp))
                                }
                            }
                        } else null,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { load(linkText) }),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrismButton(
                            onClick = { load(linkText) },
                            modifier = Modifier.weight(1f).testTag("import-link-load"),
                            enabled = linkText.isNotBlank() && !loading && !bringing,
                        ) { Text(tr(R.string.imp_link_load)) }
                        PrismOutlinedButton(
                            onClick = {
                                val clip = clipboard.getText()?.text?.trim().orEmpty()
                                if (clip.isNotEmpty()) {
                                    linkText = clip
                                    load(clip)
                                }
                            },
                            enabled = !loading && !bringing,
                        ) { Text(tr(R.string.imp_link_paste)) }
                    }
                    if (loading) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            PrismSpinner(Modifier.size(18.dp), stroke = 2.dp)
                            Text(
                                tr(R.string.imp_link_reading),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                    error?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = scheme.error)
                    }
                    loaded?.let { item ->
                        val previewNews = news
                        val alreadyHere = previewNews != null && previewNews.playlists == 0 && previewNews.playlistSongs == 0
                        Row(
                            Modifier.fillMaxWidth().padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Artwork(
                                url = item.coverUrl,
                                modifier = Modifier.size(56.dp),
                                placeholderIcon = PrismIcons.PlaylistAdd,
                            )
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    item.playlist.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    trp(R.plurals.n_songs, item.tracks.size),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = scheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (item.truncated) {
                            Text(
                                tr(R.string.imp_link_truncated, formatCount(item.tracks.size)),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                                modifier = Modifier.testTag("import-link-truncated"),
                            )
                        }
                        if (alreadyHere) {
                            Text(
                                tr(R.string.imp_link_already_here),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        } else if (previewNews != null && previewNews.playlists == 0 && previewNews.playlistSongs > 0) {
                            Text(
                                tr(R.string.imp_added, trp(R.plurals.imp_n_playlist_songs, previewNews.playlistSongs)),
                                style = MaterialTheme.typography.bodySmall,
                                color = scheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrismButton(
                                onClick = {
                                    if (bringing) return@PrismButton
                                    bringing = true
                                    scope.launch {
                                        val added = runCatching { c.scope.async { c.imports.bringPlaylistLink(item) }.await() }.getOrNull()
                                        bringing = false
                                        if (added != null) {
                                            loaded = null
                                            news = null
                                            linkText = ""
                                            message = linkBroughtMessage(added)
                                        } else {
                                            error = tr(R.string.imp_link_failed)
                                        }
                                    }
                                },
                                enabled = !bringing && !alreadyHere,
                                modifier = Modifier.testTag("import-link-bring"),
                            ) { Text(tr(R.string.imp_bring_it_in)) }
                            PrismTextButton(
                                onClick = { loaded = null; news = null },
                                enabled = !bringing,
                            ) { Text(tr(R.string.cancel)) }
                        }
                    }
                    message?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                    }
                }
            }
        }

        val byStatus = statuses.associate { MatchStatus.of(it.status) to it.n }
        val pending = byStatus[MatchStatus.PENDING] ?: 0
        val review = byStatus[MatchStatus.REVIEW] ?: 0
        if (pending > 0 || review > 0 || message != null && byStatus.isNotEmpty()) {
            item(key = "matching") {
                Group(tr(R.string.imp_matching)) {
                    val found = (byStatus[MatchStatus.SURE] ?: 0) + (byStatus[MatchStatus.FIXED] ?: 0)
                    Note(tr(R.string.imp_matching_line, formatCount(found), formatCount(pending), formatCount(byStatus[MatchStatus.NONE] ?: 0)))
                    if (review > 0) {
                        Item(
                            tr(R.string.imp_needs_a_look),
                            trp(R.plurals.imp_needs_a_look_count, review, formatCount(review)),
                            onClick = { nav.go(Routes.IMPORT_REVIEW) },
                        ) { Icon(PrismIcons.ChevronRight, null, tint = scheme.onSurfaceVariant) }
                    }
                    Toggle(tr(R.string.imp_match_on_mobile), tr(R.string.imp_match_on_mobile_detail), mobile) { c.imports.setMatchOnMobile(it) }
                }
            }
        }

        item(key = "tunemymusic") {
            Group(tr(R.string.imp_link_tunemymusic)) {
                if (!settings.isLoggedIn) {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            tr(R.string.imported_playlists_go_to_your_youtube),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        PrismOutlinedButton(onClick = { nav.go(Routes.LOGIN) }) {
                            Icon(PrismIcons.Login, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(tr(R.string.sign_in))
                        }
                    }
                } else {
                    Column(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            tr(R.string.tunemymusic_copies_your_playlists_liked_songs_all),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        PrismButton(onClick = { open("/spotify-to-youtube-music") }, Modifier.fillMaxWidth()) { Text(tr(R.string.from_spotify)) }
                        PrismButton(onClick = { open("/apple-music-to-youtube-music") }, Modifier.fillMaxWidth()) { Text(tr(R.string.from_apple_music)) }
                        PrismOutlinedButton(onClick = { open("") }, Modifier.fillMaxWidth()) {
                            Text(tr(R.string.from_another_service_or_a_file))
                            Spacer(Modifier.width(8.dp))
                            Icon(PrismIcons.OpenInNew, null, Modifier.size(18.dp))
                        }
                        Spacer(Modifier.size(4.dp))
                        Text(tr(R.string.how_it_works), style = MaterialTheme.typography.titleSmall)
                        Text(
                            tr(R.string.t_1_sign_in_to_spotify_or_all, settings.accountEmail.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()) + "\n" +
                                tr(R.string.t_3_when_the_transfer_finishes_come),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        PrismTextButton(onClick = { scope.launch { c.library.sync() } }, enabled = sync != SyncState.SYNCING) {
                            if (sync == SyncState.SYNCING) PrismSpinner(Modifier.size(16.dp), stroke = 2.dp)
                            else Icon(PrismIcons.Sync, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(if (sync == SyncState.SYNCING) tr(R.string.syncing) else tr(R.string.sync_library_now))
                        }
                        Text(
                            tr(R.string.tunemymusic_is_a_separate_service_not_all),
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
