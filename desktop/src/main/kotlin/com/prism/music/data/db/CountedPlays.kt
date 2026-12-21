package com.prism.music.data.db

import androidx.room.Dao
import androidx.room.Query

/*
 * Replay's and Rewind's numbers over the `counted_plays` view (Prism's plays together with the imported histories the
 * listener counts, "Count history from", 1.8.1): the phone's CountedPlayDao, its queries copied as they are from
 * app/src/main/java/com/prism/music/data/db/Imports.kt (the rest of that file stays the desktop's own). With only
 * "prism" in `o` each answers exactly what PlayEventDao's does; Replay asks PlayEventDao itself then
 * ([com.prism.music.data.imports.PrismPlays]).
 */
@Dao
interface CountedPlayDao {
    @Query("SELECT COALESCE(SUM(playedMs),0) FROM counted_plays WHERE origin IN (:o) AND timestamp BETWEEN :from AND :to")
    suspend fun totalMs(o: List<String>, from: Long, to: Long): Long

    @Query("SELECT COUNT(*) FROM counted_plays WHERE origin IN (:o) AND timestamp BETWEEN :from AND :to")
    suspend fun count(o: List<String>, from: Long, to: Long): Int

    @Query(
        """SELECT e.songId AS songId, COUNT(*) AS plays, SUM(e.playedMs) AS ms, s.title AS title,
           s.artistName AS artistName, s.thumbnail AS thumbnail, s.albumTitle AS albumTitle,
           s.durationSec AS durationSec, s.artistId AS artistId, s.primaryArtist AS primaryArtist
           FROM counted_plays e JOIN songs s ON s.id = e.songId
           WHERE e.origin IN (:o) AND e.timestamp BETWEEN :from AND :to
           GROUP BY e.songId ORDER BY ms DESC, plays DESC LIMIT :limit"""
    )
    suspend fun topSongs(o: List<String>, from: Long, to: Long, limit: Int): List<SongPlays>

    @Query(
        """SELECT name AS artistName, SUM(n) AS plays, SUM(ms) AS ms, MAX(thumb) AS thumbnail, $ARTIST_ID_VOTE AS artistId
           FROM (SELECT s.primaryArtist AS name, s.artistId AS id, COUNT(*) AS n, COUNT(DISTINCT e.songId) AS k,
                 SUM(e.playedMs) AS ms, MAX(s.thumbnail) AS thumb
                 FROM counted_plays e JOIN songs s ON s.id = e.songId
                 WHERE e.origin IN (:o) AND e.timestamp BETWEEN :from AND :to AND s.primaryArtist != ''
                 GROUP BY s.primaryArtist, s.artistId)
           GROUP BY name ORDER BY ms DESC LIMIT :limit"""
    )
    suspend fun topArtists(o: List<String>, from: Long, to: Long, limit: Int): List<ArtistPlays>

    @Query(
        """SELECT strftime('%Y-%m', timestamp / 1000, 'unixepoch', 'localtime') AS month, SUM(playedMs) AS ms
           FROM counted_plays WHERE origin IN (:o) AND timestamp BETWEEN :from AND :to GROUP BY month ORDER BY month"""
    )
    suspend fun monthly(o: List<String>, from: Long, to: Long): List<MonthTotal>

    /** The listening clock (1.8.5) over `counted_plays`: SQL from [com.prism.music.data.imports.LocalClock.hours]. */
    // Room on the JVM takes a RoomRawQuery (data/imports/DesktopClock.kt turns the shared SQL into one).
    @androidx.room.RawQuery(observedEntities = [PlayEventEntity::class, ImportedPlayEntity::class, ImportMatchEntity::class, SongEntity::class])
    suspend fun clockHoursRaw(q: androidx.room.RoomRawQuery): List<HourTotal>

    /** The listening calendar (1.8.5): SQL from [com.prism.music.data.imports.LocalClock.days]. */
    // Room on the JVM takes a RoomRawQuery (data/imports/DesktopClock.kt turns the shared SQL into one).
    @androidx.room.RawQuery(observedEntities = [PlayEventEntity::class, ImportedPlayEntity::class, ImportMatchEntity::class, SongEntity::class])
    suspend fun clockDaysRaw(q: androidx.room.RoomRawQuery): List<DayTotal>

    /** One hour's top songs (1.8.5): SQL from [com.prism.music.data.imports.LocalClock.songs]. */
    // Room on the JVM takes a RoomRawQuery (data/imports/DesktopClock.kt turns the shared SQL into one).
    @androidx.room.RawQuery(observedEntities = [PlayEventEntity::class, ImportedPlayEntity::class, ImportMatchEntity::class, SongEntity::class])
    suspend fun clockSongsRaw(q: androidx.room.RoomRawQuery): List<SongPlays>

