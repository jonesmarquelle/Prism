package desktop.replay.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.HistoryPause
import com.prism.music.data.ShownMilestone
import com.prism.music.data.db.ArtistPlays
import com.prism.music.data.db.DayTotal
import com.prism.music.data.db.MonthTotal
import com.prism.music.data.db.SongPlays
import com.prism.music.data.db.mergeUploads
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.screens.CalendarGrid
import com.prism.music.ui.screens.ClockGrid
import com.prism.music.ui.screens.FinishLyricCard
import com.prism.music.ui.screens.Period
import com.prism.music.ui.screens.REPLAY_SONGS_SHOWN
import com.prism.music.ui.screens.ReplaySections
import com.prism.music.ui.screens.ReplayTags
import com.prism.music.ui.screens.ReplayTimeline
import com.prism.music.ui.screens.TimelineChart
import com.prism.music.ui.screens.chipLabel
import com.prism.music.ui.screens.heading
import com.prism.music.ui.screens.listenTime
import com.prism.music.ui.screens.listenTotal
import com.prism.music.ui.screens.loadOrEmpty
import com.prism.music.ui.screens.loadTimeline
import com.prism.music.ui.screens.range
import com.prism.music.ui.screens.replayEverySong
import com.prism.music.ui.screens.replayGradient
import com.prism.music.ui.screens.replayPresets
import com.prism.music.ui.screens.toSong
import com.prism.music.ui.theme.LocalContainer
import desktop.replay.LocalReplay
import desktop.replay.Replay
import desktop.replay.Story
import desktop.ui.components.CoverArt
import desktop.ui.components.FilterPill
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.ScreenEmptyState
import desktop.ui.components.ScreenLoadingState
import desktop.ui.components.SecondaryActionButton
import desktop.ui.components.TrackRow
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import desktop.ui.theme.PrismIcons
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

/** Test tags of the desktop's Replay page (the phone's own are [ReplayTags]). */
object ReplayPageTags {
    const val SCREEN = "screen_replay"
    const val EMPTY = "replay_empty"
    const val HERO = "replay_hero"
    const val WATCH = "replay_watch"
    const val NOT_YET = "replay_not_yet"
    const val PLAY = "replay_play"
    const val SHUFFLE = "replay_shuffle"
    const val OTHER_DATES = "replay_other_dates"
    const val SONG = "replay_song"
    fun chip(key: String) = "replay_chip_$key"
}

/** What one stretch of Replay shows (the phone's ReplayData). */
internal class ReplayData(
    val totalMs: Long,
    val plays: Int,
    val activeDays: Int,
    val songCount: Int,
    val songs: List<SongPlays>,
    val artists: List<ArtistPlays>,
    val months: List<MonthTotal>,
    val genres: List<Pair<String, Long>>,
    val top250: List<SongPlays>,
    val timeline: ReplayTimeline?,
)

/** The phone's Replay loading (ReplayContent's produceState), on [replay]'s counts. */
internal suspend fun loadReplay(replay: Replay, period: Period, genresOf: suspend (List<Song>) -> Map<String, String> = { emptyMap() }): ReplayData =
    withContext(Dispatchers.IO) {
        val (from, to) = range(period, replay.now())
        val s = replay.stats
        val top = s.topSongs(from, to, 300).mergeUploads().take(250)
        val songs = top.take(REPLAY_SONGS_SHOWN)
        val genreMap = runCatching { genresOf(songs.map { it.toSong() }) }.getOrDefault(emptyMap())
        val genres = songs.filter { genreMap[it.songId] != null }.groupBy { genreMap.getValue(it.songId) }
            .mapValues { (_, v) -> v.sumOf { it.ms } }.toList().sortedByDescending { it.second }.take(6)
        ReplayData(
            totalMs = s.totalMs(from, to), plays = s.count(from, to), activeDays = s.activeDays(from, to), songCount = s.songCount(from, to),
            songs = songs, artists = s.topArtists(from, to, 12), months = s.monthly(from, to), genres = genres, top250 = top,
            timeline = runCatching { loadTimeline(s, period, from, to, replay.now()) }.getOrNull(),
        )
    }

