package desktop.ui.player

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.music.R
import com.prism.music.data.prefs.PlayerButton
import com.prism.music.data.prefs.ScrubberStyle
import com.prism.music.data.prefs.ScrubberThumb
import com.prism.music.data.prefs.TransportStyle
import com.prism.music.data.prefs.shows
import com.prism.music.tr
import com.prism.music.ui.player.scrubberFill
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.PrismTokens
import desktop.player.RepeatMode
import desktop.ui.theme.PrismDesktopTheme
import com.prism.music.ui.theme.PrismIcons as Glyphs

/** The player's ink: white on its dark backgrounds, as the theme gives it. */
@Composable
internal fun ink(): Color = PrismDesktopTheme.colors.fullPlayerOnBg

/**
 * The progress bar (the phone's ThinSlider, for a mouse): a capsule that thickens while held or under the mouse, its played
 * part in [fill] (null: the split light), a knob as [knob] picks, the waveform as bars ([wave]), Ribbons' strands
 * ([ribbons], their phase in seconds), and [marks] (the best part) as hairlines. Pressing or dragging calls [onScrub];
 * letting go calls [onRelease].
 */
@Composable
fun ProgressLine(
    value: Float,
    onScrub: (Float) -> Unit,
    onRelease: () -> Unit,
    idleHeight: Dp,
    activeHeight: Dp,
    modifier: Modifier = Modifier,
    fill: Brush? = null,
    spectrum: Boolean = true,
    knob: ScrubberThumb = ScrubberThumb.NONE,
    wave: FloatArray? = null,
    marks: List<Float> = emptyList(),
    ribbons: (() -> Float)? = null,
) {
    val color = ink()
    var dragging by remember { mutableStateOf(false) }
    val hover = remember { MutableInteractionSource() }
    val hovered by hover.collectIsHoveredAsState()
    val scrub by rememberUpdatedState(onScrub)
    val release by rememberUpdatedState(onRelease)
    val height by animateDpAsState(if (dragging || hovered) activeHeight else idleHeight, label = "barHeight")
    val strands = remember { List(3) { Path() } }
    Box(
        modifier.fillMaxWidth().height(activeHeight + 18.dp).hoverable(hover)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    dragging = true
                    scrub((down.position.x / size.width).coerceIn(0f, 1f))
                    while (true) {
                        val e = awaitPointerEvent()
                        val p = e.changes.firstOrNull { it.id == down.id } ?: break
                        if (!p.pressed) { p.consume(); break }
                        scrub((p.position.x / size.width).coerceIn(0f, 1f))
                        p.consume()
                    }
                    dragging = false
                    release()
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val r = CornerRadius(size.height / 2f)
            val filled = size.width * value.coerceIn(0f, 1f)
            val brush = fill ?: if (spectrum) Brush.horizontalGradient(*PrismTokens.spectrumColors(true).toTypedArray(), startX = 0f, endX = size.width) else null
            if (wave != null && wave.isNotEmpty()) {
                val step = size.width / wave.size
                val w = (step * 0.6f).coerceAtLeast(1f)
                wave.forEachIndexed { i, v ->
                    val h = size.height * (0.18f + 0.82f * v.coerceIn(0f, 1f))
                    val x = step * i + (step - w) / 2
                    val top = Offset(x, (size.height - h) / 2)
                    if (x + w / 2 <= filled) {
                        if (brush != null) drawRoundRect(brush, top, Size(w, h), CornerRadius(w / 2)) else drawRoundRect(color.copy(alpha = 0.92f), top, Size(w, h), CornerRadius(w / 2))
                    } else drawRoundRect(color.copy(alpha = 0.22f), top, Size(w, h), CornerRadius(w / 2))
                }
            } else {
                drawRoundRect(color.copy(alpha = 0.20f), cornerRadius = r)
                if (filled > 0f) {
                    val played = Size(filled.coerceAtLeast(size.height).coerceAtMost(size.width), size.height)
                    if (brush != null) drawRoundRect(brush, size = played, cornerRadius = r) else drawRoundRect(color.copy(alpha = 0.92f), size = played, cornerRadius = r)
                    ribbons?.let { drawRibbons(strands, filled, it(), brush, color) }
                }
            }
            marks.forEach { m ->
                val x = size.width * m.coerceIn(0f, 1f)
                drawLine(color.copy(alpha = 0.34f), Offset(x, -1.5.dp.toPx()), Offset(x, size.height + 1.5.dp.toPx()), 1.dp.toPx(), StrokeCap.Round)
            }
            if (knob != ScrubberThumb.NONE) {
                val base = (if (dragging) 9.dp else 7.dp).toPx()
                val x = filled.coerceIn(base, size.width - base)
                val y = size.height / 2
                when (knob) {
                    ScrubberThumb.LINE -> {
                        val half = maxOf(size.height / 2 + 5.dp.toPx(), base)
                        drawLine(Color.Black.copy(alpha = 0.18f), Offset(x, y - half + 1f), Offset(x, y + half + 1f), 4.5f, StrokeCap.Round)
                        drawLine(color, Offset(x, y - half), Offset(x, y + half), 3.dp.toPx(), StrokeCap.Round)
                    }
                    ScrubberThumb.RING -> {
                        drawCircle(Color.Black.copy(alpha = 0.55f), base, Offset(x, y))
                        drawCircle(color, base, Offset(x, y), style = Stroke(2.dp.toPx()))
                    }
                    else -> {
                        drawCircle(Color.Black.copy(alpha = 0.18f), base + 1.5f, Offset(x, y + 1f))
                        drawCircle(color, base, Offset(x, y))
                    }
                }
            }
        }
    }
}

