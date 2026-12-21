package com.prism.music.data.lyrics

/**
 * Where [LyricsRepository] keeps each song's lyrics per source, and its "not found" answers (an empty [CachedLyrics.content]).
 * On the phone it's Room's `lyrics` table (`LyricsDao`, adapted in :app's `LyricsRepository(http, LyricsDao, ...)`).
 */
interface LyricsCache {
    suspend fun get(songId: String, source: String): CachedLyrics?
    /** The song's saved lyrics from every source, leaving out "not found" answers. */
    suspend fun allFor(songId: String): List<CachedLyrics>
    /** Saves [row], replacing the song's row for that source. */
    suspend fun put(row: CachedLyrics)
}

/** One song's lyrics from one source ([LyricsSource][com.prism.music.data.prefs.LyricsSource]'s name), as saved. */
data class CachedLyrics(
    val songId: String,
    val source: String,
    val synced: Boolean,
    val content: String,
    val fetchedAt: Long,
)
