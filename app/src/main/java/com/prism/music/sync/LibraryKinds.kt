package com.prism.music.sync

import com.prism.music.data.PlaylistFolder
import com.prism.music.data.PrismLibrary
import com.prism.music.data.PrismList
import com.prism.music.data.SavedAlbum
import com.prism.music.data.SavedPlaylist
import com.prism.music.data.SmartRules
import com.prism.music.data.model.Song
import com.prism.music.playback.together.fromPeer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The sync kinds of Prism's own library file ([PrismLibrary], `library/prism.json`): the same file and code on the phone
 * and the desktop, so these adapters are shared as they are (the desktop compiles this file).
 *
 * - [SyncKinds.PLAYLIST]: a Prism playlist's details (title, description, created time, smart rules), not its songs.
 * - [SyncKinds.PLAYLIST_SONG]: its songs, an ordered list (smart playlists' songs are worked out on each device, so not sent).
 * - [SyncKinds.FOLDER] and [SyncKinds.FOLDER_OF]: folders, and which folder each playlist sits in.
 * - [SyncKinds.ALBUM], [SyncKinds.SAVED_PLAYLIST]: saved albums and bookmarked YouTube playlists.
 *
 * A file that couldn't be read ([PrismLibrary.readable] false) is never scanned, so it can't delete anything elsewhere.
 * Songs that never leave a device (its own files, anything not a YouTube song) stay where they are in its playlists
 * when another device's version of the list comes in.
 */
object LibraryKinds {
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    /**
     * The details of a Prism playlist that sync carries (its songs go as [SyncKinds.PLAYLIST_SONG]). [updatedAt] is when
     * the playlist was last changed as these details were taken: only a first exchange reads it (the copy changed last
     * wins, as in Bring); a song added later doesn't make the details a new change.
     */
    @Serializable
    data class ListDetails(val title: String, val description: String = "", val createdAt: Long = 0, val smart: SmartRules? = null, val updatedAt: Long = 0) {
        fun same(o: ListDetails) = title == o.title && description == o.description && createdAt == o.createdAt && smart == o.smart
    }

    @Serializable
    data class FolderDetails(val name: String, val createdAt: Long = 0)

    /** Every kind of the library file, owners before their lists. [store]: the sync store (the playlists' details compare with it). */
    fun all(library: PrismLibrary, store: () -> SyncStore? = { null }): List<DataKind> = listOf(
        Playlists(library, store), Folders(library), FolderOf(library, store), Albums(library), SavedPlaylists(library), PlaylistSongs(library),
    )

    /**
     * A song as a playlist member carries it: only a YouTube song, cleaned as one from another device ([fromPeer]). Its
     * value is canonical: the shared Song class's JSON (fixed field order, the same on the phone and the desktop), with
     * nothing that differs by device ("unavailable" here is about this device's region and connection).
     */
    fun memberOf(song: Song): Member? {
        if (!SyncKinds.syncable(song.id)) return null
        val clean = song.fromPeer()?.copy(unavailable = false) ?: return null
        return Member(clean.id, json.encodeToString(Song.serializer(), clean))
    }

    fun songOf(m: Member): Song? = runCatching { json.decodeFromString(Song.serializer(), m.value) }.getOrNull()
        ?.takeIf { it.id == m.id }?.fromPeer()

    /**
     * What the sync store holds for a kind's items as the app last had them: each item's value, or, for one still
     * waiting to reach the app ([SyncStore.pending]), its value before the change that waits. A kind that sends that
     * held value again when the app's copy means the same ("the same details as sent before") then reports the app's
     * own state even while a change waits, as the engine needs to tell a local edit from no edit.
     */
    class Held(private val store: SyncStore?, private val kind: String) {
        private val waiting: Set<String> = store?.pending()?.filter { it.kind == kind }?.mapTo(HashSet()) { it.id }.orEmpty()

        fun value(id: String): String? = store?.let { s -> if (id in waiting) s.pendingBase(ItemKey(kind, id))?.value else s.value(kind, id) }
    }

    /** A YouTube playlist's id as sync names it: without "VL", so both forms are one item. */
    fun playlistKey(id: String): String = id.removePrefix("VL")

    /**
     * Review S-1: a value another device sent that this build can't read is refused (thrown), never skipped. The engine
     * then keeps it waiting, held as the app's refusal and tried again later, where a skip would count it delivered and
     * the next scan would read it as deleted here and delete it on every device. Thrown before anything is written.
     */
    fun unreadable(kind: String, id: String): Nothing = throw IllegalArgumentException("this build can't read the $kind $id")

    class Playlists(private val library: PrismLibrary, private val store: () -> SyncStore? = { null }) : RegisterKind, SeedRule {
        override val name = SyncKinds.PLAYLIST
        override fun rows(): Map<String, String>? {
            if (!library.readable) return null
            val held = Held(store(), name)
            return library.lists.value.filter { PrismLibrary.isPrismList(it.id) && '/' !in it.id }.associate { l ->
                val now = ListDetails(l.title, l.description, l.createdAt, l.smart, l.updatedAt)
                val kept = held.value(l.id)
                // The same details as sent before: that value again (its updatedAt is then of the details' last change).
                l.id to (kept?.takeIf { k -> details(k)?.same(now) == true } ?: json.encodeToString(ListDetails.serializer(), now))
            }
        }

        override fun applyIncoming(changed: Map<String, String?>) {
            check(library.readable) { "the library file couldn't be read" }
            val out = LinkedHashMap<String, PrismList?>()
            for ((id, v) in changed) {
                if (!PrismLibrary.isPrismList(id)) continue
                if (v == null) { out[id] = null; continue }
                val d = details(v) ?: unreadable(name, id)
                out[id] = PrismList(id, d.title, d.description, emptyList(), d.createdAt, d.updatedAt, d.smart)
            }
            library.syncLists(out)
        }

        /** A first exchange: the copy changed last wins (Bring's rule). */
        override fun keepOurs(id: String, ours: String, theirs: String): Boolean? {
            val a = details(ours)?.updatedAt ?: return null
            val b = details(theirs)?.updatedAt ?: return null
            return if (a == b) null else a > b
        }

        private fun details(v: String) = runCatching { json.decodeFromString(ListDetails.serializer(), v) }.getOrNull()
    }

    class PlaylistSongs(private val library: PrismLibrary) : ListKind {
        override val name = SyncKinds.PLAYLIST_SONG
        override val parent = SyncKinds.PLAYLIST
        override fun lists(): Map<String, List<Member>>? {
            if (!library.readable) return null
            return library.lists.value.filter { PrismLibrary.isPrismList(it.id) && it.smart == null && '/' !in it.id }
                .associate { l -> l.id to l.songs.mapNotNull(::memberOf) }
        }

        override fun applyIncoming(changed: Map<String, List<Member>>) {
            check(library.readable) { "the library file couldn't be read" }
            val out = LinkedHashMap<String, List<Song>>()
            for ((id, members) in changed) {
                // The playlist isn't in the library yet (its details still wait): its songs wait with it.
                val mine = library.list(id) ?: throw IllegalStateException("the playlist $id isn't here yet")
                if (mine.smart != null) continue
                // Any member that doesn't read: the whole list waits (taking the rest would read as that song removed here).
                val songs = members.map { m -> songOf(m) ?: unreadable(name, "$id/${m.id}") }
                out[id] = keepLocal(mine.songs, songs)
            }
            library.syncSongs(out)
        }

        /** [incoming] with this device's own songs that never sync ([memberOf] null) put back where they were. */
        internal fun keepLocal(mine: List<Song>, incoming: List<Song>): List<Song> {
            val stays = mine.withIndex().filter { memberOf(it.value) == null }
            if (stays.isEmpty()) return incoming
            val out = incoming.toMutableList()
            for ((i, s) in stays) out.add(i.coerceAtMost(out.size), s)
            return out.distinctBy { it.id }
        }
    }

    class Folders(private val library: PrismLibrary) : RegisterKind {
        override val name = SyncKinds.FOLDER
        override fun rows(): Map<String, String>? {
            if (!library.readable) return null
            return library.folders.value.associate { f -> f.id to json.encodeToString(FolderDetails.serializer(), FolderDetails(f.name, f.createdAt)) }
        }

        override fun applyIncoming(changed: Map<String, String?>) {
            check(library.readable) { "the library file couldn't be read" }
            val out = LinkedHashMap<String, PlaylistFolder?>()
            for ((id, v) in changed) {
                if (v == null) { out[id] = null; continue }
                val d = runCatching { json.decodeFromString(FolderDetails.serializer(), v) }.getOrNull() ?: unreadable(name, id)
                out[id] = PlaylistFolder(id, d.name, emptyList(), d.createdAt)
            }
            library.syncFolders(out)
        }
    }

    class FolderOf(private val library: PrismLibrary, private val store: () -> SyncStore? = { null }) : RegisterKind {
        override val name = SyncKinds.FOLDER_OF
        override fun rows(): Map<String, String>? {
            if (!library.readable) return null
            val out = LinkedHashMap<String, String>()
            for (f in library.folders.value) for (p in f.playlists) if (SyncKinds.syncable(p)) out[playlistKey(p)] = f.id
            return out
        }

        override fun applyIncoming(changed: Map<String, String?>) =
            library.syncFolderOf(changed) { folder -> store()?.value(SyncKinds.FOLDER, folder) != null }
    }

    class Albums(private val library: PrismLibrary) : RegisterKind {
        override val name = SyncKinds.ALBUM
        override fun rows(): Map<String, String>? {
            if (!library.readable) return null
            return library.albums.value.associate { a -> a.id to json.encodeToString(SavedAlbum.serializer(), a) }
        }

        override fun applyIncoming(changed: Map<String, String?>) {
            check(library.readable) { "the library file couldn't be read" }
            val out = LinkedHashMap<String, SavedAlbum?>()
            for ((id, v) in changed) {
                if (v == null) { out[id] = null; continue }
                val a = runCatching { json.decodeFromString(SavedAlbum.serializer(), v) }.getOrNull()?.takeIf { it.id == id } ?: unreadable(name, id)
                out[id] = a.copy(title = a.title.take(300), subtitle = a.subtitle.take(300), thumbnail = a.thumbnail?.takeIf { it.startsWith("https://") })
            }
            library.syncAlbums(out)
        }
    }

    class SavedPlaylists(private val library: PrismLibrary) : RegisterKind {
        override val name = SyncKinds.SAVED_PLAYLIST
        override fun rows(): Map<String, String>? {
            if (!library.readable) return null
            return library.savedPlaylists().associate { p -> playlistKey(p.id) to json.encodeToString(SavedPlaylist.serializer(), p) }
        }

        override fun applyIncoming(changed: Map<String, String?>) {
            check(library.readable) { "the library file couldn't be read" }
            val out = LinkedHashMap<String, SavedPlaylist?>()
            for ((id, v) in changed) {
                if (v == null) { out[id] = null; continue }
                val p = runCatching { json.decodeFromString(SavedPlaylist.serializer(), v) }.getOrNull()?.takeIf { playlistKey(it.id) == id } ?: unreadable(name, id)
                out[id] = p.copy(title = p.title.take(300), subtitle = p.subtitle.take(300), thumbnail = p.thumbnail?.takeIf { it.startsWith("https://") })
            }
            library.syncSavedPlaylists(out)
        }
    }
}
