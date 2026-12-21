package desktop.data.backup

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.prism.music.data.db.SongTagEntity
import com.prism.music.data.db.TransitionEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import java.io.File

/** Tags as a backup carries them (`files/library/tags.json`, the phone's TagsFile): each tag with its songs. */
@Serializable
data class TagsFile(val tags: List<TagEntry> = emptyList())

@Serializable
data class TagEntry(val tag: String, val songs: List<TaggedSong> = emptyList())

@Serializable
data class TaggedSong(val song: Song, val at: Long)

/** The playlists' transitions as a backup carries them (`files/library/transitions.json`, the phone's TransitionsFile). */
@Serializable
data class TransitionsFile(val rows: List<TransitionEntity> = emptyList())

/**
 * The library's part of the database (tags and transitions), which the phone's backups carry as files of their own so
 * Library and Listening history can be restored apart. Read from and written into a database file that nothing else
 * has open (a snapshot, a staged restore), with Room, in one transaction.
 */
object BackupLibrary {
    const val TAGS_ENTRY = "files/library/tags.json"
    const val TRANSITIONS_ENTRY = "files/library/transitions.json"
    private const val MAX_TAG = 40

    fun tagsJson(t: TagsFile): String = InnerTube.json.encodeToString(TagsFile.serializer(), t)
    fun transitionsJson(t: TransitionsFile): String = InnerTube.json.encodeToString(TransitionsFile.serializer(), t)
    fun tags(text: String): TagsFile = InnerTube.json.decodeFromString(TagsFile.serializer(), text)
    fun transitions(text: String): TransitionsFile = InnerTube.json.decodeFromString(TransitionsFile.serializer(), text)

    /** The tags and transitions in [db] (a file nothing else has open). */
    fun read(db: File): Pair<TagsFile, TransitionsFile> = onFile(db) { r ->
        runBlocking {
            val dao = r.backup()
            val tags = dao.taggedSongs().groupBy { it.tag }.map { (tag, rows) -> TagEntry(tag, rows.map { TaggedSong(it.song.toSong(), it.addedAt) }) }
            TagsFile(tags) to TransitionsFile(dao.transitions())
        }
    }

    /**
     * Every tag in [db] replaced by [tags] and every transition by [transitions] (null leaves that one as it is), in one
     * transaction: songs a tag names that the database doesn't have yet go in (one it has keeps what it knows), as the
     * phone's TagStore.replaceWith does. Tags are tidied the phone's way; podcast episodes aren't tagged.
     */
    fun replace(db: File, tags: TagsFile?, transitions: TransitionsFile?) = onFile(db) { r ->
        runBlocking {
            r.useWriterConnection { t ->
                t.immediateTransaction {
                    val dao = r.backup()
                    if (tags != null) {
                        val entries = tags.tags.mapNotNull { e -> clean(e.tag)?.let { it to e.songs.filter { s -> !s.song.isRss } } }
                        val songs = entries.flatMap { (_, s) -> s.map { it.song } }.distinctBy { it.id }
                        songs.chunked(500).forEach { part ->
                            val have = r.songs().getAll(part.map { it.id }).associateBy { it.id }
                            r.songs().upsertAll(part.map { it.toEntity(have[it.id]) })
                        }
                        dao.clearTags()
                        entries.flatMap { (tag, s) -> s.map { SongTagEntity(tag, it.song.id, it.at) } }.distinctBy { it.tag to it.songId }
                            .chunked(500).forEach { dao.putTags(it) }
                    }
                    if (transitions != null) {
                        dao.clearTransitions()
                        transitions.rows.chunked(500).forEach { dao.putTransitions(it) }
                    }
                }
            }
        }
    }

    /** A tag as typed, tidied (the phone's TagStore.clean): spaces trimmed and run together, at most 40 letters. */
    private fun clean(typed: String): String? = typed.trim().replace(Regex("\\s+"), " ").take(MAX_TAG).trim().takeIf { it.isNotEmpty() }

    /**
     * Runs [block] on [db] opened with Room (migrated if older), then closes it and folds its log back in, so the file is
     * one self-contained database again.
     */
    private fun <T> onFile(db: File, block: (com.prism.music.data.db.PrismDatabase) -> T): T {
        val room = DesktopDatabase.build(db)
        val result = try {
            DesktopDatabase.forceOpen(room)
            block(room)
        } finally {
            room.close()
        }
        DesktopDatabase.foldLog(db)
        DesktopDatabase.sidecar(db, "-shm").delete()
        return result
    }
}