    @Query("SELECT COUNT(DISTINCT strftime('%Y-%m-%d', timestamp / 1000, 'unixepoch', 'localtime')) FROM counted_plays WHERE origin IN (:o) AND timestamp BETWEEN :from AND :to")
    suspend fun activeDays(o: List<String>, from: Long, to: Long): Int

    @Query("SELECT MIN(timestamp) FROM counted_plays WHERE origin IN (:o)")
    suspend fun firstEvent(o: List<String>): Long?

    @Query(
        """SELECT 0 AS id, COALESCE(songId, '') AS songId, timestamp, playedMs, source, excluded FROM counted_plays
           WHERE origin IN (:o) AND timestamp BETWEEN :from AND :to ORDER BY timestamp"""
    )
    suspend fun events(o: List<String>, from: Long, to: Long): List<PlayEventEntity>

    @Query("SELECT COUNT(DISTINCT songId) FROM counted_plays WHERE origin IN (:o) AND timestamp BETWEEN :from AND :to")
    suspend fun songCount(o: List<String>, from: Long, to: Long): Int

    @Query("SELECT COUNT(*) FROM counted_plays WHERE origin IN (:o) AND songId = :songId AND timestamp <= :to")
    suspend fun playsOf(o: List<String>, songId: String, to: Long): Int

    @Query("SELECT COUNT(DISTINCT s.primaryArtist) FROM counted_plays e JOIN songs s ON s.id = e.songId WHERE e.origin IN (:o) AND e.timestamp BETWEEN :from AND :to AND s.primaryArtist != ''")
    suspend fun artistCount(o: List<String>, from: Long, to: Long): Int

    @Query(
        """SELECT name AS artistName, SUM(n) AS plays, SUM(ms) AS ms, MAX(thumb) AS thumbnail, $ARTIST_ID_VOTE AS artistId
           FROM (SELECT s.primaryArtist AS name, s.artistId AS id, COUNT(*) AS n, COUNT(DISTINCT e.songId) AS k,
                 SUM(e.playedMs) AS ms, MAX(s.thumbnail) AS thumb
                 FROM counted_plays e JOIN songs s ON s.id = e.songId
                 WHERE e.origin IN (:o) AND e.timestamp BETWEEN :from AND :to AND s.primaryArtist != '' AND s.primaryArtist IN (
                     SELECT s2.primaryArtist FROM counted_plays e2 JOIN songs s2 ON s2.id = e2.songId WHERE e2.origin IN (:o)
                     GROUP BY s2.primaryArtist HAVING MIN(e2.timestamp) BETWEEN :from AND :to)
                 GROUP BY s.primaryArtist, s.artistId)
           GROUP BY name ORDER BY ms DESC"""
    )
    suspend fun newArtists(o: List<String>, from: Long, to: Long): List<ArtistPlays>

    @Query(
        """SELECT s.albumTitle AS albumTitle, COALESCE(NULLIF(MAX(s.primaryArtist), ''), MAX(s.artistName)) AS artistName,
           COUNT(*) AS plays, SUM(e.playedMs) AS ms, COUNT(DISTINCT e.songId) AS songs, MAX(s.thumbnail) AS thumbnail
           FROM counted_plays e JOIN songs s ON s.id = e.songId
           WHERE e.origin IN (:o) AND e.timestamp BETWEEN :from AND :to AND s.albumTitle IS NOT NULL AND s.albumTitle != ''
           GROUP BY s.albumTitle, s.primaryArtist ORDER BY ms DESC LIMIT :limit"""
    )
    suspend fun topAlbums(o: List<String>, from: Long, to: Long, limit: Int): List<AlbumPlays>

    @Query(
        """SELECT e.songId AS songId, s.title AS title, s.artistName AS artistName, s.thumbnail AS thumbnail, e.timestamp AS timestamp
           FROM counted_plays e JOIN songs s ON s.id = e.songId
           WHERE e.origin IN (:o) AND e.timestamp BETWEEN :from AND :to ORDER BY e.timestamp LIMIT 1"""
    )
    suspend fun firstPlay(o: List<String>, from: Long, to: Long): FirstPlay?

    @Query("SELECT source AS source, COUNT(*) AS plays, SUM(playedMs) AS ms FROM counted_plays WHERE origin IN (:o) AND timestamp BETWEEN :from AND :to GROUP BY source")
    suspend fun bySource(o: List<String>, from: Long, to: Long): List<SourcePlays>

    // Taste (mixes, radio, Quick picks): only plays matched to a song, and none the listener excluded.

