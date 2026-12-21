package com.prism.music.sync

import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.SongEntity
import com.prism.music.data.db.SongTagEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.Song
import com.prism.music.playback.together.fromPeer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The database, as each platform reaches it: one transaction at a time, blocking (the engine's kinds aren't suspending). */
interface SyncDb {
    /** [block] as one transaction (the phone: Room's withTransaction; the desktop: DesktopDatabase.write). */
    fun <T> write(block: suspend (PrismDatabase) -> T): T

    /** One-shot reads. */
    fun <T> read(block: suspend (PrismDatabase) -> T): T
}

/**
 * The sync kinds kept in Prism's database, the same schema on the phone and the desktop: Replay's plays and the tags.
 * Each item carries its song (a YouTube song only, cleaned as one from another device), so the other device can show it
 * even when it has never seen that song.
 */
object DbKinds {
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    /**
     * A play as it travels, small (50,000 plays must fit the phone's store with room to spare): how long it played,
     * where from, whether it's left out of Replay. Its id is `<songId>@<timestamp>` ([Plays]); the song's details travel
     * once per song ([SONG]).
     */
    @Serializable
    data class SyncPlay(val ms: Long, val src: String? = null, val x: Boolean = false)

    /** A tag on a song: when it was tagged, and the song. */
    @Serializable
    data class SyncTag(val at: Long, val song: Song? = null)

    /** A like: when the song was liked, and the song. */
    @Serializable
    data class SyncLike(val at: Long, val song: Song? = null)

    /** Song details ([SongsKind]): one item per song a play needs, so a song played a thousand times travels once. */
    const val SONG = "song"

    /** [e]'s song as it travels, or null for a song that never leaves this device (its own files, a podcast episode). */
    fun songOf(e: SongEntity?): Song? = e?.takeIf { SyncKinds.syncable(it.id) }?.toSong()?.fromPeer()

    private fun clean(s: Song?, id: String): Song? = s?.takeIf { it.id == id }?.fromPeer()

    /** A play's value as [Plays.record] keeps it. */
    fun playValue(e: PlayEventEntity): String = json.encodeToString(SyncPlay.serializer(), SyncPlay(e.playedMs, e.source?.take(80), e.excluded))

    /** A song's value ([SONG]). */
    fun songValue(s: Song): String = json.encodeToString(Song.serializer(), s)

    /**
     * Room left in [store] for about [bytes] more of this device's own: its cap less a tenth kept for what comes in.
     * Past it, plays wait here (the store never fills up so far that it refuses every page).
     */
    fun hasRoom(store: SyncStore, bytes: Long): Boolean = store.bytes() + bytes <= store.limits.maxStoreBytes - store.limits.maxStoreBytes / 10

    /**
     * The bytes [edits] take in [store], counted as the store counts them ([SyncStore.sizeOf]: UTF-8 after JSON escaping,
     * so a Japanese title counts three bytes a character, not one).
     */
    fun sizeOf(store: SyncStore, edits: List<Edit>): Long = edits.sumOf { e ->
        SyncStore.jsonSize(e.kind) + SyncStore.jsonSize(e.id) + SyncStore.jsonSize(store.device) + (e.value?.let(SyncStore::jsonSize) ?: 4) + 80L
    }

    /** Edits for the songs among [songs] the store doesn't hold yet. */
    private fun songEdits(store: SyncStore, songs: Collection<SongEntity?>): List<Edit> = songs.mapNotNull { e ->
        val s = songOf(e) ?: return@mapNotNull null
        if (store.get(SONG, s.id) != null) return@mapNotNull null
        val v = songValue(s)
        if (!store.writable(SONG, s.id, v)) null else Edit(SONG, s.id, v)
    }.distinctBy { it.id }

    // ------------------------------------------------------------ Songs and plays

    /**
     * Song details ([SONG]): written with the first play of a song that needs them, never scanned. One that comes in is
     * added to the database when this device doesn't know the song (with its latest play here as "last played"); a song
     * already here keeps its own details. Never deletes a song.
     */
    class SongsKind(private val db: SyncDb) : RegisterKind {
        override val name = SONG
        override fun rows(): Map<String, String>? = null

        override fun applyIncoming(changed: Map<String, String?>) {
            val songs = changed.mapNotNull { (id, v) ->
                if (v == null || !SyncKinds.syncable(id)) null
                else clean(runCatching { json.decodeFromString(Song.serializer(), v) }.getOrNull(), id)
            }
            if (songs.isEmpty()) return
            db.write { d ->
                val have = songs.map { it.id }.chunked(500).flatMap { d.songs().getAll(it) }.mapTo(HashSet()) { it.id }
                for (s in songs) if (s.id !in have) d.songs().upsert(s.toEntity().copy(lastPlayed = d.plays().lastPlayOf(s.id) ?: 0L))
            }
        }
    }

