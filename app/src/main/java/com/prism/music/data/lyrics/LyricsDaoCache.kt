package com.prism.music.data.lyrics

import com.prism.music.BuildConfig
import com.prism.music.CoreWiring
import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.prefs.LyricsSettings
import okhttp3.OkHttpClient

/** Room's `lyrics` table ([LyricsDao]) as :core's [LyricsCache]. */
class LyricsDaoCache(private val dao: LyricsDao) : LyricsCache {
    override suspend fun get(songId: String, source: String): CachedLyrics? = dao.get(songId, source)?.cached()
    override suspend fun allFor(songId: String): List<CachedLyrics> = dao.allFor(songId).map { it.cached() }
    override suspend fun put(row: CachedLyrics) = dao.put(LyricsEntity(row.songId, row.source, row.synced, row.content, row.fetchedAt))

    private fun LyricsEntity.cached() = CachedLyrics(songId, source, synced, content, fetchedAt)
}

/** The phone's [LyricsRepository], as it was always made: over Room's table, stamped with this version of Prism. */
fun LyricsRepository(
    http: OkHttpClient,
    dao: LyricsDao,
    ytm: YouTubeMusic,
    settings: () -> LyricsSettings,
): LyricsRepository {
    CoreWiring.install()
    return LyricsRepository(http, LyricsDaoCache(dao), ytm, settings).apply { appVersion = BuildConfig.VERSION_CODE }
}
