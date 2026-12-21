package desktop.ui.components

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons

/**
 * Shared callbacks for song-row context / overflow menus across Search, Library, Album, Artist,
 * and Playlist screens.
 */
data class SongActions(
    val enabled: Boolean = false,
    val signedIn: Boolean = false,
    val likedIds: Set<String> = emptySet(),
    val onPlayNext: (Song) -> Unit = {},
    val onAddToQueue: (Song) -> Unit = {},
    val onToggleLike: (Song) -> Unit = {},
    val onAddToPlaylist: (Song) -> Unit = {},
    val onEditTags: ((Song) -> Unit)? = null,
    val onSignIn: () -> Unit = {},
    /** Where "Copy link" puts the song's link (the system clipboard; tests catch it). */
    val copyText: (String) -> Unit = SongLinks::toClipboard,
    /** What a song extra changed ("Cover changed"), for the window's status line. */
    val onMessage: (String) -> Unit = {},
) {
    companion object {
        val None = SongActions(enabled = false)
    }
}

/**
 * A song's link to share, as the phone's ShareLinks makes it: music.youtube.com, or with Settings → Accounts & sharing
 * → "Links you share" on YouTube ([youtube], `share_youtube_links`), a youtu.be link (the phone's `asYouTube`).
 */
object SongLinks {
    fun of(videoId: String, youtube: Boolean): String =
        if (youtube) "https://youtu.be/$videoId" else "https://music.youtube.com/watch?v=$videoId"

    fun toClipboard(text: String) {
        runCatching {
            java.awt.Toolkit.getDefaultToolkit().systemClipboard.setContents(java.awt.datatransfer.StringSelection(text), null)
        }
    }
}

/** Triggers [onClick] on a right-click (secondary mouse button press). */
fun Modifier.onSecondaryClick(onClick: () -> Unit): Modifier = pointerInput(onClick) {
    awaitPointerEventScope {
        while (true) {
            val event = awaitPointerEvent()
            if (event.type == PointerEventType.Press && event.buttons.isSecondaryPressed) {
                event.changes.forEach { it.consume() }
                onClick()
            }
        }
    }
}

/**
 * Overflow "⋮" button and anchored [DropdownMenu] for a song row.
 * Callers can also pass [expanded] / [onExpandedChange] so a right-click on the row opens the same menu.
 */
