package com.prism.music.ui.screens

// Desktop stand-in for the parts of the phone's ReplayScreen.kt that aren't its screen, copied as they are: Replay's
// stretches of time (Period, range, the chips), the listening time's words, the clock's and calendar's grids, the
// sections' rules and their test tags. The shared ReplayTimeline.kt, ReplayCards.kt and RecapHomeCard.kt reach for them,
// and the desktop's own Replay page (desktop.replay.ui) draws with them. The phone's screen itself is a phone page
// (its container, navigation, Android's share sheet and video recording), so it stays there.
// Phone-side follow-up: move these into a file of their own (ReplayParts.kt) on the phone; this copy then goes and the
// file is shared through copyShared like the rest. Only one change: ClockGrid.hourLabel's 12/24-hour pattern.

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.material3.MaterialTheme
import com.prism.music.R
import com.prism.music.data.db.DayTotal
import com.prism.music.data.db.HourTotal
import com.prism.music.data.db.SongPlays
import com.prism.music.data.db.mergeUploads
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.lit
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale

internal fun SongPlays.toSong() = Song(
    id = songId, title = title,
    artists = artistName.split(", ").mapIndexed { i, n -> ArtistRef(n, if (i == 0) artistId else null) },
    album = albumTitle?.let { AlbumRef(it) }, durationSec = durationSec, thumbnail = thumbnail,
)

/** Replay's own colors, or the theme's when "Use theme colors" is on: always dark enough for white text. */
@Composable
fun replayGradient(): List<Color> {
    val scheme = MaterialTheme.colorScheme
    return if (LocalAppSettings.current.replayThemeColors) listOf(scheme.primary.compositeDark(0.6f), scheme.tertiary.compositeDark(0.5f), scheme.secondary.compositeDark(0.6f))
    else listOf(Color(0xFFFF3B5C).lit(), Color(0xFF7C5CFF).lit(), Color(0xFF00B4D8).lit())
}

/** White text on [bg], or near-black when that reads better (the phone's inkOn). */
internal fun inkOn(bg: Color): Color = if (bg.luminance() > 0.18f) Color(0xFF111111) else Color.White

internal fun Color.compositeDark(amount: Float = 0.7f): Color = Color(red * (1 - amount), green * (1 - amount), blue * (1 - amount), 1f)

/**
 * A stretch of Replay: today, this week, this month, the last 30 days, a calendar year (its Rewind), everything, or
 * (1.7.8, #149) any month ([year] + [month], 0–11) or any days ([fromDay]..[toDay], days since 1970 on the phone's clock).
 * 1.8.4 (D58, D59): yesterday and last week too (last month is its month, [lastMonth]).
 */
internal data class Period(val kind: Kind, val year: Int = 0, val month: Int = 0, val fromDay: Long = 0, val toDay: Long = 0) {
    enum class Kind { TODAY, WEEK, MONTH, DAYS30, YEAR, ALL, MONTH_OF, DAYS, YESTERDAY, LAST_WEEK }