    /**
     * Replay plays ([SyncKinds.PLAY]): written as they happen ([recordPlay]) and for the history already there each time
     * the store opens ([seedPlays]); never scanned. Another device's play goes into `play_events` unless the same song at
     * the same time is there (BringOver's rule: one play, never two); a deletion takes that play out.
     */
    class PlaysKind(private val db: SyncDb) : RegisterKind {
        override val name = SyncKinds.PLAY
        override fun rows(): Map<String, String>? = null

        override fun applyIncoming(changed: Map<String, String?>) {
            val adds = ArrayList<PlayEventEntity>()
            val gone = HashSet<Pair<String, Long>>()
            for ((id, v) in changed) {
                val (songId, at) = Plays.parse(id) ?: continue
                if (!SyncKinds.syncable(songId) || at <= 0) continue
                if (v == null) { gone += songId to at; continue }
                val p = runCatching { json.decodeFromString(SyncPlay.serializer(), v) }.getOrNull() ?: continue
                adds += PlayEventEntity(songId = songId, timestamp = at, playedMs = p.ms.coerceIn(0, 24 * 3_600_000L), source = p.src?.take(80), excluded = p.x)
            }
            if (adds.isEmpty() && gone.isEmpty()) return
            db.write { d ->
                // Only these songs' plays are read, never a whole stretch of history.
                val songIds = (adds.map { it.songId } + gone.map { it.first }).distinct()
                val held = songIds.chunked(500).flatMap { d.plays().eventsOf(it) }
                val have = held.mapTo(HashSet()) { it.songId to it.timestamp }
                val dropIds = held.filter { (it.songId to it.timestamp) in gone }.map { it.id }
                if (dropIds.isNotEmpty()) dropIds.chunked(500).forEach { d.plays().deleteByIds(it) }
                val latest = HashMap<String, Long>()
                for (e in adds) {
                    if (!have.add(e.songId to e.timestamp)) continue
                    d.plays().insert(e)
                    latest[e.songId] = maxOf(latest[e.songId] ?: 0L, e.timestamp)
                }
                if (latest.isNotEmpty()) latest.keys.toList().chunked(500).flatMap { d.songs().getAll(it) }.forEach { row ->
                    val at = latest[row.id] ?: return@forEach
                    if (row.lastPlayed < at) d.songs().upsert(row.copy(lastPlayed = at))
                }
            }
        }
    }

    /** What [seedPlays] did: plays written, and how many waited because the store is near its cap. */
    data class Seeded(val written: Int, val heldBack: Int)

    /**
     * The history in the database that the store doesn't hold yet, recorded as this device's plays (each time the store
     * opens; a play held already, or deleted, is skipped, so it's done once per play), with each new song's details
     * first. Stops when the store nears its cap ([hasRoom]): the rest waits, and [Seeded.heldBack] says how many.
     */
    fun seedPlays(store: SyncStore, db: SyncDb, chunk: Int = 2_000): Seeded {
        val events = db.read { d -> d.plays().events(0, Long.MAX_VALUE) }
            .filter { SyncKinds.syncable(it.songId) && it.timestamp > 0 && store.get(SyncKinds.PLAY, Plays.id(it.songId, it.timestamp)) == null }
            .distinctBy { it.songId to it.timestamp }
        if (events.isEmpty()) return Seeded(0, 0)
        val songs = HashMap<String, SongEntity>()
        events.map { it.songId }.distinct().chunked(500).forEach { ids -> db.read { d -> d.songs().getAll(ids) }.forEach { songs[it.id] = it } }
        var n = 0
        var left = events.size
        for (part in events.chunked(chunk)) {
            val songEdits = songEdits(store, part.map { songs[it.songId] })
            val plays = part.mapNotNull { e ->
                val id = Plays.id(e.songId, e.timestamp)
                val v = playValue(e)
                if (!store.writable(SyncKinds.PLAY, id, v)) null else Edit(SyncKinds.PLAY, id, v)
            }
            val edits = songEdits + plays
            if (!hasRoom(store, sizeOf(store, edits)) || !writeIfRoom(store, edits)) break
            n += plays.size
            left -= part.size
        }
        return Seeded(n, left)
    }

    /** What [recordPlay] did with a play. */
    enum class Recorded {
        /** In the store: it goes to the other devices. */
        WRITTEN,
        /** Not for sync (a local file, no time) or held already. */
        SKIPPED,
        /** The store is at its cap: the play stays in this device's history and waits ([seedPlays] takes it later). */
        HELD,
    }