/** Ribbons (the phone's drawRibbonStrands): thin strands rising off the played part and back onto it. */
private fun DrawScope.drawRibbons(paths: List<Path>, filled: Float, phase: Float, brush: Brush?, color: Color) {
    val strands = listOf(Triple(0.21f, 0.32f, 0.70f) to 0f, Triple(0.30f, -0.22f, 0.50f) to 1.7f, Triple(0.43f, 0.45f, 0.36f) to 3.9f)
    val rise = 8.dp.toPx() + size.height * 0.4f
    val step = 3.dp.toPx()
    val fadeIn = 28.dp.toPx()
    val fadeOut = 14.dp.toPx()
    val end = filled - fadeOut * 0.4f
    if (end <= step) return
    val stroke = Stroke(1.4.dp.toPx(), cap = StrokeCap.Round)
    strands.forEachIndexed { k, (s, shift) ->
        val (wave, speed, alpha) = s
        val path = paths[k]
        path.reset()
        val lambda = size.width * wave
        var x = 0f
        var first = true
        while (x <= end) {
            val env = (x / fadeIn).coerceIn(0f, 1f) * ((filled - x) / fadeOut).coerceIn(0f, 1f)
            val a = 2f * Math.PI.toFloat() * (x / lambda - phase * speed) + shift
            val y = -rise * env * (0.5f - 0.5f * kotlin.math.cos(a))
            if (first) { path.moveTo(x, y); first = false } else path.lineTo(x, y)
            x += step
        }
        if (brush != null) drawPath(path, brush, alpha = alpha, style = stroke) else drawPath(path, color, alpha = alpha * 0.9f, style = stroke)
    }
}

/** The calm outline the phone draws while a song isn't scanned (SongWaves.CALM): the desktop doesn't scan songs yet. */
internal val CALM_WAVE: FloatArray = FloatArray(100) { i ->
    val t = i / 99f
    val swell = kotlin.math.sin(t * Math.PI).toFloat()
    val ripple = 0.5f + 0.5f * kotlin.math.sin(i * 0.45).toFloat()
    (0.16f + 0.16f * swell + 0.08f * ripple * swell).coerceIn(0.12f, 0.42f)
}

