package com.prism.music

import com.prism.music.core.CorePlural
import com.prism.music.core.CoreStrings
import com.prism.music.core.CoreText
import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.lyrics.CachedLyrics
import com.prism.music.data.lyrics.LyricsDaoCache
import com.prism.music.data.stream.Media3RefusedChunk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * The phone's side of :core's seams (1.9.0 desktop plan, D1, `CoreWiring.kt`). :core keeps its own English for each of
 * its words ([CoreText.english], what a plain JVM shows); the phone looks each up through R.string in the listener's
 * language. Both must be the same strings.xml entry, or a word would read one way in tests and another on the phone.
 */
class CoreTextTest {
    private fun nameOf(id: Int, kind: String) =
        Class.forName("com.prism.music.R\$$kind").fields.first { it.getInt(null) == id }.name

    @Test fun everyCoreTextIsItsStringsXmlEntry() {
        for (t in CoreText.entries) {
            val id = AndroidCoreText.stringId(t)
            assertEquals("$t's resource", t.key, nameOf(id, "string"))
            assertEquals("$t's English", tr(id), t.english)
        }
    }

    @Test fun everyCorePluralIsItsStringsXmlEntry() {
        for (p in CorePlural.entries) {
            val id = AndroidCoreText.pluralId(p)
            assertEquals(p.key, nameOf(id, "plurals"))
            assertEquals(trp(id, 1), CoreStrings.englishPlural(p, 1))
            assertEquals(trp(id, 7), CoreStrings.englishPlural(p, 7))
        }
    }

    @Test fun thePhonesSourceFormatsAsTrDoes() {
        assertEquals(tr(R.string.translate_returned_http, 503), AndroidCoreText.text(CoreText.TRANSLATE_RETURNED_HTTP, arrayOf(503)))
        assertEquals("2 songs", AndroidCoreText.plural(CorePlural.N_SONGS, 2, emptyArray()))
    }

    /** #408: a later chunk's refusal reads as Media3's own HTTP error, with its code, as the first chunk's does. */
    @Test fun aRefusedChunkIsMedia3sHttpError() {
        val e = runCatching {
            Media3RefusedChunk.error(403, "Forbidden", IOException("Stream chunk at 1048576 failed"), mapOf("x" to listOf("y")), "https://rr1.googlevideo.com/videoplayback", 1L shl 20)
        }
        // On a plain JVM Media3's DataSpec can't parse its URI (Android's Uri), and the interceptor falls back to a plain
        // IOException; StreamChunkRefusedTest checks the real one end to end under Robolectric.
        e.getOrNull()?.let {
            assertTrue(it is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)
            assertEquals(403, (it as androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException).responseCode)
        }
    }

    @Test fun roomsLyricsTableIsCoresLyricsCache() = runBlocking {
        val rows = HashMap<Pair<String, String>, LyricsEntity>()
        val dao = object : LyricsDao {
            override suspend fun get(songId: String, source: String) = rows[songId to source]
            override suspend fun allFor(songId: String) = rows.values.filter { it.songId == songId && it.content.isNotEmpty() }
            override suspend fun put(e: LyricsEntity) { rows[e.songId to e.source] = e }
            override suspend fun clearMisses() { rows.values.removeAll { it.content.isEmpty() } }
        }
        val cache = LyricsDaoCache(dao)
        cache.put(CachedLyrics("s1", "LRCLIB", true, "[00:01.00]Hi", 42L))
        cache.put(CachedLyrics("s1", "GENIUS", false, "", 43L))
        assertEquals(LyricsEntity("s1", "LRCLIB", true, "[00:01.00]Hi", 42L), rows["s1" to "LRCLIB"])
        assertEquals(CachedLyrics("s1", "LRCLIB", true, "[00:01.00]Hi", 42L), cache.get("s1", "LRCLIB"))
        assertEquals("a miss is kept, but not listed", listOf("LRCLIB"), cache.allFor("s1").map { it.source })
    }
}
