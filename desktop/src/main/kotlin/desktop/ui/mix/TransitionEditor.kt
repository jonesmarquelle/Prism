package desktop.ui.mix

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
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
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.playback.MusicKey
import com.prism.music.playback.Tempo
import com.prism.music.playback.Transition
import com.prism.music.playback.TransitionStyle
import com.prism.music.playback.Transitions
import com.prism.music.tr
import desktop.player.SongScans
import desktop.player.TransitionBook
import desktop.player.TransitionPreview
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.roundToLong

/** Two songs side by side in a playlist, [from] running into [to]: what Mix it yourself edits (the phone's TransitionPair). */
data class TransitionPair(val playlistId: String, val from: Song, val to: Song)

/**
 * What the editor needs from the app (desktop/sound, B21): where transitions are kept, the song scans (tempo, keys and
 * outlines), Listen, the listener's crossfade curve, and the queue's song to pause while Listen plays.
 */
class MixItYourself(
    val book: TransitionBook,
    val scans: SongScans?,
    val outline: (String) -> FloatArray?,
    val preview: TransitionPreview,
    val curve: () -> CrossfadeCurve,
    /** Pauses the queue's song; true when it was playing (it comes back when the editor closes). */
    val pauseQueue: () -> Boolean,
    val resumeQueue: () -> Unit,
    /** Why the player didn't blend into the last song (Settings' Crossfade ⓘ says so), or null. */
    val lastWhy: () -> desktop.player.MixWhy? = { null },
) {
    companion object {
        /** Mix it yourself for the app's player ([desktop.player.DesktopPlayer] with a [TransitionBook]); null for any other. */
        fun of(player: desktop.player.PlayerController, settings: com.prism.music.data.prefs.SettingsRepository): MixItYourself? {
            val p = player as? desktop.player.DesktopPlayer ?: return null
            val book = p.transitionBook ?: return null
            val scanner = p.songScans as? desktop.player.SongScanner
            return MixItYourself(
                book = book, scans = p.songScans, outline = { id -> scanner?.waves?.get(id) },
                preview = TransitionPreview(p.trackOpener, { desktop.player.JavaSoundOutput() }, { p.state.value.volume }),
                curve = { settings.current.sound.crossfadeCurve },
                pauseQueue = { val was = p.state.value.playing; if (was) p.pause(); was },
                resumeQueue = { p.play() },
                lastWhy = { p.state.value.mixWhy },
            )
        }
    }
}

/** Mix it yourself, where the app offers it (the shell provides it; none: no "Transition to the next song"). */
val LocalMixItYourself = staticCompositionLocalOf<MixItYourself?> { null }

