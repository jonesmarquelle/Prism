package com.prism.music.ui.player

import com.prism.music.R
import com.prism.music.tr
import com.prism.music.trp
import androidx.compose.foundation.border
import com.prism.music.ui.theme.PrismIcons
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag as dragPointer
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.prism.music.data.model.Song
import com.prism.music.data.model.hiRes
import com.prism.music.playback.QueueEntry
import com.prism.music.ui.components.listRowLook
import com.prism.music.ui.theme.LocalContainer
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The queue, inside the player: now playing, what's next, then autoplay. */
@Composable
fun InlineQueue(onRevealPlayer: () -> Unit, onHidePlayer: () -> Unit, modifier: Modifier = Modifier, onClose: (() -> Unit)? = null, onCollapse: (() -> Unit)? = null) {
    val c = LocalContainer.current
    val pc = c.player
    val queue by pc.queue.collectAsState()
    val index by pc.currentIndex.collectAsState()
    val autoplayStart by c.queue.autoplayStart.collectAsState()
    val source by c.queue.source.collectAsState()
    val settings by c.settings.flow.collectAsState()
    // Songs already played sit above Now Playing (#68), a scroll up; the list opens at Now Playing.
    val playedIdx by pc.played.collectAsState()
    val played = playedIdx.takeLast(MAX_PLAYED).mapNotNull { queue.getOrNull(it) }
    val nowItem = if (played.isEmpty()) 0 else played.size + 1
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = nowItem)
    LaunchedEffect(index) { if (listState.firstVisibleItemIndex != nowItem) listState.animateScrollToItem(nowItem) }

    val now = queue.getOrNull(index)
    val autoplayFrom = if (autoplayStart > 0) autoplayStart else queue.size
    val upNext by pc.upNext.collectAsState()
    val shuffled by pc.shuffle.collectAsState()
    // In play order, so with shuffle on this is the shuffled order.
    val order = upNext.mapNotNull { queue.getOrNull(it) }
    val userQueued by c.queue.userQueued.collectAsState()
    // What the listener lined up next has its own heading; every song is listed where it plays (#368).
    // I111: an added copy of a song the list has coming too is the one under "Next in queue", not the list's.
    val markedAhead = order.filter { it.queuedMark }.mapTo(HashSet()) { it.song.id }
    val sections = com.prism.music.playback.QueueEdit.sections(
        order, { com.prism.music.playback.QueueEdit.queuedByListener(it.song.id, it.queuedMark, userQueued, markedAhead) },
        { it.index >= autoplayFrom },
    )
    val queued = sections.queued
    val upcoming = sections.upcoming
    val autoplay = sections.autoplay

    val controlsOnScroll = remember { ControlsOnScroll(onHide = onHidePlayer, onReveal = onRevealPlayer) }
    controlsOnScroll.reveals = scrollReveals(settings)

    // A song taken out (swiped away or its ×, #149) can be put back for a few seconds.
    var undo by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    LaunchedEffect(undo) { if (undo != null) { kotlinx.coroutines.delay(8_000); undo = null } }
    val remove: (QueueEntry) -> Unit = { entry -> pc.removeForUndo(entry.index)?.let { undo = entry.song.title to it } }
    // I242 (#771): "Not for me" from a song's ⋯ here takes it out too (the playing one: on to the next). Undo puts it back,
    // takes the mark off, and likes it again if marking it is what unliked it.
    val notForMe: (QueueEntry) -> Unit = { entry ->
        val liked = c.library.isLiked(entry.song.id)
        c.library.setDisliked(entry.song, true)
        pc.removeForUndo(entry.index)?.let { putBack ->
            undo = entry.song.title to {
                putBack()
                c.library.setDisliked(entry.song, false)
                if (liked) c.library.setLiked(entry.song, true)
            }
        }
    }

    // A queue made for editing (R11, #159): hold a song to pick several and move or take them out together; each song's
    // ⋯ has the same for one; "Lock" keeps the order still (no drag handles, no swiping away) while you scroll.
    val locked = settings.behavior.queueLocked
    var selected by remember { mutableStateOf<Set<String>?>(null) }
    val selecting = selected != null
    val toggle: (QueueEntry) -> Unit = { e -> selected = (selected ?: emptySet()).let { if (e.uid in it) it - e.uid else it + e.uid } }
    val startSelecting: (QueueEntry) -> Unit = { e -> onHidePlayer(); selected = setOf(e.uid) }
    androidx.activity.compose.BackHandler(selecting) { selected = null }
    fun picked(): List<Int> = selected.orEmpty().let { uids -> queue.filter { it.uid in uids }.map { it.index } }
    var menuFor by remember { mutableStateOf<QueueEntry?>(null) }
    var adding by remember { mutableStateOf<List<Song>?>(null) }
    // The current song can be picked too (to add to a playlist), but it never moves or goes.
    menuFor?.let { e ->
        val isNow = e.index == index
        com.prism.music.ui.components.SongActionsSheet(
            e.song,
            extra = if (isNow) listOf(
                com.prism.music.ui.components.SheetItem(PrismIcons.Delete, tr(R.string.clear_everything_after_this), danger = true) { pc.clearAfter(e.index) },
            ) else listOf(
                com.prism.music.ui.components.SheetItem(PrismIcons.PlaylistPlay, tr(R.string.move_up_next)) { pc.moveNext(listOf(e.index)) },
                com.prism.music.ui.components.SheetItem(PrismIcons.QueueMusic, tr(R.string.move_to_the_end)) { pc.moveToEnd(listOf(e.index)) },
                com.prism.music.ui.components.SheetItem(PrismIcons.Close, tr(R.string.remove_from_the_queue)) { remove(e) },
                com.prism.music.ui.components.SheetItem(PrismIcons.Delete, tr(R.string.clear_everything_after_this), danger = true) { pc.clearAfter(e.index) },
            ),
            onNotForMe = { notForMe(e) },
        ) { menuFor = null }
    }
    adding?.let { songs -> com.prism.music.ui.components.PlaylistPicker(songs, tr(R.string.from_your_queue)) { adding = null } }

    // DJ mode: its switch, energy curve and how far the scans have got; each song's key and tempo as badges.
    val dj by c.dj.on.collectAsState()
    val djProgress by c.dj.progress.collectAsState()
    val djRevision by c.dj.revision.collectAsState()
    // #493: why the last two songs didn't blend, behind an ⓘ by the DJ chip.
    val lastWhy by c.mixState.why.collectAsState()
    // Smart Shuffle's picks are marked ✦.
    val smartPicks by c.queue.smartPicks.collectAsState()
    val badge: (Song) -> String? = remember(dj, djRevision, smartPicks) {
        { song ->
            when {
                dj -> if (!c.mixTempo.keyed(song.id)) "…" else djBadge(c.mixTempo.key(song.id), c.mixTempo.djBpm(song.id))
                song.id in smartPicks -> tr(R.string.pick)
                else -> null
            }
        }
    }

    var saving by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    if (saving) com.prism.music.ui.components.NewPlaylistDialog(onDismiss = { saving = false }, local = !settings.isLoggedIn) { name, privacy ->
        saving = false
        val queueSongs = (listOfNotNull(now) + order).map { it.song }
        // #620: signed in, only what YouTube Music can hold goes there (a phone file in the request made the save fail).
        val pick = com.prism.music.playback.QueueEdit.forYouTube(queueSongs)
        // Signed out, the queue becomes a Prism playlist on the phone (H7); signed in, so does a queue of phone files only.
        if (!settings.isLoggedIn || (pick.ids.isEmpty() && pick.phoneFilesLeftOut > 0)) {
            val list = queueSongs.filter { !it.isLive && !it.isEpisode }.distinctBy { it.id }
            c.prismLibrary.create(name, list)
            android.widget.Toast.makeText(context, tr(R.string.saved_to, com.prism.music.data.model.songCount(list.size), name), android.widget.Toast.LENGTH_SHORT).show()
            return@NewPlaylistDialog
        }
        val songs = pick.ids
        c.scope.launch(kotlinx.coroutines.Dispatchers.Main) {
            val id = if (songs.isEmpty()) null else runCatching { c.ytm.createPlaylist(name, songs, privacy = privacy) }.getOrNull()
            val left = pick.phoneFilesLeftOut
            val text = if (id == null) tr(R.string.couldn_t_save_the_queue)
            else tr(R.string.saved_to, com.prism.music.data.model.songCount(songs.size), name) + (if (left > 0) "\n" + trp(R.plurals.n_phone_songs_left_out, left) else "")
            android.widget.Toast.makeText(context, text, if (id != null && left > 0) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT).show()
            if (id != null) c.library.created(id, name, songs.size)
        }
    }

    Column(modifier.fillMaxWidth()) {
        // Pulled down by its title row, the queue closes (#149); the list itself keeps scrolling as before.
        val pullToClose = if (onClose == null) Modifier else Modifier.pointerInput(Unit) {
            var total = 0f
            detectVerticalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = { if (total > 90f) onClose() },
            ) { change, amount -> change.consume(); total += amount }
        }
        if (selecting) {
            val n = selected.orEmpty().size
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(trp(R.plurals.n_songs_picked, n), style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                QueueChip(tr(R.string.done), selected = true) { selected = null }
            }
            Spacer(Modifier.height(10.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp), verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
                val enabled = n > 0
                QueueChip(tr(R.string.move_up_next)) { if (enabled) { pc.moveNext(picked()); selected = null } }
                QueueChip(tr(R.string.move_to_the_end)) { if (enabled) { pc.moveToEnd(picked()); selected = null } }
                QueueChip(tr(R.string.add_to_playlist)) { if (enabled) adding = pc.songsAt(picked()).filter { !it.isLive && !it.isEpisode } }
                QueueChip(tr(R.string.remove)) { if (enabled) { pc.removeMany(picked()); selected = null } }
            }
        } else QueueHeader(
            title = tr(R.string.queue),
            dj = if (order.size > 1 && settings.view.queueDjChip) dj else null, onDj = { pc.setDjMode(!dj) },
            djWhy = queueDjWhy(lastWhy?.why, dj || settings.mix.on),
            onSave = if (queue.size > 1) ({ saving = true }) else null,
            onClear = if (order.isNotEmpty()) ({ pc.clearUpcoming() }) else null,
            locked = locked, onLock = { c.settings.setQueueLocked(!locked) },
            modifier = pullToClose,
        )
        // I321 (#622): with "Show where it's playing from", a clickable "Playing from <playlist>" header line.
        val playlistOrigin = if (!selecting && settings.player.showPlayingFromPlaylist) playingFromPlaylist(source) else null
        if (playlistOrigin != null) {
            val nav = com.prism.music.ui.LocalNavigator.current
            Text(
                tr(R.string.tv_playing_from, playlistOrigin.title),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 2.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .clickable { onCollapse?.invoke(); nav.go(playlistOrigin.route) }
                    .padding(vertical = 2.dp)
                    .testTag("queuePlayingFromPlaylist"),
            )
        }
        // Q4 (1.8.8.5, #405): with "Song lengths in the queue", how many songs are still to come and how long they last.
        if (!selecting && settings.view.queueLengths) {
            com.prism.music.playback.QueueEdit.summary((queued + upcoming).map { it.song })?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f), maxLines = 1, modifier = Modifier.padding(top = 2.dp).testTag("queueSummary"))
            }
        }
        if (dj) {
            Spacer(Modifier.height(10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                for (flow in com.prism.music.playback.DjFlow.entries) {
                    QueueChip(flow.label, selected = settings.djFlow == flow) { c.settings.setDjFlow(flow) }
                    Spacer(Modifier.width(8.dp))
                }
            }
            Spacer(Modifier.height(6.dp))
            // Only an order it has: how far the scans are, songs waiting for Wi-Fi (with mobile data offered), or how many are in order.
            val (status, offerData) = com.prism.music.playback.DjStatus.of(djProgress)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(status, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.6f), modifier = Modifier.weight(1f, fill = false))
                if (offerData) {
                    Spacer(Modifier.width(8.dp))
                    // For this DJ set only (until Prism closes): "Measure songs on mobile data" stays as the listener set it.
                    QueueChip(tr(R.string.use_mobile_data)) { c.dj.rescan(allowData = true) }
                }
            }
        }
        undo?.let { (title, putBack) ->
            Row(
                Modifier.padding(top = 10.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.12f))
                    .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(tr(R.string.removed, title), style = MaterialTheme.typography.bodyMedium, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Text(
                    tr(R.string.undo), style = MaterialTheme.typography.labelLarge, color = Color.White,
                    modifier = Modifier.clip(RoundedCornerShape(50)).clickable { putBack(); undo = null }.padding(horizontal = 12.dp, vertical = 8.dp),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        // "Queue headings" off (#197): one continuous list of songs (Autoplay keeps its heading: it holds the switch).
        val headings = settings.view.queueHeadings
        val dragging = remember { mutableStateOf<com.prism.music.playback.QueueDrag?>(null) }
        // A dropped song shows where it was dropped until the queue comes back with it moved (or a moment has passed).
        LaunchedEffect(queue, upNext, userQueued) { if (dragging.value?.settled == true) dragging.value = null }
        LaunchedEffect(dragging.value) { if (dragging.value?.settled == true) { kotlinx.coroutines.delay(1_000); dragging.value = null } }
        LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().nestedScroll(controlsOnScroll), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (!headings) item(key = "h-gap") { Spacer(Modifier.height(8.dp)) }
            val rows = SectionRows(selected, toggle, startSelecting, { menuFor = it }, locked, onDragStart = onHidePlayer, settings.view.queueLengths, settings.view.queueTidy, dragging, listState)
            if (played.isNotEmpty()) {
                if (headings) item(key = "h-played") { Heading(tr(R.string.played), Modifier.padding(top = 12.dp, bottom = 6.dp)) }
                // #294, #331: "Move songs you've played": handles here too, moving only among themselves.
                if (settings.view.queuePlayedMoves) queueSection(played, shuffled, onRemove = remove, rows = rows, played = true)
                else items(played, key = { "played-" + it.uid }) { entry ->
                    QueueRow(
                        entry.song, isCurrent = false, onClick = { if (selecting) toggle(entry) else pc.skipTo(entry.index) },
                        onRemove = if (selecting) null else { { remove(entry) } },
                        modifier = Modifier.alpha(0.6f),
                        pick = selected?.let { entry.uid in it }, onLongClick = { startSelecting(entry) }, onMore = { menuFor = entry }, swipeable = !locked,
                        showLength = rows.lengths, removeButton = !rows.tidy,
                    )
                }
            }
            if (now != null) {
                if (headings) item(key = "h-now") { Heading(tr(R.string.now_playing), Modifier.padding(top = 12.dp, bottom = 6.dp)) }
                item(key = "now-" + now.uid) {
                    QueueRow(
                        now.song, isCurrent = true, onClick = { if (selecting) toggle(now) }, onRemove = null, badge = badge(now.song),
                        pick = selected?.let { now.uid in it }, onLongClick = { startSelecting(now) }, onMore = { menuFor = now },
                        showLength = rows.lengths,
                    )
                }
            }
            val nextFrom: @Composable () -> Unit = {
                Heading(tr(R.string.next_from, source.title.ifBlank { now?.song?.album?.title ?: tr(R.string.queue) }), Modifier.padding(top = 16.dp, bottom = 6.dp))
            }
            if (queued.isNotEmpty()) {
                if (headings) item(key = "h-queued") { Heading(tr(R.string.next_in_queue), Modifier.padding(top = 16.dp, bottom = 6.dp)) }
                // I113 (1.8.9, #677): what's queued and what the list has coming are dragged as one, past the heading too.
                queueSection(
                    queued + upcoming, shuffled, badge = badge, onRemove = remove, rows = rows, queuedCount = queued.size,
                    divider = nextFrom.takeIf { headings && upcoming.isNotEmpty() },
                )
            } else if (upcoming.isNotEmpty()) {
                if (headings) item(key = "h-next") { nextFrom() }
                queueSection(upcoming, shuffled, badge = badge, onRemove = remove, rows = rows)
            }
            if (settings.autoplay || autoplay.isNotEmpty()) {
                item(key = "h-auto") { AutoplayHeading(autoplay.isNotEmpty()) }
                queueSection(autoplay, shuffled, badge = badge, onRemove = remove, rows = rows)
            }
        }
    }
}