@Composable
fun SongMenuButton(
    song: Song,
    actions: SongActions,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onRemoveFromPlaylist: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** desktop/sound (B21): "Transition to the next song" in a playlist (Mix it yourself); null hides it. */
    onTransition: (() -> Unit)? = null,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val isLiked = song.id in actions.likedIds
    // Song extras (milestone 4, B12): credits, details, versions and cover, where this run has them.
    val extras = desktop.data.extras.LocalSongExtras.current
    var extraOpen by remember { mutableStateOf<desktop.ui.extras.SongExtra?>(null) }
    if (extras != null) extraOpen?.let { e -> desktop.ui.extras.SongExtraDialog(e, song, extras, actions.onMessage) { extraOpen = null } }

    Box(modifier = modifier) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(shapes.pill)
                .clickable { onExpandedChange(true) }
                .testTag("song_menu_${song.id}"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = PrismIcons.MoreVert,
                contentDescription = com.prism.music.tr(com.prism.music.R.string.d_song_menu_more_options, song.title),
                tint = colors.material.onSurfaceVariant,
                modifier = Modifier.size(16.dp),
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            modifier = Modifier.testTag("song_menu_popup_${song.id}"),
        ) {
            DropdownMenuItem(
                text = { Text(com.prism.music.tr(com.prism.music.R.string.play_next)) },
                onClick = {
                    onExpandedChange(false)
                    actions.onPlayNext(song)
                },
                modifier = Modifier.testTag("song_menu_play_next"),
            )
            DropdownMenuItem(
                text = { Text(com.prism.music.tr(com.prism.music.R.string.add_to_queue)) },
                onClick = {
                    onExpandedChange(false)
                    actions.onAddToQueue(song)
                },
                modifier = Modifier.testTag("song_menu_add_queue"),
            )
            HorizontalDivider()
            DropdownMenuItem(
                text = {
                    Text(
                        when {
                            isLiked -> com.prism.music.tr(com.prism.music.R.string.unlike)
                            else -> com.prism.music.tr(com.prism.music.R.string.widget_like)
                        },
                    )
                },
                onClick = {
                    onExpandedChange(false)
                    actions.onToggleLike(song)
                },
                modifier = Modifier.testTag("song_menu_like"),
            )
            DropdownMenuItem(
                text = {
                    Text(if (actions.signedIn) com.prism.music.tr(com.prism.music.R.string.d_song_menu_add_to_playlist_ellipsis) else com.prism.music.tr(com.prism.music.R.string.d_song_menu_sign_in_to_add))
                },
                onClick = {
                    onExpandedChange(false)
                    if (actions.signedIn) actions.onAddToPlaylist(song) else actions.onSignIn()
                },
                modifier = Modifier.testTag("song_menu_add_playlist"),
            )
            // Download, or Remove download (desktop/offline, B22).
            desktop.ui.offline.DownloadMenuItem(song) { onExpandedChange(false) }
            if (actions.onEditTags != null && com.prism.music.data.TagStore.taggable(song)) {
                DropdownMenuItem(
                    text = { Text(com.prism.music.tr(com.prism.music.R.string.tags)) },
                    onClick = {
                        onExpandedChange(false)
                        actions.onEditTags.invoke(song)
                    },
                    modifier = Modifier.testTag("song_menu_tags"),
                )
            }
            // The song's link, in Settings → Accounts & sharing's kind (YouTube Music or YouTube).
            val youtubeLinks = PrismDesktopTheme.settings.shareYoutubeLinks
            DropdownMenuItem(
                text = { Text(com.prism.music.tr(com.prism.music.R.string.copy_link)) },
                onClick = {
                    onExpandedChange(false)
                    actions.copyText(SongLinks.of(song.id, youtubeLinks))
                },
                modifier = Modifier.testTag("song_menu_copy_link"),
            )
            if (extras != null) {
                HorizontalDivider()
                val pick = extras.versions.picks.collectAsState().value[song.id]
                listOfNotNull(
                    desktop.ui.extras.SongExtra.CREDITS to com.prism.music.tr(com.prism.music.R.string.song_credits),
                    desktop.ui.extras.SongExtra.DETAILS to com.prism.music.tr(com.prism.music.R.string.song_details),
                    (desktop.ui.extras.SongExtra.VERSIONS to com.prism.music.tr(com.prism.music.R.string.play_a_different_version)).takeIf { !song.isLocal && !song.isEpisode },
                    desktop.ui.extras.SongExtra.COVER to com.prism.music.tr(com.prism.music.R.string.change_cover),
                ).forEach { (extra, label) ->
                    DropdownMenuItem(
                        text = {
                            Column {
                                Text(label)
                                // The version that plays now, under its row (the phone's menu shows it the same way).
                                if (extra == desktop.ui.extras.SongExtra.VERSIONS && pick != null && pick.label.isNotBlank()) Text(
                                    pick.label, style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        },
                        onClick = { onExpandedChange(false); extraOpen = extra },
                        modifier = Modifier.testTag("song_menu_${extra.name.lowercase()}"),
                    )
                }
            }
            if (onTransition != null) {
                DropdownMenuItem(
                    text = { Text(com.prism.music.tr(com.prism.music.R.string.transition_to_the_next_song)) },
                    onClick = { onExpandedChange(false); onTransition() },
                    modifier = Modifier.testTag("song_menu_transition"),
                )
            }
            if (onRemoveFromPlaylist != null) {
                DropdownMenuItem(
                    text = {
                        Text(if (actions.signedIn) com.prism.music.tr(com.prism.music.R.string.d_song_menu_remove_from_playlist) else com.prism.music.tr(com.prism.music.R.string.d_song_menu_sign_in_to_remove))
                    },
                    onClick = {
                        onExpandedChange(false)
                        if (actions.signedIn) onRemoveFromPlaylist() else actions.onSignIn()
                    },
                    modifier = Modifier.testTag("song_menu_remove_playlist"),
                )
            }
        }
    }
}

/** Dialog listing the user's playlists plus a "New playlist" option for adding [song]. */
@Composable
fun AddToPlaylistDialog(
    song: Song,
    playlists: List<PlaylistItem>,
    onSelectPlaylist: (PlaylistItem) -> Unit,
    onNewPlaylist: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val editablePlaylists = remember(playlists) {
        playlists.filter { it.id != "LM" && !it.isMix }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("dialog_add_to_playlist"),
        title = {
            Text(
                text = com.prism.music.tr(com.prism.music.R.string.add_to_playlist),
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = song.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.material.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(6.dp))

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(shapes.rounded(10.dp))
                        .clickable(onClick = onNewPlaylist)
                        .padding(horizontal = 10.dp, vertical = 10.dp)
                        .testTag("dialog_add_new_playlist"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = PrismIcons.Plus,
                        contentDescription = null,
                        tint = colors.material.primary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = com.prism.music.tr(com.prism.music.R.string.new_playlist),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.material.primary,
                    )
                }

                if (editablePlaylists.isEmpty()) {
                    Text(
                        text = com.prism.music.tr(com.prism.music.R.string.d_playlist_no_playlists_yet),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.material.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                } else {
                    HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
                    editablePlaylists.forEach { playlist ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(shapes.rounded(10.dp))
                                .clickable { onSelectPlaylist(playlist) }
                                .padding(horizontal = 10.dp, vertical = 8.dp)
                                .testTag("dialog_playlist_${playlist.id}"),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CoverArt(
                                thumbnail = playlist.thumbnail,
                                seedKey = playlist.id.ifBlank { playlist.title },
                                shape = shapes.playlistArt,
                                modifier = Modifier.size(32.dp),
                            )
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = playlist.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = colors.material.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (playlist.subtitle.isNotBlank()) {
                                    Text(
                                        text = playlist.subtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.material.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(com.prism.music.tr(com.prism.music.R.string.cancel))
            }
        },
    )
}

/** Dialog for creating a new playlist or renaming an existing one. */
@Composable
fun PlaylistNameDialog(
    title: String,
    confirmLabel: String,
    initialName: String = "",
    subtitle: String? = null,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var name by remember(initialName) { mutableStateOf(initialName) }
    val trimmed = name.trim()

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("dialog_playlist_name"),
        title = {
            Text(text = title, style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = PrismDesktopTheme.colors.material.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(com.prism.music.tr(com.prism.music.R.string.d_playlist_name_label)) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("dialog_playlist_name_input"),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { if (trimmed.isNotEmpty()) onConfirm(trimmed) },
                enabled = trimmed.isNotEmpty(),
                modifier = Modifier.testTag("dialog_playlist_name_confirm"),
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(com.prism.music.tr(com.prism.music.R.string.cancel))
            }
        },
    )
}

/** Confirmation dialog before deleting a playlist the user owns. */
@Composable
fun DeletePlaylistDialog(
    playlistTitle: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("dialog_delete_playlist"),
        title = {
            Text(text = com.prism.music.tr(com.prism.music.R.string.delete_playlist), style = MaterialTheme.typography.titleLarge)
        },
        text = {
            Text(
                text = com.prism.music.tr(com.prism.music.R.string.d_playlist_delete_confirm, playlistTitle),
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PrismDesktopTheme.colors.material.error,
                    contentColor = PrismDesktopTheme.colors.material.onError,
                ),
                modifier = Modifier.testTag("dialog_delete_playlist_confirm"),
            ) {
                Text(com.prism.music.tr(com.prism.music.R.string.delete))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(com.prism.music.tr(com.prism.music.R.string.cancel))
            }
        },
    )
}
