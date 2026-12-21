package com.prism.music.data.db

/**
 * What a song's saved lyrics are at, without reading them (I122): how many rows, and the newest one's time. The rows of
 * the phone's `LyricsStampDao.all()` (Room reads them into this class); [com.prism.music.data.lyrics.LyricsRepository]
 * compares them with what it worked a song's lyric level out from.
 */
data class LyricsStamp(val songId: String, val rowCount: Int, val latest: Long)
