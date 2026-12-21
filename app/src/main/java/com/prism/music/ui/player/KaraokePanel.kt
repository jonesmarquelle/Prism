package com.prism.music.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.playback.karaoke.Karaoke
import com.prism.music.playback.karaoke.KaraokeScore
import com.prism.music.tr
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.PrismTokens

/** The grade's word. */
internal fun karaokeGradeWord(g: KaraokeScore.Grade): String = when (g) {
    KaraokeScore.Grade.SUPERSTAR -> tr(R.string.karaoke_superstar)
    KaraokeScore.Grade.GREAT -> tr(R.string.karaoke_great)
    KaraokeScore.Grade.GOOD -> tr(R.string.karaoke_good)
    KaraokeScore.Grade.KEEP_GOING -> tr(R.string.karaoke_keep_going)
}

/** What the score's line says when it isn't scoring, or null when there's nothing to show. */
internal fun karaokeWords(state: Karaoke.State): String? = when (state) {
    Karaoke.State.Off -> null
    Karaoke.State.Waiting -> tr(R.string.karaoke_waiting)
    Karaoke.State.NoSeparation -> tr(R.string.karaoke_no_separation)
    Karaoke.State.Preparing -> tr(R.string.karaoke_preparing)
    Karaoke.State.NotScored -> tr(R.string.karaoke_not_scored)
    Karaoke.State.VoiceOn -> tr(R.string.karaoke_voice_on)
    is Karaoke.State.NoMic -> if (state.permission) tr(R.string.karaoke_allow_mic) else tr(R.string.the_microphone_isn_t_available)
    is Karaoke.State.Scoring -> null
}

/**
 * 1.9.0 Karaoke (preview): Sing's score over the open lyrics, a glass line in Sing's look. While scoring, a small pitch
 * line (the song's notes as faint bars, the singer's pitch as a colored trail folded into their octave, "now" in the
 * middle) and the score; in Performance mode only the score. At the song's end, the final score and its grade (a tap
 * puts it away). Only there with "Score my singing" and Sing on; the microphone listens only while this is on screen
 * and Prism is in the foreground ([Karaoke.attach]).
 */
