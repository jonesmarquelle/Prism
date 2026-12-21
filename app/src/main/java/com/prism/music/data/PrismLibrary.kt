package com.prism.music.data

import com.prism.music.R
import com.prism.music.tr
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.model.songCount
import com.prism.music.playback.together.fromPeer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/** A playlist kept on the phone, made in Prism without a YouTube Music account. */
@Serializable
data class PrismList(
    val id: String,
    val title: String,
    val description: String = "",
    val songs: List<Song> = emptyList(),
    val createdAt: Long,
    val updatedAt: Long,
    /**
     * A smart playlist's rules (1.8.3): its songs are what they find, worked out again as it opens; [songs] keeps the
     * last of them for what plays it without opening it (Home, Android Auto, a tile's menu).
     */
    val smart: SmartRules? = null,
) {
    fun item() = PlaylistItem(
        id, title,
        if (smart != null) tr(R.string.smart_playlist_n, songCount(songs.size)) else tr(R.string.prism_playlist, songCount(songs.size)),
        songs.firstOrNull()?.thumbnail,
        owned = true,
    )
}

/** An album saved to the library on the phone (the bookmark on an album page, without an account). */
@Serializable
data class SavedAlbum(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnail: String? = null,
    val playlistId: String? = null,
    val savedAt: Long,
) {
    fun item() = AlbumItem(id, title, subtitle, thumbnail, playlistId)
}

/**
 * A YouTube playlist saved to the library on the phone, without an account (H7): a bookmark, opened live from YouTube
 * each time, so it follows the playlist's own changes. [id] is the playlist's browse id or plain id, as it was opened.
 */
@Serializable
data class SavedPlaylist(
    val id: String,
    val title: String,
    val subtitle: String,
    val thumbnail: String? = null,
    val savedAt: Long,
) {
    fun item() = PlaylistItem(id, title, subtitle, thumbnail)
}

/** A folder of playlists in Library (1.7.6): Prism's own, YouTube's and saved ones alike, by id. */
@Serializable
data class PlaylistFolder(val id: String, val name: String, val playlists: List<String> = emptyList(), val createdAt: Long)

@Serializable
private data class PrismLibraryFile(
    val lists: List<PrismList> = emptyList(),
    val albums: List<SavedAlbum> = emptyList(),
    val playlists: List<SavedPlaylist> = emptyList(),
    val folders: List<PlaylistFolder> = emptyList(),
)

/**
 * Playlists and saved albums kept on the phone, for listeners who don't sign in (and anyone who wants a list that's only
 * Prism's). One JSON file in `files/library/` (so it's in backups), written whole on every change, through a temporary file.
 * Playlists' ids start with [PREFIX], which is how the playlist page knows one.
 */
class PrismLibrary(private val dir: File) {
    /**
     * Whether the file could be read (or there was none yet). False: sync leaves the library alone this run, so a file
     * that didn't read never deletes the other devices' playlists. Declared before [data], which reads the file.
     */
    @Volatile var readable: Boolean = true
        private set
    private val file = File(dir, "prism.json")
    /**
     * Every change is read, applied once and written under this lock (review B1, 1.9.0): home sync and the YouTube
     * mirror write from background threads while the UI writes too. Without it a change could be applied twice (a
     * retry of the update), a check say it wrote when it didn't, a stale copy be written over a newer one, or two
     * writers' temporary files meet and take prism.json away.
     */
    private val lock = Any()
    private val data = MutableStateFlow(read())
    private val _lists = MutableStateFlow(data.value.lists)
    private val _albums = MutableStateFlow(data.value.albums)
    private val _playlists = MutableStateFlow(data.value.playlists)
    private val _folders = MutableStateFlow(data.value.folders)

    /** Library's playlist folders, in the order they were made. */
    val folders: StateFlow<List<PlaylistFolder>> = _folders

    fun folderOf(playlistId: String): PlaylistFolder? = _folders.value.firstOrNull { f -> f.playlists.any { samePlaylist(it, playlistId) } }

