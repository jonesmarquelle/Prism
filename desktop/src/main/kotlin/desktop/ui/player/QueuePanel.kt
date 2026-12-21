package desktop.ui.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.data.model.songCount
import com.prism.music.tr
import com.prism.music.ui.theme.LocalAppSettings
import desktop.ui.components.CoverArt
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import kotlin.math.roundToInt

/** How a queue's rows group under the headings: what's played, what plays now, and what's to come. */
data class QueueSections(val played: List<Int>, val now: Int?, val upcoming: List<Int>) {
    companion object {
        fun of(size: Int, current: Int): QueueSections {
            val now = current.takeIf { it in 0 until size }
            val cut = now ?: -1
            return QueueSections((0 until size).filter { it < cut }, now, (0 until size).filter { it > cut })
        }
    }
}

/** Where a dragged row may land: played songs only among themselves (with "Move songs you've played"), the rest after the song playing. */
fun queueDropTarget(from: Int, wanted: Int, size: Int, current: Int): Int {
    val last = size - 1
    return if (current in 0..last && from < current) wanted.coerceIn(0, current - 1)
    else wanted.coerceIn(if (current in 0..last) current + 1 else 0, last)
}

/** How many songs are still to come and how long they last ("4 songs · 13 min"), the phone's QueueEdit.summary. */
fun queueSummary(songs: List<Song>): String? {
    if (songs.isEmpty()) return null
    val count = songCount(songs.size)
    val minutes = songs.sumOf { it.durationSec.coerceAtLeast(0).toLong() } / 60
    if (minutes < 1) return count
    val h = minutes / 60
    val m = minutes % 60
    return "$count · " + if (h > 0) tr(R.string.hr_min, h, m) else tr(R.string.min, m)
}

/**
 * Up next in the full player's side panel, as Settings → Player → In the queue sets it: Played / Now playing / Next in
 * queue headings, each song's length (and the time still to come), songs already played that can be dragged among
 * themselves, and "Tidier queue" (no × on each row: it shows on the row under the mouse only).
 */
@Composable
fun QueuePanel(
    queue: List<Song>,
    currentIndex: Int,
    onSkipTo: (Int) -> Unit,
    onRemoveAt: (Int) -> Unit,
    onMove: (Int, Int) -> Unit,
    modifier: Modifier = Modifier,
    /** The queue places of Smart Shuffle's picks: each marked "✦ Pick", as on the phone. */
    smartPicks: Set<Int> = emptySet(),
    /** DJ mode's switch, its line and its flow, as on the phone's queue (desktop/sound, B20); null hides them. */
    dj: QueueDj? = null,
) {
    val colors = PrismDesktopTheme.colors
    val view = LocalAppSettings.current.view
    if (queue.isEmpty()) {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(tr(R.string.d_player_queue_empty), style = MaterialTheme.typography.bodySmall, color = colors.fullPlayerMuted)
        }
        return
    }
    val rowHeightPx = with(LocalDensity.current) { 58.dp.toPx() }
    var draggingIndex by remember { mutableStateOf<Int?>(null) }
    var dragOffsetY by remember { mutableFloatStateOf(0f) }
    val sections = QueueSections.of(queue.size, currentIndex)

    Column(modifier) {
        dj?.let { DjRow(it) }
        if (view.queueLengths) queueSummary(sections.upcoming.map { queue[it] })?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = colors.fullPlayerMuted, maxLines = 1, modifier = Modifier.padding(bottom = 6.dp).testTag("queue_summary"))
        }
        LazyColumn(Modifier.fillMaxSize().testTag("queue_list"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            fun heading(key: String, text: String) = item(key = "h-$key") {
                Text(
                    text, style = MaterialTheme.typography.labelMedium, color = colors.fullPlayerMuted,
                    modifier = Modifier.padding(top = 8.dp, bottom = 2.dp).testTag("queue_heading_$key"),
                )
            }
            fun rows(indexes: List<Int>, played: Boolean) = items(indexes, key = { "${queue[it].id}_$it" }) { index ->
                val canDrag = !played || view.queuePlayedMoves
                QueueRow(
                    song = queue[index], index = index, current = index == currentIndex, played = played,
                    dragging = draggingIndex == index, dragOffsetY = if (draggingIndex == index) dragOffsetY else 0f,
                    showLength = view.queueLengths, tidy = view.queueTidy, pick = index in smartPicks,
                    onClick = { onSkipTo(index) }, onRemove = if (index == currentIndex) null else ({ onRemoveAt(index) }),
                    dragHandle = if (!canDrag || index == currentIndex) null else Modifier.pointerInput(index, queue.size, currentIndex) {
                        detectDragGestures(
                            onDragStart = { draggingIndex = index; dragOffsetY = 0f },
                            onDragEnd = {
                                draggingIndex?.let { from ->
                                    val target = queueDropTarget(from, from + (dragOffsetY / rowHeightPx).roundToInt(), queue.size, currentIndex)
                                    if (target != from) onMove(from, target)
                                }
                                draggingIndex = null; dragOffsetY = 0f
                            },
                            onDragCancel = { draggingIndex = null; dragOffsetY = 0f },
                            onDrag = { change, amount -> change.consume(); dragOffsetY += amount.y },
                        )
                    },
                )
            }
            if (sections.played.isNotEmpty()) {
                if (view.queueHeadings) heading("played", tr(R.string.played))
                rows(sections.played, played = true)
            }
            sections.now?.let {
                if (view.queueHeadings) heading("now", tr(R.string.now_playing))
                rows(listOf(it), played = false)
            }
            if (sections.upcoming.isNotEmpty()) {
                if (view.queueHeadings) heading("next", tr(R.string.next_in_queue))
                rows(sections.upcoming, played = false)
            }
        }
    }
}

