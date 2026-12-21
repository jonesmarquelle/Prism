package desktop.ui.settings.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.tr
import desktop.player.MixWhy

/** Crossfade's four choices, one face over `mix`, `mix_auto` and `mix_automix` (the phone's SoundChoices.Crossfade). */
internal enum class Crossfade(val label: String) {
    OFF(tr(R.string.off)), AUTO(tr(R.string.automatic_plain)), FIXED(tr(R.string.fixed_length)), AUTOMIX(tr(R.string.automix));

    companion object {
        fun of(s: AppSettings): Crossfade = when {
            !s.mix.on -> OFF
            s.mix.automix -> AUTOMIX
            s.mix.auto -> AUTO
            else -> FIXED
        }

        /** What a choice's card says under its example (the phone's crossfadeDetail). */
        fun detail(x: Crossfade): String = tr(
            when (x) {
                OFF -> R.string.crossfade_off_detail
                AUTO -> R.string.crossfade_auto_detail
                FIXED -> R.string.crossfade_fixed_detail
                AUTOMIX -> R.string.crossfade_automix_detail
            },
        )

        /** The two volumes across a change of song for each choice (the phone's crossfadeGains): the next song's, the ending one's. */
        fun gains(x: Crossfade, p: Float): Pair<Float, Float> {
            fun ramp(from: Float, to: Float) = ((p - from) / (to - from)).coerceIn(0f, 1f)
            return when (x) {
                OFF -> (if (p >= 0.54f) 1f else 0f) to (if (p <= 0.46f) 1f else 0f)
                AUTO -> ramp(0.2f, 0.8f) to 1f - ramp(0.2f, 0.8f)
                FIXED -> ramp(0.35f, 0.65f) to 1f - ramp(0.35f, 0.65f)
                AUTOMIX -> (0.85f * ramp(0.25f, 0.35f) + 0.15f * ramp(0.6f, 0.62f)) to (if (p < 0.6f) 1f else 1f - ramp(0.6f, 0.75f))
            }
        }

        /**
         * Crossfade's ⓘ: what the choices do, Automix's in a paragraph of its own, and (the phone's #493) "Last time: …"
         * when the last two songs didn't blend.
         */
        fun info(last: MixWhy?): String {
            val base = tr(R.string.crossfade_choice_info) + "\n\n" + tr(R.string.automix_info) + "\n\n" + tr(R.string.crossfade_transition_editor_hint)
            return if (last == null) base else base + "\n\n" + tr(R.string.mix_why_last, tr(last.text))
        }
    }
}

/** Two volumes drawn over a card (the phone's CurveSample and CrossfadeSample): the incoming song in accent, the ending one gray. */
@Composable
internal fun GainsSample(beats: Boolean = false, gains: (Float) -> Pair<Float, Float>) {
    val incoming = MaterialTheme.colorScheme.primary
    val outgoing = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
    val tick = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    Canvas(Modifier.fillMaxWidth().height(44.dp)) {
        val steps = 80
        fun path(pick: (Pair<Float, Float>) -> Float) = Path().apply {
            for (i in 0..steps) {
                val p = i.toFloat() / steps
                val y = size.height - pick(gains(p)) * (size.height - 4f) - 2f
                if (i == 0) moveTo(p * size.width, y) else lineTo(p * size.width, y)
            }
        }
        if (beats) for (b in 1..9) {
            val bx = size.width * b / 10f
            drawLine(tick, Offset(bx, size.height - 6.dp.toPx()), Offset(bx, size.height), 1.dp.toPx())
        }
        val stroke = Stroke(2.dp.toPx(), cap = StrokeCap.Round)
        drawPath(path { it.second }, outgoing, style = stroke)
        drawPath(path { it.first }, incoming, style = stroke)
    }
}

@Composable
internal fun CrossfadeSample(x: Crossfade) = GainsSample(beats = x == Crossfade.AUTOMIX) { Crossfade.gains(x, it) }

@Composable
internal fun CurveSample(curve: CrossfadeCurve) = GainsSample { curve.gains(it) }
