package com.prism.music.ui.player

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.prism.music.R
import com.prism.music.data.lyrics.LrclibPayload
import com.prism.music.data.lyrics.LrclibPublisher
import com.prism.music.data.lyrics.LyricsSyncSession
import com.prism.music.data.model.Song
import com.prism.music.playback.VideoSyncState
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.components.PrismButton
import com.prism.music.ui.components.PrismOutlinedButton
import com.prism.music.ui.components.PrismSlider
import com.prism.music.ui.components.PrismTextButton
import com.prism.music.ui.components.pane
import com.prism.music.ui.components.quietFill
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.MonoStyle
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.rememberHaptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat
import kotlin.math.abs

private enum class SyncStep { TAP, REVIEW }

private const val SEEK_STEP_MS = 5_000L
/**
 * Whether taps on the sync screen may stamp the playhead (1.8.9 review): only while the song being synced is the one
 * playing. After it ends and another starts, the playhead is that song's.
 */
internal fun syncTapAllowed(playingId: String?, syncedId: String): Boolean = playingId == syncedId

/** Whether closing the sync sheet would lose unsaved timings (1.8.9). */
internal fun hasUnsavedTaps(session: LyricsSyncSession, hasUnsavedChanges: Boolean): Boolean =
    hasUnsavedChanges && session.stampedCount > 0

private const val PLAY_POLL_MS = 33L
private const val PAUSED_POLL_MS = 100L

/**
 * Full-screen "Sync it yourself" editor (1.8.9, S1): plays the current song while the listener taps
 * as each line starts, then lets them shift all lines earlier/later or adjust/re-stamp individual
 * lines before saving as valid LRC on the phone.
 */