/** The editor's rules apart from the screen (the phone's TransitionEditing, and the mouse's zoom), tested on their own. */
object TransitionEditing {
    /** Saves and resets, one after another in the order made (a reset can't land before the save it follows). */
    val io: java.util.concurrent.Executor = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "prism-transition-save").apply { isDaemon = true } }

    /** The first song's handle stays in its last 90 s, and a second before its end. */
    fun outRange(fromMs: Long): LongRange = (fromMs - Transitions.WINDOW_MS).coerceAtLeast(0)..(fromMs - 1_000).coerceAtLeast(0)

    /** The second song's handle stays in its first 90 s, and a second before its end. */
    fun inRange(toMs: Long): LongRange = 0L..minOf(Transitions.WINDOW_MS, (toMs - 1_000).coerceAtLeast(0))

    fun placeOut(ms: Long, fromMs: Long, tempo: Tempo?, snap: Boolean): Long = place(ms, outRange(fromMs), tempo, snap, fromStart = false)
    fun placeIn(ms: Long, toMs: Long, tempo: Tempo?, snap: Boolean): Long = place(ms, inRange(toMs), tempo, snap, fromStart = true)

    private fun place(ms: Long, range: LongRange, tempo: Tempo?, snap: Boolean, fromStart: Boolean): Long {
        val c = ms.coerceIn(range)
        if (!snap || tempo == null || !tempo.steady) return c
        val beat = tempo.periodMs
        var b = Transitions.nearestBeat(tempo, c, fromStart).toDouble()
        if (b > range.last) b -= ceil((b - range.last) / beat) * beat
        if (b < range.first) b += ceil((range.first - b) / beat) * beat
        return if (b.toLong() in range) b.toLong() else c
    }

    /** Snapping can be on: both songs have a steady beat. */
    fun canSnap(a: Tempo?, b: Tempo?): Boolean = a?.steady == true && b?.steady == true

    /** [points] bars of a song [songMs] long between [fromMs] and [toMs] from its [outline], the tallest 1; null without one. */
    fun wave(outline: FloatArray?, songMs: Long, fromMs: Long, toMs: Long, points: Int): FloatArray? {
        val src = outline?.takeIf { it.isNotEmpty() } ?: return null
        if (songMs <= 0 || toMs <= fromMs || points <= 0) return null
        val msPer = songMs.toDouble() / src.size
        val out = FloatArray(points) { i -> src[((fromMs + (toMs - fromMs) * (i + 0.5) / points) / msPer).toInt().coerceIn(0, src.size - 1)] }
        val top = out.maxOrNull()?.takeIf { it > 0f } ?: return out
        for (i in out.indices) out[i] /= top
        return out
    }

    /** "12.5 s" (one decimal, none when whole). */
    fun seconds(ms: Long): String {
        val tenths = (ms / 100.0).roundToLong()
        return tr(R.string.d_sound_seconds, if (tenths % 10 == 0L) "${tenths / 10}" else "${tenths / 10}.${kotlin.math.abs(tenths % 10)}")
    }

    /**
     * The mouse wheel over a waveform: the part shown ([view], within [bounds]) zooms in (wheel up, [scrollY] < 0) or out
     * around [atMs], the point under the mouse staying put; never closer than [MIN_SPAN_MS] or wider than [bounds].
     */
    fun zoom(view: LongRange, atMs: Long, scrollY: Float, bounds: LongRange): LongRange {
        val span = (view.last - view.first).coerceAtLeast(1)
        val factor = Math.pow(1.25, scrollY.toDouble().coerceIn(-4.0, 4.0))
        val full = bounds.last - bounds.first
        val newSpan = (span * factor).roundToLong().coerceIn(minOf(MIN_SPAN_MS, full), full)
        val share = ((atMs - view.first).toDouble() / span).coerceIn(0.0, 1.0)
        var from = (atMs - share * newSpan).roundToLong()
        from = from.coerceIn(bounds.first, bounds.last - newSpan)
        return from..from + newSpan
    }

    /** The time under [x] of a waveform [width] wide showing [view]. */
    fun msAt(x: Float, width: Float, view: LongRange): Long =
        (view.first + (x / width.coerceAtLeast(1f)).coerceIn(0f, 1f) * (view.last - view.first)).roundToLong()

    const val MIN_SPAN_MS = 2_000L
    /** Bars across each waveform. */
    const val WAVE_POINTS = 120
}

object TransitionEditorTags {
    const val DIALOG = "transition_editor"
    const val OUT = "transitionOut"
    const val IN = "transitionIn"
    const val LENGTH = "transitionLength"
    const val LISTEN = "transitionListen"
    const val RESET = "transitionReset"
    const val SHORTENED = "transitionShortened"
    const val SNAP = "transitionSnap"
    fun style(s: TransitionStyle) = "transitionStyle_${s.key}"
}

/** A style's name: the curves' own names, Automix's moves by theirs (the phone's styleLabel). */
fun styleLabel(s: TransitionStyle): String = s.curve?.label ?: when (s) {
    TransitionStyle.BASS_SWAP -> tr(R.string.transition_bass_swap)
    TransitionStyle.FILTER_OUT -> tr(R.string.transition_filter_out)
    TransitionStyle.ECHO_OUT -> tr(R.string.transition_echo_out)
    else -> tr(R.string.automatic_2)
}

fun styleDetail(s: TransitionStyle): String = s.curve?.detail ?: when (s) {
    TransitionStyle.BASS_SWAP -> tr(R.string.transition_bass_swap_detail)
    TransitionStyle.FILTER_OUT -> tr(R.string.transition_filter_out_detail)
    TransitionStyle.ECHO_OUT -> tr(R.string.transition_echo_out_detail)
    else -> tr(R.string.transition_auto_detail)
}