    /**
     * Writes [edits] in one frame (all land, or none); false, with nothing written, when they don't fit the store
     * ([SyncStoreFullException]). Every write of this device's own outside the scan goes through here.
     */
    fun writeIfRoom(store: SyncStore, edits: List<Edit>): Boolean {
        if (edits.isEmpty()) return true
        return try { store.write(edits); true } catch (e: SyncStoreFullException) { false }
    }

    /** A play this device just wrote ([e], of [song]): recorded for the other devices with its song if new, in one frame. */
    fun recordPlay(store: SyncStore, e: PlayEventEntity, song: SongEntity?): Recorded = synchronized(store) {
        if (!SyncKinds.syncable(e.songId) || e.timestamp <= 0) return Recorded.SKIPPED
        val id = Plays.id(e.songId, e.timestamp)
        val v = playValue(e)
        if (store.get(SyncKinds.PLAY, id) != null || !store.writable(SyncKinds.PLAY, id, v)) return Recorded.SKIPPED
        val edits = songEdits(store, listOf(song)) + Edit(SyncKinds.PLAY, id, v)
        if (!hasRoom(store, sizeOf(store, edits))) return Recorded.HELD
        if (writeIfRoom(store, edits)) Recorded.WRITTEN else Recorded.HELD
    }

    /** Plays taken out of history here: deletion markers, so they go on the other devices too. False: the store is full. */
    fun removePlays(store: SyncStore, events: List<PlayEventEntity>): Boolean {
        val edits = events.filter { SyncKinds.syncable(it.songId) }.map { Plays.id(it.songId, it.timestamp) }
            .filter { store.value(SyncKinds.PLAY, it) != null }.distinct().map { Edit(SyncKinds.PLAY, it, null) }
        return writeIfRoom(store, edits)
    }

    /**
     * Plays put back here (Undo after removing them): written again, above their deletion markers, with their songs if
     * new. False: the store is full, nothing was written, and the plays stay in this device's history only.
     */
    fun restorePlays(store: SyncStore, events: List<PlayEventEntity>, songs: Map<String, SongEntity>): Boolean {
        val ok = events.filter { SyncKinds.syncable(it.songId) && it.timestamp > 0 }
        val songEdits = songEdits(store, ok.map { songs[it.songId] })
        return writeIfRoom(store, songEdits + ok.map { Edit(SyncKinds.PLAY, Plays.id(it.songId, it.timestamp), playValue(it)) })
    }

    // ------------------------------------------------------------ Likes