/**
 * Replay on the desktop: the phone's page laid out for a window. The stretches as chips (today to all time, each year,
 * any month), the headline card that opens the story, Play and Shuffle, the graph, the listening clock and calendar
 * (each can be saved or copied as a picture), top artists and genres, milestones, Finish the lyric, and the top songs.
 */
@Composable
fun ReplayPage(
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
    modifier: Modifier = Modifier,
    replay: Replay = LocalReplay.current,
    /** The songs' genres as far as they're known (Home & library's lookups). */
    genresOf: suspend (List<Song>) -> Map<String, String> = replay.genresOf,
    /** Stories move on by themselves (the phone's); tests step through them by hand. */
    storyAutoAdvance: Boolean = true,
) {
    val colors = PrismDesktopTheme.colors
    val spacing = PrismDesktopTheme.spacing
    val settings = PrismDesktopTheme.settings
    val scope = rememberCoroutineScope()
    var periodKey by remember { mutableStateOf(Period.year(Replay.yearNow(replay)).key) }
    val period = remember(periodKey) { Period.of(periodKey) }
    val years by produceState(listOf(Replay.yearNow(replay)), replay) { value = runCatching { replay.years() }.getOrDefault(value) }
    val data by produceState<ReplayData?>(null, replay, period) {
        value = null
        value = runCatching { loadReplay(replay, period, genresOf) }.getOrNull() ?: ReplayData(0, 0, 0, 0, emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), null)
    }
    var story by remember { mutableStateOf<Story?>(null) }
    var storyLoading by remember { mutableStateOf(false) }
    fun open(p: Period) {
        if (storyLoading) return
        scope.launch {
            storyLoading = true
            story = runCatching { replay.story(p) }.onFailure { System.err.println("replay: story failed: $it") }.getOrNull()
            storyLoading = false
        }
    }
    // A story asked for from elsewhere (Home's Rewind or recap card, a notice): that stretch, and its story.
    val request by replay.storyRequests.collectAsState()
    LaunchedEffect(request) {
        val key = request ?: return@LaunchedEffect
        replay.storyRequests.value = null
        periodKey = key
        val p = Period.of(key)
        if (!p.isYear || replay.isOpen(p.year)) open(p)
    }
    story?.let { s -> StoryOverlay(s, onClose = { story = null }, onPlay = { songs -> onPlaySongs(songs, 0) }, autoAdvance = storyAutoAdvance) }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = spacing.xl, vertical = spacing.md).testTag(ReplayPageTags.SCREEN),
        verticalArrangement = Arrangement.spacedBy(spacing.lg),
    ) {
        Column {
            Text(tr(R.string.replay_2), style = MaterialTheme.typography.displaySmall, color = colors.material.onSurface)
            Text(tr(R.string.your_listening_recapped_on_device), style = MaterialTheme.typography.titleMedium, color = colors.material.onSurfaceVariant)
            if (HistoryPause.paused(settings.behavior)) Text(
                tr(R.string.hist_paused_line, tr(R.string.hist_paused_until_on)),
                style = MaterialTheme.typography.bodyMedium, color = colors.material.primary, modifier = Modifier.padding(top = 6.dp),
            )
        }
        PeriodChips(replay, years, period) { periodKey = it.key }
        val d = data
        when {
            d == null -> ScreenLoadingState(label = tr(R.string.replay_2), tag = "replay_loading")
            d.plays == 0 -> ScreenEmptyState(tr(R.string.nothing_to_replay_yet), tr(R.string.listen_for_a_while_songs_you), tag = ReplayPageTags.EMPTY)
            else -> ReplayBody(replay, d, period, storyLoading, onOpen = { open(period) }, onPlaySongs, onNavigate)
        }
        Spacer(Modifier.height(spacing.lg))
    }
}

/** This year, on [replay]'s clock. */
internal fun Replay.Companion.yearNow(replay: Replay): Int = Instant.ofEpochMilli(replay.now()).atZone(ZoneId.systemDefault()).year