@Composable
private fun QueueRow(
    song: Song,
    index: Int,
    current: Boolean,
    played: Boolean,
    dragging: Boolean,
    dragOffsetY: Float,
    showLength: Boolean,
    tidy: Boolean,
    pick: Boolean = false,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
    dragHandle: Modifier?,
) {
    val colors = PrismDesktopTheme.colors
    val shapes = PrismDesktopTheme.shapes
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth().zIndex(if (dragging) 1f else 0f).graphicsLayer { translationY = dragOffsetY }
            .alpha(if (played && !dragging) 0.6f else 1f)
            .clip(shapes.smallArt)
            .background(
                when {
                    dragging -> colors.fullPlayerActiveRow.copy(alpha = 0.28f)
                    current -> colors.fullPlayerActiveRow
                    else -> Color.Transparent
                },
            )
            .hoverable(hover)
            .clickable(onClick = onClick)
            .padding(6.dp)
            .testTag("queue_item_$index"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(24.dp).then(dragHandle ?: Modifier).testTag(if (dragHandle != null) "queue_drag_$index" else "queue_nodrag_$index"), contentAlignment = Alignment.Center) {
            if (dragHandle != null) Icon(PrismIcons.DragHandle, tr(R.string.d_player_drag_reorder), tint = colors.fullPlayerMuted, modifier = Modifier.size(14.dp))
        }
        CoverArt(thumbnail = desktop.data.extras.OwnCovers.artOf(song), seedKey = song.id, shape = shapes.rounded(8.dp), modifier = Modifier.size(40.dp))
        Column(Modifier.weight(1f)) {
            Text(song.title, style = MaterialTheme.typography.titleSmall, color = colors.fullPlayerOnBg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(song.artistText, style = MaterialTheme.typography.bodySmall, color = colors.fullPlayerMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        // Smart Shuffle put it in (the phone's badge on its queue rows).
        if (pick) Text(
            tr(R.string.pick), style = MaterialTheme.typography.labelSmall, color = colors.fullPlayerMuted, maxLines = 1,
            modifier = Modifier.testTag("queue_pick_$index"),
        )
        if (showLength && song.durationSec > 0) Text(
            PlayerLook.formatTime(song.durationSec * 1000L), style = MaterialTheme.typography.labelSmall, color = colors.fullPlayerMuted,
            modifier = Modifier.testTag("queue_length_$index"),
        )
        // Tidier queue: the × only on the row under the mouse.
        if (onRemove != null && (!tidy || hovered)) Box(
            Modifier.size(24.dp).clip(shapes.pill).clickable(onClick = onRemove).testTag("queue_remove_$index"),
            contentAlignment = Alignment.Center,
        ) {
            Icon(PrismIcons.Close, tr(R.string.d_player_remove_from_queue), tint = colors.fullPlayerMuted, modifier = Modifier.size(13.dp))
        } else if (onRemove != null) Spacer(Modifier.size(24.dp))
    }
}

/** DJ mode in the queue (desktop/sound, B20): [on] and how far it has got ([progress]), its [flow], and the two changes. */
class QueueDj(
    val on: Boolean,
    val progress: com.prism.music.playback.DjProgress?,
    val flow: com.prism.music.playback.DjFlow,
    val onToggle: (Boolean) -> Unit,
    val onFlow: (com.prism.music.playback.DjFlow) -> Unit,
)

/** The phone's DJ row: the switch with what it's doing (DjStatus), then Steady / Build up / Wind down while it's on. */
@Composable
private fun DjRow(dj: QueueDj) {
    val colors = PrismDesktopTheme.colors
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("queue_dj")) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val line = if (dj.on) com.prism.music.playback.DjStatus.of(dj.progress).first else tr(R.string.dj_mode)
            Text(line, style = MaterialTheme.typography.bodySmall, color = colors.fullPlayerOnBg, maxLines = 2,
                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("queue_dj_line"))
            com.prism.music.ui.components.PrismSwitch(dj.on, { dj.onToggle(it) }, Modifier.testTag("queue_dj_switch"))
        }
        if (dj.on) Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (f in com.prism.music.playback.DjFlow.entries) {
                val picked = f == dj.flow
                Text(
                    f.label, style = MaterialTheme.typography.labelMedium,
                    color = if (picked) colors.fullPlayerButtonIcon else colors.fullPlayerOnBg,
                    modifier = Modifier.clip(PrismDesktopTheme.shapes.pill)
                        .background(if (picked) colors.fullPlayerOnBg else Color.Transparent)
                        .clickable { dj.onFlow(f) }.padding(horizontal = 10.dp, vertical = 4.dp).testTag("queue_dj_flow_${f.name.lowercase()}"),
                )
            }
        }
    }
}