/** How many played songs the queue lists above Now Playing (the latest ones). */
private const val MAX_PLAYED = 100

/**
 * A section of the queue whose songs can be dragged: in the list itself, or while [shuffled] (the queue then shows the
 * shuffled play order) in the play order, beside the song shown next to it in this section.
 */
/** How a section's rows take part in editing the queue: picking several, each one's ⋯, the lock, a drag starting. */
private class SectionRows(
    val selected: Set<String>?,
    val toggle: (QueueEntry) -> Unit,
    val startSelecting: (QueueEntry) -> Unit,
    val onMore: (QueueEntry) -> Unit,
    val locked: Boolean,
    val onDragStart: () -> Unit,
    /** #331: each song's length on its row. */
    val lengths: Boolean,
    /** #294: no × on the rows. */
    val tidy: Boolean,
    /** D46 (1.8.3): the song being dragged and how far, shown on screen only until the finger lets go. */
    val drag: androidx.compose.runtime.MutableState<com.prism.music.playback.QueueDrag?>,
    /** I116 (1.8.9): the queue's list, scrolled while a row is held at its top or bottom. */
    val list: androidx.compose.foundation.lazy.LazyListState,
)

/** The "Next from" heading's place among the rows being dragged (I113). */
private const val NEXT_HEADING = "h-next"