    /**
     * Liked songs ([SyncKinds.LIKE], id the song's), the database's `songs.liked`: only while this device is signed out
     * of YouTube (the runner registers the kind only then; signed in, likes go through the account). Only when it was
     * liked decides whether a like changed, as for tags. What comes in is written to the database alone: never sent to
     * an account, never waiting to land on one, never downloaded. A like for a song unknown here brings the song.
     *
     * [on] is the same switch as the runner's (signed out): while it's off the kind reads nothing (no scan) and takes
     * nothing, should it be asked between a sign-in and the runner seeing it. [received]: the songs liked here by
     * another device, as they land (the phone keeps them out of everything that writes to the account).
     */
    class LikesKind(
        private val db: SyncDb,
        private val store: () -> SyncStore?,
        private val on: () -> Boolean = { true },
        private val received: (liked: Set<String>, unliked: Set<String>) -> Unit = { _, _ -> },
    ) : RegisterKind {
        override val name = SyncKinds.LIKE

        private fun valid(id: String) = SyncKinds.syncable(id) && !id.startsWith(Song.RSS_PREFIX) && id.length <= SyncStore.MAX_ID

        override fun rows(): Map<String, String>? {
            if (!runCatching(on).getOrDefault(false)) return null
            val held = LibraryKinds.Held(store(), name)
            val out = LinkedHashMap<String, String>()
            for (e in db.read { d -> d.songs().liked() }) {
                if (!valid(e.id)) continue
                val kept = held.value(e.id)
                val keptAt = kept?.let { runCatching { json.decodeFromString(SyncLike.serializer(), it) }.getOrNull()?.at }
                out[e.id] = if (kept != null && keptAt == e.likedAt) kept else json.encodeToString(SyncLike.serializer(), SyncLike(e.likedAt, songOf(e)))
            }
            return out
        }

        override fun applyIncoming(changed: Map<String, String?>) {
            val likes = ArrayList<Pair<String, SyncLike>>()
            val gone = ArrayList<String>()
            for ((id, v) in changed) {
                if (!valid(id)) continue
                if (v == null) { gone += id; continue }
                likes += id to (runCatching { json.decodeFromString(SyncLike.serializer(), v) }.getOrNull() ?: LibraryKinds.unreadable(name, id))
            }
            if (likes.isEmpty() && gone.isEmpty()) return
            if (!runCatching(on).getOrDefault(false)) return
            // A like for a song this device doesn't know, that brings no song it can read, waits for the song (taken
            // without one, it wouldn't be among the likes here, and the next scan would unlike it everywhere).
            val bringing = likes.mapNotNull { (id, l) -> clean(l.song, id)?.let { id to it } }.toMap()
            val unknown = likes.map { it.first }.filter { it !in bringing }
            if (unknown.isNotEmpty()) {
                val known = db.read { d -> unknown.chunked(500).flatMap { d.songs().getAll(it) } }.mapTo(HashSet()) { it.id }
                unknown.firstOrNull { it !in known }?.let { LibraryKinds.unreadable(name, it) }
            }
            received(likes.mapTo(HashSet()) { it.first }, gone.toSet())
            db.write { d ->
                for (id in gone) d.songs().setLiked(id, false, 0)
                for ((id, l) in likes) {
                    val at = l.at.coerceAtLeast(0)
                    val row = d.songs().get(id)
                    when {
                        row != null -> d.songs().setLiked(id, true, at)
                        // A song this device doesn't know: it comes with its like (or waits for the song's details).
                        else -> bringing[id]?.let { s -> d.songs().upsert(s.toEntity().copy(liked = true, likedAt = at)) }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ Tags

    /**
     * Tags on songs ([SyncKinds.TAG], id `<tag>/<songId>`). Only when it was tagged decides whether a tag changed: the
     * song's own details (a fresher cover) don't make a change, so two devices that know a song a little differently
     * don't keep sending it to each other. [store] is the sync store the value is compared with.
     */
    class TagsKind(private val db: SyncDb, private val store: () -> SyncStore?) : RegisterKind {
        override val name = SyncKinds.TAG
        private companion object { const val MAX_TAG = 60 }

        override fun rows(): Map<String, String> {
            val held = LibraryKinds.Held(store(), name)
            val rows = db.read { d -> d.tags().allRows() }.filter { valid(it.tag, it.songId) }
            val out = LinkedHashMap<String, String>()
            val fresh = ArrayList<SongTagEntity>()
            for (r in rows) {
                val id = "${r.tag}/${r.songId}"
                val kept = held.value(id)
                val keptAt = kept?.let { runCatching { json.decodeFromString(SyncTag.serializer(), it) }.getOrNull()?.at }
                if (kept != null && keptAt == r.addedAt) out[id] = kept else fresh += r
            }
            if (fresh.isNotEmpty()) {
                val songs = fresh.map { it.songId }.distinct().chunked(500).flatMap { ids -> db.read { d -> d.songs().getAll(ids) } }.associateBy { it.id }
                for (r in fresh) out["${r.tag}/${r.songId}"] = json.encodeToString(SyncTag.serializer(), SyncTag(r.addedAt, songOf(songs[r.songId])))
            }
            return out
        }

        private fun valid(tag: String, songId: String) =
            tag.isNotBlank() && tag.length <= MAX_TAG && SyncKinds.syncable(songId) && "$tag/$songId".length <= SyncStore.MAX_ID

        override fun applyIncoming(changed: Map<String, String?>) {
            val adds = ArrayList<Pair<SongTagEntity, Song?>>()
            val gone = ArrayList<Pair<String, String>>()
            for ((id, v) in changed) {
                val songId = id.substringAfterLast('/', "")
                val tag = id.substringBeforeLast('/', "")
                if (!valid(tag, songId)) continue
                if (v == null) { gone += tag to songId; continue }
                val t = runCatching { json.decodeFromString(SyncTag.serializer(), v) }.getOrNull() ?: LibraryKinds.unreadable(name, id)
                adds += SongTagEntity(tag, songId, t.at) to clean(t.song, songId)
            }
            if (adds.isEmpty() && gone.isEmpty()) return
            db.write { d ->
                for ((tag, songId) in gone) d.tags().remove(tag, listOf(songId))
                for ((row, song) in adds) if (song != null && d.songs().get(row.songId) == null) d.songs().upsert(song.toEntity())
                // Every tag is kept, its song known here or not (one that isn't shows once the song is), so this device
                // never reads as having taken it off. One tagged again later elsewhere takes the new time.
                val rows = adds.map { it.first }
                for (r in rows) d.tags().remove(r.tag, listOf(r.songId))
                rows.chunked(500).forEach { d.tags().add(it) }
            }
        }
    }
}