@Composable
private fun PeriodChips(replay: Replay, years: List<Int>, period: Period, onPick: (Period) -> Unit) {
    val today = Instant.ofEpochMilli(replay.now()).atZone(ZoneId.systemDefault()).toLocalDate()
    val lastMonth = Period.lastMonth(today)
    val presets = replayPresets(years, today)
    val chips = presets + (if (period !in presets) listOf(period) else emptyList())
    var months by remember { mutableStateOf<List<Period>?>(null) }
    val scope = rememberCoroutineScope()
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        chips.forEach { p -> FilterPill(chipLabel(p, lastMonth), p == period, { onPick(p) }, ReplayPageTags.chip(p.key)) }
        Box {
            FilterPill(tr(R.string.other_dates_2), false, {
                scope.launch {
                    months = runCatching { replay.stats.monthly(0, replay.now()) }.getOrDefault(emptyList())
                        .mapNotNull { m -> m.month.split("-").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 }?.let { (y, mo) -> Period.monthOf(y, mo - 1) } }
                        .reversed()
                }
            }, ReplayPageTags.OTHER_DATES)
            DropdownMenu(expanded = months != null, onDismissRequest = { months = null }) {
                Text(tr(R.string.a_month), style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                months.orEmpty().forEach { m -> DropdownMenuItem(text = { Text(m.label) }, onClick = { months = null; onPick(m) }) }
            }
        }
    }
}

@Composable
private fun ReplayBody(
    replay: Replay,
    d: ReplayData,
    period: Period,
    storyLoading: Boolean,
    onOpen: () -> Unit,
    onPlaySongs: (List<Song>, Int) -> Unit,
    onNavigate: (Route) -> Unit,
) {
    val colors = PrismDesktopTheme.colors
    val settings = PrismDesktopTheme.settings
    val notYet = period.isYear && !replay.isOpen(period.year)
    HeroCard(d, period, notYet, storyLoading, onOpen)
    val songs = remember(d) { d.top250.map { it.toSong() } }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PrimaryActionButton(tr(R.string.widget_play), PrismIcons.Play, { onPlaySongs(songs, 0) }, ReplayPageTags.PLAY, enabled = songs.isNotEmpty())
        SecondaryActionButton(tr(R.string.shuffle), PrismIcons.Shuffle, { onPlaySongs(songs.shuffled(), 0) }, ReplayPageTags.SHUFFLE, enabled = songs.isNotEmpty())
    }
    val t = d.timeline
    if (t != null) Section(t.heading()) { TimelineChart(t, Modifier.fillMaxWidth().height(196.dp)) }
    else if (d.months.size > 1) Section(if (settings.replayHours) tr(R.string.hours_by_month) else tr(R.string.minutes_by_month)) {
        MonthBars(d.months, settings.replayHours, colors.material.onSurface, colors.material.primary, Modifier.fillMaxWidth().height(176.dp))
    }
    if (ReplaySections.showsClock(period, d.plays)) ClockSection(replay, period)
    if (ReplaySections.showsCalendar(period, d.activeDays)) CalendarSection(replay, period)
    if (d.artists.isNotEmpty()) Section(tr(R.string.top_artists)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            d.artists.forEachIndexed { i, a ->
                Column(
                    Modifier.width(120.dp).clip(PrismDesktopTheme.shapes.rounded(16.dp))
                        .clickable(enabled = a.artistId != null) { a.artistId?.let { onNavigate(Route.Artist(it, a.artistName)) } },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box {
                        CoverArt(a.thumbnail, seedKey = a.artistName, shape = CircleShape, modifier = Modifier.size(108.dp), contentDescription = a.artistName)
                        Text(
                            "${i + 1}", color = Color.White, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.align(Alignment.BottomStart).clip(CircleShape).background(Brush.horizontalGradient(colors.spectrum)).padding(horizontal = 9.dp, vertical = 2.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(a.artistName, style = MaterialTheme.typography.titleSmall, color = colors.material.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(listenTime(a.ms), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurfaceVariant)
                }
            }
        }
    }
    if (d.genres.isNotEmpty()) Section(tr(R.string.top_genres)) {
        val max = d.genres.maxOf { it.second }.coerceAtLeast(1)
        Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            d.genres.forEach { (g, ms) ->
                Box(Modifier.fillMaxWidth().height(36.dp).clip(PrismDesktopTheme.shapes.rounded(10.dp)).background(colors.material.onSurface.copy(alpha = 0.06f))) {
                    Box(Modifier.fillMaxWidth(ms / max.toFloat()).height(36.dp).background(Brush.horizontalGradient(listOf(colors.material.primary, colors.material.tertiary))))
                    Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(com.prism.music.data.meta.Genres.shown(g), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = colors.material.onSurface)
                        Text(listenTime(ms), style = MaterialTheme.typography.bodySmall, color = colors.material.onSurface)
                    }
                }
            }
        }
    }
    MilestonesSection(replay)
    // "Finish the lyric": the phone's own card and game (nothing unless its setting is on and enough lyrics are saved).
    CompositionLocalProvider(LocalContainer provides replay.container) { FinishLyricCard(Modifier.widthIn(max = 720.dp)) }
    TopSongs(replay, d, period, onPlaySongs)
}

