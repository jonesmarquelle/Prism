package desktop.offline

import android.content.SharedPreferences
import com.prism.music.data.model.Song
import com.prism.music.download.PlaylistDownloads
import kotlinx.coroutines.CancellationException

/**
 * Playlists kept downloaded (B23, the phone's KeptPlaylists, #298): new songs in a playlist downloaded with Download come
 * down by themselves, at most once an hour per playlist ([PlaylistDownloads.readDue]). Skipped and failed songs are left
 * alone; nothing is ever deleted here; and a download the listener deleted stays deleted (each kept list has a short
 * record of those, in the phone's "kept_playlists" prefs, under "deleted:<id>") until the song leaves the list, is
 * downloaded again, or the list stops being kept. The list of kept playlists is the phone's setting (`kept_playlists`).
 */
class KeptPlaylists(
    private val reads: SharedPreferences,
    private val kept: () -> Set<String>,
    private val setKept: (key: String, keep: Boolean) -> Unit,
    private val downloads: DesktopDownloads,
    /** A playlist's songs, and whether that is all of it; null when it can't be read. */
    private val readList: suspend (String) -> Pair<List<Song>, Boolean>?,
    private val mayFetch: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()

    init {
        downloads.onDeletedByListener = ::noteDeleted
        downloads.onAsked = ::forgive
    }

    /** Keeps [id] from now on (its songs come down with [sync]), or stops, leaving its downloads as they are. */
    fun set(id: String, keep: Boolean) {
        val key = PlaylistDownloads.keepKey(id)
        setKept(key, keep)
        // Asked to keep it: all of it, what was deleted before included.
        synchronized(lock) { reads.edit().remove(DELETED + key).remove(key).apply() }
    }

    fun isKept(id: String) = PlaylistDownloads.keepKey(id) in kept()

    /** The listener deleted these downloads: the lists kept now leave them out from here on. */
    fun noteDeleted(ids: Set<String>) {
        val lists = kept()
        if (lists.isEmpty() || ids.isEmpty()) return
        synchronized(lock) {
            val e = reads.edit()
            for (id in lists) e.putStringSet(DELETED + id, deleted(id) + ids)
            e.apply()
        }
    }

    /** Downloaded again: wanted after all, on every list. */
    fun forgive(ids: Set<String>) {
        if (kept().isEmpty()) return
        synchronized(lock) {
            val e = reads.edit()
            for (key in reads.all.keys) {
                if (!key.startsWith(DELETED)) continue
                val had = reads.getStringSet(key, null).orEmpty()
                if (had.any { it in ids }) e.putStringSet(key, had - ids)
            }
            e.apply()
        }
    }

    private fun deleted(id: String): Set<String> = reads.getStringSet(DELETED + id, null).orEmpty()

    /** Every kept playlist not read lately. */
    suspend fun syncAll() {
        if (!mayFetch()) return
        for (id in kept()) {
            try { sync(id) } catch (e: CancellationException) { throw e } catch (_: Exception) { /* Next time. */ }
        }
    }

    /** Reads [id] (when due, or [force]) and fetches what it has that isn't here yet. */
    suspend fun sync(id: String, force: Boolean = false) {
        if (!mayFetch()) return
        val time = now()
        if (!force && !PlaylistDownloads.readDue(reads.getLong(id, 0L), time)) return
        reads.edit().putLong(id, time).apply()
        val (songs, whole) = readList(id) ?: return
        if (whole && songs.isNotEmpty()) synchronized(lock) {
            val had = deleted(id)
            val left = PlaylistDownloads.stillDeleted(had, songs, emptyMap())
            if (left.size != had.size) reads.edit().putStringSet(DELETED + id, left).apply()
        }
        fetch(id, songs)
    }

    /** The songs an open page has loaded already: no read of the playlist, just what's on it. */
    fun fromPage(id: String, songs: List<Song>) {
        val key = PlaylistDownloads.keepKey(id)
        if (key !in kept() || !mayFetch()) return
        fetch(key, songs)
    }

    private fun fetch(id: String, songs: List<Song>) {
        val deleted = synchronized(lock) { deleted(id) }
        PlaylistDownloads.toFetch(songs, downloads.skips.value, emptyMap(), downloads.knownIds(), downloads.failedIds(), deleted)
            .forEach { downloads.download(it) }
    }

    companion object {
        const val PREFS = "kept_playlists"
        private const val DELETED = "deleted:"
    }
}
