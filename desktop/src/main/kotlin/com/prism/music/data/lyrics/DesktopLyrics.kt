package com.prism.music.data.lyrics

import com.prism.music.data.db.LyricsDao
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.prefs.LyricsSettings
import desktop.core.DaoLyricsCache
import desktop.core.DesktopCore
import okhttp3.OkHttpClient

/**
 * The desktop's [LyricsRepository], made as before the :core move (same arguments): over the database's `lyrics` table
 * ([DaoLyricsCache]), stamped with this version of Prism.
 */
fun LyricsRepository(http: OkHttpClient, dao: LyricsDao, ytm: YouTubeMusic, settings: () -> LyricsSettings): LyricsRepository {
    DesktopCore.install()
    return LyricsRepository(http, DaoLyricsCache(dao), ytm, settings).apply { appVersion = com.prism.music.BuildConfig.VERSION_CODE }
}
