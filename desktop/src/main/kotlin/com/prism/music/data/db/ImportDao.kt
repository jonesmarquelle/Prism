package com.prism.music.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

// The desktop's copy of the phone's ImportDao (app/src/main/java/com/prism/music/data/db/Imports.kt) and the small rows
// it returns, query for query, as far as Bring your history on the desktop uses it (milestone 4, B8). Two are the
// desktop's own, because Room on the JVM has no Android SQLite statements: [indexRows] (the phone reads it off a
// cursor in ImportedIndex.of) and [upgradePlay] (the phone's compiled UPDATE in HistoryImporter.upgradeRows).
// ImportDaoTest pins every shared query's text to the phone's.

/** One source's imported plays: how many, from when to when, how many matched, how long. */
data class ImportSummary(val origin: String, val plays: Int, val firstAt: Long?, val lastAt: Long?, val matched: Int, val ms: Long)

/** A song's match state without its candidates (1.8.9.5, #743). */
data class MatchState(val songKey: String, val status: String, val matchedId: String?)

/** A waiting song as Needs a look lists it: no candidates (1.8.9.5, #743). */
data class ReviewRow(val songKey: String, val title: String, val artist: String, val album: String?, val durationMs: Long)

/** How many songs are in each state of matching. */
data class StatusCount(val status: String, val n: Int)

/** A Prism play with its song's name, to tell an imported play that is really one of Prism's own. */
data class PrismPlayName(val songId: String, val timestamp: Long, val title: String, val primaryArtist: String, val artistName: String)

/** One stored play as an earlier import's index reads it ([com.prism.music.data.imports.ImportedIndex]). */
data class ImportIndexRow(val songKey: String, val timestamp: Long, val id: Long, val plain: Boolean, val artist: String)

