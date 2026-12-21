package desktop.replay

import androidx.compose.runtime.staticCompositionLocalOf
import com.prism.music.AppContainer
import com.prism.music.R
import com.prism.music.data.Habits
import com.prism.music.data.MilestoneWatch
import com.prism.music.data.Personality
import com.prism.music.data.PrismYear
import com.prism.music.data.ReplayStats
import com.prism.music.data.RewindBuild
import com.prism.music.data.RewindCalendar
import com.prism.music.data.RewindKeeper
import com.prism.music.data.RewindMilestone
import com.prism.music.data.RewindSnapshot
import com.prism.music.data.RewindStore
import com.prism.music.data.SeasonGenre
import com.prism.music.data.StoryFacts
import com.prism.music.data.StoryPart
import com.prism.music.data.StoryParts
import com.prism.music.data.db.AlbumPlays
import com.prism.music.data.db.ArtistPlays
import com.prism.music.data.db.FirstPlay
import com.prism.music.data.db.MonthTotal
import com.prism.music.data.db.SongPlays
import com.prism.music.data.db.mergeUploads
import com.prism.music.data.imports.PlayStats
import com.prism.music.data.model.Song
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.screens.Period
import com.prism.music.ui.screens.range
import com.prism.music.ui.screens.rangeBefore
import com.prism.music.ui.screens.toSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Calendar
import java.util.Locale

/**
 * Replay on the desktop (milestone 4, B1-B3): what it counts ([stats], this computer's plays), the kept Rewinds of
 * finished years (the phone's [RewindKeeper] and [RewindStore], in `<data>\rewind`), the stories, the milestones and
 * the parts the shared drawing reads ([container]: the monthly recap, Finish the lyric). [None] counts nothing.
 */
