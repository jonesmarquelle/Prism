package desktop.replay

import com.prism.music.data.ReplayStats
import com.prism.music.data.RewindBuild
import com.prism.music.data.RewindCalendar
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.TimeZone
import kotlin.random.Random

/**
 * Replay's numbers from a seeded desktop database (made-up songs) equal the phone's maths: every query of the phone's
 * PlayEventDao (run through [DatabaseReplay]) is checked against the same sums worked out in Kotlin from the seeded plays,
 * and the clock and streaks against the phone's own [ReplayStats.habits].
 */
class ReplayDatabaseTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: DesktopDatabase
    private lateinit var stats: DatabaseReplay
    private val zone: ZoneId = ZoneId.systemDefault()

    private val songs = listOf(
        song("s1", "Made-up Morning", "Band Alpha", "UCalpha"),
        song("s2", "Made-up Evening", "Band Alpha", "UCalpha"),
        song("s3", "Made-up Rain", "Singer Beta", "UCbeta"),
        song("s4", "Made-up Road (Live)", "Singer Beta", "UCbeta"),
        song("s5", "Made-up Lights", "Gamma Trio", "UCgamma"),
        song("s6", "Made-up Shore", "Gamma Trio", null),
    )
    private val plays = ArrayList<PlayEventEntity>()

    private fun song(id: String, title: String, artist: String, artistId: String?) =
        Song(id = id, title = title, artists = listOf(ArtistRef(artist, artistId)), durationSec = 200, thumbnail = "https://example.invalid/$id.jpg")

    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0, z: ZoneId = zone) = LocalDateTime.of(y, mo, d, h, mi).atZone(z).toInstant().toEpochMilli()

    @Before fun seed() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        stats = DatabaseReplay(db)
        val r = Random(42)
        // A run of five days in a row in March (the longest streak), then scattered plays through the year.
        for (d in 1..5) plays += PlayEventEntity(songId = "s1", timestamp = at(2026, 3, d, 8, 15), playedMs = 180_000)
        repeat(300) {
            val day = LocalDate.of(2026, 1, 1).plusDays(r.nextLong(0, 330))
            // Every third day of the year is skipped (so no run is longer than two days), and none near March's run.
            val near = day.monthValue == 3 && day.dayOfMonth <= 10 || day.monthValue == 2 && day.dayOfMonth >= 20
            val safe = (if (near) day.plusDays(30) else day).let { if (it.dayOfYear % 3 == 0) it.plusDays(1) else it }
            val s = songs[r.nextInt(songs.size)]
            plays += PlayEventEntity(songId = s.id, timestamp = at(safe.year, safe.monthValue, safe.dayOfMonth, r.nextInt(24), r.nextInt(60)), playedMs = r.nextLong(10_000, 240_000))
        }
        runBlocking {
            db.write { d ->
                songs.forEach { d.songs().upsert(it.toEntity()) }
                plays.forEach { d.plays().insert(it) }
            }
        }
    }

    @After fun close() { db.close() }

    private val from get() = RewindCalendar.bounds(2026, zone).first
    private val to get() = RewindCalendar.bounds(2026, zone).second

    @Test fun totalsCountsAndDaysAreThePlaysSums() = runBlocking {
        assertEquals(plays.size, stats.count(from, to))
        assertEquals(plays.sumOf { it.playedMs }, stats.totalMs(from, to))
        assertEquals(plays.map { it.songId }.distinct().size, stats.songCount(from, to))
        assertEquals(plays.map { Instant.ofEpochMilli(it.timestamp).atZone(zone).toLocalDate() }.distinct().size, stats.activeDays(from, to))
        assertEquals(3, stats.artistCount(from, to))
        assertEquals(plays.minOf { it.timestamp }, stats.firstEvent())
        // A stretch with nothing in it.
        assertEquals(0, stats.count(at(2026, 12, 20, 0), at(2026, 12, 31, 0)))
    }

    @Test fun topSongsAndArtistsRankByTimeListened() = runBlocking {
        val bySong = plays.groupBy { it.songId }.mapValues { (_, v) -> v.sumOf { it.playedMs } }
        val top = stats.topSongs(from, to, 10)
        assertEquals(bySong.entries.sortedByDescending { it.value }.map { it.key }, top.map { it.songId })
        top.forEach { s ->
            assertEquals(bySong.getValue(s.songId), s.ms)
            assertEquals(plays.count { it.songId == s.songId }, s.plays)
        }
        val artistOf = songs.associate { it.id to it.artists.first().name }
        val byArtist = plays.groupBy { artistOf.getValue(it.songId) }.mapValues { (_, v) -> v.sumOf { it.playedMs } }
        val artists = stats.topArtists(from, to, 10)
        assertEquals(byArtist.entries.sortedByDescending { it.value }.map { it.key }, artists.map { it.artistName })
        artists.forEach { assertEquals(byArtist.getValue(it.artistName), it.ms) }
        // Gamma Trio's songs link to one page and none: the page is the artist's.
        assertEquals("UCgamma", artists.first { it.artistName == "Gamma Trio" }.artistId)
    }

    @Test fun monthsAreTheLocalMonthsSums() = runBlocking {
        val expected = plays.groupBy { Instant.ofEpochMilli(it.timestamp).atZone(zone).let { t -> "%04d-%02d".format(t.year, t.monthValue) } }
            .mapValues { (_, v) -> v.sumOf { it.playedMs } }.toSortedMap()
        val months = stats.monthly(from, to)
        assertEquals(expected.keys.toList(), months.map { it.month })
        assertEquals(expected.values.toList(), months.map { it.ms })
    }

    @Test fun theClockAndCalendarMatchThePhonesHabitsMaths() = runBlocking {
        val events = stats.events(from, to)
        assertEquals(plays.size, events.size)
        val habits = ReplayStats.habits(events, zone)
        val hours = stats.byHour(from, to)
        val byHour = LongArray(24).also { a -> hours.forEach { a[it.hour] += it.ms } }
        val byWeekday = LongArray(7).also { a -> hours.forEach { a[it.weekday] += it.ms } }
        assertTrue(habits.byHour.contentEquals(byHour))
        assertTrue(habits.byWeekday.contentEquals(byWeekday))
        assertEquals(plays.size, hours.sumOf { it.plays })
        val days = stats.byDay(from, to)
        assertEquals(habits.biggestDay.toString(), days.maxBy { it.ms }.day)
        assertEquals(stats.activeDays(from, to), days.size)
        // The run of five March mornings is the longest streak.
        assertEquals(5, habits.longestStreak)
        // One hour's songs: the songs played between 8 and 9, as the clock's busiest hour lists them.
        val eight = stats.topSongsInHour(from, to, 8, 10)
        val expected = plays.filter { Instant.ofEpochMilli(it.timestamp).atZone(zone).hour == 8 }.groupBy { it.songId }.mapValues { (_, v) -> v.sumOf { it.playedMs } }
        assertEquals(expected.entries.sortedByDescending { it.value }.map { it.key }, eight.map { it.songId })
    }

    @Test fun theClockPlacesPlaysByTheOffsetOfTheirDayAcrossDaylightSaving() = runBlocking {
        val before = TimeZone.getDefault()
        try {
            val ny = ZoneId.of("America/New_York")
            TimeZone.setDefault(TimeZone.getTimeZone(ny))
            // 02:30 is past the spring change's hour; 07:30 on both sides of it and of the autumn change.
            val extra = listOf(at(2027, 3, 13, 7, 30, ny), at(2027, 3, 15, 7, 30, ny), at(2027, 11, 6, 7, 30, ny), at(2027, 11, 8, 7, 30, ny))
            runBlocking { db.write { d -> extra.forEach { d.plays().insert(PlayEventEntity(songId = "s5", timestamp = it, playedMs = 60_000)) } } }
            val (a, b) = RewindCalendar.bounds(2027, ny)
            val hours = stats.byHour(a, b)
            assertEquals(listOf(7), hours.map { it.hour }.distinct())
            assertEquals(4, hours.sumOf { it.plays })
        } finally {
            TimeZone.setDefault(before)
        }
    }

    @Test fun aRewindBuiltFromTheDatabaseCountsTheSamePlays() = runBlocking {
        // Built at the end of November: the year so far.
        val now = at(2026, 11, 30, 12)
        val s = RewindBuild.build(2026, stats, now, zone)
        val upTo = plays.filter { it.timestamp <= now }
        assertEquals(upTo.size, s.plays)
        assertEquals(upTo.sumOf { it.playedMs }, s.totalMs)
        assertEquals(stats.topSongs(from, now, 1).first().songId, s.songs.first().songId)
        assertEquals(5, s.longestStreak)
        assertEquals(365, s.days.size)
        assertEquals(upTo.sumOf { it.playedMs }, s.days.sum())
        assertEquals(7 * 24, s.weekHours.size)
        // The first song of the year is the earliest play.
        assertEquals(upTo.minBy { it.timestamp }.songId, s.firstSong?.songId)
    }

    @Test fun noPlaysCountNothing() = runBlocking {
        assertEquals(0, NoPlays.count(0, Long.MAX_VALUE))
        assertTrue(NoPlays.topSongs(0, Long.MAX_VALUE, 10).isEmpty())
    }
}
