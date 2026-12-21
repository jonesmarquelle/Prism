package com.prism.music.data.db

import androidx.room.DatabaseView
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

// The desktop's copy of the phone's Imports.kt tables and view (see Database.kt); the DAOs come when the desktop
// imports histories itself.

/**
 * A play brought in from another app's history (1.8.1, "Bring your history"): Spotify's data download, YouTube Music's
 * Google Takeout, Last.fm. Kept apart from Prism's own plays ([PlayEventEntity]) with where it came from, so Replay only
 * counts it when the listener says so and removing a source takes exactly its plays away.
 */
@Entity(
    tableName = "imported_plays",
    indices = [
        Index("songKey"), Index("timestamp"),
        // The same file brought in twice adds nothing (and queries by source use it).
        Index(value = ["origin", "timestamp", "songKey"], unique = true),
    ],
)
data class ImportedPlayEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** "spotify", "takeout" or "lastfm". */
    val origin: String,
    /** When it was played: the end for Spotify (what it gives), the start for Takeout and Last.fm (theirs). */
    val timestamp: Long,
    /** How long it was heard. Estimated for Takeout and Last.fm (see [estimated]). */
    val playedMs: Long,
    val skipped: Boolean = false,
    /** No listen length in the source: the song's length, capped by the gap to the next play. */
    val estimated: Boolean = false,
    val title: String,
    val artist: String,
    val album: String? = null,
    /** The source's own id for the song (a Spotify URI, a YouTube video id), when it has one. */
    val sourceId: String? = null,
    /** The song as its name: links the play to its [ImportMatchEntity]. */
    val songKey: String,
    /** The YouTube Music song it was matched to; null until it's matched (or when it can't be). */
    val matchedId: String? = null,
)

/**
 * One song from an imported history or library and the YouTube Music song it stands for (1.8.1): matched once, then
 * remembered, so a song is never matched twice and the listener's own picks stay.
 */
@Entity(tableName = "import_matches", indices = [Index("status")])
data class ImportMatchEntity(
    @PrimaryKey val songKey: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    /** The song's exact length when the source shows it (a Spotify play that ran to the end), else 0. */
    val durationMs: Long = 0,
    /** The longest any play of it ran: the song is at least this long. */
    val atLeastMs: Long = 0,
    val sourceId: String? = null,
    val isrc: String? = null,
    /** The YouTube video the source names itself (Google Takeout): no search needed to know which song it is. */
    val youtubeId: String? = null,
    /** The match status by name. */
    val status: String,
    val matchedId: String? = null,
    /** Up to three candidates for "Needs a look", as JSON songs. */
    val candidates: String? = null,
    val checkedAt: Long = 0,
    val tries: Int = 0,
)

/**
 * Every play Replay can count: Prism's own ("prism") and the imported ones by source. Imported plays shorter than 10 s
 * don't count, as Prism doesn't record those of its own.
 */
@DatabaseView(viewName = "counted_plays", value = COUNTED_PLAYS_SQL)
data class CountedPlay(
    val origin: String,
    val songId: String?,
    val timestamp: Long,
    val playedMs: Long,
    val source: String?,
    val excluded: Boolean,
)

/** [CountedPlay]'s query: the migration that made the view uses it too (Room checks the view's text matches). */
const val COUNTED_PLAYS_SQL = """SELECT 'prism' AS origin, songId, timestamp, playedMs, source, excluded FROM play_events
UNION ALL
SELECT origin, matchedId AS songId, timestamp, playedMs, origin AS source, 0 AS excluded FROM imported_plays WHERE playedMs >= 10000 AND (matchedId IS NOT NULL OR estimated = 0)"""