/**
 * [played]: the songs already played (#294, #331): dimmed as ever, and moving only among themselves, so nothing played
 * can be dragged into what's still to come by accident.
 */
private fun LazyListScope.queueSection(
    entries: List<QueueEntry>,
    shuffled: Boolean,
    badge: (Song) -> String? = { null },
    onRemove: (QueueEntry) -> Unit,
    rows: SectionRows,
    played: Boolean = false,
    /** I113: how many of [entries] (from the first) are under "Next in queue"; 0 when it isn't in this section. */
    queuedCount: Int = 0,
    /** The "Next from" heading, drawn after the queued songs and dragged past like a row; null without one. */
    divider: (@Composable () -> Unit)? = null,
) {
    val selecting = rows.selected != null
    val slots: List<QueueEntry?> = if (divider == null) entries else entries.subList(0, queuedCount) + null + entries.subList(queuedCount, entries.size)
    val slotId: (QueueEntry?) -> String = { it?.uid ?: NEXT_HEADING }
    // D46 (1.8.3): while a song is dragged its rows trade places here only; the player moves it once, on letting go.
    val shown = com.prism.music.playback.QueueDrag.shown(slots, rows.drag.value, slotId)
    val keyOf: (QueueEntry?) -> String = { (if (played) "played-" else "") + slotId(it) }
    val headingAt = shown.indexOf(null)
    items(shown.size, key = { keyOf(shown[it]) }) { at ->
        val entry = shown[at]
        if (entry == null) { divider?.invoke(); return@items }
        // The row's place in its own section (under whichever heading it shows).
        val position = if (headingAt in 0 until at) at - headingAt - 1 else at
        val pc = LocalContainer.current.player
        val rowPx = with(LocalDensity.current) { 56.dp.toPx() }
        val dragStartPx = with(LocalDensity.current) { 3.dp.toPx() }
        var drag by remember { mutableFloatStateOf(0f) }
        // Read at each step of a drag, not as they were when it started (the section as the player has it, unmoved).
        val section by androidx.compose.runtime.rememberUpdatedState(slots)
        val queuedNow by androidx.compose.runtime.rememberUpdatedState(queuedCount)
        val current by androidx.compose.runtime.rememberUpdatedState(entry)
        val shuffleOn by androidx.compose.runtime.rememberUpdatedState(shuffled)
        /** The drag so far, moved in the player in one go (in the list's order, or shuffled, in the play order). */
        fun commit() {
            val d = rows.drag.value?.takeIf { it.uid == current.uid && !it.settled } ?: return
            val drop = com.prism.music.playback.QueueEdit.dropped(section, d, queuedNow, slotId)
            if (drop == null) { rows.drag.value = null; return }
            // Kept on screen as dropped until the queue comes back moved (InlineQueue lets it go then).
            rows.drag.value = d.copy(settled = true)
            val target = drop.target
            var now = current.index
            if (target != null) {
                if (!shuffleOn) { pc.move(current.index, target.index); now = target.index }
                else pc.moveInPlayOrder(current.index, target.index, after = drop.after)
            }
            // I113: across "Next in queue"'s edge, it joins the queued songs or leaves them.
            drop.queued?.let { pc.setQueued(now, it) }
        }
        /** Moves the song one place down ([down]) or up; false where it can't go further. */
        fun step(down: Boolean): Boolean {
            val mine = rows.drag.value?.takeIf { it.uid == current.uid }
            // Moved in the player, not yet back in this list: the indices here are old, so nothing moves until it is.
            if (mine?.settled == true) return false
            val d = mine ?: com.prism.music.playback.QueueDrag(current.uid, 0)
            com.prism.music.playback.QueueDrag.step(section, d, down, slotId)?.let { rows.drag.value = it; return true }
            if (shuffleOn || played) return false
            // At the section's end with a drag so far: that goes into the player first, and the next step goes on from
            // where the queue then has it (moving `current.index` now would move whichever song took its old place).
            if (d.offset != 0) { commit(); return false }
            // From the section's edge: what 1.8.2 did there.
            val from = current.index
            if (!down && from == 0) return false
            pc.move(from, if (down) from + 1 else from - 1)
            return true
        }
        val key = keyOf(entry)
        var held by remember { mutableStateOf(false) }
        /** The row (or heading) [down] or up of this one as the list has it laid out, and its height. */
        fun neighbour(down: Boolean): Pair<Boolean, Float> {
            val now = com.prism.music.playback.QueueDrag.shown(section, rows.drag.value, slotId)
            val i = now.indexOfFirst { slotId(it) == current.uid }
            val next = now.getOrNull(i + if (down) 1 else -1)
            if (i < 0 || (next == null && (i + if (down) 1 else -1) !in now.indices)) return false to rowPx
            val seen = rows.list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == keyOf(next) }
            return true to (seen?.size?.toFloat() ?: rowPx)
        }
        /** Trades places with a neighbour each time the row crosses one. */
        fun cross() {
            val down = drag > 0
            val (inside, size) = neighbour(down)
            if (kotlin.math.abs(drag) <= size * 0.6f) return
            // I116: the list stays where it is while rows trade places. It follows the row at its top otherwise, which
            // took the carried one off the screen and ended the drag (dragging upward stopped short).
            if (inside) rows.list.requestScrollToItem(rows.list.firstVisibleItemIndex, rows.list.firstVisibleItemScrollOffset)
            if (step(down)) drag -= if (down) size else -size
            else drag = if (down) size * 0.6f else -size * 0.6f
        }
        // I116 (1.8.9, #678): held at the list's top or bottom, the queue scrolls and the song keeps moving.
        if (held) androidx.compose.runtime.LaunchedEffect(key) {
            while (true) {
                androidx.compose.runtime.withFrameNanos { }
                val info = rows.list.layoutInfo
                val row = info.visibleItemsInfo.firstOrNull { it.key == key } ?: continue
                val top = row.offset + drag
                val by = com.prism.music.playback.QueueDrag.edgeScroll(
                    top, top + row.size, info.viewportStartOffset.toFloat(), (info.viewportEndOffset - info.afterContentPadding).toFloat(),
                    zone = rowPx * 1.5f, max = rowPx * 0.25f,
                )
                // Only while the song can go further that way: past its last place the list would scroll it off.
                if (by == 0f || !neighbour(by > 0).first) continue
                val scrolled = rows.list.scrollBy(by)
                // Let go while it scrolled: the row is back in its place, so nothing more moves it (review).
                if (!held) break
                drag += scrolled
                cross()
            }
        }
        QueueRow(
            entry.song,
            isCurrent = false,
            onClick = { if (selecting) rows.toggle(entry) else pc.skipTo(entry.index) },
            onRemove = if (selecting) null else { { onRemove(entry) } },
            badge = badge(entry.song),
            modifier = Modifier.offset { IntOffset(0, drag.roundToInt()) }.then(if (played) Modifier.alpha(0.6f) else Modifier),
            pick = rows.selected?.let { entry.uid in it },
            onLongClick = { rows.startSelecting(entry) },
            onMore = { rows.onMore(entry) },
            swipeable = !rows.locked,
            showLength = rows.lengths,
            removeButton = !rows.tidy,
            position = position,
            // Locked (or picking songs), there's nothing to grab: scrolling can't move a song.
            dragHandle = if (rows.locked || selecting) null else Modifier.pointerInput(entry.uid) {
                // I199 (#734): the row follows the finger from the first pixel. detectDragGestures hands on only what is past
                // the touch slop, so the row held back by that much and then went a place at a time behind the finger.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var travelled = 0f
                    var started = false
                    try {
                        dragPointer(down.id) { change ->
                            val dy = change.position.y - change.previousPosition.y
                            travelled += kotlin.math.abs(dy)
                            drag += dy
                            // The player's controls go once it is a drag and not a tap (R11); until then a tap, a long
                            // press or a sideways swipe on the row still reaches the row.
                            if (!started && travelled >= dragStartPx) { started = true; held = true; rows.onDragStart() }
                            if (started) change.consume()
                            cross()
                        }
                    } finally {
                        // Also when the gesture is cancelled (the queue locked, picking songs): nothing stays lifted.
                        held = false; drag = 0f; commit()
                    }
                }
            },
        )
    }
}