    /** A new folder named [name], with [playlistId] in it if given; its id. */
    fun createFolder(name: String, playlistId: String? = null): String {
        val id = "folder:" + UUID.randomUUID().toString().replace("-", "").take(10)
        change { lib ->
            val out = lib.folders.map { f -> f.copy(playlists = f.playlists.filterNot { p -> playlistId != null && samePlaylist(p, playlistId) }) }
            lib.copy(folders = out + PlaylistFolder(id, name.trim().ifBlank { tr(R.string.folder) }, listOfNotNull(playlistId), System.currentTimeMillis()))
        }
        return id
    }

    fun renameFolder(id: String, name: String) = change { lib ->
        lib.copy(folders = lib.folders.map { if (it.id == id) it.copy(name = name.trim().ifBlank { it.name }) else it })
    }

    /** The folder goes; its playlists go back to Library's list. */
    fun deleteFolder(id: String) = change { lib -> lib.copy(folders = lib.folders.filterNot { it.id == id }) }

    /** Puts the playlist in [folderId] (out of any other), or out of every folder when it's null. */
    fun moveToFolder(playlistId: String, folderId: String?) = change { lib ->
        lib.copy(folders = lib.folders.map { f ->
            val without = f.playlists.filterNot { samePlaylist(it, playlistId) }
            if (f.id == folderId) f.copy(playlists = without + playlistId) else f.copy(playlists = without)
        })
    }

    /** Newest change first. */
    val lists: StateFlow<List<PrismList>> = _lists
    /** Newest saved first. */
    val albums: StateFlow<List<SavedAlbum>> = _albums
    /** YouTube playlists saved on the phone, newest saved first. */
    val playlists: StateFlow<List<SavedPlaylist>> = _playlists

    fun list(id: String): PrismList? = _lists.value.firstOrNull { it.id == id }
    fun isSaved(albumId: String) = _albums.value.any { it.id == albumId }
    fun isPlaylistSaved(id: String) = _playlists.value.any { samePlaylist(it.id, id) }

    /** A new playlist named [title] (with [songs] in it); its id. */
    fun create(title: String, songs: List<Song> = emptyList(), description: String = ""): String {
        val now = System.currentTimeMillis()
        val id = PREFIX + UUID.randomUUID().toString().replace("-", "").take(12)
        change { it.copy(lists = listOf(PrismList(id, title.trim().ifBlank { tr(R.string.my_playlist) }, description, songs.distinctBy { s -> s.id }, now, now)) + it.lists) }
        return id
    }

    /** A new smart playlist (1.8.3); its id. Its songs come when it's first worked out. */
    fun createSmart(title: String, rules: SmartRules): String {
        val now = System.currentTimeMillis()
        val id = PREFIX + UUID.randomUUID().toString().replace("-", "").take(12)
        change { it.copy(lists = listOf(PrismList(id, title.trim().ifBlank { tr(R.string.smart_playlist) }, "", emptyList(), now, now, smart = rules)) + it.lists) }
        return id
    }

    /** A smart playlist's new name and rules. */
    fun setSmart(id: String, title: String, rules: SmartRules) = edit(id) { it.copy(title = title.trim().ifBlank { it.title }, smart = rules) }

    /**
     * What a smart playlist found, kept for what plays it unopened: neither its place among the playlists nor its
     * "changed" time moves (it's the same playlist), and nothing is written when it found the same.
     */
    fun keepFound(id: String, songs: List<Song>) {
        val l = _lists.value.firstOrNull { it.id == id } ?: return
        if (l.smart == null || l.songs.map { it.id } == songs.map { it.id }) return
        change { lib -> lib.copy(lists = lib.lists.map { if (it.id == id) it.copy(songs = songs) else it }) }
    }

    fun rename(id: String, title: String, description: String) = edit(id) { it.copy(title = title.trim().ifBlank { it.title }, description = description.trim()) }