/**
 * The progress bar with its times (Settings → Player → Progress bar and times): its style, color, thickness and knob,
 * which times show and whether the right one is the length or the time left (a click on it switches, [onToggleLength]).
 * [center] goes between the times (the best part, or the stream's quality).
 */
@Composable
fun PlayerProgress(
    positionMs: Long,
    durationMs: Long,
    playing: Boolean,
    cover: String?,
    onSeek: (Long) -> Unit,
    onToggleLength: () -> Unit,
    modifier: Modifier = Modifier,
    bestMark: Float? = null,
    small: Boolean = false,
    center: @Composable BoxScope.() -> Unit = {},
) {
    val s = LocalAppSettings.current
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration = durationMs.coerceAtLeast(1)
    val shown = scrub ?: (positionMs.toFloat() / duration).coerceIn(0f, 1f)
    val style = s.scrubberStyle
    val wave = if (style == ScrubberStyle.WAVE) CALM_WAVE else null
    val thick = if (wave != null) 1f else s.scrubberThickness
    val (idle, held) = if (wave != null) 22.dp to 26.dp else PlayerLook.barHeights(style, thick)
    val phase = remember { mutableFloatStateOf(0f) }
    if (style == ScrubberStyle.RIBBONS && playing && !s.reduceMotion) LaunchedEffect(Unit) {
        var last = 0L
        while (true) withFrameNanos { t -> if (last != 0L) phase.floatValue += (t - last) / 1e9f; last = t }
    }
    val muted = PrismDesktopTheme.colors.fullPlayerMuted
    val times = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
    Column(modifier.fillMaxWidth().testTag("full_player_progress")) {
        ProgressLine(
            shown, { scrub = it }, { scrub?.let { onSeek((it * duration).toLong()) }; scrub = null },
            idleHeight = if (small) idle * 0.8f else idle, activeHeight = if (small) held * 0.8f else held,
            modifier = Modifier.testTag("full_player_progress_bar_${style.name.lowercase()}"),
            fill = scrubberFill(s.scrubberColor, cover), knob = PlayerLook.knob(s), wave = wave,
            marks = listOfNotNull(bestMark),
            ribbons = if (style == ScrubberStyle.RIBBONS) ({ phase.floatValue }) else null,
        )
        val (elapsed, right) = PlayerLook.times(s.player.times)
        if (elapsed || right) Box(Modifier.fillMaxWidth().offset(y = (-6).dp).heightIn(min = 16.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (elapsed) Text(PlayerLook.formatTime((shown * duration).toLong()), style = times, color = muted, modifier = Modifier.testTag("full_player_time_elapsed"))
                else Spacer(Modifier.width(1.dp))
                if (right) Text(
                    PlayerLook.rightTime((shown * duration).toLong(), durationMs, s.showTrackLength), style = times, color = muted,
                    modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onToggleLength).testTag("full_player_time_right"),
                )
            }
            center()
        } else Box(Modifier.fillMaxWidth().heightIn(min = 16.dp)) { center() }
    }
}

/** "Best part" in the middle under the bar (the phone's chip): a click skips there. */
@Composable
fun BoxScope.BestPartChip(onClick: () -> Unit) {
    val c = ink()
    Row(
        Modifier.align(Alignment.Center).clip(CircleShape).background(c.copy(alpha = 0.08f))
            .border(1.dp, PrismTokens.spectrumRing(), CircleShape).clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 3.dp).testTag("full_player_best_part"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Glyphs.named("Flame"), null, tint = c.copy(alpha = 0.92f), modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(5.dp))
        Text(tr(R.string.best_part), style = MaterialTheme.typography.labelMedium, color = c.copy(alpha = 0.92f))
    }
}

/** The stream's quality under the bar ("Opus · 160 kbps"). */
@Composable
fun BoxScope.QualityLabel(text: String) {
    Text(
        text, style = MaterialTheme.typography.labelSmall, color = PrismDesktopTheme.colors.fullPlayerMuted,
        modifier = Modifier.align(Alignment.Center).testTag("full_player_quality"),
    )
}