class Replay(
    val stats: PlayStats,
    /** The shared drawing's container for Replay: what it counts, saved lyrics, the recap, and playing a list. */
    val container: AppContainer,
    rewindDir: File?,
    /** Each song's genre as far as it is known already (the phone's MetaRepository.cachedGenres); none: no genres. */
    val genresOf: suspend (List<Song>) -> Map<String, String> = { emptyMap() },
    /** The milestones' list and notice (the phone's MilestoneWatch); null: none (tests, no database). */
    val milestones: MilestoneWatch? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    /**
     * Opens the year under way's Rewind before 1 December (the phone's debug builds do; release builds don't). Off on
     * the desktop unless started with -Dprism.rewindEarly=true, for trying it out.
     */
    val early: Boolean = System.getProperty("prism.rewindEarly") == "true",
) {
    private val keeper = rewindDir?.let { RewindKeeper(RewindStore(it), clock) }

    fun now(): Long = clock()

    /**
     * A story asked for from outside Replay's page (Home's Rewind or recap card, a notice): the stretch's key
     * ([Period.key], "y2026", "m2026-10"). Replay's page opens that stretch and its story, then clears it.
     */
    val storyRequests = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    /** Opens Replay on [link]'s stretch with its story (a notice's link, [ReplayLinks]); Replay itself for any other. */
    fun open(link: String) { ReplayLinks.periodOf(link)?.let { storyRequests.value = it } }

    /** Whether [year]'s Rewind is open: finished years always, this one from 1 December (the phone's rule). */
    fun isOpen(year: Int, now: Long = clock()): Boolean = RewindCalendar.isOpen(year, now, early = early)

    /** Years with listening, newest first; this year always. */
    suspend fun years(): List<Int> {
        val now = clock()
        return RewindCalendar.years(runCatching { stats.firstEvent() }.getOrNull(), now).ifEmpty { listOf(RewindCalendar.yearOf(now)) }
    }

    /** [year]'s Rewind: kept, or worked out now (and kept once the year is over), as on the phone. */
    suspend fun rewind(year: Int): RewindSnapshot = withContext(Dispatchers.IO) {
        val build: suspend (Int, PlayStats) -> RewindSnapshot = { y, s ->
            RewindBuild.build(y, s, clock(), ZoneId.systemDefault(), genresOf = { songs -> genres(songs) })
        }
        keeper?.snapshot(year, stats, build) ?: build(year, stats)
    }

    private suspend fun genres(songs: List<SongPlays>): Map<String, String> =
        runCatching { genresOf(songs.map { it.toSong() }) }.getOrDefault(emptyMap())

    /** The story of [period]: a year's Rewind, or the stretch's Replay story. */
    internal suspend fun story(period: Period): Story = if (period.isYear) Story.of(rewind(period.year)) else periodStory(period)

    private suspend fun periodStory(period: Period): Story = withContext(Dispatchers.IO) {
        val (from, to) = range(period, clock())
        val songs = stats.topSongs(from, to, 150).mergeUploads().take(100)
        val artists = stats.topArtists(from, to, 20)
        val totalMs = stats.totalMs(from, to)
        val genreMap = genres(songs)
        val genres = songs.groupBy { genreMap[it.songId] ?: "" }.filterKeys { it.isNotEmpty() }
            .mapValues { (_, v) -> v.sumOf { it.ms } }.toList().sortedByDescending { it.second }.take(5)
        // The same stretch one step back, as the phone compares (Replay's story: "up 24% on last month").
        val before = previous(period, from, to)
        val previousMs = before?.let { (a, b, _) -> comparableBefore(totalMs, stats.totalMs(a, b)) }
        val habits = ReplayStats.habits(stats.events(from, to))
        val artistCount = stats.artistCount(from, to)
        val newArtists = if (period == Period.ALL || stats.firstEvent()?.let { it >= from } == true) null else stats.newArtists(from, to)
        val activeDays = stats.activeDays(from, to)
        val plays = stats.count(from, to)
        val songCount = stats.songCount(from, to)
        val top = songs.firstOrNull()
        val genreTotal = genres.sumOf { it.second }.coerceAtLeast(1)
        Story(
            period = period, title = storyTitle(period), totalMs = totalMs, previousMs = previousMs, previousLabel = before?.third,
            plays = plays, activeDays = activeDays, songCount = songCount, artistCount = artistCount, songs = songs, artists = artists,
            genres = genres, habits = habits, newArtists = newArtists,
            personality = ReplayStats.personality(
                totalMs = totalMs, topFiveArtistsMs = artists.take(5).sumOf { it.ms }, artistCount = artistCount,
                newArtistCount = newArtists?.size, plays = plays, songCount = songCount, topSongPlays = top?.plays ?: 0,
                topSongTitle = top?.title, activeDays = activeDays,
                topGenreShare = genres.firstOrNull()?.let { it.second.toDouble() / genreTotal }, habits = habits,
            ),
            months = if (period == Period.ALL) emptyList() else stats.monthly(from, to),
        )
    }

    /** The stretch before [period] that its story compares with, and its words (the phone's loadPeriodStory). */
    private fun previous(period: Period, from: Long, to: Long): Triple<Long, Long, String>? {
        fun shift(t: Long, field: Int, by: Int) = Calendar.getInstance().apply { timeInMillis = t; add(field, by) }.timeInMillis
        return when (period.kind) {
            Period.Kind.MONTH -> Triple(shift(from, Calendar.MONTH, -1), shift(to, Calendar.MONTH, -1), tr(R.string.the_same_time_last_month))
            Period.Kind.MONTH_OF -> rangeBefore(period, from)!!.let { (a, b) -> Triple(a, b, tr(R.string.the_month_before)) }
            Period.Kind.YESTERDAY -> rangeBefore(period, from)!!.let { (a, b) -> Triple(a, b, tr(R.string.the_day_before)) }
            Period.Kind.LAST_WEEK -> rangeBefore(period, from)!!.let { (a, b) -> Triple(a, b, tr(R.string.the_week_before)) }
            Period.Kind.DAYS30 -> Triple(from - 30L * 86_400_000, from - 1, tr(R.string.the_30_days_before))
            Period.Kind.TODAY -> Triple(from - 86_400_000, to - 86_400_000, tr(R.string.this_time_yesterday))
            Period.Kind.WEEK -> Triple(from - 7 * 86_400_000L, to - 7 * 86_400_000L, tr(R.string.the_same_time_last_week))
            Period.Kind.DAYS -> (to - from).let { span -> Triple(from - span - 1, from - 1, trp(R.plurals.the_n_days_before, (span / 86_400_000 + 1).toInt())) }
            Period.Kind.YEAR, Period.Kind.ALL -> null
        }
    }

    companion object {
        /** No plays, nothing kept: Replay's empty page. */
        val None: Replay = Replay(NoPlays, AppContainer(), rewindDir = null)

        /**
         * The time before, when it means something (the phone's comparableBefore): over a minute, and a tenth of now
         * ("24669% more" against a minute and a half isn't news).
         */
        fun comparableBefore(now: Long, before: Long): Long? = before.takeIf { it > 60_000 && it * 10 >= now }

        /** A story's title: "2026", "October", "Last 30 days", "All time". */
        internal fun storyTitle(p: Period, locale: Locale = Locale.getDefault()): String = when (p.kind) {
            Period.Kind.YEAR -> "${p.year}"
            Period.Kind.MONTH -> monthName(Calendar.getInstance().get(Calendar.MONTH) + 1, locale)
            Period.Kind.MONTH_OF -> monthName(p.month + 1, locale)
            else -> p.label
        }

        /** A month's name standing on its own, as a title (the phone's monthName). */
        fun monthName(month: Int, locale: Locale = Locale.getDefault()): String =
            java.time.Month.of(month).getDisplayName(TextStyle.FULL_STANDALONE, locale).replaceFirstChar { it.titlecase(locale) }

        /** "Your Rewind is ready" goes out (the phone's Rewinds.tells): on, not told yet this year, and a year worth a story. */
        fun tellsRewind(year: Int, on: Boolean, toldYear: Int, yearMs: Long): Boolean = on && toldYear < year && yearMs > StoryParts.LIGHT_MS
    }
}