    fun delete(id: String) {
        change { it.copy(lists = it.lists.filterNot { l -> l.id == id }) }
        onDeleted(id)
        deleteListeners.forEach { runCatching { it(id) } }
    }

    /** A playlist of Prism's own was deleted (1.8.8: its saved transitions go with it, [TransitionStore.forgetPlaylist]). */
    @Volatile var onDeleted: (String) -> Unit = {}

    /** More to tell when a playlist is deleted (sync 1b: its YouTube mirror goes too, [PrismPlaylistMirror]). */
    private val deleteListeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

    fun addDeleteListener(f: (String) -> Unit) { deleteListeners += f }

    /**
     * Sync 1b: the playlist as its YouTube mirror has it, changed elsewhere (title, description and songs in one change).
     * A smart playlist's songs are its rules', so it's never taken from a mirror.
     */
    fun fromMirror(id: String, title: String, description: String, songs: List<Song>) {
        fromMirrorIf(id, { true }, title, description, songs)
    }

    /**
     * [fromMirror], only if the playlist still passes [still] at the moment it's written (checked and written under the
     * file's own lock): an edit made while a sync ran is never written over. Whether it was written.
     */
    fun fromMirrorIf(id: String, still: (PrismList) -> Boolean, title: String, description: String, songs: List<Song>): Boolean {
        var wrote = false
        change { lib ->
            val l = lib.lists.firstOrNull { it.id == id } ?: return@change lib
            if (l.smart != null || !still(l)) return@change lib
            // [change] runs this once, under the lock, and writes what it returns: true means it was written.
            wrote = true
            val changed = l.copy(
                title = title.trim().ifBlank { l.title }.take(200), description = description.trim().take(2_000),
                songs = songs.distinctBy { s -> s.id }, updatedAt = System.currentTimeMillis(),
            )
            lib.copy(lists = listOf(changed) + lib.lists.filterNot { it.id == id })
        }
        return wrote
    }

    /** Adds the songs not in it yet, at the end; how many were added. */
    fun add(id: String, songs: List<Song>): Int {
        // A smart playlist's songs are what its rules find.
        if (list(id)?.smart != null) return 0
        var added = 0
        edit(id) { l ->
            val have = l.songs.map { it.id }.toHashSet()
            val fresh = songs.filter { have.add(it.id) }
            added = fresh.size
            l.copy(songs = l.songs + fresh)
        }
        return added
    }

    fun remove(id: String, songId: String) = edit(id) { l -> l.copy(songs = l.songs.filterNot { it.id == songId }) }

    /** Takes these songs out in one change (L5: Undo after adding to several playlists). */
    fun removeAll(id: String, songIds: Set<String>) { if (songIds.isNotEmpty()) edit(id) { l -> l.copy(songs = l.songs.filterNot { it.id in songIds }) } }

    /** Puts the songs in this order (a reordered copy of the playlist's own songs). */
    fun reorder(id: String, songs: List<Song>) = edit(id) { l ->
        val ids = l.songs.map { it.id }.toSet()
        l.copy(songs = songs.filter { it.id in ids }.distinctBy { it.id })
    }

    /** Makes the playlist exactly [songs] (a copy brought up to date). */
    fun replace(id: String, songs: List<Song>) = edit(id) { l -> l.copy(songs = songs.distinctBy { it.id }) }

    fun saveAlbum(album: SavedAlbum) = change { it.copy(albums = listOf(album) + it.albums.filterNot { a -> a.id == album.id }) }
    fun unsaveAlbum(id: String) = change { it.copy(albums = it.albums.filterNot { a -> a.id == id }) }

    fun savePlaylist(p: SavedPlaylist) = change { it.copy(playlists = listOf(p) + it.playlists.filterNot { s -> samePlaylist(s.id, p.id) }) }
    fun unsavePlaylist(id: String) = change { it.copy(playlists = it.playlists.filterNot { s -> samePlaylist(s.id, id) }) }

