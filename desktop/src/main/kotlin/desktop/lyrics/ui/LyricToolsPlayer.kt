package desktop.lyrics.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.MenuAction
import com.prism.music.ui.player.LyricsState
import desktop.lyrics.LrclibPayload
import desktop.lyrics.LyricTools
import desktop.player.PlayerState
import desktop.ui.components.SongLinks
import desktop.ui.lyrics.PlayerLyrics

/** Which of the full player's lyric tools is open: the sync editor (for the song it opened on), LRCLIB, the song's card. */
class LyricToolsState {
    /** The sync editor's song, lyrics and their state while it is open; null: closed. */
    var sync by mutableStateOf<SyncOpen?>(null)
    var lrclib by mutableStateOf<LrclibPayload?>(null)
    var shareOpen by mutableStateOf(false)
}

/** The sync editor opened on [song] (it keeps syncing that song if another starts), [adjust]: its timings kept to fix. */
data class SyncOpen(val song: Song, val lines: List<LyricLine>, val state: LyricsState, val adjust: Boolean)

@Composable
fun rememberLyricToolsState(): LyricToolsState = remember { LyricToolsState() }

/**
 * The ⋯ menu's lyric actions the desktop has (the phone's PlayerOptions): "Sync these lyrics" and "Report wrong lyrics"
 * while the song has lyrics, "Share to LRCLIB" while it plays lyrics you synced. None without [tools].
 */
fun lyricToolActions(st: LyricToolsState, tools: LyricTools?, song: Song?, lyrics: PlayerLyrics, durationMs: Long = 0L): Map<MenuAction, () -> Unit> = buildMap {
    if (tools == null || song == null) return@buildMap
    val ls = lyrics.state ?: return@buildMap
    val lines = ls.lyrics?.lines.orEmpty()
    if (lines.any { !it.isGap && it.text.isNotBlank() }) {
        put(MenuAction.SYNC_LYRICS) { st.sync = SyncOpen(song, lines, ls, adjust = false) }
        put(MenuAction.REPORT_WRONG_LYRICS) { st.sync = SyncOpen(song, lines, ls, adjust = true) }
    }
    if (tools.publish != null && ls.source == LyricsSource.USER) {
        tools.userLyrics?.get(song.id)?.let { lrc ->
            put(MenuAction.SHARE_LYRICS_LRCLIB) { st.lrclib = LrclibPayload.from(song, lrc, (durationMs / 1000L).toInt().takeIf { it > 0 }) }
        }
    }
}

/** The windows and the dialog the lyric tools open, over the full player. */
@Composable
fun LyricToolsWindows(
    st: LyricToolsState,
    tools: LyricTools?,
    song: Song?,
    state: PlayerState,
    positionNow: () -> Long,
    onTogglePlay: () -> Unit,
    onSeek: (Long) -> Unit,
    youtubeLinks: Boolean,
) {
    if (tools == null) return
    val now by rememberUpdatedState(state)
    val latestPos by rememberUpdatedState(positionNow)
    val latestToggle by rememberUpdatedState(onTogglePlay)
    val latestSeek by rememberUpdatedState(onSeek)
    st.sync?.let { open ->
        val player = remember(open) {
            SyncPlayer(
                playingId = { now.current?.id }, playing = { now.playing }, positionNow = { latestPos() },
                durationMs = { now.durationMs }, togglePlay = { latestToggle() }, seekTo = { latestSeek(it) },
            )
        }
        LyricsSyncWindow(
            open.song, open.lines, player,
            onSave = { lrc -> open.state.saveUserSynced(lrc) },
            onPublish = tools.publish, startOnAdjust = open.adjust, onClose = { st.sync = null },
        )
    }
    val publish = tools.publish
    st.lrclib?.let { payload -> if (publish != null) LrclibWindow(payload, publish) { st.lrclib = null } }
    if (st.shareOpen && song != null) SongShareDialog(
        song, SongLinks.of(song.id, youtubeLinks), youtubeLinks, tools.cover, SongLinks::toClipboard, onDismiss = { st.shareOpen = false },
    )
}
