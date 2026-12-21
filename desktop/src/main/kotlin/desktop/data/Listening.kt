package desktop.data

import com.prism.music.data.ArtistBio
import com.prism.music.data.ArtistBioCheck
import com.prism.music.data.ArtistBios
import com.prism.music.data.innertube.SearchRank
import com.prism.music.data.meta.MetaRepository
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.ln

/** One play kept on this computer (or brought from the phone): the song, when, and for how long. */
data class Played(val song: Song, val at: Long, val ms: Long)

/**
 * What Home, Library, Search and the album, artist and playlist pages read of the listener's own music: the plays kept
 * here (desktop.data.PlayHistory writes them), the likes, the songs' genres and the artists' Wikipedia bios.
 * [None] for tests and a run without a database: every part is empty, so each page shows what it has without them.
 */
interface ListeningData {
    /** The plays that count towards the listener's taste since [since], oldest first. */
    suspend fun plays(since: Long = 0L): List<Played>

    /** Liked songs, newest like first. */
    suspend fun liked(): List<Song>

    /** The songs liked since [since] (wall-clock ms), newest first: Home's "Liked this month". */
    suspend fun likedSince(since: Long): List<Song> = emptyList()

    /** Each song's genre (Prism's own categories, by song id), as far as it is known or can be found; [onBatch] as they come. */
    suspend fun genres(songs: List<Song>, onBatch: (Map<String, String>) -> Unit) {}

    /** The artist's Wikipedia bio in the listener's language, kept or asked for; null when there is none or it isn't sure. */
    suspend fun bio(page: ArtistPage, locale: Locale): ArtistBio? = null

    object None : ListeningData {
        override suspend fun plays(since: Long): List<Played> = emptyList()
        override suspend fun liked(): List<Song> = emptyList()
    }
}

/** [ListeningData] from the database, the phone's genre lookups ([meta]) and its bios ([bios]); either may be left out. */
class DatabaseListening(
    private val database: DesktopDatabase,
    private val meta: MetaRepository? = null,
    private val bios: ArtistBios? = null,
) : ListeningData {
    override suspend fun plays(since: Long): List<Played> = withContext(Dispatchers.IO) {
        database.read { db ->
            val events = db.plays().tasteEventsSince(since)
            val songs = events.map { it.songId }.distinct().chunked(500).flatMap { db.songs().getAll(it) }.associateBy { it.id }
            val made = HashMap<String, Song>()
            events.mapNotNull { e -> songs[e.songId]?.let { Played(made.getOrPut(it.id) { it.toSong() }, e.timestamp, e.playedMs) } }
        }
    }

    override suspend fun liked(): List<Song> = withContext(Dispatchers.IO) { database.read { db -> db.songs().liked().map { it.toSong() } } }

    override suspend fun likedSince(since: Long): List<Song> =
        withContext(Dispatchers.IO) { database.read { db -> db.songs().liked().filter { it.likedAt >= since }.map { it.toSong() } } }

    override suspend fun genres(songs: List<Song>, onBatch: (Map<String, String>) -> Unit) {
        val m = meta ?: return
        runCatching { m.resolveGenres(songs, onBatch = onBatch) }
    }

    override suspend fun bio(page: ArtistPage, locale: Locale): ArtistBio? {
        val b = bios ?: return null
        val lang = ArtistBioCheck.wikiLanguage(locale) ?: return null
        // YouTube's own description being Wikipedia's text, the page already has it: nothing is asked (as on the phone).
        if (ArtistBioCheck.youTubeQuotesIt(page.description)) return null
        return runCatching { b.bio(page.id, page.name, ArtistBioCheck.titlesOf(page), lang, mayAsk = true) }.getOrNull()
    }
}

/** The songs played, newest first, each once. */
fun recentSongs(plays: List<Played>, limit: Int = 50): List<Song> =
    plays.sortedByDescending { it.at }.map { it.song }.distinctBy { it.id }.take(limit)