    /**
     * The library for another of the listener's devices ("Bring your Prism", 1.8.0), in this file's own format: the
     * phone's files leave their playlists (their names never go).
     */
    fun forBringing(): String {
        val lib = data.value
        val out = lib.copy(lists = lib.lists.map { l -> l.copy(songs = l.songs.filterNot { it.isLocal }) })
        return InnerTube.json.encodeToString(PrismLibraryFile.serializer(), out)
    }

    /**
     * Another device's library ([forBringing]) merged into this one: playlists by id (one on both keeps the copy changed
     * last), saved albums and playlists added if missing, folders by id (their playlists joined). Nothing here goes.
     * Songs only from YouTube ([com.prism.music.playback.together.fromPeer]). How many playlists and albums came.
     */
    fun mergeFrom(text: String): Pair<Int, Int> {
        val theirs = runCatching { InnerTube.json.decodeFromString(PrismLibraryFile.serializer(), text) }.getOrNull() ?: return 0 to 0
        var lists = 0
        var albums = 0
        change { mine ->
            val byId = mine.lists.associateBy { it.id }.toMutableMap()
            for (l in theirs.lists.take(MAX_BROUGHT)) {
                if (!isPrismList(l.id) || l.id.length > 80) continue
                val have = byId[l.id]
                if (have != null && have.updatedAt >= l.updatedAt) continue
                val songs = l.songs.filterNot { it.isLocal }.mapNotNull { it.fromPeer() }.distinctBy { it.id }.take(MAX_SONGS)
                byId[l.id] = l.copy(title = l.title.take(200), description = l.description.take(2_000), songs = songs)
                if (have == null) lists++
            }
            val outAlbums = mine.albums.toMutableList()
            for (a in theirs.albums.take(MAX_BROUGHT)) if (a.id.length <= 80 && outAlbums.none { it.id == a.id }) {
                outAlbums += a.copy(title = a.title.take(300), subtitle = a.subtitle.take(300), thumbnail = a.thumbnail?.takeIf { it.startsWith("https://") })
                albums++
            }
            val outPlaylists = mine.playlists.toMutableList()
            for (p in theirs.playlists.take(MAX_BROUGHT)) if (p.id.length <= 120 && outPlaylists.none { samePlaylist(it.id, p.id) }) {
                outPlaylists += p.copy(title = p.title.take(300), subtitle = p.subtitle.take(300), thumbnail = p.thumbnail?.takeIf { it.startsWith("https://") })
            }
            // A playlist sits in one folder at most: one already in a folder here stays where it is.
            val placed = mine.folders.flatMapTo(HashSet()) { it.playlists }
            val outFolders = mine.folders.toMutableList()
            for (f in theirs.folders.take(MAX_BROUGHT)) {
                if (f.id.length > 80) continue
                val i = outFolders.indexOfFirst { it.id == f.id }
                val fresh = f.playlists.filter { p -> p.length <= 120 && placed.none { samePlaylist(it, p) } }
                placed += fresh
                if (i >= 0) outFolders[i] = outFolders[i].copy(playlists = outFolders[i].playlists + fresh)
                else outFolders += f.copy(name = f.name.take(100), playlists = fresh)
            }
            mine.copy(
                lists = byId.values.sortedByDescending { it.updatedAt },
                albums = outAlbums.sortedByDescending { it.savedAt },
                playlists = outPlaylists.sortedByDescending { it.savedAt },
                folders = outFolders,
            )
        }
        return lists to albums
    }

    // ------------------------------------------------------------ Sync (plan-sync.md, Part 2: com.prism.music.sync.LibraryKinds)