@Dao
interface ImportDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPlays(plays: List<ImportedPlayEntity>): List<Long>

    @Query("SELECT * FROM import_matches WHERE songKey IN (:keys)")
    suspend fun matches(keys: List<String>): List<ImportMatchEntity>

    @Query("SELECT * FROM import_matches WHERE songKey = :key")
    suspend fun match(key: String): ImportMatchEntity?

    @Upsert
    suspend fun putMatches(m: List<ImportMatchEntity>)

    /** Songs to match now: never tried, or not found a week ago ([before]). Plays first, so Replay fills in soonest. */
    @Query(
        """SELECT m.* FROM import_matches m WHERE m.status = 'PENDING' OR (m.status = 'NONE' AND m.checkedAt < :before)
           ORDER BY m.status DESC, (SELECT COUNT(*) FROM imported_plays p WHERE p.songKey = m.songKey) DESC LIMIT :limit"""
    )
    suspend fun toMatch(before: Long, limit: Int): List<ImportMatchEntity>

    @Query("SELECT COUNT(*) FROM import_matches WHERE status = 'PENDING' OR (status = 'NONE' AND checkedAt < :before)")
    suspend fun toMatchCount(before: Long): Int

    /** Needs a look's list: only the columns its rows show (the candidates stay out, #743). */
    @Query("SELECT songKey, title, artist, album, durationMs FROM import_matches WHERE status = 'REVIEW' ORDER BY title")
    fun reviewRowsFlow(): Flow<List<ReviewRow>>

    /** One waiting song's candidates, read when its row is shown. */
    @Query("SELECT candidates FROM import_matches WHERE songKey = :key")
    suspend fun candidatesOf(key: String): String?

    /** How many waiting songs have a candidate to take (counted inside SQLite: no candidate text is read). */
    @Query("SELECT COUNT(*) FROM import_matches WHERE status = 'REVIEW' AND candidates IS NOT NULL AND candidates NOT IN ('', '[]')")
    fun reviewWithCandidatesFlow(): Flow<Int>

    /** Each key's state without its candidates (the library step reads thousands; #743). */
    @Query("SELECT songKey, status, matchedId FROM import_matches WHERE songKey IN (:keys)")
    suspend fun statesOf(keys: List<String>): List<MatchState>

    /** The next [limit] waiting songs' keys after [after] (by key), for taking them a page at a time. */
    @Query("SELECT songKey FROM import_matches WHERE status = 'REVIEW' AND songKey > :after ORDER BY songKey LIMIT :limit")
    suspend fun reviewKeysAfter(after: String, limit: Int): List<String>

    @Query("SELECT status, COUNT(*) AS n FROM import_matches GROUP BY status")
    fun statusFlow(): Flow<List<StatusCount>>

    @Query("SELECT status, COUNT(*) AS n FROM import_matches GROUP BY status")
    suspend fun statusCounts(): List<StatusCount>

    /** Every play of [key] gets its song (or loses it: [id] null). */
    @Query("UPDATE imported_plays SET matchedId = :id WHERE songKey = :key")
    suspend fun setPlaysMatched(key: String, id: String?)

    /** Plays whose length was estimated never run longer than the song itself. */
    @Query("UPDATE imported_plays SET playedMs = MIN(playedMs, :songMs) WHERE songKey = :key AND estimated = 1 AND :songMs > 0")
    suspend fun capEstimated(key: String, songMs: Long)

    /** [capEstimated] for every matched play from [origin] whose song's length is known. */
    @Query(
        """UPDATE imported_plays SET playedMs = MIN(playedMs, (SELECT s.durationSec * 1000 FROM songs s WHERE s.id = imported_plays.matchedId))
           WHERE origin = :origin AND estimated = 1 AND matchedId IS NOT NULL
           AND (SELECT s.durationSec FROM songs s WHERE s.id = imported_plays.matchedId) > 0"""
    )
    suspend fun capEstimatedAll(origin: String)

    /** New plays of songs matched before get their song at once. */
    @Query(
        """UPDATE imported_plays SET matchedId = (SELECT m.matchedId FROM import_matches m WHERE m.songKey = imported_plays.songKey AND m.status IN ('SURE', 'FIXED'))
           WHERE origin = :origin AND matchedId IS NULL"""
    )
    suspend fun linkKnown(origin: String)

    @Query(
        """SELECT origin, COUNT(*) AS plays, MIN(timestamp) AS firstAt, MAX(timestamp) AS lastAt,
           SUM(CASE WHEN matchedId IS NOT NULL THEN 1 ELSE 0 END) AS matched, COALESCE(SUM(playedMs), 0) AS ms
           FROM imported_plays GROUP BY origin"""
    )
    fun summariesFlow(): Flow<List<ImportSummary>>

    @Query(
        """SELECT origin, COUNT(*) AS plays, MIN(timestamp) AS firstAt, MAX(timestamp) AS lastAt,
           SUM(CASE WHEN matchedId IS NOT NULL THEN 1 ELSE 0 END) AS matched, COALESCE(SUM(playedMs), 0) AS ms
           FROM imported_plays GROUP BY origin"""
    )
    suspend fun summaries(): List<ImportSummary>

    @Query("DELETE FROM imported_plays WHERE origin = :origin")
    suspend fun deletePlays(origin: String): Int

    /** The newest play [origin] brought (a repeat Last.fm import asks only for scrobbles since). */
    @Query("SELECT MAX(timestamp) FROM imported_plays WHERE origin = :origin")
    suspend fun newest(origin: String): Long?

    /**
     * Takes away YouTube Music (live) plays a Takeout brought later (1.8.1): the same song within [slackMs] of the live
     * play's estimated time, and no later than the Takeout's own newest play (a live play after it isn't in the Takeout).
     */
    @Query(
        """DELETE FROM imported_plays WHERE origin = 'youtube_live'
           AND timestamp <= (SELECT MAX(t.timestamp) FROM imported_plays t WHERE t.origin = 'takeout')
           AND EXISTS (SELECT 1 FROM imported_plays d WHERE d.origin = 'takeout' AND d.songKey = imported_plays.songKey
               AND d.timestamp BETWEEN imported_plays.timestamp - :slackMs AND imported_plays.timestamp + :slackMs)"""
    )
    suspend fun dropYouTubeLiveTwins(slackMs: Long): Int

    /** Matches no imported play refers to (the listener's own picks aside, kept for a later import). */
    @Query("SELECT songKey FROM import_matches WHERE status != 'FIXED' AND songKey NOT IN (SELECT DISTINCT songKey FROM imported_plays)")
    suspend fun orphanMatches(): List<String>

    @Query("DELETE FROM import_matches WHERE songKey IN (:keys)")
    suspend fun deleteMatches(keys: List<String>): Int

    /** Prism's own plays between two times with their songs' names (to leave out Takeout and Last.fm plays that are Prism's). */
    @Query(
        """SELECT e.songId AS songId, e.timestamp AS timestamp, s.title AS title, s.primaryArtist AS primaryArtist, s.artistName AS artistName
           FROM play_events e JOIN songs s ON s.id = e.songId WHERE e.timestamp BETWEEN :from AND :to"""
    )
    suspend fun prismPlays(from: Long, to: Long): List<PrismPlayName>

    // ---- The desktop's own (see the top of this file)

    /** [origin]'s stored plays by song, oldest first: what the phone's ImportedIndex.of reads off a cursor. */
    @Query("SELECT songKey, timestamp, id, sourceId IS NULL AS plain, artist FROM imported_plays WHERE origin = :origin ORDER BY songKey, timestamp")
    suspend fun indexRows(origin: String): List<ImportIndexRow>

    /** One account-data play takes an extended download's details (the phone's HistoryImporter.upgradeRows statement). */
    @Query(
        "UPDATE OR IGNORE imported_plays SET timestamp = :timestamp, playedMs = :playedMs, skipped = :skipped, album = COALESCE(album, :album), sourceId = :sourceId WHERE id = :id"
    )
    suspend fun upgradePlay(id: Long, timestamp: Long, playedMs: Long, skipped: Boolean, album: String?, sourceId: String?): Int
}
