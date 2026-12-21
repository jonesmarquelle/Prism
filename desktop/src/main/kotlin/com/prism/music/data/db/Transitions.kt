package com.prism.music.data.db

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

// The desktop's copy of the phone's Transitions.kt table and DAO (see Database.kt), for Mix it yourself (desktop/sound, B21).

/**
 * The listener's own transition between two songs of a playlist (1.8.8, "Mix it yourself"): kept with the playlist,
 * for [fromId] running into [toId] in that order. [usedAt]: when it last played (0: never), for the yearly prune.
 */
@Serializable
@Entity(tableName = "transitions", primaryKeys = ["playlistId", "fromId", "toId"])
data class TransitionEntity(
    val playlistId: String,
    val fromId: String,
    val toId: String,
    val outMs: Long,
    val inMs: Long,
    val lengthMs: Long,
    val style: String,
    val snap: Boolean,
    val changedAt: Long,
    val usedAt: Long = 0,
)

/** The phone's TransitionDao, as Mix it yourself uses it on the desktop ([desktop.player.TransitionBook]). */
@Dao
abstract class TransitionDao {
    @Query("SELECT * FROM transitions WHERE playlistId = :playlistId")
    abstract fun forPlaylistFlow(playlistId: String): Flow<List<TransitionEntity>>

    @Query("SELECT * FROM transitions WHERE playlistId = :playlistId")
    abstract suspend fun forPlaylist(playlistId: String): List<TransitionEntity>

    @Query("SELECT * FROM transitions WHERE playlistId = :playlistId AND fromId = :fromId AND toId = :toId")
    abstract suspend fun get(playlistId: String, fromId: String, toId: String): TransitionEntity?

    @Upsert
    abstract suspend fun put(t: TransitionEntity)

    @Upsert
    abstract suspend fun putAll(rows: List<TransitionEntity>)

    @Query("DELETE FROM transitions WHERE playlistId = :playlistId AND fromId = :fromId AND toId = :toId")
    abstract suspend fun delete(playlistId: String, fromId: String, toId: String)

    @Query("UPDATE transitions SET usedAt = :at WHERE playlistId = :playlistId AND fromId = :fromId AND toId = :toId")
    abstract suspend fun used(playlistId: String, fromId: String, toId: String, at: Long)

    @Query("SELECT * FROM transitions")
    abstract suspend fun all(): List<TransitionEntity>
}
