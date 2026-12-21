package desktop.replay.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.prism.music.R
import com.prism.music.data.MilestoneWatch
import com.prism.music.data.ReplayStats
import com.prism.music.data.StoryPart
import com.prism.music.data.db.SongPlays
import com.prism.music.localNumber
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.screens.ClockGrid
import com.prism.music.ui.screens.Period
import com.prism.music.ui.screens.listenTime
import com.prism.music.ui.screens.listenTotal
import com.prism.music.ui.screens.replayGradient
import com.prism.music.ui.screens.toSong
import desktop.replay.Story
import desktop.ui.components.CoverArt
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.YearMonth

/** Test tags of the story. */
object StoryTags {
    const val STORY = "replay_story"
    const val CLOSE = "replay_story_close"
    const val NEXT = "replay_story_next"
    const val BACK = "replay_story_back"
    const val SHARE = "replay_story_share"
    const val PLAY = "replay_story_play"
    const val AGAIN = "replay_story_again"
    fun slide(part: StoryPart) = "replay_slide_${part.name}"
}

/**
 * A story over the whole window (the phone's is over the whole screen): the phone's slides for [story]
 * ([Story.parts], the phone's choice), one after another. Each moves on by itself after its time (the phone's
 * [StoryPart.seconds]); a click on the right two thirds or → goes on, on the left third or ← goes back, Space pauses,
 * Esc closes. The last slide sums it up, with Play, the picture to save or copy, and Watch again.
 */
@Composable
internal fun StoryOverlay(story: Story, onClose: () -> Unit, onPlay: (List<com.prism.music.data.model.Song>) -> Unit, autoAdvance: Boolean = true) {
    Popup(onDismissRequest = onClose, properties = PopupProperties(focusable = true)) {
        StoryView(story, onClose, onPlay, Modifier.fillMaxSize(), autoAdvance)
    }
}

@Composable
internal fun StoryView(story: Story, onClose: () -> Unit, onPlay: (List<com.prism.music.data.model.Song>) -> Unit, modifier: Modifier = Modifier, autoAdvance: Boolean = true, start: Int = 0) {
    val parts = remember(story) { story.parts }
    var index by remember(story) { mutableIntStateOf(start.coerceIn(0, parts.lastIndex)) }
    var paused by remember { mutableStateOf(false) }
    val still = PrismDesktopTheme.settings.let { it.performanceMode || it.reduceMotion }
    val part = parts[index]
    fun next() { if (index < parts.lastIndex) index++ }
    fun back() { if (index > 0) index-- }
    LaunchedEffect(index, paused, autoAdvance) {
        if (!autoAdvance || paused || part.seconds <= 0) return@LaunchedEffect
        delay(part.seconds * 1000L)
        next()
    }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    val gradient = slideColors(part, replayGradient())
    Box(
        modifier.background(Color.Black).focusRequester(focus).focusable().testTag(StoryTags.STORY).onPreviewKeyEvent { e ->
            if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (e.key) {
                Key.DirectionRight, Key.Enter, Key.PageDown -> { next(); true }
                Key.DirectionLeft, Key.PageUp -> { back(); true }
                Key.Spacebar -> { paused = !paused; true }
                Key.Escape -> { onClose(); true }
                Key.MoveHome -> { index = 0; true }
                Key.MoveEnd -> { index = parts.lastIndex; true }
                else -> false
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Upright like the phone's, as tall as the window allows; a wide window shows the colors around it.
            Box(Modifier.fillMaxSize().background(Brush.linearGradient(gradient.map { it.copy(alpha = 0.55f) })))
            Box(
                Modifier.align(Alignment.Center).fillMaxHeight().aspectRatio(9f / 16f, matchHeightConstraintsFirst = true).clip(PrismDesktopTheme.shapes.rounded(18.dp))
                    .background(Brush.linearGradient(gradient))
                    .pointerInput(index) { detectTapGestures { p -> if (p.x < size.width / 3f) back() else next() } },
            ) {
                Column(Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp)) {
                    Progress(parts.size, index)
                    Spacer(Modifier.height(10.dp))
                    Text(story.brand + " · " + story.title.uppercase(), style = kicker(), color = Color.White.copy(alpha = 0.85f))
                    Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (still) SlideBody(part, story, onPlay, onAgain = { index = 0 })
                        else AnimatedContent(part, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "slide") { p -> SlideBody(p, story, onPlay, onAgain = { index = 0 }) }
                    }
                    Text(tr(R.string.d_story_keys), style = TextStyle(fontSize = 11.sp), color = Color.White.copy(alpha = 0.6f))
                }
            }
            // Keyboard-free ways on for the mouse: the window's edges.
            Box(Modifier.align(Alignment.CenterStart).fillMaxHeight().width(64.dp).clickable(MutableInteractionSource(), null) { back() }.testTag(StoryTags.BACK))
            Box(Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(64.dp).clickable(MutableInteractionSource(), null) { next() }.testTag(StoryTags.NEXT))
            // Last, so it sits above the right edge.
            IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd).padding(12.dp).testTag(StoryTags.CLOSE)) {
                Icon(com.prism.music.ui.theme.PrismIcons.Close, tr(R.string.close), tint = Color.White)
            }
        }
    }
}

