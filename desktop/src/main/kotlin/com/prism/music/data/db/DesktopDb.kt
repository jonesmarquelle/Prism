package com.prism.music.data.db

/** The lyric cache kept in memory, for checks that must leave no file behind (the app uses the database's). */
class MemoryLyricsDao : LyricsDao {
    private val rows = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, LyricsEntity>()
    override suspend fun get(songId: String, source: String) = rows[songId to source]
    override suspend fun allFor(songId: String) = rows.values.filter { it.songId == songId && it.content.isNotEmpty() }
    override suspend fun put(e: LyricsEntity) { rows[e.songId to e.source] = e }
}