/** Holding previous or next this long seeks instead (the phone's HOLD_TO_SEEK_MS), again every [HOLD_REPEAT_MS]. */
private const val HOLD_MS = 400L
private const val HOLD_REPEAT_MS = 450L

/**
 * Previous, play / pause and next in Player → Controls' style (Classic glyphs, a filled play button, or rings), the split
 * light ring round play (Ring on the play button), shuffle and repeat either side when they're on the player, and
 * holding previous or next seeking by Keys & mouse → Hold previous / next ([holdSeconds], 0 off).
 */
@Composable
fun TransportControls(
    playing: Boolean,
    shuffle: Boolean,
    repeat: RepeatMode,
    onPrevious: () -> Unit,
    onTogglePlay: () -> Unit,
    onNext: () -> Unit,
    onSeekBy: (Long) -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    modifier: Modifier = Modifier,
    small: Boolean = false,
    minimal: Boolean = false,
    /** Shuffle and repeat may sit beside the transport (Player → Shuffle and repeat); not in the full window view. */
    modes: Boolean = true,
    /** Smart Shuffle is on: its own icon on the shuffle button, as on the phone. */
    smartShuffle: Boolean = false,
) {
    val s = LocalAppSettings.current
    val style = s.transportStyle
    val skips = s.shows(com.prism.music.data.prefs.PlayerPart.PREV_NEXT) && !minimal
    val withModes = modes && s.player.shuffleRepeat && !minimal
    val hold = s.holdSeekSeconds * 1000L
    val c = ink()
    val playSize = when { minimal -> 76.dp; small -> 48.dp; else -> 60.dp }
    val skip = if (small) 26.dp else 32.dp
    Row(
        modifier.fillMaxWidth().testTag("full_player_transport_${style.name.lowercase()}"),
        horizontalArrangement = Arrangement.spacedBy(if (small) 12.dp else 20.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (withModes) ModeGlyph(Glyphs.named(if (smartShuffle) "SmartShuffle" else "Shuffle"), tr(R.string.shuffle), shuffle, tag = "full_player_shuffle", onClick = onToggleShuffle)
        if (skips) SkipGlyph(
            Glyphs.named(if (style == TransportStyle.GLYPHS) "Backward" else "Previous"), tr(R.string.widget_previous), skip, c,
            onClick = onPrevious, onHold = if (hold > 0) ({ onSeekBy(-hold) }) else null, tag = "full_player_previous",
        )
        if (style == TransportStyle.GLYPHS) {
            Box(
                Modifier.size(playSize).clip(CircleShape).clickable(onClick = onTogglePlay).testTag("full_player_play_pause"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Glyphs.named(if (playing) "Pause" else "Play"),
                    if (playing) tr(R.string.widget_pause) else tr(R.string.widget_play), tint = c, modifier = Modifier.size(playSize * 0.62f),
                )
            }
        } else PlayDisc(playing, filled = style == TransportStyle.BUTTON, ring = s.view.playRing, size = playSize, onClick = onTogglePlay)
        if (skips) SkipGlyph(
            Glyphs.named(if (style == TransportStyle.GLYPHS) "Forward" else "Next"), tr(R.string.widget_next), skip, c,
            onClick = onNext, onHold = if (hold > 0) ({ onSeekBy(hold) }) else null, tag = "full_player_next",
        )
        if (withModes) ModeGlyph(
            Glyphs.named("Repeat"),
            when (repeat) { RepeatMode.ALL -> tr(R.string.repeat_all); RepeatMode.ONE -> tr(R.string.repeat_one); else -> tr(R.string.repeat_off) },
            repeat != RepeatMode.OFF, badge = if (repeat == RepeatMode.ONE) "1" else null, tag = "full_player_repeat", onClick = onCycleRepeat,
        )
    }
}

/** Play / pause in a disc, filled or on glass, edged with the split light when [ring] (the phone's PlayDisc). */
@Composable
private fun PlayDisc(playing: Boolean, filled: Boolean, ring: Boolean, size: Dp, onClick: () -> Unit) {
    val c = ink()
    val bg = PrismDesktopTheme.colors
    Box(
        Modifier.size(size).clip(CircleShape)
            .background(if (filled) bg.fullPlayerButtonBg else c.copy(alpha = 0.10f))
            .then(if (ring) Modifier.border(2.dp, PrismTokens.spectrumRing(), CircleShape) else Modifier)
            .clickable(onClick = onClick).testTag("full_player_play_pause"),
        contentAlignment = Alignment.Center,
    ) {
        if (ring) Box(Modifier.matchParentSize().testTag("full_player_play_ring"))
        Icon(
            Glyphs.named(if (playing) "Pause" else "Play"), if (playing) tr(R.string.widget_pause) else tr(R.string.widget_play),
            tint = if (filled) bg.fullPlayerButtonIcon else c, modifier = Modifier.size(size * if (filled) 0.46f else 0.4f),
        )
    }
}

/** Previous or next: a click changes songs; held, it seeks by [onHold] at once and again while held. */
@Composable
private fun SkipGlyph(icon: ImageVector, description: String, size: Dp, tint: Color, onClick: () -> Unit, onHold: (() -> Unit)?, tag: String) {
    val tap by rememberUpdatedState(onClick)
    val step by rememberUpdatedState(onHold)
    Box(
        Modifier.size(size + 14.dp).clip(CircleShape).testTag(tag)
            .semantics { contentDescription = description }
            .then(
                if (onHold == null) Modifier.clickable(onClick = onClick)
                else Modifier.pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown()
                        var up = false
                        val first = withTimeoutOrNull(HOLD_MS) { waitForUpOrCancellation().also { up = true } }
                        if (up) { if (first != null) { first.consume(); tap() }; return@awaitEachGesture }
                        do {
                            step?.invoke()
                            up = false
                            withTimeoutOrNull(HOLD_REPEAT_MS) { waitForUpOrCancellation()?.consume(); up = true }
                        } while (!up)
                    }
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = tint, modifier = Modifier.size(size))
    }
}

