package com.prism.music.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** A tag with its song (the phone's TaggedRow). */
data class TaggedSongRow(
    val tag: String,
    val addedAt: Long,
    @Embedded val song: SongEntity,
)

/**
 * What a backup's Library carries out of the database, and puts back (desktop.data.backup): the listener's tags on
 * songs and the playlists' own transitions, as the phone's TagStore and TransitionStore export and replace them.
 */
@Dao
interface BackupDao {
    @Query("SELECT t.tag AS tag, t.addedAt AS addedAt, s.* FROM song_tags t JOIN songs s ON s.id = t.songId ORDER BY t.addedAt")
    suspend fun taggedSongs(): List<TaggedSongRow>

    @Query("DELETE FROM song_tags")
    suspend fun clearTags()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putTags(rows: List<SongTagEntity>)

    @Query("SELECT * FROM transitions")
    suspend fun transitions(): List<TransitionEntity>

    @Query("DELETE FROM transitions")
    suspend fun clearTransitions()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putTransitions(rows: List<TransitionEntity>)
}
