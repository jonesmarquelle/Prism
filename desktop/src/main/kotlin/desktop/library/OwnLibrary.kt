package desktop.library

import com.prism.music.data.PrismLibrary
import com.prism.music.data.PrismList
import com.prism.music.data.SmartPlaylists
import com.prism.music.data.SmartResult
import com.prism.music.data.SmartRules
import com.prism.music.data.TagStore
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.SongEntity
import com.prism.music.data.db.SongTraitsEntity
import com.prism.music.data.db.TagSummary
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.data.LibraryData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Smart playlists and tags on the desktop (milestone 4, B11), the phone's own rules on this computer's database:
 *
 * - Smart playlists are Prism playlists with rules, kept in the phone's playlist file ([PrismLibrary], `library/prism.json`
 *   in the data folder); their songs are the phone's one SQL query ([SmartPlaylists]) over the songs this computer knows as
 *   the listener's (liked, played, tagged), their plays, tags and measurements. Downloads and the phone's own files aren't
 *   on the desktop yet, so rules on those find nothing; genres are the ones already saved (no network, as on the phone).
 * - Tempo, key, energy and loudness rules read the `song_traits` table: only songs measured somewhere (a phone's
 *   restored library) have values; the computer's own scan comes with milestone 5. [SmartResult.unmeasured] says how
 *   many of the listener's songs those rules can't see yet.
 * - Tags are the phone's [TagStore] on the `song_tags` table (the same rows backups restore).
 *
 * Every call reaches the current database ([DesktopDatabase.read] / [DesktopDatabase.write] / [DesktopDatabase.live]), so
 * a phone's library swapped in is followed at once. [database] null: nothing (no database this run).
 */
class OwnLibrary(
    dataDir: File,
    private val database: DesktopDatabase?,
    /** Songs' saved genres (the phone's MetaRepository.cachedGenres; asks nobody). */
    private val genres: suspend (List<Song>) -> Map<String, String> = { emptyMap() },
) {
    val playlists = PrismLibrary(File(dataDir, "library"))
    private val libraryDir = File(dataDir, "library")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** The runner for each database (it keeps a little of what it learned between runs). */
    @Volatile private var runner: Pair<PrismDatabase, SmartPlaylists>? = null

    private fun runnerFor(db: PrismDatabase): SmartPlaylists =
        runner?.takeIf { it.first === db }?.second
            ?: SmartPlaylists(db, { emptyList() }, { emptyList() }, genres).also { runner = db to it }

    /** Every Prism playlist, smart ones included, the newest change first. */
    val lists: StateFlow<List<PrismList>> get() = playlists.lists

    val smartLists: Flow<List<PrismList>> get() = playlists.lists.map { all -> all.filter { it.smart != null } }

    /**
     * What's Prism's own here, kept without an account: playlists made in Prism (here or on a paired phone), saved
     * playlists and albums, and, signed out, the songs liked here or on the phone ([liked]). Smart playlists have their
     * own row ([smartLists]).
     */
    fun kept(liked: Boolean): Flow<LibraryData> = combine(
        playlists.lists, playlists.playlists, playlists.albums,
        // The playlists don't wait for the likes to be read (nor while another library is put in place).
        (if (liked) database?.live { it.songs().likedFlow() }?.onStart { emit(emptyList()) } else null) ?: flowOf(emptyList()),
    ) { lists, saved, albums, likes ->
        LibraryData(
            playlists = lists.filter { it.smart == null }.map { it.item() } + saved.map { it.item() },
            albums = albums.map { it.item() },
            likedSongs = likes.map(SongEntity::toSong),
        )
    }

    /** The songs of [id], one of Prism's own playlists (a smart one's worked out now), or null when it isn't here. */
    suspend fun songsOf(id: String): List<Song>? = open(id)?.songs

    /** What [rules] find now; an empty result with no database. */
    suspend fun run(rules: SmartRules, now: Long = System.currentTimeMillis()): SmartResult = withContext(Dispatchers.IO) {
        val d = database ?: return@withContext SmartResult(emptyList(), 0)
        d.read { db -> runnerFor(db).run(rules, now) }
    }

    /** Smart playlist [id]'s songs worked out again (kept in the file for what plays it unopened); null when it's gone. */
    suspend fun open(id: String, now: Long = System.currentTimeMillis()): SmartResult? {
        val list = playlists.list(id) ?: return null
        val rules = list.smart ?: return SmartResult(list.songs, 0)
        val result = run(rules, now)
        withContext(Dispatchers.IO) { playlists.keepFound(id, result.songs) }
        return result
    }

    fun createSmart(title: String, rules: SmartRules): String = playlists.createSmart(title, rules)
    fun setSmart(id: String, title: String, rules: SmartRules) = playlists.setSmart(id, title, rules)
    fun delete(id: String) = playlists.delete(id)

    /** The measurements of [songId] (tempo, key, energy), for "Goes with what's playing"; null when it has none. */
    suspend fun traits(songId: String): SongTraitsEntity? = withContext(Dispatchers.IO) {
        database?.read { it.traits().get(songId) }
    }

    // ---------------------------------------------------------------- Tags

    /** Every tag, the one added to last first. */
    val tags: Flow<List<TagSummary>> get() = database?.live { it.tags().summariesFlow() } ?: flowOf(emptyList())

    fun tagsOf(songId: String): Flow<List<String>> = database?.live { it.tags().tagsOfFlow(songId) } ?: flowOf(emptyList())

    /** A tag's songs, the newest tagged first. */
    fun tagSongs(tag: String): Flow<List<Song>> = database?.live { it.tags().songsFlow(tag) }?.map { rows -> rows.map(SongEntity::toSong) } ?: emptyFlow()

    private fun <T> withTags(block: suspend (TagStore) -> T): T? = database?.write { db -> block(TagStore(db, scope, libraryDir)) }

    /** How many of [ids] each tag has. */
    suspend fun holds(ids: List<String>): Map<String, Int> = withContext(Dispatchers.IO) { database?.read { db -> TagStore(db, scope, libraryDir).holds(ids) } ?: emptyMap() }

    /** Tags [songs] with [tag]; how many were new to it. */
    suspend fun tag(tag: String, songs: List<Song>): Int = withContext(Dispatchers.IO) { withTags { it.add(tag, songs) } ?: 0 }

    suspend fun untag(tag: String, ids: List<String>): Int = withContext(Dispatchers.IO) { withTags { it.remove(tag, ids) } ?: 0 }

    /** [from] renamed to [to] (joining that tag if there is one); the name it went under, or null for an empty name. */
    suspend fun renameTag(from: String, to: String): String? = withContext(Dispatchers.IO) { withTags { it.rename(from, to) } }

    suspend fun deleteTag(tag: String) { withContext(Dispatchers.IO) { withTags { it.delete(tag) } } }

    companion object {
        /** No database and no file: nothing kept (tests that don't need it). */
        fun none(dir: File): OwnLibrary = OwnLibrary(dir, null)
    }
}