@Composable
fun KaraokePanel(song: Song, modifier: Modifier = Modifier) {
    val c = LocalContainer.current
    val settings = LocalAppSettings.current
    val singOn by c.sing.on.collectAsState()
    if (!settings.lyrics.singScore || !singOn || !c.sing.canSing(song)) return
    val k = c.karaoke
    // On screen and in the foreground: the score runs; off screen or in the background, the microphone stops at once.
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        var on = false
        fun set(want: Boolean) { if (want != on) { on = want; if (want) k.attach() else k.detach() } }
        val watch = LifecycleEventObserver { _, _ -> set(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) }
        owner.lifecycle.addObserver(watch)
        set(owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose { owner.lifecycle.removeObserver(watch); set(false) }
    }
    val state by k.state.collectAsState()
    val final by k.final.collectAsState()
    val shape = LocalUi.current.button
    val f = final
    if (f != null) LaunchedEffect(f) { kotlinx.coroutines.delay(FINAL_SHOWN_MS); k.dismissFinal() }
    val words = karaokeWords(state)
    val scoring = state as? Karaoke.State.Scoring
    if (f == null && words == null && scoring == null) return
    Row(
        modifier.fillMaxWidth().padding(horizontal = 4.dp).height(KARAOKE_HEIGHT).clip(shape)
            .background(Color.White.copy(alpha = 0.10f))
            .border(1.dp, Color.White.copy(alpha = 0.16f), shape)
            .then(if (f != null) Modifier.clickable(onClickLabel = tr(R.string.dismiss)) { k.dismissFinal() } else Modifier)
            .testTag("karaokePanel")
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val text = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum")
        when {
            f != null -> {
                val score = f.score.toInt().coerceIn(0, 100)
                Text(
                    tr(R.string.karaoke_your_score) + "  $score · " + karaokeGradeWord(f.grade),
                    Modifier.weight(1f).testTag("karaokeFinal"), style = MaterialTheme.typography.titleSmall, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            scoring != null -> {
                val score = scoring.score.takeIf { !it.isNaN() }?.toInt()?.coerceIn(0, 100)
                if (!settings.performanceMode) {
                    PitchLine(k, scoring, Modifier.weight(1f).fillMaxHeight().padding(vertical = 6.dp))
                    Spacer(Modifier.width(12.dp))
                } else Spacer(Modifier.weight(1f))
                Text(
                    when {
                        score != null -> tr(R.string.karaoke_score, score)
                        scoring.listening -> tr(R.string.listening)
                        else -> tr(R.string.paused)
                    },
                    Modifier.testTag("karaokeScore").semantics { contentDescription = score?.let { tr(R.string.karaoke_score, it) } ?: "" },
                    style = text, color = Color.White.copy(alpha = 0.9f), maxLines = 1,
                )
            }
            else -> Text(
                words!!, Modifier.weight(1f).testTag("karaokeWords"), style = text, color = Color.White.copy(alpha = 0.85f),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * The pitch line: [WINDOW] frames (2 s) either side of now. The song's notes as faint bars; the singer's pitch, folded
 * into the octave of the note it's measured against, as a trail up to now; the range ±[RANGE] semitones about the
 * notes in view.
 */
@Composable
private fun PitchLine(k: Karaoke, s: Karaoke.State.Scoring, modifier: Modifier) {
    val score = k.scoring ?: return
    val ref = score.ref
    val sung = score.sung
    val key = score.key
    val trail = PrismTokens.spectrumColors(true).map { it.second }
    val color = trail.getOrElse(trail.size / 2) { Color.White }
    Canvas(modifier) {
        val now = s.index
        if (now < 0) return@Canvas
        val from = now - WINDOW
        val to = now + WINDOW
        // The middle: the median of the notes in view (the last known when there are none).
        val inView = (maxOf(0, from)..minOf(ref.size - 1, to)).mapNotNull { i -> ref[i].takeIf { !it.isNaN() }?.plus(key) }
        val mid = if (inView.isEmpty()) return@Canvas else inView.sorted()[inView.size / 2]
        val w = size.width
        val h = size.height
        fun x(i: Int) = (i - from).toFloat() / (to - from) * w
        fun y(m: Float) = (h / 2 - (m - mid) / RANGE * (h / 2)).coerceIn(0f, h)
        val bar = 3.dp.toPx()
        for (i in maxOf(0, from) until minOf(ref.size - 1, to)) {
            val a = ref[i]; val b = ref[i + 1]
            if (a.isNaN() || b.isNaN()) continue
            drawLine(Color.White.copy(alpha = 0.30f), Offset(x(i), y(a + key)), Offset(x(i + 1), y(b + key)), bar, StrokeCap.Round)
        }
        // The singer, folded into the octave of the note (or the middle where the song has none).
        fun fold(i: Int): Float {
            val v = sung[i]
            if (v.isNaN()) return Float.NaN
            val target = ref[i].takeIf { !it.isNaN() }?.plus(key) ?: mid
            return v + 12f * kotlin.math.round((target - v) / 12f)
        }
        var prev = Float.NaN
        for (i in maxOf(0, from)..minOf(sung.size - 1, now)) {
            val v = fold(i)
            if (!v.isNaN() && !prev.isNaN()) drawLine(color, Offset(x(i - 1), y(prev)), Offset(x(i), y(v)), 2.dp.toPx(), StrokeCap.Round)
            prev = v
        }
        drawLine(Color.White.copy(alpha = 0.45f), Offset(x(now), 0f), Offset(x(now), h), 1.dp.toPx())
        if (!prev.isNaN()) drawCircle(color, 3.5.dp.toPx(), Offset(x(now), y(prev)))
    }
}

private val KARAOKE_HEIGHT = 44.dp
private const val WINDOW = 100
private const val RANGE = 8f
private const val FINAL_SHOWN_MS = 12_000L