/**
 * The queue's top row: its title, then DJ ([dj] null: no button), Save and Clear (null: not offered) and the lock.
 */
@Composable
internal fun QueueHeader(
    title: String,
    dj: Boolean?, onDj: () -> Unit,
    /** #493: "Last time: …", behind an ⓘ by the DJ chip (null: no ⓘ). */
    djWhy: String? = null,
    onSave: (() -> Unit)?,
    onClear: (() -> Unit)?,
    locked: Boolean, onLock: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // #427 (1.8.4): a plain Row gave the buttons their width first and the title what was left, so with a large display
    // size and big text "Queue" was cut to a letter per line and the last button wrapped. Now the title keeps its one
    // line (up to half the row when the buttons want more; "…" past that), the buttons scroll sideways in the rest, and
    // the lock stays at the end. When everything fits, it's laid out as before.
    androidx.compose.ui.layout.Layout(
        content = {
            Text(title, style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
            ) {
                if (dj != null) QueueChip("DJ", selected = dj, onClick = onDj)
                if (dj != null && djWhy != null) QueueWhy(djWhy)
                if (onSave != null) QueueChip(tr(R.string.save), onClick = onSave)
                if (onClear != null) QueueChip(tr(R.string.clear), onClick = onClear)
            }
            // The lock: the order stays put while you scroll (#159).
            Box(
                Modifier.padding(start = 8.dp).size(34.dp).clip(CircleShape).background(if (locked) Color.White else Color.White.copy(alpha = 0.12f))
                    .clickable(onClickLabel = if (locked) tr(R.string.unlock_the_order) else tr(R.string.lock_the_order), onClick = onLock),
                contentAlignment = Alignment.Center,
            ) { Icon(PrismIcons.Lock, if (locked) tr(R.string.order_locked) else tr(R.string.lock_the_order), tint = if (locked) Color.Black else Color.White, modifier = Modifier.size(17.dp)) }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val lock = measurables[2].measure(loose)
        val chipsWant = measurables[1].maxIntrinsicWidth(constraints.maxHeight)
        val gap = if (chipsWant > 0) 8.dp.roundToPx() else 0
        if (!constraints.hasBoundedWidth) {
            val titleP = measurables[0].measure(loose)
            val chips = measurables[1].measure(loose)
            val height = maxOf(titleP.height, chips.height, lock.height)
            return@Layout layout(titleP.width + gap + chips.width + lock.width, height) {
                titleP.placeRelative(0, (height - titleP.height) / 2)
                chips.placeRelative(titleP.width + gap, (height - chips.height) / 2)
                lock.placeRelative(titleP.width + gap + chips.width, (height - lock.height) / 2)
            }
        }
        val width = constraints.maxWidth
        val room = (width - lock.width).coerceAtLeast(0)
        val titleP = measurables[0].measure(loose.copy(maxWidth = maxOf(room - chipsWant - gap, room / 2)))
        val chips = measurables[1].measure(loose.copy(maxWidth = (room - titleP.width - gap).coerceAtLeast(0)))
        val height = maxOf(titleP.height, chips.height, lock.height).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width, height) {
            titleP.placeRelative(0, (height - titleP.height) / 2)
            chips.placeRelative(width - lock.width - chips.width, (height - chips.height) / 2)
            lock.placeRelative(width - lock.width, (height - lock.height) / 2)
        }
    }
}