@Composable
fun LyricsSyncDialog(
    song: Song,
    lyricsState: LyricsState,
    /** When true ("Report wrong lyrics", S2), opens directly on the adjust step with existing timings kept. */
    startOnAdjust: Boolean = false,
    onDismiss: () -> Unit,
) {
    val c = LocalContainer.current
    val pc = c.player
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val publisher = remember(c.http) { LrclibPublisher(c.http) }
    // The song being synced is the one the screen opened on, for as long as it's open (1.8.9 review): when the song
    // ends and the next one starts, the taps so far stay (and are saved to this song); taps and seeks wait until this
    // song plays again, since the playhead would be another song's.
    val syncSong = remember { song }
    val syncState = remember { lyricsState }
    val playingSong by pc.currentSong.collectAsState()
    val here = syncTapAllowed(playingSong?.id, syncSong.id)
    val playingNow by pc.isPlaying.collectAsState()
    val isPlaying = playingNow && here
    val videoSync by pc.videoSync.collectAsState()
    val videoLagMs = (videoSync as? VideoSyncState.Synced)?.lagMs ?: 0L

    /** Live playback position in the song's own audio timeline (independent of any old lyric offset). */
    fun livePositionMs(): Long = (pc.position - videoLagMs).coerceAtLeast(0L)

    // Keep the screen awake while the listener taps through the song.
    DisposableEffect(Unit) {
        val prev = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = prev }
    }

    // Smooth playhead readout for the scrubber and live preview highlight.
    var positionMs by remember { mutableLongStateOf(livePositionMs()) }
    LaunchedEffect(isPlaying, videoLagMs, here) {
        while (here) {
            positionMs = livePositionMs()
            delay(if (isPlaying) PLAY_POLL_MS else PAUSED_POLL_MS)
        }
    }

    val sourceLines = remember { syncState.lines }
    val hadExistingTimings = remember(sourceLines) { sourceLines.any { !it.isGap && it.timeMs >= 0L } }
    // "Report wrong lyrics" fixes the timings it has; plain lyrics have none to fix, so they start with tapping.
    val adjustFirst = startOnAdjust && hadExistingTimings
    var session by remember { mutableStateOf(LyricsSyncSession.fromLines(sourceLines, keepTimings = adjustFirst)) }
    var step by remember { mutableStateOf(if (adjustFirst) SyncStep.REVIEW else SyncStep.TAP) }
    var totalNudgeMs by remember { mutableLongStateOf(0L) }
    var saving by remember { mutableStateOf(false) }
    var dirty by remember { mutableStateOf(false) }
    var confirmDiscard by remember { mutableStateOf(false) }
    // After saving, offer "Share to LRCLIB" on the exact saved payload (never sent until confirmed).
    var savedPayload by remember { mutableStateOf<LrclibPayload?>(null) }

    val durationMs = ((if (here) pc.duration.takeIf { it > 0L } else null) ?: (syncSong.durationSec * 1000L)).coerceAtLeast(1L)

    fun requestClose() {
        if (savedPayload == null && hasUnsavedTaps(session, dirty)) {
            confirmDiscard = true
        } else {
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = ::requestClose,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            val payloadToShare = savedPayload
            if (payloadToShare != null) {
                ShareToLrclibContent(
                    payload = payloadToShare,
                    justSaved = true,
                    onPublish = { payload, onStep -> publisher.publish(payload, onStep) },
                    onClose = onDismiss,
                )
            } else {
                LyricsSyncContent(
                    songTitle = com.prism.music.data.SongVersions.shownOf(syncSong).title,
                    songArtist = com.prism.music.data.SongVersions.shownOf(syncSong).artistText,
                    session = session,
                    step = step,
                    totalNudgeMs = totalNudgeMs,
                    hadExistingTimings = hadExistingTimings,
                    isPlaying = isPlaying,
                    canTap = here,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    saving = saving,
                    onClose = ::requestClose,
                    onTogglePlay = { if (here) pc.togglePlay() },
                    onRestart = {
                        if (here) {
                            pc.seekTo(videoLagMs.coerceAtLeast(0L))
                            positionMs = 0L
                            if (!isPlaying) pc.togglePlay()
                        }
                    },
                    onSeekBy = { delta ->
                        if (here) {
                            pc.seekBy(delta)
                            positionMs = (positionMs + delta).coerceIn(0L, durationMs)
                        }
                    },
                    onSeekTo = { target ->
                        if (here) {
                            pc.seekTo((target + videoLagMs).coerceAtLeast(0L))
                            positionMs = target.coerceIn(0L, durationMs)
                        }
                    },
                    onTapLine = tap@{
                        if (!here) return@tap
                        val now = livePositionMs()
                        val next = session.tap(now)
                        session = next
                        dirty = true
                        if (next.isComplete) step = SyncStep.REVIEW
                    },
                    onUndo = {
                        val next = session.undo()
                        session = next
                        if (next.stampedCount == 0) dirty = false
                    },
                    onOpenReview = {
                        step = SyncStep.REVIEW
                    },
                    onAdjustExisting = {
                        session = LyricsSyncSession.fromLines(sourceLines, keepTimings = true)
                        totalNudgeMs = 0L
                        dirty = false
                        step = SyncStep.REVIEW
                    },
                    onBackToTap = {
                        session = session.reset()
                        totalNudgeMs = 0L
                        dirty = false
                        step = SyncStep.TAP
                    },
                    onNudgeAll = { delta ->
                        session = session.nudgeAll(delta)
                        totalNudgeMs += delta
                        dirty = true
                    },
                    onNudgeLine = { index, delta ->
                        session = session.nudgeLine(index, delta)
                        dirty = true
                    },
                    onStampLineNow = { index ->
                        if (here) {
                            session = session.setLineTime(index, livePositionMs())
                            dirty = true
                        }
                    },
                    onSave = {
                        if (saving || !session.canSave) return@LyricsSyncContent
                        val snap = session
                        val lrc = snap.toLrc()
                        if (lrc.isBlank()) return@LyricsSyncContent
                        saving = true
                        scope.launch {
                            val ok = syncState.saveUserSynced(lrc)
                            withContext(Dispatchers.Main) {
                                if (ok) {
                                    dirty = false
                                    // Clear any old per-song timing offset so the freshly synced timestamps line up as tapped
                                    // (the offset is the playing song's: only when that is still this one).
                                    if (syncTapAllowed(pc.currentSong.value?.id, syncSong.id)) pc.setLyricOffset(0L)
                                    Toast.makeText(context, tr(R.string.sync_lyrics_saved), Toast.LENGTH_SHORT).show()
                                    val durSec = (durationMs / 1000L).toInt().takeIf { it > 0 }
                                    if (snap.allTimed) {
                                        savedPayload = LrclibPayload.from(syncSong, lrc, durationSecOverride = durSec)
                                        saving = false
                                    } else {
                                        saving = false
                                        onDismiss()
                                    }
                                } else {
                                    Toast.makeText(context, tr(R.string.sync_lyrics_save_failed), Toast.LENGTH_SHORT).show()
                                    saving = false
                                }
                            }
                        }
                    },
                )
            }
        }
        if (confirmDiscard) {
            AlertDialog(
                onDismissRequest = { confirmDiscard = false },
                title = { Text(tr(R.string.sync_lyrics_discard_title)) },
                confirmButton = {
                    PrismTextButton(onClick = {
                        confirmDiscard = false
                        onDismiss()
                    }) { Text(tr(R.string.sync_lyrics_discard)) }
                },
                dismissButton = {
                    PrismTextButton(onClick = { confirmDiscard = false }) { Text(tr(R.string.sync_lyrics_keep_timing)) }
                },
            )
        }
    }
}

