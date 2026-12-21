package desktop.replay

import com.prism.music.AppContainer
import com.prism.music.data.Habits
import com.prism.music.data.Personality
import com.prism.music.data.PrismYear
import com.prism.music.data.RewindMilestone
import com.prism.music.data.SeasonGenre
import com.prism.music.data.db.AlbumPlays
import com.prism.music.data.db.ArtistPlays
import com.prism.music.data.db.FirstPlay
import com.prism.music.data.db.MonthTotal
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongPlays
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.ui.screens.Period
import desktop.data.DesktopDatabase
import kotlinx.coroutines.runBlocking
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

/** Made-up listening for Replay's tests and pictures: songs, a seeded database, a story with every slide. */
object ReplayFixtures {
    val zone: ZoneId get() = ZoneId.systemDefault()

    fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int = 0): Long = LocalDateTime.of(y, mo, d, h, mi).atZone(zone).toInstant().toEpochMilli()

    private val names = listOf(
        Triple("Glass Hours", "Lumen Bay", "UClumen"), Triple("Late Drive", "Lumen Bay", "UClumen"), Triple("Tidewater", "Rue Laurel", "UCrue"),
        Triple("Paper Moon", "Rue Laurel", "UCrue"), Triple("Static Bloom", "Night Static", "UCnight"), Triple("Northern Line", "Night Static", "UCnight"),
        Triple("Low Orbit", "Coral Avenue", "UCcoral"), Triple("Velvet Signal", "Coral Avenue", "UCcoral"),
    )

    val songs: List<Song> = names.mapIndexed { i, (t, a, id) ->
        Song(id = "s$i", title = "Made-up $t", artists = listOf(ArtistRef(a, id)), durationSec = 210, album = com.prism.music.data.model.AlbumRef("Made-up Album ${i / 2}", "MPRE$i"))
    }

    /** A database with a year of plays (2026, up to [until]), more for the first songs, every day of March, a few each evening. */
    fun seeded(dir: File, until: Long = at(2026, 12, 5, 12)): DesktopDatabase {
        val db = DesktopDatabase.open(File(dir, "prism.db"))
        val r = Random(7)
        val plays = ArrayList<PlayEventEntity>()
        var t = at(2026, 1, 2, 18)
        while (t < until) {
            val n = r.nextInt(0, 5)
            repeat(n) { k ->
                val i = minOf(songs.lastIndex, (r.nextDouble() * r.nextDouble() * songs.size).toInt())
                plays += PlayEventEntity(songId = songs[i].id, timestamp = t + k * 240_000L + r.nextLong(0, 3_600_000), playedMs = r.nextLong(60_000, 230_000))
            }
            t += 86_400_000L
        }
        runBlocking { db.write { d -> songs.forEach { d.songs().upsert(it.toEntity()) }; plays.forEach { d.plays().insert(it) } } }
        return db
    }

    /** Replay over [db] with its clock at [now] and kept Rewinds in [dir]. */
    fun replay(db: DesktopDatabase, dir: File, now: Long, genres: Map<String, String> = emptyMap()): Replay {
        val stats = DatabaseReplay(db)
        return Replay(stats, AppContainer(imports = AppContainer.Imports { stats }), File(dir, "rewind"), { list -> list.mapNotNull { s -> genres[s.id]?.let { s.id to it } }.toMap() }, clock = { now })
    }

    private fun sp(i: Int, plays: Int) = names[i].let { (t, a, id) -> SongPlays("s$i", plays, plays * 200_000L, "Made-up $t", a, null, "Made-up Album", 210, id, a) }

    /** A Rewind with enough of everything for every slide ([com.prism.music.data.StoryParts.pick] picks them all). */
    internal fun everySlide(): Story = Story(
        period = Period.year(2026), title = "2026", totalMs = 300 * 3_600_000L, previousMs = 200 * 3_600_000L, previousLabel = "2025",
        plays = 4_000, activeDays = 280, songCount = 600, artistCount = 120,
        songs = (0..7).map { sp(it, 80 - it * 5) },
        artists = listOf("Lumen Bay", "Rue Laurel", "Night Static", "Coral Avenue", "Made-up Fifth").mapIndexed { i, a -> ArtistPlays(a, 300 - i * 20, (60 - i * 5) * 3_600_000L, null, "UC$i") },
        genres = listOf("pop" to 90 * 3_600_000L, "rock" to 60 * 3_600_000L, "jazz" to 20 * 3_600_000L),
        habits = Habits(LongArray(24) { (it + 1) * 60_000L }, LongArray(7) { (it + 1) * 600_000L }, 12, java.time.LocalDate.of(2026, 3, 14), 5 * 3_600_000L),
        newArtists = listOf(ArtistPlays("Coral Avenue", 40, 10 * 3_600_000L, null, "UCcoral")),
        personality = Personality("The Explorer", "Made-up line about exploring."),
        rewind = true,
        months = (1..12).map { MonthTotal("2026-%02d".format(it), it * 3_600_000L) },
        topAlbum = AlbumPlays("Made-up Album 0", "Lumen Bay", 120, 30 * 3_600_000L, 6, null),
        firstSong = FirstPlay("s1", "Made-up Late Drive", "Lumen Bay", null, at(2026, 1, 1, 0, 12)),
        seasons = listOf(SeasonGenre("January–March", "pop", 1L, "Made-up Glass Hours"), SeasonGenre("April–June", "rock", 1L, "Made-up Tidewater")),
        prism = PrismYear(sung = 4, djSongs = 20, recognized = 3),
        previousTopArtist = "Rue Laurel", previousSongCount = 450,
        days = List(365) { if (it % 2 == 0) (it % 7 + 1) * 600_000L else 0L },
        weekHours = List(7 * 24) { if (it % 3 == 0) (it % 11 + 1) * 60_000L else 0L },
        hourSongs = listOf(sp(2, 30)),
        milestones = listOf(
            RewindMilestone("SONG_PLAYS", 100, at(2026, 6, 1, 12), songId = "s0", songTitle = "Made-up Glass Hours"),
            RewindMilestone("HOURS", 250, at(2026, 9, 1, 12)),
        ),
        finds = listOf(sp(6, 25), sp(7, 18)), findCount = 2,
    )
}