@Composable
private fun Section(title: String, modifier: Modifier = Modifier, action: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    Column(modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.headlineSmall, color = PrismDesktopTheme.colors.material.onSurface, modifier = Modifier.weight(1f))
            action?.invoke()
        }
        Spacer(Modifier.height(12.dp))
        content()
    }
}

@Composable
private fun HeroCard(d: ReplayData, period: Period, notYet: Boolean, loading: Boolean, onOpen: () -> Unit) {
    val total = listenTotal(d.totalMs)
    val top = d.songs.firstOrNull()
    Box(
        Modifier.fillMaxWidth().clip(PrismDesktopTheme.shapes.rounded(28.dp)).background(Brush.linearGradient(replayGradient()))
            .clickable(enabled = !notYet && !loading, onClick = onOpen).padding(28.dp).testTag(ReplayPageTags.HERO),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f)) {
                Text(
                    (if (period.isYear) tr(R.string.rewind_x, period.label) else tr(R.string.replay_x, period.label)).uppercase(),
                    style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.85f), modifier = Modifier.testTag(ReplayTags.HERO_LABEL),
                )
                Text(total.full, style = MaterialTheme.typography.displayMedium, color = Color.White, fontWeight = FontWeight.Bold)
                Text(
                    listOf(trp(R.plurals.plays_word, d.plays).let { "${d.plays} $it" }, trp(R.plurals.songs_word, d.songCount).let { "${d.songCount} $it" },
                        trp(R.plurals.days_word, d.activeDays).let { "${d.activeDays} $it" }).joinToString(" · "),
                    style = MaterialTheme.typography.titleMedium, color = Color.White.copy(alpha = 0.85f),
                )
                Spacer(Modifier.height(16.dp))
                if (notYet) Text(tr(R.string.your_rewind_opens_on_december_1, period.year), style = MaterialTheme.typography.titleSmall, color = Color.White, modifier = Modifier.testTag(ReplayPageTags.NOT_YET))
                else TextButton(onClick = onOpen, enabled = !loading, modifier = Modifier.testTag(ReplayPageTags.WATCH)) {
                    Icon(PrismIcons.Play, null, tint = Color.White)
                    Spacer(Modifier.width(6.dp))
                    Text(if (period.isYear) tr(R.string.watch_your_rewind) else tr(R.string.watch_your_replay), color = Color.White, style = MaterialTheme.typography.titleSmall)
                }
            }
            if (top != null) Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.width(160.dp)) {
                CoverArt(top.thumbnail, seedKey = top.songId, modifier = Modifier.size(140.dp), contentDescription = top.title)
                Spacer(Modifier.height(8.dp))
                Text(tr(R.string.your_1_song), style = MaterialTheme.typography.labelMedium, color = Color.White.copy(alpha = 0.8f))
                Text(top.title, style = MaterialTheme.typography.titleSmall, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** The clock's sums for [period] (the phone's loadClock). */
internal class ClockData(val cells: LongArray, val max: Long, val busiestHour: Int?, val hourMs: Long, val busiestDay: Int?, val dayMs: Long)

internal suspend fun loadClock(replay: Replay, period: Period): ClockData {
    val (from, to) = range(period, replay.now())
    val hours = replay.stats.byHour(from, to)
    val cells = ClockGrid.cells(hours)
    val byHour = ClockGrid.byHour(hours)
    val byDay = ClockGrid.byWeekday(hours)
    val h = ClockGrid.busiest(byHour)
    val d = ClockGrid.busiest(byDay)
    return ClockData(cells, cells.maxOrNull() ?: 0L, h, h?.let { byHour[it] } ?: 0L, d, d?.let { byDay[it] } ?: 0L)
}

@Composable
private fun ClockSection(replay: Replay, period: Period) {
    val colors = PrismDesktopTheme.colors
    val clock by produceState<ClockData?>(null, replay, period) { value = loadOrEmpty(null) { loadClock(replay, period) } }
    val c = clock ?: return
    var hour by remember(period) { mutableStateOf<Int?>(null) }
    val title = tr(R.string.when_you_listen).lowercase().replaceFirstChar { it.titlecase() }
    val gradient = replayGradient()
    Section(title, Modifier.testTag(ReplayTags.CLOCK), action = {
        ShareButton(ReplayTags.CLOCK_SHARE, "${tr(R.string.prism_replay)} ${period.label}") {
            ShareCard(gradient, tr(R.string.prism_replay), title, period.label) { ClockChart(c.cells, c.max, Color.White, Color.White, Modifier.fillMaxWidth()) }
        }
    }) {
        Column(Modifier.widthIn(max = 900.dp)) {
            ClockChart(c.cells, c.max, colors.material.onSurface, colors.material.primary, Modifier.fillMaxWidth(), hour) { hour = if (hour == it) null else it }
            Spacer(Modifier.height(8.dp))
            c.busiestHour?.let {
                Text(tr(R.string.replay_busiest_hour, ClockGrid.hourLabel(it, false), listenTime(c.hourMs)), style = MaterialTheme.typography.bodyMedium,
                    color = colors.material.onSurfaceVariant, modifier = Modifier.testTag(ReplayTags.CLOCK_BUSIEST))
            }
            c.busiestDay?.let {
                Text(tr(R.string.replay_busiest_day, ClockGrid.dayName(it), listenTime(c.dayMs)), style = MaterialTheme.typography.bodyMedium,
                    color = colors.material.onSurfaceVariant, modifier = Modifier.testTag(ReplayTags.CLOCK_BUSIEST_DAY))
            }
            hour?.let { h -> HourSongs(replay, period, h) }
        }
    }
}

@Composable
private fun HourSongs(replay: Replay, period: Period, hour: Int) {
    val songs by produceState(emptyList<SongPlays>(), period, hour) {
        val (from, to) = range(period, replay.now())
        value = loadOrEmpty(emptyList()) { replay.stats.topSongsInHour(from, to, hour, 6).mergeUploads().take(3) }
    }
    Text(tr(R.string.clock_top_at, ClockGrid.hourLabel(hour, false)), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 10.dp))
    songs.forEachIndexed { i, s -> TrackRow(i, s.toSong(), onClick = {}, modifier = Modifier.testTag(ReplayTags.CLOCK_SONG)) }
}