    val isYear: Boolean get() = kind == Kind.YEAR
    val label: String get() = when (kind) {
        Kind.TODAY -> tr(R.string.today)
        Kind.YESTERDAY -> tr(R.string.yesterday)
        Kind.WEEK -> tr(R.string.this_week)
        Kind.LAST_WEEK -> tr(R.string.last_week)
        Kind.MONTH -> tr(R.string.this_month)
        Kind.DAYS30 -> tr(R.string.last_30_days)
        Kind.YEAR -> "$year"
        Kind.ALL -> tr(R.string.all_time)
        Kind.MONTH_OF -> java.time.YearMonth.of(year, month + 1).let { ym ->
            ym.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.getDefault()) + " ${ym.year}"
        }
        Kind.DAYS -> {
            val fmt = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
            val a = java.time.LocalDate.ofEpochDay(fromDay)
            val b = java.time.LocalDate.ofEpochDay(toDay)
            if (a == b) a.format(fmt) else "${a.format(fmt)} – ${b.format(fmt)}"
        }
    }
    /** For saving the pick ("y2025", "MONTH", "m2026-9", "d20380-20390"…). */
    val key: String get() = when (kind) {
        Kind.YEAR -> "y$year"
        Kind.MONTH_OF -> "m$year-$month"
        Kind.DAYS -> "d$fromDay-$toDay"
        else -> kind.name
    }

    companion object {
        val TODAY = Period(Kind.TODAY)
        val YESTERDAY = Period(Kind.YESTERDAY)
        val WEEK = Period(Kind.WEEK)
        val LAST_WEEK = Period(Kind.LAST_WEEK)
        val MONTH = Period(Kind.MONTH)
        val DAYS30 = Period(Kind.DAYS30)
        val ALL = Period(Kind.ALL)
        fun year(y: Int) = Period(Kind.YEAR, y)
        fun monthOf(y: Int, m: Int) = Period(Kind.MONTH_OF, y, m)
        /** The month before [today]'s (December of the year before, in January). */
        fun lastMonth(today: java.time.LocalDate = java.time.LocalDate.now()) = java.time.YearMonth.from(today).minusMonths(1).let { monthOf(it.year, it.monthValue - 1) }
        fun days(from: Long, to: Long) = Period(Kind.DAYS, fromDay = minOf(from, to), toDay = maxOf(from, to))
        fun thisYear() = year(Calendar.getInstance().get(Calendar.YEAR))
        fun of(key: String): Period {
            if (key.startsWith("y")) key.drop(1).toIntOrNull()?.let { return year(it) }
            if (key.startsWith("m")) key.drop(1).split("-").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 }?.let { (y, m) -> return monthOf(y, m) }
            if (key.startsWith("d")) key.drop(1).split("-").mapNotNull { it.toLongOrNull() }.takeIf { it.size == 2 }?.let { (a, b) -> return days(a, b) }
            return Kind.entries.firstOrNull { it.name == key && it != Kind.YEAR && it != Kind.MONTH_OF && it != Kind.DAYS }?.let { Period(it) } ?: thisYear()
        }
    }
}

/**
 * [p] from its first to its last millisecond, at [now] on the clock of [zone], the week starting on [firstDay] (the
 * phone's own unless a test says otherwise).
 */