/** The DJ chip's ⓘ line (#493): why the last two songs didn't blend, while DJ mode or Crossfade is on and there's a reason. */
internal fun queueDjWhy(why: com.prism.music.playback.MixWhy?, mixing: Boolean): String? =
    if (why == null || !mixing) null else com.prism.music.ui.screens.settings.mixWhyLine(why)

/** Test tag of the DJ chip's ⓘ. */
internal const val QUEUE_DJ_WHY = "queue/dj-why"

/** The small ⓘ by the DJ chip: [text] opens under it (#493). */
@Composable
private fun QueueWhy(text: String) {
    var open by remember { mutableStateOf(false) }
    Box {
        Icon(
            PrismIcons.Info, tr(R.string.mix_why_last_blend), tint = Color.White.copy(alpha = if (open) 1f else 0.7f),
            modifier = Modifier.testTag(QUEUE_DJ_WHY).size(30.dp).clip(CircleShape).clickable { open = !open }.padding(6.dp),
        )
        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).width(240.dp))
        }
    }
}

/** A small action at the top of the queue ("Save", "Clear"; [selected] for a switch like "DJ"). */
@Composable
private fun QueueChip(label: String, selected: Boolean = false, onClick: () -> Unit) {
    Text(
        label, style = MaterialTheme.typography.labelLarge, color = if (selected) Color.Black else Color.White,
        // Never on two lines (#427): in a row too narrow for it, it ends in "…".
        maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (selected) Color.White else Color.White.copy(alpha = 0.12f))
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

/** A scanned song's key on the Camelot wheel and its tempo ("8A · 124"), as DJ mode sees them (what's clear of them). */
private fun djBadge(key: com.prism.music.playback.MusicKey?, bpmValue: Double?): String? {
    val k = key?.takeIf { it.sure }?.camelot
    val bpm = bpmValue?.roundToInt()?.toString()
    return listOfNotNull(k, bpm).joinToString(" · ").ifEmpty { null }
}

@Composable
private fun Heading(title: String, modifier: Modifier = Modifier) {
    Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = modifier.fillMaxWidth())
}