    /**
     * Other devices' playlist changes, in one write: id → its new title, description, created time and smart rules (its
     * songs stay as they are; a new one starts empty, its songs come with [syncSongs]), or null: it was deleted.
     */
    fun syncLists(changed: Map<String, PrismList?>) {
        if (changed.isEmpty()) return
        checkReadable()
        val gone = ArrayList<String>()
        change { lib ->
            val now = System.currentTimeMillis()
            val byId = LinkedHashMap<String, PrismList>()
            lib.lists.forEach { byId[it.id] = it }
            val front = ArrayList<PrismList>()
            for ((id, l) in changed) {
                if (!isPrismList(id)) continue
                if (l == null) { if (byId.remove(id) != null) gone += id; continue }
                val title = l.title.take(200)
                val description = l.description.take(2_000)
                val have = byId[id]
                // The same details again (a retry, an echo): the list stays as it is, where it is.
                if (have != null && have.title == title && have.description == description && have.createdAt == l.createdAt && have.smart == l.smart) continue
                byId.remove(id)
                // When the details last changed, as the other device says (now, if it doesn't).
                val at = l.updatedAt.takeIf { it > 0 } ?: now
                front += (have ?: PrismList(id, title, createdAt = l.createdAt, updatedAt = at)).copy(
                    title = title, description = description, createdAt = l.createdAt, smart = l.smart, updatedAt = at,
                )
            }
            lib.copy(lists = front + byId.values)
        }
        gone.forEach { onDeleted(it) }
    }

    /** Other devices' changes to playlists' songs: each list made exactly these songs (smart ones and unknown ids left alone). */
    fun syncSongs(changed: Map<String, List<Song>>) {
        if (changed.isEmpty()) return
        checkReadable()
        change { lib ->
            val now = System.currentTimeMillis()
            var moved = false
            val out = lib.lists.map { l ->
                val songs = changed[l.id]
                val next = songs?.distinctBy { it.id }?.take(MAX_SONGS)
                // The same songs again (a retry, an echo): the list stays as it is.
                if (next == null || l.smart != null || next == l.songs) l
                else { moved = true; l.copy(songs = next, updatedAt = now) }
            }
            if (!moved) lib else lib.copy(lists = out.sortedByDescending { it.updatedAt })
        }
    }

    /** Other devices' saved albums: id → the album, or null: unsaved. */
    fun syncAlbums(changed: Map<String, SavedAlbum?>) {
        if (changed.isEmpty()) return
        checkReadable()
        change { lib ->
            val out = lib.albums.filterNot { it.id in changed }.toMutableList()
            changed.values.filterNotNull().forEach { out += it }
            lib.copy(albums = out.sortedByDescending { it.savedAt })
        }
    }

    /** Other devices' saved YouTube playlists: id (either form, [samePlaylist]) → the bookmark, or null: unsaved. */
    fun syncSavedPlaylists(changed: Map<String, SavedPlaylist?>) {
        if (changed.isEmpty()) return
        checkReadable()
        change { lib ->
            val out = lib.playlists.filterNot { p -> changed.keys.any { samePlaylist(it, p.id) } }.toMutableList()
            changed.values.filterNotNull().forEach { out += it }
            lib.copy(playlists = out.sortedByDescending { it.savedAt })
        }
    }

    /** Other devices' folders: id → its name and created time (the playlists in it stay as they are), or null: deleted. */
    fun syncFolders(changed: Map<String, PlaylistFolder?>) {
        if (changed.isEmpty()) return
        checkReadable()
        change { lib ->
            val out = lib.folders.filter { f -> f.id !in changed || changed[f.id] != null }
                .map { f -> changed[f.id]?.let { c -> f.copy(name = c.name.take(100), createdAt = c.createdAt) } ?: f }
                .toMutableList()
            for ((id, f) in changed) if (f != null && out.none { it.id == id }) out += f.copy(name = f.name.take(100), playlists = emptyList())
            lib.copy(folders = out.sortedBy { it.createdAt })
        }
    }

