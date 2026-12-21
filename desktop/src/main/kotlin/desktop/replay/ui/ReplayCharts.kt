package desktop.replay.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.music.data.db.DayTotal
import com.prism.music.data.db.MonthTotal
import com.prism.music.ui.screens.CalendarGrid
import com.prism.music.ui.screens.ClockGrid
import com.prism.music.ui.screens.ReplayTags
import com.prism.music.ui.screens.monthBarLabel
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle as DateStyle
import java.time.temporal.WeekFields
import java.util.Locale

/** The week's first day as the computer's region starts it. */
internal fun firstDayOfWeek(): DayOfWeek = WeekFields.of(Locale.getDefault()).firstDayOfWeek

/** Months' listening as bars, each with its number over it (the phone's MonthChart: "Hours by month"). */
@Composable
internal fun MonthBars(months: List<MonthTotal>, hours: Boolean, ink: Color, bar: Color, modifier: Modifier = Modifier) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 11.sp, color = ink.copy(alpha = 0.75f))
    val locale = Locale.getDefault()
    Canvas(modifier) {
        if (months.isEmpty()) return@Canvas
        val most = months.maxOf { it.ms }.coerceAtLeast(1L).toFloat()
        val labelH = 16.dp.toPx()
        val step = size.width / months.size
        val w = step * 0.6f
        months.forEachIndexed { i, m ->
            val x = step * i + (step - w) / 2
            val h = ((size.height - labelH * 2) * (m.ms / most)).coerceAtLeast(if (m.ms > 0) 3.dp.toPx() else 0f)
            val top = size.height - labelH - h
            drawRoundRect(bar.copy(alpha = if (m.ms == months.maxOf { it.ms }) 1f else 0.72f), Offset(x, top), Size(w, h), CornerRadius(minOf(w / 2, 6.dp.toPx())))
            val num = monthBarLabel(m.ms, hours)
            if (num.isNotEmpty()) {
                val t = measurer.measure(num, style)
                drawText(t, topLeft = Offset(x + w / 2 - t.size.width / 2, top - t.size.height - 2))
            }
            val name = m.month.split("-").mapNotNull { it.toIntOrNull() }.getOrNull(1)
                ?.let { java.time.Month.of(it).getDisplayName(DateStyle.SHORT, locale) } ?: m.month
            val t = measurer.measure(name, style)
            drawText(t, topLeft = Offset(x + w / 2 - t.size.width / 2, size.height - t.size.height))
        }
    }
}

/**
 * The listening clock: the week's days down, the day's 24 hours across, each cell as strong as its listening against
 * the busiest ([ClockGrid], the phone's sums). A click picks an hour ([onHour]).
 */
@Composable
internal fun ClockChart(cells: LongArray, max: Long, ink: Color, hue: Color, modifier: Modifier = Modifier, selectedHour: Int? = null, onHour: ((Int) -> Unit)? = null) {
    val rows = ClockGrid.rows(firstDayOfWeek())
    val measurer = rememberTextMeasurer()
    val labelStyle = TextStyle(fontSize = 11.sp, color = ink.copy(alpha = 0.7f))
    val names = rows.map { ClockGrid.dayName(it, style = DateStyle.SHORT) }
    val labelW = with(LocalDensity.current) { (names.maxOfOrNull { measurer.measure(it, labelStyle).size.width } ?: 0).toDp() + 8.dp }
    Column(modifier.testTag(ReplayTags.CLOCK_GRID)) {
        Row {
            Column(Modifier.width(labelW)) {
                names.forEach { Text(it, style = MaterialTheme.typography.labelSmall, color = ink.copy(alpha = 0.7f), modifier = Modifier.height(18.dp)) }
            }
            Canvas(
                Modifier.weight(1f).height(18.dp * 7).then(
                    if (onHour != null) Modifier.pointerInput(Unit) {
                        detectTapGestures { p -> ClockGrid.hourAt(p.x, size.width.toFloat())?.let(onHour) }
                    } else Modifier,
                ),
            ) {
                val cw = size.width / 24f
                val ch = size.height / 7f
                val gap = 2.dp.toPx()
                for ((r, weekday) in rows.withIndex()) for (h in 0 until 24) {
                    val v = cells[weekday * 24 + h]
                    val a = if (v <= 0 || max <= 0) 0.06f else 0.18f + 0.82f * (v.toFloat() / max)
                    val color = if (v <= 0) ink.copy(alpha = 0.06f) else hue.copy(alpha = a)
                    drawRoundRect(color, Offset(h * cw + gap / 2, r * ch + gap / 2), Size(cw - gap, ch - gap), CornerRadius(3.dp.toPx()))
                }
                selectedHour?.let { h ->
                    drawRoundRect(ink.copy(alpha = 0.8f), Offset(h * cw, 0f), Size(cw, size.height), CornerRadius(4.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()))
                }
            }
        }
        Row(Modifier.padding(start = labelW)) {
            listOf(0, 6, 12, 18).forEach { h ->
                Text(ClockGrid.hourLabel(h, is24 = false), style = MaterialTheme.typography.labelSmall, color = ink.copy(alpha = 0.7f), modifier = Modifier.weight(1f))
            }
        }
    }
}

/** The listening calendar: months side by side, each day as strong as its listening ([CalendarGrid], the phone's layout). */
@Composable
internal fun CalendarChart(days: Map<LocalDate, DayTotal>, months: List<YearMonth>, max: Long, ink: Color, hue: Color, modifier: Modifier = Modifier) {
    val first = firstDayOfWeek()
    val measurer = rememberTextMeasurer()
    val style = TextStyle(fontSize = 11.sp, color = ink.copy(alpha = 0.75f))
    val locale = Locale.getDefault()
    BoxWithConstraints(modifier.testTag(ReplayTags.CALENDAR_GRID)) {
        val density = LocalDensity.current.density
        val widthPx = constraints.maxWidth.toFloat()
        val layout = CalendarGrid.Layout(widthPx, months.size, density)
        val heightDp = (layout.height / density).dp
        Canvas(Modifier.fillMaxWidth().height(heightDp)) {
            months.forEachIndexed { i, ym ->
                val o = layout.monthOrigin(i)
                val name = ym.month.getDisplayName(DateStyle.SHORT, locale) + if (months.first().year != months.last().year) " ${ym.year % 100}" else ""
                drawText(measurer.measure(name, style), topLeft = o)
                for (row in 0 until 6) for (col in 0 until 7) {
                    val d = CalendarGrid.dayAt(ym, first, col, row) ?: continue
                    val level = CalendarGrid.level(days[d]?.ms ?: 0, max)
                    val color = if (level == 0) ink.copy(alpha = 0.07f) else hue.copy(alpha = 0.25f + 0.1875f * level)
                    drawRoundRect(color, layout.cellOrigin(i, col, row), Size(layout.cell, layout.cell), CornerRadius(layout.cell * 0.22f))
                }
            }
        }
        Spacer(Modifier.height(heightDp))
    }
}