@Composable
private fun AutoplayHeading(hasTracks: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(PrismIcons.Autoplay, null, tint = Color.White.copy(alpha = 0.75f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(tr(R.string.autoplay), style = MaterialTheme.typography.titleMedium, color = Color.White)
            Text(
                if (hasTracks) tr(R.string.similar_music_plays_next) else tr(R.string.similar_music_will_play_after_your),
                style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.55f),
            )
        }
    }
}

@Composable
internal fun QueueRow(
    song: Song,
    isCurrent: Boolean,
    onClick: () -> Unit,
    onRemove: (() -> Unit)?,
    modifier: Modifier = Modifier,
    dragHandle: Modifier? = null,
    badge: String? = null,
    /** Picking songs: whether this one is picked; null when not picking. */
    pick: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    /** The song's ⋯ (its menu with the queue's own actions). */
    onMore: (() -> Unit)? = null,
    /** Swiping it away is on (off while the order is locked). */
    swipeable: Boolean = true,
    /** #331: the song's length, when it's known. */
    showLength: Boolean = false,
    /** #294: the × ([onRemove] still goes with a swipe; the ⋯ has it too). */
    removeButton: Boolean = true,
    /** #488, #559: the row's place in its section, for "Rows in lists" (null: plain). */
    position: Int? = null,
) {
    val listRows = com.prism.music.ui.theme.LocalAppSettings.current.view.listRows
    // Swiped left past a third of the row, it slides out and goes (#149); short of that it springs back. Moved in the
    // drawing layer, so a swipe doesn't lay the row out again each frame.
    val slide = remember { androidx.compose.animation.core.Animatable(0f) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val haptics = com.prism.music.ui.theme.rememberHaptics()
    // The swipe outlives a recomposition (it's keyed on the song), so it calls the latest onRemove: the row's place
    // in the queue changes when a song above it goes, and an old one would take out its neighbour.
    val removeNow by androidx.compose.runtime.rememberUpdatedState(onRemove)
    val swipe = if (onRemove == null || !swipeable) Modifier else Modifier.pointerInput(song.id) {
        val goAt = size.width / 3f
        detectHorizontalDragGestures(
            onDragEnd = {
                scope.launch {
                    if (slide.value <= -goAt) {
                        haptics.gestureEnd()
                        slide.animateTo(-size.width.toFloat(), androidx.compose.animation.core.tween(160))
                        removeNow?.invoke()
                    } else slide.animateTo(0f)
                }
            },
            onDragCancel = { scope.launch { slide.animateTo(0f) } },
        ) { change, d ->
            change.consume()
            val after = (slide.value + d).coerceAtMost(0f)
            if ((slide.value > -goAt) != (after > -goAt)) haptics.threshold()
            scope.launch { slide.snapTo(after) }
        }
    }
    Row(
        modifier.fillMaxWidth().then(swipe)
            .graphicsLayer {
                translationX = slide.value
                alpha = 1f - (-slide.value / size.width.coerceAtLeast(1f)).coerceIn(0f, 0.7f)
            }
            .clip(RoundedCornerShape(8.dp))
            // #488, #559: the line starts under the words (after the handle or tick, and the cover).
            .listRowLook(listRows, position, Color.White, lineStart = (if (pick != null) 30.dp else if (dragHandle != null) 24.dp else 0.dp) + 56.dp)
            .then(if (pick == true) Modifier.background(Color.White.copy(alpha = 0.1f)) else Modifier)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (pick != null) {
            if (pick) Icon(PrismIcons.CheckCircle, tr(R.string.picked), tint = Color.White, modifier = Modifier.size(22.dp))
            else Box(Modifier.size(22.dp).padding(2.dp).border(1.5.dp, Color.White.copy(alpha = 0.4f), CircleShape))
            Spacer(Modifier.width(8.dp))
        } else if (dragHandle != null) {
            Icon(PrismIcons.DragHandle, tr(R.string.drag_to_reorder), tint = Color.White.copy(alpha = 0.4f), modifier = Modifier.size(20.dp).offset(x = (-4).dp).then(dragHandle))
            Spacer(Modifier.width(4.dp))
        }
        AsyncImage(hiRes(com.prism.music.data.PlaylistCovers.artOf(song), 226), null, modifier = Modifier.size(44.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.08f)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            // #328: as the version picked to play in its place, if any.
            val shown = com.prism.music.data.SongVersions.shownOf(song)
            Text(shown.title, style = MaterialTheme.typography.titleMedium, color = if (isCurrent) Color.White else Color.White.copy(alpha = 0.92f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(shown.artistText, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.55f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (showLength && song.durationSec > 0) {
            Spacer(Modifier.width(8.dp))
            Text(
                com.prism.music.data.model.formatDuration(song.durationSec), style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.55f), maxLines = 1,
            )
            Spacer(Modifier.width(8.dp))
        }
        if (badge != null) {
            Text(
                badge, style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f), maxLines = 1,
                modifier = Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = 0.12f)).padding(horizontal = 9.dp, vertical = 3.dp),
            )
            Spacer(Modifier.width(8.dp))
        }
        if (isCurrent) {
            Icon(PrismIcons.Equalizer, tr(R.string.widget_now_playing), tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
        }
        if (onMore != null && pick == null) Box(Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onMore), contentAlignment = Alignment.Center) {
            Icon(PrismIcons.More, tr(R.string.more_for, song.title), tint = Color.White.copy(alpha = 0.55f), modifier = Modifier.size(18.dp))
        }
        if (onRemove != null && removeButton) Box(Modifier.size(32.dp).clip(CircleShape).clickable(onClick = onRemove), contentAlignment = Alignment.Center) {
            Icon(PrismIcons.Close, tr(R.string.remove), tint = Color.White.copy(alpha = 0.55f), modifier = Modifier.size(18.dp))
        }
    }
}
