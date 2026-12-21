package desktop.replay

import com.prism.music.data.db.AlbumPlays
import com.prism.music.data.db.ArtistPlays
import com.prism.music.data.db.DayTotal
import com.prism.music.data.db.FirstPlay
import com.prism.music.data.db.HourTotal
import com.prism.music.data.db.MonthTotal
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongPlays
import com.prism.music.data.db.SourcePlays
import com.prism.music.data.imports.ImportSource
import com.prism.music.data.imports.PlayStats
import com.prism.music.data.imports.CountedPlays
import com.prism.music.data.imports.PrismPlays
import desktop.data.DesktopDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What Replay, Rewind, the milestones and the monthly recap count on the desktop: this computer's plays (and a phone's,
 * once its library was brought in), asked exactly as the phone asks its own ([PrismPlays], the phone's queries in
 * desktop's copy of the database). Each question goes to the database open at that moment, so a library swapped in
 * while Replay is open is the one counted next. With histories brought in and counted ("Count history from", the
 * phone's `count_<source>` switches, [counted]), the phone's [CountedPlays] asks the same questions of its
 * `counted_plays` view; with none, [PrismPlays] asks exactly what Replay always asked.
 */
class DatabaseReplay(
    private val database: DesktopDatabase,
    /** The imported sources counted besides Prism's own plays, read at each question (none: Prism's only). */
    private val counted: () -> Set<ImportSource> = { emptySet() },
) : PlayStats {
    /** In the phone's order (Spotify, YouTube Music, Last.fm, then the live ones). */
    override val sources: List<ImportSource> get() = ImportSource.entries.filter { it in counted() }

    private suspend fun <T> ask(q: suspend PlayStats.() -> T): T = withContext(Dispatchers.IO) {
        val s = sources
        database.read { db -> (if (s.isEmpty()) PrismPlays(db.plays()) else CountedPlays(s, db.counted(), db.plays())).q() }
    }

    override suspend fun totalMs(from: Long, to: Long) = ask { totalMs(from, to) }
    override suspend fun count(from: Long, to: Long) = ask { count(from, to) }
    override suspend fun topSongs(from: Long, to: Long, limit: Int) = ask { topSongs(from, to, limit) }
    override suspend fun topArtists(from: Long, to: Long, limit: Int) = ask { topArtists(from, to, limit) }
    override suspend fun monthly(from: Long, to: Long) = ask { monthly(from, to) }
    override suspend fun byHour(from: Long, to: Long) = ask { byHour(from, to) }
    override suspend fun byDay(from: Long, to: Long) = ask { byDay(from, to) }
    override suspend fun topSongsInHour(from: Long, to: Long, hour: Int, limit: Int) = ask { topSongsInHour(from, to, hour, limit) }
    override suspend fun activeDays(from: Long, to: Long) = ask { activeDays(from, to) }
    override suspend fun firstEvent() = ask { firstEvent() }
    override suspend fun events(from: Long, to: Long) = ask { events(from, to) }
    override suspend fun songCount(from: Long, to: Long) = ask { songCount(from, to) }
    override suspend fun playsOf(songId: String, to: Long) = ask { playsOf(songId, to) }
    override suspend fun artistCount(from: Long, to: Long) = ask { artistCount(from, to) }
    override suspend fun newArtists(from: Long, to: Long) = ask { newArtists(from, to) }
    override suspend fun topAlbums(from: Long, to: Long, limit: Int) = ask { topAlbums(from, to, limit) }
    override suspend fun firstPlay(from: Long, to: Long) = ask { firstPlay(from, to) }
    override suspend fun bySource(from: Long, to: Long) = ask { bySource(from, to) }
    override suspend fun recognizedIn(from: Long, to: Long) = ask { recognizedIn(from, to) }
    override suspend fun blendsIn(from: Long, to: Long) = ask { blendsIn(from, to) }
    override suspend fun releasesFoundIn(from: Long, to: Long) = ask { releasesFoundIn(from, to) }
}

/** No plays at all (tests, previews, a run without a database): Replay shows its empty page. */
object NoPlays : PlayStats {
    override val sources: List<ImportSource> get() = emptyList()
    override suspend fun totalMs(from: Long, to: Long) = 0L
    override suspend fun count(from: Long, to: Long) = 0
    override suspend fun topSongs(from: Long, to: Long, limit: Int) = emptyList<SongPlays>()
    override suspend fun topArtists(from: Long, to: Long, limit: Int) = emptyList<ArtistPlays>()
    override suspend fun monthly(from: Long, to: Long) = emptyList<MonthTotal>()
    override suspend fun byHour(from: Long, to: Long) = emptyList<HourTotal>()
    override suspend fun byDay(from: Long, to: Long) = emptyList<DayTotal>()
    override suspend fun topSongsInHour(from: Long, to: Long, hour: Int, limit: Int) = emptyList<SongPlays>()
    override suspend fun activeDays(from: Long, to: Long) = 0
    override suspend fun firstEvent(): Long? = null
    override suspend fun events(from: Long, to: Long) = emptyList<PlayEventEntity>()
    override suspend fun songCount(from: Long, to: Long) = 0
    override suspend fun artistCount(from: Long, to: Long) = 0
    override suspend fun newArtists(from: Long, to: Long) = emptyList<ArtistPlays>()
    override suspend fun topAlbums(from: Long, to: Long, limit: Int) = emptyList<AlbumPlays>()
    override suspend fun firstPlay(from: Long, to: Long): FirstPlay? = null
    override suspend fun bySource(from: Long, to: Long) = emptyList<SourcePlays>()
    override suspend fun recognizedIn(from: Long, to: Long) = 0
    override suspend fun blendsIn(from: Long, to: Long) = 0
    override suspend fun releasesFoundIn(from: Long, to: Long) = 0
}