/** Shuffle or repeat beside the transport: bright with a dot under it when on, dim when off. */
@Composable
private fun ModeGlyph(icon: ImageVector, description: String, active: Boolean, badge: String? = null, tag: String, onClick: () -> Unit) {
    val c = ink()
    val alpha by animateFloatAsState(if (active) 1f else 0.45f, label = "modeAlpha")
    Box(
        Modifier.size(40.dp).clip(CircleShape).semantics { selected = active }.clickable(onClick = onClick).testTag(tag),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, tint = c.copy(alpha = alpha), modifier = Modifier.size(20.dp))
        if (badge != null) Text(badge, color = c, fontSize = 9.sp, fontWeight = FontWeight.Medium, modifier = Modifier.align(Alignment.TopEnd).padding(top = 5.dp, end = 6.dp))
        if (active) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(4.dp).clip(CircleShape).background(c))
    }
}

/**
 * The volume row: Prism's own volume (the desktop never moves the computer's), white, or like the progress bar with
 * "Volume bar like the progress bar" (its heights, thickness and light).
 */
@Composable
fun VolumeRow(level: Float, onChange: (Float) -> Unit, cover: String?, modifier: Modifier = Modifier) {
    val s = LocalAppSettings.current
    val c = ink()
    var dragged by remember { mutableStateOf<Float?>(null) }
    val like = s.volumeMatchesProgress
    val (idle, held) = if (like) PlayerLook.barHeights(s.scrubberStyle, s.scrubberThickness) else 6.dp to 10.dp
    Row(modifier.fillMaxWidth().testTag("full_player_volume"), verticalAlignment = Alignment.CenterVertically) {
        Icon(Glyphs.named("VolumeDown"), null, tint = c.copy(alpha = 0.5f), modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        ProgressLine(
            dragged ?: level, { dragged = it; onChange(it) }, { dragged = null }, idle, held,
            modifier = Modifier.weight(1f).testTag(if (like) "full_player_volume_like_progress" else "full_player_volume_plain"),
            fill = if (like) scrubberFill(s.scrubberColor, cover) else null, spectrum = like,
        )
        Spacer(Modifier.width(10.dp))
        Icon(Glyphs.named("VolumeUp"), null, tint = c.copy(alpha = 0.5f), modifier = Modifier.size(18.dp))
    }
}

/** What the bottom row's buttons stand for now, and what they do. */
class ButtonRowState(
    val lyricsOpen: Boolean,
    val queueShown: Boolean,
    val liked: Boolean,
    val onLyrics: () -> Unit,
    val onQueue: () -> Unit,
    val onLike: () -> Unit,
    val onAddToPlaylist: (() -> Unit)?,
    val onShare: (() -> Unit)?,
    val onRadio: (() -> Unit)?,
    /** desktop/sing: Sing's window (null: Sing isn't offered). */
    val onSing: (() -> Unit)? = null,
    val singOn: Boolean = false,
)

/**
 * The player's bottom row (Player → Buttons in the row), in one glass capsule or spread apart (Player → Buttons:
 * In a capsule / Apart). Only the buttons the desktop can do show ([PlayerLook.DESKTOP_BUTTONS]).
 */
@Composable
fun ButtonRow(buttons: List<PlayerButton>, pill: Boolean, st: ButtonRowState, modifier: Modifier = Modifier) {
    val c = ink()
    val width = when { buttons.size >= 6 -> 44.dp; buttons.size == 5 -> 48.dp; else -> 52.dp }
    Box(modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(
            if (pill) Modifier.clip(CircleShape).background(c.copy(alpha = 0.10f)).border(1.dp, c.copy(alpha = 0.16f), CircleShape).padding(4.dp).testTag("full_player_buttons_pill")
            else Modifier.fillMaxWidth().testTag("full_player_buttons_apart"),
            horizontalArrangement = if (pill) Arrangement.spacedBy(4.dp) else Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (b in buttons) when (b) {
                PlayerButton.LYRICS -> RowGlyph("Lyrics", if (st.lyricsOpen) tr(R.string.close_lyrics) else tr(R.string.lyrics), st.lyricsOpen, width, "lyrics", st.onLyrics)
                PlayerButton.QUEUE -> RowGlyph("Queue", tr(R.string.up_next), st.queueShown, width, "queue", st.onQueue)
                PlayerButton.LIKE -> RowGlyph("Heart", if (st.liked) tr(R.string.remove_from_liked) else tr(R.string.widget_like), st.liked, width, "like", st.onLike)
                PlayerButton.ADD_TO_PLAYLIST -> st.onAddToPlaylist?.let { RowGlyph("PlaylistAdd", tr(R.string.add_to_playlist), false, width, "add_to_playlist", it) }
                PlayerButton.SHARE -> st.onShare?.let { RowGlyph("Share", tr(R.string.share), false, width, "share", it) }
                PlayerButton.RADIO -> st.onRadio?.let { RowGlyph("Radio", tr(R.string.start_radio), false, width, "radio", it) }
                PlayerButton.SING -> st.onSing?.let { RowGlyph("Mic", tr(R.string.sing), st.singOn, width, "sing", it) }
                else -> {}
            }
        }
    }
}

@Composable
private fun RowGlyph(icon: String, description: String, on: Boolean, width: Dp, tag: String, onClick: () -> Unit) {
    val c = ink()
    Box(
        Modifier.size(width = width, height = 40.dp).clip(CircleShape)
            .background(if (on) c.copy(alpha = 0.16f) else Color.Transparent)
            .semantics { selected = on }.clickable(onClick = onClick).testTag("full_player_button_$tag"),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Glyphs.named(icon), description, tint = c.copy(alpha = if (on) 1f else 0.7f), modifier = Modifier.size(22.dp))
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp).size(width = 14.dp, height = 2.dp).clip(CircleShape).background(PrismTokens.spectrum))
    }
}