@Composable
private fun Progress(count: Int, at: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        repeat(count) { i ->
            Box(Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = if (i <= at) 0.95f else 0.3f)))
        }
    }
}

/** Each part's colors: Replay's own (or the theme's), turned a little for each slide so the story moves through them. */
private fun slideColors(part: StoryPart, base: List<Color>): List<Color> {
    val n = base.size
    val shift = part.ordinal % n
    return List(n) { base[(it + shift) % n] }
}

@Composable
private fun storyFont(): Boolean = PrismDesktopTheme.settings.view.replayStoryFont

/** The slides' big type: Prism's story type (heavy, tight), or the listener's own font ("Stories in your font"). */
@Composable
private fun display(size: TextUnit): TextStyle =
    if (storyFont()) TextStyle(fontSize = size, fontWeight = FontWeight.Bold, lineHeight = size * 1.1f)
    else TextStyle(fontSize = size, fontWeight = FontWeight.Black, lineHeight = size * 1.05f, letterSpacing = (-0.5).sp)

@Composable
private fun kicker(): TextStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.6.sp)

@Composable
private fun Kicker(text: String) = Text(text.uppercase(), style = kicker(), color = Color.White.copy(alpha = 0.85f))

@Composable
private fun Big(text: String, size: TextUnit = 44.sp, lines: Int = 3) =
    Text(text, style = display(size), color = Color.White, maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
private fun Line(text: String) = Text(text, style = TextStyle(fontSize = 17.sp, lineHeight = 22.sp), color = Color.White.copy(alpha = 0.9f))

@Composable
private fun SongList(songs: List<SongPlays>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        songs.take(5).forEachIndexed { i, s ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("${i + 1}", style = display(22.sp), color = Color.White, modifier = Modifier.width(28.dp))
                CoverArt(s.thumbnail, seedKey = s.songId, modifier = Modifier.size(48.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.title, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(s.artistName, color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Column(Modifier.padding(vertical = 4.dp)) {
        Text(label.uppercase(), style = kicker(), color = Color.White.copy(alpha = 0.7f))
        Text(value, style = display(26.sp), color = Color.White)
    }
}

/** One slide: what the phone's slide of [part] says, laid out for the window. */
@Composable
internal fun SlideBody(part: StoryPart, s: Story, onPlay: (List<com.prism.music.data.model.Song>) -> Unit, onAgain: () -> Unit) {
    Column(Modifier.fillMaxWidth().testTag(StoryTags.slide(part)), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when (part) {
            StoryPart.INTRO -> {
                Big(s.title, 72.sp, 2)
                Line(
                    when (s.period.kind) {
                        Period.Kind.YEAR -> tr(R.string.your_year_in_music_2)
                        Period.Kind.MONTH, Period.Kind.MONTH_OF -> tr(R.string.your_month_in_music)
                        Period.Kind.DAYS30 -> tr(R.string.your_last_30_days_in_music)
                        Period.Kind.TODAY -> tr(R.string.your_day_in_music)
                        Period.Kind.YESTERDAY -> tr(R.string.your_yesterday_in_music)
                        Period.Kind.WEEK, Period.Kind.LAST_WEEK -> tr(R.string.your_week_in_music)
                        Period.Kind.DAYS -> tr(R.string.those_days_in_music)
                        Period.Kind.ALL -> tr(R.string.everything_you_ve_played_in_one)
                    },
                )
            }
            StoryPart.MINUTES -> {
                val total = listenTotal(s.totalMs)
                Kicker(tr(R.string.you_listened_for))
                Big(total.text(total.value), 80.sp, 1)
                Line(total.unit.ifBlank { tr(R.string.of_music) })
                Line(tr(R.string.that_s_1f_hours_of_music, s.totalMs / 3_600_000.0))
                val prev = s.previousMs
                if (prev != null && prev > 0 && s.previousLabel != null) {
                    val change = ((s.totalMs - prev) * 100 / prev).toInt()
                    Line(if (change >= 0) tr(R.string.more_than, localNumber(change), s.previousLabel) else tr(R.string.less_than, localNumber(-change), s.previousLabel))
                }
            }
            StoryPart.SEASONS -> {
                Kicker(tr(R.string.your_year_season_by_season))
                s.seasons.forEach { q -> Fact(q.label, q.genre?.let { com.prism.music.data.meta.Genres.shown(it) } ?: tr(R.string.a_bit_of_everything)) }
            }
            StoryPart.GENRES -> {
                Kicker(tr(R.string.your_top_genre))
                s.genres.firstOrNull()?.let { (g, _) -> Big(com.prism.music.data.meta.Genres.shown(g), 56.sp) }
                s.genres.drop(1).forEach { (g, ms) -> Line(com.prism.music.data.meta.Genres.shown(g) + " · " + listenTime(ms)) }
            }
            StoryPart.TOP_ARTIST -> s.artists.firstOrNull()?.let { a ->
                Kicker(tr(R.string.your_top_artist_2))
                CoverArt(s.topArtistImage ?: a.thumbnail, seedKey = a.artistName, shape = CircleShape, modifier = Modifier.size(180.dp))
                Big(a.artistName, 52.sp)
                Line(tr(R.string.listened) + " " + listenTime(a.ms) + " · " + "${a.plays} " + trp(R.plurals.plays_word, a.plays))
                val share = (a.ms * 100 / s.totalMs.coerceAtLeast(1)).toInt()
                if (share > 0) Line(tr(R.string.of_everything_you_played_was_them, localNumber(share)))
            }
            StoryPart.TOP_ARTISTS -> {
                Kicker(tr(R.string.your_top_artists))
                s.artists.take(5).forEachIndexed { i, a ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("${i + 1}", style = display(22.sp), color = Color.White, modifier = Modifier.width(28.dp))
                        CoverArt(a.thumbnail, seedKey = a.artistName, shape = CircleShape, modifier = Modifier.size(48.dp))
                        Text(a.artistName, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            StoryPart.TOP_SONG -> s.songs.firstOrNull()?.let { t ->
                Kicker(tr(R.string.your_1_song_2))
                CoverArt(t.thumbnail, seedKey = t.songId, modifier = Modifier.size(200.dp))
                Big(t.title, 44.sp)
                Line(t.artistName)
                Line(trp(R.plurals.played_it_n_times, t.plays, t.plays, listenTime(t.ms)))
                s.topLyric?.let { Text("“$it”", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Medium) }
            }
            StoryPart.TOP_SONGS -> { Kicker(tr(R.string.your_top_songs)); SongList(s.songs) }
            StoryPart.TOP_ALBUM -> s.topAlbum?.let { a ->
                Kicker(tr(R.string.your_top_album))
                CoverArt(a.thumbnail, seedKey = a.albumTitle, modifier = Modifier.size(200.dp))
                Big(a.albumTitle, 40.sp)
                Line(a.artistName)
                Line(tr(R.string.of_its_songs_plays, trp(R.plurals.n_of_its_songs, a.songs, localNumber(a.songs)), trp(R.plurals.n_plays, a.plays, a.plays), listenTime(a.ms)))
            }
            StoryPart.MONTHS -> {
                Kicker(tr(R.string.your_biggest_month))
                s.months.maxByOrNull { it.ms }?.let { m ->
                    val mo = m.month.split("-").mapNotNull { it.toIntOrNull() }.getOrNull(1) ?: 1
                    Big(desktop.replay.Replay.monthName(mo), 56.sp)
                    Line(tr(R.string.that_month, listenTime(m.ms)))
                }
                MonthBars(s.months, PrismDesktopTheme.settings.replayHours, Color.White, Color.White, Modifier.fillMaxWidth().height(160.dp))
            }
            StoryPart.CALENDAR -> {
                Kicker(tr(R.string.rw_calendar_title))
                val year = s.period.year
                val days = s.days.mapIndexedNotNull { i, ms -> if (ms > 0) LocalDate.ofYearDay(year, i + 1).let { it to com.prism.music.data.db.DayTotal(it.toString(), ms, 1) } else null }.toMap()
                CalendarChart(days, (1..12).map { YearMonth.of(year, it) }, s.days.maxOrNull() ?: 0, Color.White, Color.White, Modifier.fillMaxWidth())
                Line("${days.size} " + trp(R.plurals.rw_days_with_music, days.size))
            }
            StoryPart.FIRST_SONG -> s.firstSong?.let { f ->
                Kicker(tr(R.string.where_it_started))
                CoverArt(f.thumbnail, seedKey = f.songId, modifier = Modifier.size(180.dp))
                Big(f.title, 40.sp)
                Line(f.artistName)
                Line(tr(R.string.your_first_song_of, s.title))
            }
            StoryPart.HABITS -> {
                val h = s.habits
                Kicker(tr(R.string.when_you_listen))
                Fact(tr(R.string.prime_time), ReplayStats.hourLabel(h.peakHour))
                Fact(tr(R.string.favorite_day), ReplayStats.weekdays[h.topWeekday])
                Fact(tr(R.string.longest_streak), trp(R.plurals.n_days_in_a_row, h.longestStreak, localNumber(h.longestStreak)))
                h.biggestDay?.let { Fact(tr(R.string.biggest_day), it.format(com.prism.music.localDates("MMMMd")) + " · " + listenTime(h.biggestDayMs)) }
            }
            StoryPart.CLOCK -> {
                Kicker(tr(R.string.rw_clock_title))
                val cells = s.weekHours.toLongArray()
                ClockChart(cells, cells.maxOrNull() ?: 0, Color.White, Color.White, Modifier.fillMaxWidth())
                s.hourSongs.firstOrNull()?.let { Line(tr(R.string.rw_clock_song, ClockGrid.hourLabel(s.habits.peakHour, false)) + ": " + it.title) }
            }
            StoryPart.DISCOVERY -> {
                val found = s.newArtists.orEmpty()
                Kicker(tr(R.string.new_to_you))
                Big("${found.size}", 72.sp, 1)
                Kicker(trp(R.plurals.new_artists_title, found.size))
                Line(tr(R.string.found_their_way_into_your_rotation))
                found.firstOrNull()?.let { a -> Line(tr(R.string.your_favorite_find_with, a.artistName, listenTime(a.ms))) }
            }
            StoryPart.FOUND -> {
                Kicker(tr(R.string.rw_found_title))
                val n = maxOf(s.findCount, s.finds.size)
                Big("$n " + trp(R.plurals.rw_found_songs, n), 44.sp)
                Line(tr(R.string.rw_found_line))
                SongList(s.finds)
            }
            StoryPart.MILESTONES -> {
                Kicker(tr(R.string.rw_milestones_title))
                s.shownMilestones.take(5).forEach { (r, m) ->
                    val title = r.songTitle ?: r.songId?.let { id -> s.songs.firstOrNull { it.songId == id }?.title }
                    Line(MilestoneWatch.line(m, title))
                }
            }
            StoryPart.PRISM_YEAR -> {
                val p = s.prism
                Kicker(tr(R.string.your_year_in_prism))
                Line(tr(R.string.more_than_listening))
                if (p.sung > 0) Fact(tr(R.string.songs_you_sang), "${p.sung}")
                if (p.djSongs > 0) Fact(tr(R.string.songs_in_dj_sets), "${p.djSongs}")
                if (p.smartPicks > 0) Fact(tr(R.string.smart_shuffle_finds_played), "${p.smartPicks}")
                if (p.recognized > 0) Fact(tr(R.string.songs_recognized), "${p.recognized}")
                if (p.blends > 0) Fact(trp(R.plurals.blends_made, p.blends), "${p.blends}")
                if (p.radarFinds > 0) Fact(tr(R.string.release_radar_finds), "${p.radarFinds}")
            }
            StoryPart.YEAR_COMPARE -> {
                val prev = s.previousMs ?: 0L
                Kicker("${s.period.year - 1} → ${s.period.year}")
                Big(if (s.totalMs >= prev) tr(R.string.more_music) else tr(R.string.less_music), 52.sp)
                Fact(tr(R.string.listening), "${listenTime(prev)} → ${listenTime(s.totalMs)}")
                s.previousSongCount?.let { Fact(tr(R.string.different_songs), "$it → ${s.songCount}") }
                s.previousTopArtist?.let { Fact(tr(R.string.top_artist), "$it → ${s.artists.firstOrNull()?.artistName ?: ""}") }
            }
            StoryPart.PERSONALITY -> {
                Kicker(tr(R.string.your_listening_personality))
                Big(s.personality.name, 52.sp)
                Line(s.personality.line)
            }
            StoryPart.SUMMARY -> Summary(s, onPlay, onAgain)
        }
    }
}

/** The last slide: the story on one card (what the picture holds), with Play, the picture and Watch again. */
@Composable
private fun Summary(s: Story, onPlay: (List<com.prism.music.data.model.Song>) -> Unit, onAgain: () -> Unit) {
    SummaryCard(s)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { onPlay(s.songs.map { it.toSong() }) }, enabled = s.songs.isNotEmpty(), modifier = Modifier.testTag(StoryTags.PLAY)) {
            Text(tr(R.string.widget_play), color = Color.White)
        }
        TextButton(onClick = onAgain, modifier = Modifier.testTag(StoryTags.AGAIN)) { Text(tr(R.string.watch_again), color = Color.White) }
        val gradient = replayGradient()
        val name = if (s.rewind) tr(R.string.rewind_3) else tr(R.string.replay_2)
        ShareButton(StoryTags.SHARE, tr(R.string.my_prism, name, s.title), tint = Color.White) {
            ShareCard(gradient, s.brand, s.title, "", footer = if (s.rewind) tr(R.string.made_with_prism_rewind) else tr(R.string.made_with_prism_replay)) { SummaryCard(s) }
        }
    }
    // Once for a monthly Replay, once for the year's Rewind, then never (the phone's line, desktop.support).
    desktop.support.SupportStoryLine(s.rewind, com.prism.music.ui.theme.LocalAppSettings.current, Modifier.padding(top = 14.dp))
}

/** The story's numbers and its top five: the summary slide, and the picture made of it. */
@Composable
internal fun SummaryCard(s: Story) {
    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        val total = listenTotal(s.totalMs)
        Text(tr(R.string.listened_2, total.unit).uppercase(), style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp), color = Color.White.copy(alpha = 0.8f))
        Text(total.text(total.value), style = TextStyle(fontSize = 48.sp, fontWeight = FontWeight.Black), color = Color.White)
        Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Column(Modifier.weight(1f)) {
                Text(tr(R.string.top_artists).uppercase(), style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp), color = Color.White.copy(alpha = 0.8f))
                s.artists.take(5).forEachIndexed { i, a -> Text("${i + 1}  ${a.artistName}", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
            Column(Modifier.weight(1f)) {
                Text(tr(R.string.top_songs_3).uppercase(), style = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.5.sp), color = Color.White.copy(alpha = 0.8f))
                s.songs.take(5).forEachIndexed { i, t -> Text("${i + 1}  ${t.title}", color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            }
        }
        s.genres.firstOrNull()?.let { (g, _) ->
            Text(tr(R.string.top_genre).uppercase() + "  " + com.prism.music.data.meta.Genres.shown(g), color = Color.White, textAlign = TextAlign.Start, fontWeight = FontWeight.SemiBold)
        }
    }
}
