package desktop.data.imports

import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.LibraryAlbum
import com.prism.music.data.imports.LibraryJob
import com.prism.music.data.imports.LibraryNews
import com.prism.music.data.imports.MatchStatus
import com.prism.music.data.imports.ParsedLibrary
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.spotify.SpotifyShelf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * A Spotify data download's Liked Songs and playlists on the desktop (desktop/spotify-web): the phone's [LibraryJob]
 * (what's lined up, what's done, a newer download topping up the same lists) on this computer's database, its songs
 * matched by Bring your history's own matcher with every other import's ([HistoryImporter.addLibrarySongs]).
 *
 * Where they land differs from the phone: there Liked Songs become Prism likes and playlists Prism playlists. Here likes
 * follow the YouTube Music account (a sync takes away likes the account doesn't have) and Library lists no plain Prism
 * playlists yet, so both go on a shelf of their own ([shelf], listed in Library beside the Spotify playlists): one
 * "Liked Songs" list ([LIKED_ID]) and one list per playlist, each filled as its songs are matched. Nothing is written
 * to either account. Saved albums and followed artists stay out (the desktop keeps neither yet).
 */
class DownloadLibrary(
    private val db: DesktopDatabase,
    /** The job (`imports\library.json`, the phone's name). */
    private val jobFile: File,
    val shelf: SpotifyShelf,
    /** The Liked Songs list's name. */
    private val likedTitle: () -> String,
) {
    private val lock = Mutex()

    private fun only(lib: ParsedLibrary) = ParsedLibrary(liked = lib.liked, playlists = lib.playlists)

    /** What [lib] would add to what earlier downloads brought (the preview says it). */
    fun news(lib: ParsedLibrary): LibraryNews = LibraryJob.load(jobFile).news(only(lib))

    /** Lines [lib]'s Liked Songs and playlists up: their songs wait for matching with the history's. */
    suspend fun add(lib: ParsedLibrary, importer: HistoryImporter) = lock.withLock {
        withContext(Dispatchers.IO) {
            val l = only(lib)
            if (l.isEmpty) return@withContext
            LibraryJob.save(jobFile, LibraryJob.load(jobFile).plus(l, CHOICE))
            importer.addLibrarySongs(l.liked + l.playlists.flatMap { it.tracks })
        }
    }

    /** Puts in their lists the songs matched so far; makes a playlist's list once all its songs were looked up. */
    suspend fun apply() = lock.withLock {
        withContext(Dispatchers.IO) {
            val job = LibraryJob.load(jobFile)
            if (job == LibraryJob()) return@withContext
            val next = job.apply(hands)
            if (next != job) LibraryJob.save(jobFile, next)
        }
    }

    /** The download's history was removed: what was done is remembered (a newer download tops it up), nothing waits. */
    suspend fun forgetWaiting() = lock.withLock {
        withContext(Dispatchers.IO) {
            val job = LibraryJob.load(jobFile).remembered()
            if (job == LibraryJob()) jobFile.delete() else LibraryJob.save(jobFile, job)
        }
    }

    private val hands = object : LibraryJob.Hands {
        override suspend fun matched(keys: Collection<String>): Map<String, Song> = db.read { d ->
            val ids = keys.toList().chunked(500).flatMap { d.imports().statesOf(it) }
                .filter { MatchStatus.of(it.status).matched && it.matchedId != null }.associate { it.songKey to it.matchedId!! }
            val songs = ids.values.distinct().chunked(500).flatMap { d.songs().getAll(it) }.associateBy { it.id }
            ids.mapNotNull { (k, id) -> songs[id]?.let { k to it.toSong() } }.toMap()
        }

        override suspend fun pending(keys: Collection<String>): Set<String> = db.read { d ->
            keys.toList().chunked(500).flatMap { d.imports().statesOf(it) }.filter { MatchStatus.of(it.status) == MatchStatus.PENDING }.map { it.songKey }.toSet()
        }

        override suspend fun like(songs: List<Song>) { shelf.append(LIKED_ID, likedTitle(), songs) }
        override fun createPlaylist(name: String, songs: List<Song>): String = shelf.create(name, songs, "")
        override fun addToPlaylist(id: String, songs: List<Song>) { shelf.get(id)?.let { shelf.append(id, it.title, songs) } }
        override fun playlistExists(id: String): Boolean = shelf.exists(id)
        // Never asked: albums and artists aren't lined up ([CHOICE]).
        override suspend fun saveAlbum(album: LibraryAlbum): Boolean = false
        override suspend fun starArtist(name: String): Boolean = false
    }

    companion object {
        /** The download's Liked Songs list on [shelf]. */
        const val LIKED_ID = SpotifyShelf.PREFIX + "download-liked"
        val CHOICE = LibraryJob.LibraryChoice(liked = true, playlists = true, albums = false, artists = false)
    }
}