    /**
     * Other devices' placings: playlist id → the folder it is in, or null: in none. A folder this library doesn't have is
     * left alone (it was deleted here; the placing goes with it).
     */
    fun syncFolderOf(changed: Map<String, String?>, comesLater: (String) -> Boolean = { false }) {
        if (changed.isEmpty()) return
        checkReadable()
        // A folder that's on its way (sync has it, the library not yet): the placing waits for it rather than being lost.
        changed.values.filterNotNull().firstOrNull { f -> _folders.value.none { it.id == f } && comesLater(f) }
            ?.let { throw IllegalStateException("the folder $it isn't here yet") }
        change { lib ->
            var folders = lib.folders
            for ((playlist, folder) in changed) {
                if (folder != null && folders.none { it.id == folder }) continue
                folders = folders.map { f ->
                    val without = f.playlists.filterNot { samePlaylist(it, playlist) }
                    if (f.id == folder) f.copy(playlists = without + (f.playlists.firstOrNull { samePlaylist(it, playlist) } ?: playlist)) else f.copy(playlists = without)
                }
            }
            lib.copy(folders = folders)
        }
    }

    /** The saved albums, YouTube playlists and folders as they are now (sync reads them with the playlists). */
    fun savedPlaylists(): List<SavedPlaylist> = _playlists.value

    private fun edit(id: String, f: (PrismList) -> PrismList) = change { lib ->
        val l = lib.lists.firstOrNull { it.id == id } ?: return@change lib
        val changed = f(l).copy(updatedAt = System.currentTimeMillis())
        lib.copy(lists = listOf(changed) + lib.lists.filterNot { it.id == id })
    }

    @Synchronized
    /** Sync never writes a library file that didn't read (it would replace the listener's playlists with nothing). */
    private fun checkReadable() = check(readable) { "the library file couldn't be read" }

    /**
     * One change: read, [f] applied once, the new library set and written, all under [lock] (so [f] may count or note
     * what it did; it runs exactly once). [f] must be quick and must not call back into this library.
     */
    private fun change(f: (PrismLibraryFile) -> PrismLibraryFile) {
        synchronized(lock) {
            val next = f(data.value)
            data.value = next
            _lists.value = next.lists
            _albums.value = next.albums
            _playlists.value = next.playlists
            _folders.value = next.folders
            write(next)
        }
        com.prism.music.sync.SyncSignal.changed()
    }

    private fun read(): PrismLibraryFile = runCatching {
        if (!file.isFile) PrismLibraryFile()
        else InnerTube.json.decodeFromString(PrismLibraryFile.serializer(), file.readText())
    }.getOrElse { readable = false; PrismLibraryFile() }

    /**
     * The whole library to prism.json, through a temporary file beside it moved over it in one step (called under
     * [lock]). Only the atomic move: a plain one may delete the old file first. If it fails, prism.json stays as it was
     * and the next change writes it again.
     */
    private fun write(lib: PrismLibraryFile) {
        runCatching {
            dir.mkdirs()
            val tmp = File(dir, "prism.json.tmp")
            tmp.writeText(InnerTube.json.encodeToString(PrismLibraryFile.serializer(), lib))
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    companion object {
        /** Prism playlists' ids start with this. */
        const val PREFIX = "prism:"
        /** The most playlists, albums or folders, and songs in one playlist, another device's library brings. */
        private const val MAX_BROUGHT = 5_000
        private const val MAX_SONGS = 20_000
        fun isPrismList(id: String) = id.startsWith(PREFIX)

        /** A playlist's browse id ("VLPL…") and its plain id ("PL…") are the same playlist. */
        fun samePlaylist(a: String, b: String) = a.removePrefix("VL") == b.removePrefix("VL")

        /**
         * A YouTube Music mix (made for you, different each time): not something to keep (H7). YouTube Music's own
         * featured playlists ("RDCLAK5uy_…") start the same way but stay as they are, so they can be kept.
         */
        fun isMix(id: String) = id.removePrefix("VL").let { it.startsWith("RD") && !it.startsWith("RDCLAK") }
    }
}