/**
 * Mix it yourself's editor (milestone 5, B21), made for a mouse: the first song's last 90 s above and the second's first
 * 90 s below, each with its handle (drag it, or click where it should go; the wheel zooms in around the mouse), how long
 * they overlap, how they cross, snap to beat, Listen and Reset. Every change is saved at once, as on the phone.
 */
@Composable
fun TransitionEditorDialog(pair: TransitionPair, mix: MixItYourself, onClose: () -> Unit) {
    val fromMs = pair.from.durationSec * 1000L
    val toMs = pair.to.durationSec * 1000L
    var t by remember { mutableStateOf<Transition?>(null) }
    var a by remember { mutableStateOf<Tempo?>(null) }
    var b by remember { mutableStateOf<Tempo?>(null) }
    var ka by remember { mutableStateOf<MusicKey?>(null) }
    var kb by remember { mutableStateOf<MusicKey?>(null) }
    var waveA by remember { mutableStateOf<FloatArray?>(null) }
    var waveB by remember { mutableStateOf<FloatArray?>(null) }
    var measuring by remember { mutableStateOf(false) }
    var pausedQueue by remember { mutableStateOf(false) }
    val listening by mix.preview.phase.collectAsState()

    suspend fun readSides() = withContext(Dispatchers.IO) {
        a = mix.scans?.cached(pair.from.id); b = mix.scans?.cached(pair.to.id)
        ka = mix.scans?.key(pair.from.id); kb = mix.scans?.key(pair.to.id)
        waveA = runCatching { mix.outline(pair.from.id) }.getOrNull()
        waveB = runCatching { mix.outline(pair.to.id) }.getOrNull()
    }
    LaunchedEffect(pair) {
        readSides()
        t = withContext(Dispatchers.IO) { runCatching { mix.book.get(pair.playlistId, pair.from.id, pair.to.id) }.getOrNull() }
            ?: Transitions.automatic(a, b, fromMs)
        // Songs not measured yet are measured now (in the background, as every scan), and the editor fills in when they are.
        val missing = listOf(pair.from, pair.to).filter { mix.scans?.scanned(it.id) == false }
        if (missing.isNotEmpty()) {
            measuring = true
            mix.scans?.want(missing, true)
            // Until they're read, or the scan has let them go (it couldn't read one), at most two minutes.
            val until = System.currentTimeMillis() + 120_000
            while (missing.any { mix.scans?.let { sc -> !sc.scanned(it.id) && sc.pending(it.id) } == true } && System.currentTimeMillis() < until) kotlinx.coroutines.delay(500)
            measuring = false
            readSides()
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            mix.preview.stop()
            if (pausedQueue) mix.resumeQueue()
        }
    }

    fun save(next: Transition) {
        t = next
        TransitionEditing.io.execute { runCatching { mix.book.save(pair.playlistId, pair.from.id, pair.to.id, next) } }
    }

    AlertDialog(
        onDismissRequest = onClose,
        modifier = Modifier.width(760.dp).testTag(TransitionEditorTags.DIALOG),
        title = {
            Column {
                Text(tr(R.string.transition_title))
                Text(tr(R.string.transition_from_to, pair.from.title, pair.to.title), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = {
            val now = t
            if (now == null) Text(tr(R.string.transition_measuring)) else TransitionEditorBody(
                pair, fromMs, toMs, now, a, b, ka, kb, waveA, waveB, measuring,
                listening = listening != TransitionPreview.Phase.IDLE, curve = mix.curve(),
                onSave = ::save,
                onReset = {
                    mix.preview.stop()
                    TransitionEditing.io.execute { runCatching { mix.book.reset(pair.playlistId, pair.from.id, pair.to.id) } }
                    t = Transitions.automatic(a, b, fromMs)
                },
                onListen = {
                    if (listening != TransitionPreview.Phase.IDLE) mix.preview.stop()
                    else {
                        if (mix.pauseQueue()) pausedQueue = true
                        mix.preview.play(pair.from, pair.to, now, fromMs, toMs.takeIf { it > 0 }, a?.takeIf { it.steady }?.periodMs ?: 0.0, mix.curve())
                    }
                },
            )
        },
        confirmButton = { TextButton(onClose) { Text(tr(R.string.done)) } },
    )
}

/** The editor's body from plain values (tests draw it without Prism around it). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransitionEditorBody(
    pair: TransitionPair, fromMs: Long, toMs: Long, t: Transition,
    a: Tempo?, b: Tempo?, ka: MusicKey?, kb: MusicKey?, waveA: FloatArray?, waveB: FloatArray?, measuring: Boolean,
    listening: Boolean, curve: CrossfadeCurve,
    onSave: (Transition) -> Unit, onReset: () -> Unit, onListen: () -> Unit,
) {
    val fit = Transitions.fit(t, fromMs, toMs.takeIf { it > 0 })
    val snapOk = TransitionEditing.canSnap(a, b)
    val snap = t.snap && snapOk
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (measuring) Text(tr(R.string.transition_measuring), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
        // The first song: where it leaves.
        SideLabel(tr(R.string.transition_where_leaves, pair.from.title), tr(R.string.transition_before_end, TransitionEditing.seconds(fromMs - fit.startMs)), a, ka)
        WaveEditor(
            wave = waveA, songMs = fromMs, bounds = TransitionEditing.outRange(fromMs).first..fromMs, handleMs = fit.startMs,
            overlap = fit.startMs..fit.startMs + fit.lengthMs, tag = TransitionEditorTags.OUT,
        ) { ms -> onSave(t.copy(outMs = TransitionEditing.placeOut(ms, fromMs, a, snap))) }
        // The second: where it comes in.
        SideLabel(tr(R.string.transition_where_comes_in, pair.to.title), tr(R.string.transition_from_start, TransitionEditing.seconds(fit.inMs)), b, kb)
        WaveEditor(
            wave = waveB, songMs = toMs, bounds = 0L..minOf(Transitions.WINDOW_MS, toMs.coerceAtLeast(1)), handleMs = fit.inMs,
            overlap = fit.inMs..fit.inMs + fit.lengthMs, tag = TransitionEditorTags.IN,
        ) { ms -> onSave(t.copy(inMs = TransitionEditing.placeIn(ms, toMs, b, snap))) }
        // How long they overlap (0: a cut).
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.transition_overlap), Modifier.width(96.dp), style = MaterialTheme.typography.bodyMedium)
            var dragging by remember(t.lengthMs) { mutableStateOf(t.lengthMs / 1000f) }
            Slider(
                dragging, { dragging = it }, Modifier.weight(1f).testTag(TransitionEditorTags.LENGTH),
                valueRange = 0f..(Transitions.MAX_LENGTH_MS / 1000f), steps = (Transitions.MAX_LENGTH_MS / 1000).toInt() - 1,
                onValueChangeFinished = { onSave(t.copy(lengthMs = dragging.toLong() * 1000)) },
            )
            Text(if (dragging.toInt() == 0) tr(R.string.transition_cut) else tr(R.string.transition_seconds, dragging.toInt()),
                Modifier.width(56.dp), style = MaterialTheme.typography.bodyMedium)
        }
        if (fit.shortened) Text(tr(R.string.transition_shortened, TransitionEditing.seconds(fit.lengthMs)), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(TransitionEditorTags.SHORTENED))
        // How they cross.
        Text(tr(R.string.how_they_cross), style = MaterialTheme.typography.bodyMedium)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            for (s in TransitionStyle.offered) FilterChip(t.style == s, { onSave(t.copy(style = s)) }, { Text(styleLabel(s)) },
                modifier = Modifier.testTag(TransitionEditorTags.style(s)))
        }
        Text(styleDetail(t.style), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(tr(R.string.transition_snap), style = MaterialTheme.typography.bodyMedium)
                Text(tr(R.string.transition_snap_info), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            com.prism.music.ui.components.PrismSwitch(snap, if (snapOk) ({ on -> onSave(t.copy(snap = on)) }) else null, Modifier.testTag(TransitionEditorTags.SNAP))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onListen, Modifier.testTag(TransitionEditorTags.LISTEN)) { Text(if (listening) tr(R.string.stop) else tr(R.string.listen)) }
            TextButton(onReset, Modifier.testTag(TransitionEditorTags.RESET)) { Text(tr(R.string.reset)) }
        }
    }
}

@Composable
private fun SideLabel(title: String, where: String, tempo: Tempo?, key: MusicKey?) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1)
        Text(where, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
    val bpm = tempo?.takeIf { it.steady }?.bpm?.let { "%.0f".format(it) }
    Text(
        when {
            bpm != null && key != null && key.sure -> tr(R.string.transition_bpm_key, bpm, key.name)
            bpm != null -> tr(R.string.transition_bpm, bpm)
            else -> tr(R.string.transition_not_measured)
        },
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * One song's waveform with its handle: drag the handle (or press anywhere) to move it, the wheel zooms in and out
 * around the mouse within [bounds]; the overlap is shaded.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun WaveEditor(wave: FloatArray?, songMs: Long, bounds: LongRange, handleMs: Long, overlap: LongRange, tag: String, onMove: (Long) -> Unit) {
    var view by remember(bounds) { mutableStateOf(bounds) }
    var dragMs by remember { mutableStateOf<Long?>(null) }
    val shown = dragMs ?: handleMs
    val bars = remember(wave, view, songMs) { TransitionEditing.wave(wave, songMs, view.first, view.last, TransitionEditing.WAVE_POINTS) }
    val barColor = MaterialTheme.colorScheme.onSurfaceVariant
    val handleColor = MaterialTheme.colorScheme.primary
    val shade = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    var width by remember { mutableStateOf(1f) }
    Box(
        Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
            .testTag(tag)
            .pointerInput(view) {
                awaitPointerEventScope {
                    while (true) {
                        val down = awaitPointerEvent()
                        val c = down.changes.firstOrNull() ?: continue
                        if (down.type != PointerEventType.Press || !c.pressed) continue
                        width = size.width.toFloat()
                        dragMs = TransitionEditing.msAt(c.position.x, width, view)
                        c.consume()
                        while (true) {
                            val e = awaitPointerEvent()
                            val ch = e.changes.firstOrNull { it.id == c.id } ?: break
                            if (!ch.pressed) break
                            if (ch.positionChanged()) { dragMs = TransitionEditing.msAt(ch.position.x, width, view); ch.consume() }
                        }
                        dragMs?.let(onMove)
                        dragMs = null
                    }
                }
            }
            .onPointerEvent(PointerEventType.Scroll) { e ->
                val c = e.changes.firstOrNull() ?: return@onPointerEvent
                if (c.scrollDelta.y == 0f) return@onPointerEvent
                view = TransitionEditing.zoom(view, TransitionEditing.msAt(c.position.x, width, view), c.scrollDelta.y, bounds)
                c.consume()
            },
    ) {
        Canvas(Modifier.fillMaxWidth().height(84.dp)) {
            width = size.width
            val span = (view.last - view.first).coerceAtLeast(1).toFloat()
            fun x(ms: Long) = (ms - view.first) / span * size.width
            // The overlap, shaded.
            val o0 = x(overlap.first).coerceIn(0f, size.width); val o1 = x(overlap.last).coerceIn(0f, size.width)
            if (o1 > o0) drawRect(shade, Offset(o0, 0f), Size(o1 - o0, size.height))
            bars?.let { bs ->
                val w = size.width / bs.size
                for ((i, v) in bs.withIndex()) {
                    val h = (v * (size.height - 12f)).coerceAtLeast(2f)
                    drawRect(barColor.copy(alpha = 0.7f), Offset(i * w + w * 0.15f, (size.height - h) / 2), Size(w * 0.7f, h))
                }
            } ?: drawLine(barColor.copy(alpha = 0.5f), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2f)
            val hx = x(shown)
            if (hx in 0f..size.width) {
                drawLine(handleColor, Offset(hx, 0f), Offset(hx, size.height), 3f)
                drawCircle(handleColor, 7f, Offset(hx, size.height / 2))
            }
        }
    }
    Spacer(Modifier.height(2.dp))
}