/** Replay for the pages: the window's one, or [Replay.None]. */
val LocalReplay = staticCompositionLocalOf { Replay.None }

/**
 * A story, as the phone's ReplayStory holds it (ui/screens/ReplayStory.kt), less what only the phone draws (the top
 * artist's typeface): a year's Rewind ([of]) or a stretch's Replay.
 */
internal data class Story(
    val period: Period,
    val title: String,
    val totalMs: Long,
    val previousMs: Long?,
    val previousLabel: String?,
    val plays: Int,
    val activeDays: Int,
    val songCount: Int,
    val artistCount: Int,
    val songs: List<SongPlays>,
    val artists: List<ArtistPlays>,
    val genres: List<Pair<String, Long>>,
    val habits: Habits,
    val newArtists: List<ArtistPlays>?,
    val personality: Personality,
    val rewind: Boolean = false,
    val topArtistImage: String? = null,
    val months: List<MonthTotal> = emptyList(),
    val topAlbum: AlbumPlays? = null,
    val firstSong: FirstPlay? = null,
    val seasons: List<SeasonGenre> = emptyList(),
    val prism: PrismYear = PrismYear(),
    val topLyric: String? = null,
    val previousTopArtist: String? = null,
    val previousSongCount: Int? = null,
    val days: List<Long> = emptyList(),
    val weekHours: List<Long> = emptyList(),
    val hourSongs: List<SongPlays> = emptyList(),
    val milestones: List<RewindMilestone> = emptyList(),
    val finds: List<SongPlays> = emptyList(),
    val findCount: Int = finds.size,
) {
    /** "PRISM REWIND" for a year, "PRISM REPLAY" otherwise. */
    val brand: String get() = if (rewind) tr(R.string.prism_rewind) else tr(R.string.prism_replay)

    /** The milestones this version can put into words. */
    val shownMilestones get() = milestones.mapNotNull { r -> r.milestone()?.let { r to it } }

    /** What [StoryParts.pick] chooses the slides by (the phone's ReplayStory.facts). */
    fun facts() = StoryFacts(
        rewind = rewind, totalMs = totalMs, plays = plays, activeDays = activeDays, songs = songs.size, artists = artists.size,
        genres = genres.size, seasonsWithGenre = seasons.count { it.genre != null }, album = topAlbum,
        monthsWithListening = months.count { it.ms > 0 }, firstSong = firstSong != null, newArtists = newArtists?.size ?: 0,
        prism = prism.any, previous = previousMs != null,
        calendarDays = days.count { it > 0 }, clockHours = weekHours.count { it > 0 }, hourSong = hourSongs.isNotEmpty(),
        milestones = shownMilestones.size, finds = if (finds.isEmpty()) 0 else maxOf(findCount, finds.size),
    )

    /** The slides, in order: the phone's choice ([StoryParts.pick]). */
    val parts: List<StoryPart> get() = StoryParts.pick(facts())

    companion object {
        fun of(s: RewindSnapshot) = Story(
            period = Period.year(s.year), title = "${s.year}", totalMs = s.totalMs, previousMs = s.previousMs,
            previousLabel = if (s.previousMs != null) "${s.year - 1}" else null,
            plays = s.plays, activeDays = s.activeDays, songCount = s.songCount, artistCount = s.artistCount,
            songs = s.songs, artists = s.artists, genres = s.genres.map { it.genre to it.ms }, habits = s.habits(),
            newArtists = s.newArtists, personality = s.personality, rewind = true, topArtistImage = s.topArtistImage,
            months = s.months, topAlbum = s.topAlbum, firstSong = s.firstSong, seasons = s.seasons, prism = s.prism,
            topLyric = s.topLyric, previousTopArtist = s.previousTopArtist, previousSongCount = s.previousSongCount,
            days = s.days, weekHours = s.weekHours, hourSongs = s.hourSongs, milestones = s.milestones, finds = s.finds, findCount = s.findCount,
        )

        /** When a story's slide is on screen, in local time (for the calendar slide's days). */
        fun dayOf(ms: Long, zone: ZoneId = ZoneId.systemDefault()) = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
    }
}