    @Query(
        """SELECT e.songId AS songId, COUNT(*) AS plays, SUM(e.playedMs) AS ms, s.title AS title,
           s.artistName AS artistName, s.thumbnail AS thumbnail, s.albumTitle AS albumTitle,
           s.durationSec AS durationSec, s.artistId AS artistId, s.primaryArtist AS primaryArtist
           FROM counted_plays e JOIN songs s ON s.id = e.songId
           WHERE e.origin IN (:o) AND e.timestamp BETWEEN :from AND :to AND e.excluded = 0
           GROUP BY e.songId ORDER BY ms DESC, plays DESC LIMIT :limit"""
    )
    suspend fun tasteTopSongs(o: List<String>, from: Long, to: Long, limit: Int): List<SongPlays>

    @Query(
        """SELECT name AS artistName, SUM(n) AS plays, SUM(ms) AS ms, MAX(thumb) AS thumbnail, $ARTIST_ID_VOTE AS artistId
           FROM (SELECT s.primaryArtist AS name, s.artistId AS id, COUNT(*) AS n, COUNT(DISTINCT e.songId) AS k,
                 SUM(e.playedMs) AS ms, MAX(s.thumbnail) AS thumb
                 FROM counted_plays e JOIN songs s ON s.id = e.songId
                 WHERE e.origin IN (:o) AND e.timestamp BETWEEN :from AND :to AND e.excluded = 0 AND s.primaryArtist != ''
                 GROUP BY s.primaryArtist, s.artistId)
           GROUP BY name ORDER BY ms DESC LIMIT :limit"""
    )
    suspend fun tasteTopArtists(o: List<String>, from: Long, to: Long, limit: Int): List<ArtistPlays>

    @Query(
        """SELECT 0 AS id, songId, timestamp, playedMs, source, excluded FROM counted_plays
           WHERE origin IN (:o) AND timestamp > :since AND excluded = 0 AND songId IS NOT NULL ORDER BY timestamp"""
    )
    suspend fun tasteEventsSince(o: List<String>, since: Long): List<PlayEventEntity>

    @Query("SELECT COUNT(*) FROM counted_plays WHERE origin IN (:o) AND timestamp BETWEEN :from AND :to AND songId IS NOT NULL")
    suspend fun matchedCount(o: List<String>, from: Long, to: Long): Int

    /** How many times a song's been played, as Replay counts it (#211's "Your plays"). */
    @Query("SELECT COUNT(*) FROM counted_plays WHERE origin IN (:o) AND songId = :id")
    suspend fun songPlays(o: List<String>, id: String): Int

    // An artist's page (1.8.2): their songs by the artist's id or their main artist's name, as Replay names artists.

    @Query(
        """SELECT e.songId AS songId, COUNT(*) AS plays, SUM(e.playedMs) AS ms, s.title AS title,
           s.artistName AS artistName, s.thumbnail AS thumbnail, s.albumTitle AS albumTitle,
           s.durationSec AS durationSec, s.artistId AS artistId, s.primaryArtist AS primaryArtist
           FROM counted_plays e JOIN songs s ON s.id = e.songId
           WHERE e.origin IN (:o) AND (s.artistId = :id OR (:name != '' AND s.primaryArtist = :name COLLATE NOCASE))
           GROUP BY e.songId ORDER BY ms DESC, plays DESC"""
    )
    suspend fun artistSongs(o: List<String>, id: String, name: String): List<SongPlays>

    /** [artistSongs] without the plays the listener left out of their taste. */
    @Query(
        """SELECT e.songId AS songId, COUNT(*) AS plays, SUM(e.playedMs) AS ms, s.title AS title,
           s.artistName AS artistName, s.thumbnail AS thumbnail, s.albumTitle AS albumTitle,
           s.durationSec AS durationSec, s.artistId AS artistId, s.primaryArtist AS primaryArtist
           FROM counted_plays e JOIN songs s ON s.id = e.songId
           WHERE e.origin IN (:o) AND e.excluded = 0 AND (s.artistId = :id OR (:name != '' AND s.primaryArtist = :name COLLATE NOCASE))
           GROUP BY e.songId ORDER BY ms DESC, plays DESC"""
    )
    suspend fun artistTasteSongs(o: List<String>, id: String, name: String): List<SongPlays>

    @Query(
        """SELECT MIN(e.timestamp) FROM counted_plays e JOIN songs s ON s.id = e.songId
           WHERE e.origin IN (:o) AND (s.artistId = :id OR (:name != '' AND s.primaryArtist = :name COLLATE NOCASE))"""
    )
    suspend fun artistFirstPlay(o: List<String>, id: String, name: String): Long?
}