internal fun range(
    p: Period,
    now: Long = System.currentTimeMillis(),
    zone: java.time.ZoneId = java.time.ZoneId.systemDefault(),
    firstDay: java.time.DayOfWeek = java.time.temporal.WeekFields.of(java.util.Locale.getDefault()).firstDayOfWeek,
): Pair<Long, Long> {
    // Midnight of a day on the phone's clock (whatever daylight saving does).
    fun startOf(d: java.time.LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()
    val today = java.time.Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    // The week as the phone's region starts it (Monday or Sunday).
    val thisWeek = today.with(java.time.temporal.TemporalAdjusters.previousOrSame(firstDay))
    return when (p.kind) {
        Period.Kind.TODAY -> startOf(today) to now
        // Midnight to midnight: 23 or 25 hours on the days the clocks change.
        Period.Kind.YESTERDAY -> startOf(today.minusDays(1)) to startOf(today) - 1
        Period.Kind.WEEK -> startOf(thisWeek) to now
        // The whole week before this one.
        Period.Kind.LAST_WEEK -> startOf(thisWeek.minusWeeks(1)) to startOf(thisWeek) - 1
        Period.Kind.MONTH -> startOf(today.withDayOfMonth(1)) to now
        Period.Kind.DAYS30 -> now - 30L * 86_400_000 to now
        // Midnight to midnight on the phone's clock (whatever daylight saving does), up to now for this year.
        Period.Kind.YEAR -> com.prism.music.data.RewindCalendar.bounds(p.year).let { (a, b) -> a to minOf(b, now) }
        Period.Kind.ALL -> 0L to now
        Period.Kind.MONTH_OF -> java.time.YearMonth.of(p.year, p.month + 1).let { ym -> startOf(ym.atDay(1)) to minOf(startOf(ym.plusMonths(1).atDay(1)) - 1, now) }
        Period.Kind.DAYS -> startOf(java.time.LocalDate.ofEpochDay(p.fromDay)) to minOf(startOf(java.time.LocalDate.ofEpochDay(p.toDay + 1)) - 1, now)
    }
}

/**
 * What a whole day, week or month already over is compared with: the day, the week or the month just before it (the one
 * that ends where [p] starts, at [from]), midnight to midnight on the clock of [zone]. Null for the other stretches (the
 * story works theirs out itself).
 */
internal fun rangeBefore(p: Period, from: Long, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): Pair<Long, Long>? {
    val first = java.time.Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
    val before = when (p.kind) {
        Period.Kind.YESTERDAY -> first.minusDays(1)
        Period.Kind.LAST_WEEK -> first.minusWeeks(1)
        Period.Kind.MONTH_OF -> first.minusMonths(1)
        else -> return null
    }
    return before.atStartOfDay(zone).toInstant().toEpochMilli() to from - 1
}

/** Replay's chips, in order (1.8.4): each stretch beside the one before it, then the [years], then everything. */
internal fun replayPresets(years: List<Int>, today: java.time.LocalDate = java.time.LocalDate.now()): List<Period> =
    listOf(Period.TODAY, Period.YESTERDAY, Period.WEEK, Period.LAST_WEEK, Period.MONTH, Period.lastMonth(today), Period.DAYS30) +
        years.map { Period.year(it) } + Period.ALL

/** A chip's words: the month before this one is "Last month" (its page still names the month). */
internal fun chipLabel(p: Period, lastMonth: Period): String = if (p == lastMonth) tr(R.string.last_month) else p.label

/**
 * Listening time the way Replay is set to show it: "1,204 min", or "20h 4m" with hours on.
 * Anything under a minute shows "<1 min".
 */
@Composable
@ReadOnlyComposable
fun listenTime(ms: Long): String = listenTime(ms, LocalAppSettings.current.replayHours)

fun listenTime(ms: Long, hours: Boolean): String {
    val m = ms / 60_000
    return when {
        m == 0L && ms > 0 -> tr(R.string.t_1_min)
        !hours || m < 60 -> tr(R.string.d_min).format(m)
        else -> hoursAndMinutes(m)
    }
}

/** "8h 20m", or "8h" on the hour, each in the listener's language (1.8.9.5 check: Arabic showed a Latin "h" on the hour). */
fun hoursAndMinutes(totalMinutes: Long): String =
    if (totalMinutes % 60 == 0L) tr(R.string.d_h).format(totalMinutes / 60) else tr(R.string.dh_dm).format(totalMinutes / 60, totalMinutes % 60)

@Composable
@ReadOnlyComposable
private fun minutes(ms: Long): String = listenTime(ms)

/**
 * The big headline time: [value] whole minutes, printed by [text] as "1,204" (with [unit] "minutes")
 * or, with hours on, as "20h 4m" (no unit). Animate [value] and print it with [text].
 */
class ListenTotal(val value: Long, val unit: String, val text: (Long) -> String) {
    /** The whole thing on one line: "1,204 minutes" / "20h 4m". */
    val full: String get() = (text(value) + " " + unit).trim()
}

@Composable
@ReadOnlyComposable
fun listenTotal(ms: Long): ListenTotal =
    // Under an hour stays in minutes, so the hours view never shows "0h".
    if (LocalAppSettings.current.replayHours && ms >= 3_600_000) ListenTotal(ms / 60_000, "", ::hoursAndMinutes)
    else minutesTotal(ms)

/** The total in minutes, the word in the listener's language (1.8.9: "minutes" was English in every language). */
internal fun minutesTotal(ms: Long): ListenTotal =
    (ms / 60_000).let { m -> ListenTotal(m, trp(R.plurals.minutes_word, m.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())) { "%,d".format(it) } }

/** Test tags of Replay's 1.8.5 sections. */
internal object ReplayTags {
    const val HERO_LABEL = "replay.hero.label"
    const val SHOW_ALL_SONGS = "replay.songs.showAll"
    const val CLOCK = "replay.clock"
    const val CLOCK_GRID = "replay.clock.grid"
    const val CLOCK_DAY = "replay.clock.day"
    const val CLOCK_BUSIEST = "replay.clock.busiest"
    const val CLOCK_BUSIEST_DAY = "replay.clock.busiestDay"
    const val CLOCK_SONG = "replay.clock.song"
    const val CLOCK_SHARE = "replay.clock.share"
    const val CALENDAR = "replay.calendar"
    const val CALENDAR_GRID = "replay.calendar.grid"
    const val CALENDAR_DAY = "replay.calendar.day"
    const val CALENDAR_SHARE = "replay.calendar.share"
    const val MILESTONES = "replay.milestones"
    const val MILESTONE = "replay.milestone"
    const val MILESTONES_MORE = "replay.milestones.more"
}

/**
 * #495 (1.8.8.5 L13): every song played in [from]..[to], most listened first, as the top 100 are (uploads merged with
 * their songs). Asked for the period's whole count, so none is cut.
 */
internal const val REPLAY_SONGS_SHOWN = 100

internal suspend fun replayEverySong(stats: com.prism.music.data.imports.PlayStats, from: Long, to: Long): List<com.prism.music.data.db.SongPlays> =
    stats.topSongs(from, to, stats.songCount(from, to).coerceAtLeast(1) + 50).mergeUploads()

/** Which periods get the clock and the calendar, and how much listening they need first. */
internal object ReplaySections {
    /** #495: the list shows the top [REPLAY_SONGS_SHOWN]; "Show all" follows when the period had more songs than that. */
    fun hasMoreSongs(shown: Int, songCount: Int): Boolean = shown >= REPLAY_SONGS_SHOWN && songCount > shown

    /** Fewer plays than this make a clock of a few dots: it isn't shown. */
    const val CLOCK_MIN_PLAYS = 10
    /** A calendar needs at least this many days with music. */
    const val CALENDAR_MIN_DAYS = 2
    /** How many milestones show before "(+N more)". */
    const val MILESTONES_SHOWN = 5

    /** The clock: any stretch longer than a day (a day's hours are its timeline already), with [CLOCK_MIN_PLAYS]. */
    fun showsClock(p: Period, plays: Int): Boolean {
        if (plays < CLOCK_MIN_PLAYS) return false
        return when (p.kind) {
            Period.Kind.TODAY, Period.Kind.YESTERDAY -> false
            Period.Kind.DAYS -> p.toDay > p.fromDay
            else -> true
        }
    }

    /** The calendar: a month or longer (a week's days are its timeline), with [CALENDAR_MIN_DAYS]. */
    fun showsCalendar(p: Period, activeDays: Int): Boolean {
        if (activeDays < CALENDAR_MIN_DAYS) return false
        return when (p.kind) {
            Period.Kind.MONTH, Period.Kind.MONTH_OF, Period.Kind.DAYS30, Period.Kind.YEAR, Period.Kind.ALL -> true
            Period.Kind.DAYS -> p.toDay - p.fromDay >= 13
            else -> false
        }
    }
}

/** The listening clock's sums and words. Weekdays are 0 = Monday to 6 = Sunday, as [HourTotal] has them. */
internal object ClockGrid {
    /** Time in each cell, at `weekday * 24 + hour`. */
    fun cells(hours: List<HourTotal>): LongArray = LongArray(7 * 24).also { a ->
        hours.forEach { h -> if (h.weekday in 0..6 && h.hour in 0..23) a[h.weekday * 24 + h.hour] += h.ms }
    }

    /** Time in each hour of the day, all weekdays together. */
    fun byHour(hours: List<HourTotal>): LongArray = LongArray(24).also { a -> hours.forEach { h -> if (h.hour in 0..23) a[h.hour] += h.ms } }

    /** Time on each weekday. */
    fun byWeekday(hours: List<HourTotal>): LongArray = LongArray(7).also { a -> hours.forEach { h -> if (h.weekday in 0..6) a[h.weekday] += h.ms } }

    /** The index with the most time (the first of a tie), or null when all are empty. */
    fun busiest(a: LongArray): Int? = a.indices.maxByOrNull { a[it] }?.takeIf { a[it] > 0 }

    /** The weekdays top to bottom: the locale's first day of the week first. */
    fun rows(firstDay: DayOfWeek): IntArray = IntArray(7) { (firstDay.value - 1 + it) % 7 }

    /**
     * The hour under [x] on a grid [width] wide, or null off it. Right to left ([rtl]: Arabic, Hebrew…) midnight is at
     * the right, as the hour labels under the grid and the Rewind story's clock have it.
     */
    fun hourAt(x: Float, width: Float, rtl: Boolean = false): Int? =
        if (width <= 0f || x < 0f || x >= width) null else ((if (rtl) width - x else x) / width * 24).toInt().coerceIn(0, 23)

    /** The left edge of [hour]'s column on a grid [width] wide (mirrored when [rtl]). */
    fun hourLeft(hour: Int, width: Float, rtl: Boolean = false): Float {
        val w = width / 24f
        return if (rtl) width - (hour + 1) * w else hour * w
    }

    /** An hour as the phone tells time: "21:00", or "9 PM". */
    fun hourLabel(hour: Int, is24: Boolean, locale: Locale = Locale.getDefault()): String {
        // The phone asks Android for the language's own pattern; Java 17 has no skeletons, so 24-hour is "21:00" and
        // 12-hour "9 PM" in the language's own words for AM and PM.
        val pattern = if (is24) return "%02d:00".format(locale, hour) else "h a"
        return java.time.LocalTime.of(hour, 0).format(java.time.format.DateTimeFormatter.ofPattern(pattern, locale).withDecimalStyle(java.time.format.DecimalStyle.of(locale)))
    }

    /** A weekday's name ("Wednesday", or "Wed" with [style] SHORT). */
    fun dayName(weekday: Int, locale: Locale = Locale.getDefault(), style: TextStyle = TextStyle.FULL): String =
        DayOfWeek.of(weekday + 1).getDisplayName(style, locale)
}

/** The listening calendar's grid: months side by side, each with its weeks in rows and weekdays in columns. */
internal object CalendarGrid {
    /** Blank cells before the 1st of [ym] in a week that starts on [firstDay]. */
    fun lead(ym: YearMonth, firstDay: DayOfWeek): Int = (ym.atDay(1).dayOfWeek.value - firstDay.value + 7) % 7

    /** How many week rows [ym] takes: 4 to 6. */
    fun weeks(ym: YearMonth, firstDay: DayOfWeek): Int = (lead(ym, firstDay) + ym.lengthOfMonth() + 6) / 7

    /** Every month from [from]'s to [to]'s, oldest first. */
    fun months(from: LocalDate, to: LocalDate): List<YearMonth> {
        val out = ArrayList<YearMonth>()
        var m = YearMonth.from(from)
        val last = YearMonth.from(to)
        while (m <= last) { out += m; m = m.plusMonths(1) }
        return out
    }

    /** Months an all-time calendar shows at most (the latest ones). */
    const val ALL_TIME_MONTHS = 12

    /** Where an all-time calendar starts: [first] (the first day with music), or eleven months before [last]'s month if that's later. */
    fun allTimeFrom(first: LocalDate, last: LocalDate): LocalDate =
        maxOf(first, YearMonth.from(last).minusMonths(ALL_TIME_MONTHS - 1L).atDay(1))

    /** The day of [ym] in column [col] (0..6) of week row [row], or null for a blank cell. */
    fun dayAt(ym: YearMonth, firstDay: DayOfWeek, col: Int, row: Int): LocalDate? {
        val n = row * 7 + col - lead(ym, firstDay) + 1
        return if (col in 0..6 && n in 1..ym.lengthOfMonth()) ym.atDay(n) else null
    }

    /** [d]'s column and week row in its month. */
    fun cellOf(d: LocalDate, firstDay: DayOfWeek): Pair<Int, Int> {
        val i = lead(YearMonth.from(d), firstDay) + d.dayOfMonth - 1
        return i % 7 to i / 7
    }

    /** How strongly a day is drawn: 0 for nothing, 1 to 4 by its time against the period's busiest day [max]. */
    fun level(ms: Long, max: Long): Int = if (ms <= 0 || max <= 0) 0 else kotlin.math.ceil(4.0 * ms / max).toInt().coerceIn(1, 4)

    /** Narrowest a month is drawn, and the largest a day's square gets (dp). */
    const val MONTH_MIN_DP = 100f
    const val CELL_MAX_DP = 28f
    const val GAP_DP = 2f
    const val MONTH_GAP_DP = 12f
    const val LABEL_DP = 20f
    /** Room under a month's name before its first week (dp). */
    const val LABEL_PAD_DP = 4f

    /**
     * The height of the months' names row: [LABEL_DP], or the tallest name ([textPx], measured) and a little room when
     * the text is larger (a big font size: at 2x the names ran into the first week).
     */
    fun labelPx(textPx: Float, dp: Float): Float = maxOf(LABEL_DP * dp, textPx + LABEL_PAD_DP * dp)

    /**
     * Where [count] months go across [width] px ([dp] px to a dp), with [labelPx] for the months' names. Every month has
     * room for six weeks, so rows line up.
     */
    class Layout(val width: Float, val count: Int, dp: Float, labelPx: Float = LABEL_DP * dp) {
        val perRow = (width / dp / MONTH_MIN_DP).toInt().coerceIn(1, 6).coerceAtMost(count.coerceAtLeast(1))
        val gap = GAP_DP * dp
        val monthGap = MONTH_GAP_DP * dp
        val label = labelPx
        val cell = minOf(((width - monthGap * (perRow - 1)) / perRow - gap * 6) / 7, CELL_MAX_DP * dp).coerceAtLeast(1f)
        val monthW = cell * 7 + gap * 6
        val monthH = label + cell * 6 + gap * 5
        val rows = (count + perRow - 1) / perRow
        val height = if (count <= 0) 0f else rows * monthH + (rows - 1) * monthGap

        fun monthOrigin(i: Int) = Offset((i % perRow) * (monthW + monthGap), (i / perRow) * (monthH + monthGap))
        fun cellOrigin(i: Int, col: Int, row: Int) = monthOrigin(i) + Offset(col * (cell + gap), label + row * (cell + gap))

        /** The month, column and row under (x, y), or null off the days. */
        fun hit(x: Float, y: Float): Triple<Int, Int, Int>? {
            if (x < 0f || y < 0f) return null
            val mc = (x / (monthW + monthGap)).toInt()
            val mr = (y / (monthH + monthGap)).toInt()
            if (mc >= perRow) return null
            val i = mr * perRow + mc
            if (i >= count) return null
            val o = monthOrigin(i)
            val lx = x - o.x
            val ly = y - o.y - label
            if (lx < 0f || lx > monthW || ly < 0f || ly > monthH - label) return null
            val col = (lx / (cell + gap)).toInt().coerceAtMost(6)
            val row = (ly / (cell + gap)).toInt().coerceAtMost(5)
            return Triple(i, col, row)
        }
    }
}

internal class ClockData(val cells: LongArray, val max: Long, val busiestHour: Int?, val hourMs: Long, val busiestDay: Int?, val dayMs: Long)

internal class CalendarData(val days: Map<LocalDate, DayTotal>, val months: List<YearMonth>, val max: Long, val busiest: LocalDate?)

/**
 * A section's data, or [empty] when reading it fails. A load that was cancelled (the section scrolled away while it
 * read) is not a failure: it is passed on and nothing is kept, so the section reads again when it's back. Before this
 * (found on the A16 in 1.8.5's check) a fling past the clock kept "nothing to show" for good.
 */
internal suspend fun <T> loadOrEmpty(empty: T, load: suspend () -> T): T = try {
    load()
} catch (e: kotlinx.coroutines.CancellationException) {
    throw e
} catch (e: Exception) {
    android.util.Log.w("PrismReplay", "a Replay section couldn't be read", e)
    empty
}

/**
 * The number over a bar of "Hours by month" (1.8.6): the whole hours listened ("116h", "<1h" under one), or with Replay counting in
 * minutes the minutes alone ("940", "7.0k" from a thousand, "120k" from a hundred thousand). Nothing for an empty month.
 * Short on purpose: twelve bars leave each about as wide as four letters.
 */
internal fun monthBarLabel(ms: Long, hours: Boolean): String {
    if (ms <= 0) return ""
    val m = ms / 60_000
    // Whole hours, never rounded up: a bar must not say more than the "Busiest month" line under it (19h 36m is "19h").
    if (hours) return if (m < 60) "<" + tr(R.string.d_h).format(1) else tr(R.string.d_h).format(m / 60)
    return when {
        m < 1 -> "<1"
        m < 1_000 -> m.toString()
        m < 100_000 -> "%.1fk".format(m / 1000.0)
        else -> "%,dk".format((m + 500) / 1000)
    }
}