/** The calendar's days for [period] (the phone's loadCalendar). */
internal class CalendarData(val days: Map<LocalDate, DayTotal>, val months: List<YearMonth>, val max: Long, val busiest: LocalDate?)

internal suspend fun loadCalendar(replay: Replay, period: Period, zone: ZoneId = ZoneId.systemDefault()): CalendarData {
    val (from, to) = range(period, replay.now())
    val days = replay.stats.byDay(from, to).mapNotNull { t -> runCatching { LocalDate.parse(t.day) }.getOrNull()?.let { it to t } }.toMap()
    if (days.isEmpty()) return CalendarData(emptyMap(), emptyList(), 0, null)
    val start = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
    val last = Instant.ofEpochMilli(to).atZone(zone).toLocalDate()
    val first = if (period.kind == Period.Kind.ALL) CalendarGrid.allTimeFrom(maxOf(start, days.keys.min()), last) else start
    val shown = days.filterKeys { it >= first && it <= last }
    val busiest = shown.maxByOrNull { it.value.ms }
    return CalendarData(shown, CalendarGrid.months(first, maxOf(first, last)), busiest?.value?.ms ?: 0L, busiest?.key)
}

@Composable
private fun CalendarSection(replay: Replay, period: Period) {
    val colors = PrismDesktopTheme.colors
    val cal by produceState<CalendarData?>(null, replay, period) { value = loadOrEmpty(null) { loadCalendar(replay, period) } }
    val c = cal ?: return
    if (c.days.size < ReplaySections.CALENDAR_MIN_DAYS) return
    val title = tr(R.string.rw_calendar_title).lowercase().replaceFirstChar { it.titlecase() }
    val gradient = replayGradient()
    Section(title, Modifier.testTag(ReplayTags.CALENDAR), action = {
        ShareButton(ReplayTags.CALENDAR_SHARE, "${tr(R.string.prism_replay)} ${period.label}") {
            ShareCard(gradient, tr(R.string.prism_replay), title, period.label) { CalendarChart(c.days, c.months.takeLast(6), c.max, Color.White, Color.White, Modifier.fillMaxWidth()) }
        }
    }) {
        Column(Modifier.widthIn(max = 1000.dp)) {
            CalendarChart(c.days, c.months, c.max, colors.material.onSurface, colors.material.primary, Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            Text(tr(R.string.cal_days_with_music, c.days.size), style = MaterialTheme.typography.bodyMedium, color = colors.material.onSurfaceVariant)
        }
    }
}

@Composable
private fun MilestonesSection(replay: Replay) {
    val watch = replay.milestones ?: return
    val colors = PrismDesktopTheme.colors
    val list by produceState<List<ShownMilestone>?>(null, replay) { value = loadOrEmpty(emptyList()) { watch.all(replay.now()) } }
    val all = list ?: return
    if (all.isEmpty()) return
    // What's in the list now is seen (the phone marks them when the list shows).
    LaunchedEffect(all) { withContext(Dispatchers.IO) { watch.markSeen(all) } }
    var more by remember { mutableStateOf(false) }
    Section(tr(R.string.milestones), Modifier.testTag(ReplayTags.MILESTONES)) {
        Column(Modifier.widthIn(max = 720.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            (if (more) all else all.take(ReplaySections.MILESTONES_SHOWN)).forEach { m ->
                Row(Modifier.fillMaxWidth().testTag(ReplayTags.MILESTONE), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    CoverArt(m.thumbnail, seedKey = m.milestone.key, modifier = Modifier.size(44.dp))
                    Text(m.text, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = colors.material.onSurface)
                    if (m.fresh) Text(tr(R.string.ms_new), style = MaterialTheme.typography.labelMedium, color = colors.material.primary)
                }
            }
            if (!more && all.size > ReplaySections.MILESTONES_SHOWN) TextButton(onClick = { more = true }, modifier = Modifier.testTag(ReplayTags.MILESTONES_MORE)) {
                Text(tr(R.string.ms_and_more, all.size - ReplaySections.MILESTONES_SHOWN))
            }
        }
    }
}

@Composable
private fun TopSongs(replay: Replay, d: ReplayData, period: Period, onPlaySongs: (List<Song>, Int) -> Unit) {
    var all by remember(d) { mutableStateOf<List<SongPlays>?>(null) }
    val scope = rememberCoroutineScope()
    val listed = all ?: d.songs
    val songs = remember(listed) { listed.map { it.toSong() } }
    Section(tr(R.string.top_songs_3)) {
        Column {
            listed.forEachIndexed { i, s ->
                TrackRow(i, songs[i], onClick = { onPlaySongs(songs, i) }, modifier = Modifier.testTag(ReplayPageTags.SONG))
            }
            if (all == null && ReplaySections.hasMoreSongs(d.songs.size, d.songCount)) TextButton(
                onClick = { scope.launch { val (a, b) = range(period, replay.now()); all = runCatching { replayEverySong(replay.stats, a, b) }.getOrNull() } },
                modifier = Modifier.testTag(ReplayTags.SHOW_ALL_SONGS),
            ) { Text(tr(R.string.show_all)) }
        }
    }
}