/** "Albums & playlists" for Recently played: the albums the newest plays came from, newest first, each once. */
fun recentAlbums(plays: List<Played>, limit: Int = 20): List<AlbumItem> =
    recentSongs(plays, Int.MAX_VALUE).mapNotNull { s ->
        val album = s.album ?: return@mapNotNull null
        val id = album.id?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
        AlbumItem(id, album.title, s.primaryArtist, s.thumbnail)
    }.distinctBy { it.id }.take(limit)

/** Each song's plays, most first (ties: the one played last first). */
fun playCounts(plays: List<Played>): List<Pair<Song, Int>> {
    val last = HashMap<String, Long>()
    val counts = LinkedHashMap<String, Pair<Song, Int>>()
    plays.forEach { p ->
        counts[p.song.id] = p.song to ((counts[p.song.id]?.second ?: 0) + 1)
        if (p.at > (last[p.song.id] ?: 0L)) last[p.song.id] = p.at
    }
    return counts.values.sortedWith(compareByDescending<Pair<Song, Int>> { it.second }.thenByDescending { last[it.first.id] ?: 0L })
}

/** Whether [song] is by the artist with page [id] or, where a song names them without one, by [name] (whole names only). */
fun isByArtist(song: Song, id: String, name: String): Boolean {
    val want = SearchRank.norm(name)
    return song.artists.any { a -> (a.id != null && a.id == id) || (want.isNotEmpty() && SearchRank.norm(a.name) == want) }
}

/** "You and this artist" (the phone's ArtistYou): from this computer's plays of their songs. */
data class ArtistYou(val firstPlayedAt: Long, val plays: Int, val ms: Long, val topSong: Song, val topSongPlays: Int) {
    companion object {
        fun of(plays: List<Played>, id: String, name: String): ArtistYou? {
            val theirs = plays.filter { isByArtist(it.song, id, name) }
            if (theirs.isEmpty()) return null
            val (top, n) = playCounts(theirs).first()
            return ArtistYou(theirs.minOf { it.at }, theirs.size, theirs.sumOf { it.ms }, top, n)
        }
    }
}

/**
 * An artist's essentials for this listener (the phone's ArtistEssentials, as it is): YouTube's top songs in their
 * order, moved by how much the listener plays each, with the songs they play most that aren't among those. No plays,
 * or an order no different from YouTube's: none.
 */
object ArtistEssentials {
    private const val PLAYS_WEIGHT = 0.6
    private const val MIN_PLAYS = 3
    const val SHOWN = 8
    private val BRACKETS = Regex("\\s*[(\\[][^)\\]]*[)\\]]")
    private fun key(title: String) = SearchRank.norm(title.replace(BRACKETS, ""))

    fun pick(top: List<Song>, played: List<Pair<Song, Int>>, limit: Int = SHOWN): List<Song> {
        if (played.sumOf { it.second } < MIN_PLAYS) return emptyList()
        val plays = HashMap<String, Int>()
        played.forEach { (s, n) -> plays[key(s.title)] = (plays[key(s.title)] ?: 0) + n }
        val tops = top.filter { !it.isVideo }.distinctBy { key(it.title) }
        val known = tops.mapTo(HashSet()) { key(it.title) }
        val own = played.filter { (s, _) -> !s.isVideo && key(s.title) !in known }.sortedByDescending { it.second }.map { it.first }.distinctBy { key(it.title) }
        fun score(s: Song): Double {
            val rank = tops.indexOf(s)
            val popular = if (rank < 0) 0.0 else 1.0 - rank.toDouble() / tops.size
            return popular + PLAYS_WEIGHT * ln(1.0 + (plays[key(s.title)] ?: 0))
        }
        val picked = (tops + own).sortedByDescending(::score).take(limit)
        return picked.takeUnless { it == tops.take(picked.size) }.orEmpty()
    }

    /** From this computer's plays of the artist's songs. */
    fun of(top: List<Song>, plays: List<Played>, id: String, name: String): List<Song> =
        pick(top, playCounts(plays.filter { isByArtist(it.song, id, name) }))
}

/** "A song and its video as one" (merge_liked_videos): the phone's own rule ([LikedMerge]), off shows every like. */
fun mergeLikedVideos(liked: List<Song>, merge: Boolean): List<Song> = if (merge) com.prism.music.data.LikedMerge.merge(liked) else liked