@Composable
private fun LyricsSyncContent(
    songTitle: String,
    songArtist: String,
    session: LyricsSyncSession,
    step: SyncStep,
    totalNudgeMs: Long,
    hadExistingTimings: Boolean,
    isPlaying: Boolean,
    /** False while another song plays: taps wait for this song to play again. */
    canTap: Boolean = true,
    positionMs: Long,
    durationMs: Long,
    saving: Boolean,
    onClose: () -> Unit,
    onTogglePlay: () -> Unit,
    onRestart: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
    onTapLine: () -> Unit,
    onUndo: () -> Unit,
    onOpenReview: () -> Unit,
    onAdjustExisting: () -> Unit,
    onBackToTap: () -> Unit,
    onNudgeAll: (Long) -> Unit,
    onNudgeLine: (Int, Long) -> Unit,
    onStampLineNow: (Int) -> Unit,
    onSave: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = rememberHaptics()

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("lyricsSyncScreen"),
    ) {
        // ---- Top bar
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose) {
                Icon(PrismIcons.Close, tr(R.string.close), tint = scheme.onSurface)
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(tr(R.string.sync_lyrics_title), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (songArtist.isBlank()) songTitle else "$songTitle · $songArtist",
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            when (step) {
                SyncStep.TAP -> when {
                    session.canSave -> PrismTextButton(onClick = onOpenReview) { Text(tr(R.string.sync_lyrics_review)) }
                    hadExistingTimings -> PrismTextButton(onClick = onAdjustExisting) { Text(tr(R.string.sync_lyrics_adjust_existing)) }
                }
                SyncStep.REVIEW -> PrismTextButton(onClick = onBackToTap) { Text(tr(R.string.sync_lyrics_re_tap)) }
            }
        }

        // ---- Playback deck (always available so the listener can play, pause, rewind or restart smoothly)
        PlaybackBar(
            isPlaying = isPlaying,
            positionMs = positionMs,
            durationMs = durationMs,
            onTogglePlay = { haptics.tick(); onTogglePlay() },
            onRestart = { haptics.tick(); onRestart() },
            onSeekBy = { haptics.tick(); onSeekBy(it) },
            onSeekTo = onSeekTo,
        )

        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))

        // ---- Main step body
        when (step) {
            SyncStep.TAP -> TapStepBody(
                session = session,
                canTap = canTap,
                onTapLine = { haptics.click(); onTapLine() },
                onUndo = { haptics.tick(); onUndo() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            SyncStep.REVIEW -> ReviewStepBody(
                session = session,
                totalNudgeMs = totalNudgeMs,
                positionMs = positionMs,
                saving = saving,
                onNudgeAll = { haptics.tick(); onNudgeAll(it) },
                onNudgeLine = { i, d -> haptics.tick(); onNudgeLine(i, d) },
                onStampLineNow = { i -> haptics.click(); onStampLineNow(i) },
                onPlayLine = { ms -> haptics.tick(); onSeekTo(ms); if (!isPlaying) onTogglePlay() },
                onSave = { haptics.click(); onSave() },
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun PlaybackBar(
    isPlaying: Boolean,
    positionMs: Long,
    durationMs: Long,
    onTogglePlay: () -> Unit,
    onRestart: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onSeekTo: (Long) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        val fraction = (positionMs.toFloat() / durationMs.coerceAtLeast(1L)).coerceIn(0f, 1f)
        PrismSlider(
            value = fraction,
            onValueChange = { onSeekTo((it * durationMs).toLong()) },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                LyricsSyncSession.formatDisplayTime(positionMs),
                style = MonoStyle,
                color = scheme.onSurfaceVariant,
            )
            Text(
                formatTime(durationMs),
                style = MonoStyle,
                color = scheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TransportChip(PrismIcons.Refresh, tr(R.string.sync_lyrics_restart), onClick = onRestart)
            TransportChip(PrismIcons.Backward, tr(R.string.sync_lyrics_rewind), label = "−5s", onClick = { onSeekBy(-SEEK_STEP_MS) })
            Box(
                Modifier
                    .size(50.dp)
                    .clip(CircleShape)
                    .background(scheme.onSurface)
                    .clickable(onClickLabel = if (isPlaying) tr(R.string.widget_pause) else tr(R.string.widget_play), onClick = onTogglePlay)
                    .testTag("syncPlayPause"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (isPlaying) PrismIcons.Pause else PrismIcons.Play,
                    contentDescription = if (isPlaying) tr(R.string.widget_pause) else tr(R.string.widget_play),
                    tint = scheme.surface,
                    modifier = Modifier.size(24.dp),
                )
            }
            TransportChip(PrismIcons.Forward, tr(R.string.sync_lyrics_forward), label = "+5s", onClick = { onSeekBy(SEEK_STEP_MS) })
        }
    }
}

@Composable
private fun TransportChip(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    label: String? = null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp)
            .clip(CircleShape)
            .background(quietFill())
            .clickable(onClickLabel = description, onClick = onClick)
            .padding(horizontal = if (label == null) 12.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
    ) {
        Icon(icon, description, Modifier.size(18.dp), tint = scheme.onSurface)
        if (label != null) Text(label, style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
    }
}

@Composable
private fun TapStepBody(
    session: LyricsSyncSession,
    canTap: Boolean,
    onTapLine: () -> Unit,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val listState = rememberLazyListState()

    // Keep the next line to stamp comfortably visible near the top-middle as the listener taps through.
    LaunchedEffect(session.cursor) {
        if (session.lines.isNotEmpty()) {
            val target = (session.cursor - 1).coerceIn(0, session.lines.lastIndex)
            listState.animateScrollToItem(target)
        }
    }

    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                tr(R.string.sync_lyrics_progress, session.stampedCount, session.total),
                style = MaterialTheme.typography.labelLarge,
                color = scheme.primary,
            )
            Spacer(Modifier.width(10.dp))
            if (session.stampedCount == 0) {
                Text(
                    tr(R.string.sync_lyrics_tap_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = scheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(session.lines) { index, line ->
                val isCurrent = index == session.cursor
                val isStamped = line.timeMs != null
                val shape = RoundedCornerShape(14.dp)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(shape)
                        .background(
                            when {
                                isCurrent -> scheme.primary.copy(alpha = 0.14f)
                                isStamped -> scheme.surfaceContainerLow
                                else -> Color.Transparent
                            },
                        )
                        .then(if (isCurrent) Modifier.border(1.5.dp, scheme.primary.copy(alpha = 0.65f), shape) else Modifier)
                        .padding(horizontal = 14.dp, vertical = if (isCurrent) 14.dp else 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        line.timeMs?.let { LyricsSyncSession.formatDisplayTime(it) } ?: "—:—",
                        style = MonoStyle,
                        color = when {
                            isCurrent -> scheme.primary
                            isStamped -> scheme.onSurfaceVariant
                            else -> scheme.onSurfaceVariant.copy(alpha = 0.4f)
                        },
                        modifier = Modifier.width(66.dp),
                    )
                    Text(
                        line.text,
                        style = if (isCurrent) MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                        else MaterialTheme.typography.bodyLarge,
                        color = when {
                            isCurrent -> scheme.onSurface
                            isStamped -> scheme.onSurface.copy(alpha = 0.65f)
                            else -> scheme.onSurface.copy(alpha = 0.55f)
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        // ---- Fixed bottom dock: Undo + large Tap button
        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PrismOutlinedButton(
                onClick = onUndo,
                enabled = session.canUndo,
                modifier = Modifier.height(56.dp).testTag("syncUndoButton"),
                contentPadding = PaddingValues(horizontal = 18.dp),
            ) {
                Icon(PrismIcons.Undo, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(tr(R.string.undo))
            }
            val isLast = session.cursor == session.lines.lastIndex
            PrismButton(
                onClick = onTapLine,
                enabled = canTap && !session.isComplete,
                modifier = Modifier.weight(1f).height(56.dp).testTag("syncTapButton"),
            ) {
                Text(
                    if (isLast) tr(R.string.sync_lyrics_tap_last) else tr(R.string.sync_lyrics_tap_line),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ReviewStepBody(
    session: LyricsSyncSession,
    totalNudgeMs: Long,
    positionMs: Long,
    saving: Boolean,
    onNudgeAll: (Long) -> Unit,
    onNudgeLine: (Int, Long) -> Unit,
    onStampLineNow: (Int) -> Unit,
    onPlayLine: (Long) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val ui = LocalUi.current
    var selectedIndex by remember { mutableIntStateOf(-1) }

    // Highlight the line playing right now so the listener can verify their sync live.
    val playingIndex = remember(session.lines, positionMs) {
        var idx = -1
        for (i in session.lines.indices) {
            val t = session.lines[i].timeMs ?: continue
            if (t <= positionMs) idx = i
        }
        idx
    }

    fun fmtSigned(ms: Long): String {
        val sign = if (ms > 0) "+" else if (ms < 0) "−" else ""
        return sign + "%.2f s".format(java.util.Locale.ROOT, abs(ms) / 1000f)
    }

    Column(modifier) {
        // ---- Global nudge card
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .pane(ui.card, scheme.surfaceContainerHigh)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(tr(R.string.sync_lyrics_nudge_all), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                if (totalNudgeMs != 0L) {
                    Text(
                        tr(R.string.sync_lyrics_nudge_by, fmtSigned(totalNudgeMs)),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.primary,
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(-500L to "−0.5 s", -250L to "−0.25 s", 250L to "+0.25 s", 500L to "+0.5 s").forEach { (delta, label) ->
                    Box(
                        Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp)
                            .clip(RoundedCornerShape(50))
                            .background(quietFill())
                            .clickable { onNudgeAll(delta) }
                            .padding(vertical = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(label, style = MaterialTheme.typography.labelLarge, color = scheme.onSurface)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 4.dp, start = 4.dp, end = 4.dp)) {
                Text(tr(R.string.earlier), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                Text(tr(R.string.later), style = MaterialTheme.typography.labelSmall, color = scheme.onSurfaceVariant)
            }
        }

        if (session.untimedCount > 0) {
            Text(
                trp(R.plurals.sync_lyrics_untimed_lines, session.untimedCount),
                style = MaterialTheme.typography.bodySmall,
                color = scheme.primary,
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = 4.dp)
                    .testTag("syncUntimedNotice"),
            )
        }

        Text(
            tr(R.string.sync_lyrics_tap_line_to_adjust),
            style = MaterialTheme.typography.bodySmall,
            color = scheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        // ---- Line-by-line review & single-line adjustment list
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            itemsIndexed(session.lines) { index, line ->
                val isSelected = index == selectedIndex
                val isPlayingLine = index == playingIndex
                val shape = RoundedCornerShape(14.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(shape)
                        .background(
                            when {
                                isSelected -> scheme.primary.copy(alpha = 0.13f)
                                isPlayingLine -> scheme.surfaceContainerHigh
                                else -> scheme.surfaceContainerLow
                            },
                        )
                        .then(if (isSelected) Modifier.border(1.dp, scheme.primary.copy(alpha = 0.55f), shape) else Modifier)
                        .clickable {
                            selectedIndex = if (isSelected) -1 else index
                            line.timeMs?.let(onPlayLine)
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            line.timeMs?.let { LyricsSyncSession.formatDisplayTime(it) } ?: "—:—",
                            style = MonoStyle,
                            color = if (isPlayingLine || isSelected) scheme.primary else scheme.onSurfaceVariant,
                            modifier = Modifier.width(66.dp),
                        )
                        Text(
                            line.text,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontWeight = if (isPlayingLine) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = scheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        if (line.timeMs != null) {
                            IconButton(
                                onClick = { onPlayLine(line.timeMs!!) },
                                modifier = Modifier.size(48.dp),
                            ) {
                                Icon(PrismIcons.Play, tr(R.string.sync_lyrics_play_line), Modifier.size(16.dp), tint = scheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (isSelected) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            listOf(-250L to "−0.25", -100L to "−0.1", 100L to "+0.1", 250L to "+0.25").forEach { (delta, label) ->
                                Box(
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .clip(RoundedCornerShape(50))
                                        .background(quietFill())
                                        .clickable { onNudgeLine(index, delta) }
                                        .padding(horizontal = 10.dp, vertical = 7.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurface)
                                }
                            }
                            Box(
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .clip(RoundedCornerShape(50))
                                    .background(scheme.primary.copy(alpha = 0.2f))
                                    .clickable { onStampLineNow(index) }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(tr(R.string.sync_lyrics_stamp_now), style = MaterialTheme.typography.labelMedium, color = scheme.primary)
                            }
                        }
                    }
                }
            }
        }

        // ---- Fixed bottom Save button
        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.End,
        ) {
            PrismButton(
                onClick = onSave,
                enabled = session.canSave && !saving,
                modifier = Modifier.fillMaxWidth().height(52.dp).testTag("syncSaveButton"),
            ) {
                Text(tr(R.string.save), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

/**
 * Full-screen confirmation and progress dialog for "Share to LRCLIB" (1.8.9, S2).
 *
 * Always asks before sending and shows every field in [LrclibPayload]. Never sends without an
 * explicit tap on "Share to LRCLIB", supports cancelling during the proof-of-work solve, and
 * keeps the phone's saved lyrics untouched if sending fails.
 */
@Composable
fun ShareToLrclibDialog(
    song: Song,
    syncedLrc: String,
    durationSecOverride: Int? = null,
    onDismiss: () -> Unit,
) {
    val c = LocalContainer.current
    val publisher = remember(c.http) { LrclibPublisher(c.http) }
    val payload = remember(song, syncedLrc, durationSecOverride) {
        LrclibPayload.from(song, syncedLrc, durationSecOverride)
    }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            ShareToLrclibContent(
                payload = payload,
                justSaved = false,
                onPublish = { p, onStep -> publisher.publish(p, onStep) },
                onClose = onDismiss,
            )
        }
    }
}

private sealed interface ShareUiState {
    data object Confirm : ShareUiState
    data class Sending(val step: LrclibPublisher.Step) : ShareUiState
    data object Done : ShareUiState
    data class Failed(val reason: String?) : ShareUiState
}

@Composable
internal fun ShareToLrclibContent(
    payload: LrclibPayload,
    justSaved: Boolean,
    onPublish: suspend (LrclibPayload, (LrclibPublisher.Step) -> Unit) -> LrclibPublisher.Result,
    onClose: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val ui = LocalUi.current
    val haptics = rememberHaptics()
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<ShareUiState>(ShareUiState.Confirm) }
    var sendJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose { sendJob?.cancel() }
    }

    fun startSend() {
        if (!payload.canPublish || state is ShareUiState.Sending) return
        sendJob?.cancel()
        state = ShareUiState.Sending(LrclibPublisher.Step.RequestingChallenge)
        sendJob = scope.launch {
            val result = try {
                onPublish(payload) { step ->
                    state = ShareUiState.Sending(step)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                LrclibPublisher.Result.Failed(e.message)
            }
            state = when (result) {
                LrclibPublisher.Result.Published -> ShareUiState.Done
                is LrclibPublisher.Result.Failed -> ShareUiState.Failed(result.reason)
            }
        }
    }

    fun cancelSend() {
        sendJob?.cancel()
        sendJob = null
        state = ShareUiState.Confirm
    }

    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .testTag("lrclibShareScreen"),
    ) {
        // ---- Top bar
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = {
                sendJob?.cancel()
                onClose()
            }) {
                Icon(PrismIcons.Close, tr(R.string.close), tint = scheme.onSurface)
            }
            Text(
                tr(R.string.share_to_lrclib),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            )
        }

        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))

        // ---- Body
        when (val s = state) {
            ShareUiState.Confirm -> {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (justSaved) {
                        Text(
                            tr(R.string.lrclib_share_saved_note),
                            style = MaterialTheme.typography.bodyLarge,
                            color = scheme.onSurface,
                        )
                    }
                    Text(
                        tr(R.string.lrclib_share_intro),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurfaceVariant,
                    )
                    if (!payload.canPublish) {
                        Text(
                            tr(R.string.lrclib_missing_info),
                            style = MaterialTheme.typography.bodyMedium,
                            color = scheme.error,
                        )
                    }
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .pane(ui.card, scheme.surfaceContainerHigh)
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            tr(R.string.lrclib_share_what_sent),
                            style = MaterialTheme.typography.titleSmall,
                            color = scheme.onSurface,
                        )
                        PayloadRow(tr(R.string.lrclib_field_title), payload.trackName.ifBlank { tr(R.string.none) })
                        PayloadRow(tr(R.string.lrclib_field_artist), payload.artistName.ifBlank { tr(R.string.none) })
                        PayloadRow(tr(R.string.lrclib_field_album), payload.albumName.ifBlank { tr(R.string.none) })
                        PayloadRow(tr(R.string.lrclib_field_length), tr(R.string.lrclib_field_length_sec, payload.duration))
                        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
                        Text(
                            tr(R.string.lrclib_field_synced),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        Text(
                            formatLrclibPreview(payload.syncedLyrics),
                            style = MonoStyle,
                            color = scheme.onSurface,
                            modifier = Modifier.testTag("lrclibPreviewSynced"),
                        )
                        HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
                        Text(
                            tr(R.string.lrclib_field_plain),
                            style = MaterialTheme.typography.labelMedium,
                            color = scheme.onSurfaceVariant,
                        )
                        Text(
                            payload.plainLyrics,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurface,
                            modifier = Modifier.testTag("lrclibPreviewPlain"),
                        )
                    }
                }
                HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PrismOutlinedButton(
                        onClick = { haptics.tick(); onClose() },
                        modifier = Modifier.height(52.dp).testTag("lrclibCancelButton"),
                    ) {
                        Text(tr(R.string.not_now))
                    }
                    PrismButton(
                        onClick = { haptics.click(); startSend() },
                        enabled = payload.canPublish,
                        modifier = Modifier.weight(1f).height(52.dp).testTag("lrclibConfirmButton"),
                    ) {
                        Text(tr(R.string.share_to_lrclib), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold))
                    }
                }
            }

            is ShareUiState.Sending -> {
                val progressText = when (val step = s.step) {
                    LrclibPublisher.Step.RequestingChallenge -> tr(R.string.lrclib_requesting)
                    is LrclibPublisher.Step.Solving ->
                        if (step.attempts > 0L) tr(R.string.lrclib_solving_tries, NumberFormat.getIntegerInstance().format(step.attempts))
                        else tr(R.string.lrclib_solving)
                    LrclibPublisher.Step.Publishing -> tr(R.string.lrclib_publishing)
                }
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(36.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(
                        progressText,
                        style = MaterialTheme.typography.bodyLarge,
                        color = scheme.onSurface,
                        modifier = Modifier.testTag("lrclibProgressText"),
                    )
                }
                HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    PrismOutlinedButton(
                        onClick = { haptics.tick(); cancelSend() },
                        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("lrclibStopButton"),
                    ) {
                        Text(tr(R.string.cancel))
                    }
                }
            }

            ShareUiState.Done -> {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(PrismIcons.CheckCircle, null, Modifier.size(44.dp), tint = scheme.primary)
                    Spacer(Modifier.height(14.dp))
                    Text(
                        tr(R.string.lrclib_shared),
                        style = MaterialTheme.typography.titleMedium,
                        color = scheme.onSurface,
                        modifier = Modifier.testTag("lrclibDoneText"),
                    )
                }
                HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                ) {
                    PrismButton(
                        onClick = { haptics.tick(); onClose() },
                        modifier = Modifier.fillMaxWidth().height(52.dp).testTag("lrclibDoneButton"),
                    ) {
                        Text(tr(R.string.done))
                    }
                }
            }

            is ShareUiState.Failed -> {
                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        tr(R.string.lrclib_share_failed),
                        style = MaterialTheme.typography.titleMedium,
                        color = scheme.error,
                        modifier = Modifier.testTag("lrclibFailedText"),
                    )
                    if (!s.reason.isNullOrBlank()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            s.reason,
                            style = MaterialTheme.typography.bodySmall,
                            color = scheme.onSurfaceVariant,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        tr(R.string.lrclib_share_failed_kept),
                        style = MaterialTheme.typography.bodyMedium,
                        color = scheme.onSurface,
                        modifier = Modifier.testTag("lrclibKeptText"),
                    )
                }
                HorizontalDivider(color = scheme.onSurface.copy(alpha = 0.08f))
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PrismOutlinedButton(
                        onClick = { haptics.tick(); onClose() },
                        modifier = Modifier.height(52.dp),
                    ) {
                        Text(tr(R.string.close))
                    }
                    PrismButton(
                        onClick = { haptics.click(); startSend() },
                        modifier = Modifier.weight(1f).height(52.dp).testTag("lrclibRetryButton"),
                    ) {
                        Text(tr(R.string.try_again))
                    }
                }
            }
        }
    }
}

private val LRC_PREVIEW_LINE = Regex("""^(\[\d{2,}:\d{2}(?:\.\d{1,3})?\])(.*)$""")

/**
 * Formats synced LRC text for display in the Share to LRCLIB preview so leading `[mm:ss.xx]` timestamps stay at the
 * start of each line even when the lyric text is right-to-left (Arabic, Hebrew). Never used for the published payload.
 */
internal fun formatLrclibPreview(syncedLrc: String): String =
    syncedLrc.lineSequence().joinToString("\n") { line ->
        val m = LRC_PREVIEW_LINE.matchEntire(line) ?: return@joinToString line
        "\u200E\u2066${m.groupValues[1]}\u2069${m.groupValues[2]}"
    }

@Composable
private fun PayloadRow(label: String, value: String) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant, modifier = Modifier.width(84.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurface, modifier = Modifier.weight(1f))
    }
}
