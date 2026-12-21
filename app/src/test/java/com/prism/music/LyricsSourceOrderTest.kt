package com.prism.music

import android.content.SharedPreferences
import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsPrefs
import com.prism.music.data.prefs.LyricsSource
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * #633 (I46): a saved/cached karaoke copy from a lower-ranked source (e.g. Bini) must not shadow a higher-ranked
 * source in [LyricsPrefs.order] (e.g. Better Lyrics). Explicit per-song picks ([LyricsRepository.choose]) still win,
 * and changing the order or turning "Prefer karaoke & synced lyrics" off is honoured.
 */
class LyricsSourceOrderTest {
    private val later = 2_000_000_000_000L
    private val song = Song("orderTest1", "Test Song", listOf(ArtistRef("Test Artist")), null, 200)

    private fun ttmlWordSynced(tag: String): String =
        """<tt xmlns="http://www.w3.org/ns/ttml" xmlns:itunes="http://music.apple.com/lyric-ttml-internal" itunes:timing="Word"><body dur="00:05.000"><div>""" +
            """<p begin="00:01.000" end="00:02.500"><span begin="00:01.000" end="00:01.800">$tag </span><span begin="00:01.800" end="00:02.500">one</span></p>""" +
            """<p begin="00:03.000" end="00:04.500"><span begin="00:03.000" end="00:03.800">$tag </span><span begin="00:03.800" end="00:04.500">two</span></p>""" +
            """</div></body></tt>"""

    private val biniTtml = ttmlWordSynced("Bini")
    private val appleTtml = ttmlWordSynced("Apple")
    private val lrcSynced = "[00:01.00]Lrc line one\n[00:03.00]Lrc line two"

    private val asked = CopyOnWriteArrayList<String>()
    private val rows = HashMap<String, LyricsEntity>()

    private fun ok(req: Request, body: String, code: Int = 200, mime: String = "application/json") =
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("OK")
            .body(body.toResponseBody(mime.toMediaType())).build()

    private fun escapeJson(s: String) = s.replace("\\", "\\\\").replace("\"", "\\\"")

    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        asked += req.url.host
        when (req.url.host) {
            "api.betterlyrics.org" -> ok(req, """{"ttml":"${escapeJson(appleTtml)}"}""")
            "lyrics-api.binimum.org" -> {
                if (req.url.encodedPath == "/doc.ttml") ok(req, biniTtml, mime = "application/xml")
                else ok(
                    req,
                    """{"results":[{"track_name":"Test Song","artist_name":"Test Artist","duration":200,"timing_type":"word","lyricsUrl":"https://lyrics-api.binimum.org/doc.ttml"}]}""",
                )
            }
            "lrclib.net" -> {
                if (req.url.encodedPath == "/api/get") {
                    ok(req, """{"trackName":"Test Song","artistName":"Test Artist","duration":200,"syncedLyrics":"${escapeJson(lrcSynced)}"}""")
                } else ok(req, "[]")
            }
            else -> ok(req, "{}", 404)
        }
    }).build()

    private val dao = object : LyricsDao {
        override suspend fun get(songId: String, source: String) = rows["$songId|$source"]
        override suspend fun put(e: LyricsEntity) { rows["${e.songId}|${e.source}"] = e }
        override suspend fun clearMisses() {}
        override suspend fun allFor(songId: String) = rows.values.filter { it.songId == songId && it.content.isNotEmpty() }
    }

    private class MemPrefs : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = map
        override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = map.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val ops = ArrayList<() -> Unit>()
            override fun putString(k: String, v: String?) = apply { ops += { if (v == null) map.remove(k) else map[k] = v } }
            override fun putStringSet(k: String, v: MutableSet<String>?) = this
            override fun putInt(k: String, v: Int) = apply { ops += { map[k] = v } }
            override fun putLong(k: String, v: Long) = apply { ops += { map[k] = v } }
            override fun putFloat(k: String, v: Float) = apply { ops += { map[k] = v } }
            override fun putBoolean(k: String, v: Boolean) = apply { ops += { map[k] = v } }
            override fun remove(k: String) = apply { ops += { map.remove(k) } }
            override fun clear() = apply { ops += { map.clear() } }
            override fun commit(): Boolean { ops.forEach { it() }; return true }
            override fun apply() { commit() }
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private var settings = AppSettings(
        preferSynced = true,
        lyrics = LyricsPrefs(order = listOf(LyricsSource.APPLE, LyricsSource.BINI, LyricsSource.LRCLIB)),
    )
    private val prefs = MemPrefs()
    private val repo = LyricsRepository(http, dao, YouTubeMusic(InnerTube(http, { settings })), { settings }).apply {
        choices = prefs.asStore()
    }

    @Test
    fun savedBiniKaraokeDoesNotShadowHigherRankedBetterLyrics() = runBlocking {
        // Bini karaoke already saved (from an earlier order or download); Better Lyrics is first in sourceOrder.
        rows["${song.id}|${LyricsSource.BINI.name}"] = LyricsEntity(song.id, LyricsSource.BINI.name, true, biniTtml, later)
        val got = repo.auto(song)!!
        assertEquals(LyricsSource.APPLE, got.source)
        assertTrue(got.wordSynced)
    }

    @Test
    fun changingSourceOrderIsHonoured() = runBlocking {
        // First order: Bini before Better Lyrics -> Bini wins and is cached.
        settings = settings.copy(lyrics = LyricsPrefs(order = listOf(LyricsSource.BINI, LyricsSource.APPLE)))
        assertEquals(LyricsSource.BINI, repo.auto(song)!!.source)

        // Listener moves Better Lyrics above Bini -> Better Lyrics must win now.
        settings = settings.copy(lyrics = LyricsPrefs(order = listOf(LyricsSource.APPLE, LyricsSource.BINI)))
        assertEquals(LyricsSource.APPLE, repo.auto(song)!!.source)

        // And moving Bini back first switches back to Bini.
        settings = settings.copy(lyrics = LyricsPrefs(order = listOf(LyricsSource.BINI, LyricsSource.APPLE)))
        assertEquals(LyricsSource.BINI, repo.auto(song)!!.source)
    }

    @Test
    fun preferSyncedOffHonoursSourceOrderOverSavedKaraoke() = runBlocking {
        rows["${song.id}|${LyricsSource.BINI.name}"] = LyricsEntity(song.id, LyricsSource.BINI.name, true, biniTtml, later)
        settings = AppSettings(
            preferSynced = false,
            lyrics = LyricsPrefs(order = listOf(LyricsSource.LRCLIB, LyricsSource.BINI)),
        )
        val got = repo.auto(song)!!
        assertEquals(LyricsSource.LRCLIB, got.source)
    }

    @Test
    fun preferSyncedOnStillPrefersWordSyncedOverLineSynced() = runBlocking {
        settings = AppSettings(
            preferSynced = true,
            lyrics = LyricsPrefs(order = listOf(LyricsSource.LRCLIB, LyricsSource.BINI)),
        )
        val got = repo.auto(song)!!
        assertEquals(LyricsSource.BINI, got.source)
        assertTrue(got.wordSynced)
    }

    @Test
    fun explicitUserChoiceStillWinsOverSourceOrder() = runBlocking {
        rows["${song.id}|${LyricsSource.APPLE.name}"] = LyricsEntity(song.id, LyricsSource.APPLE.name, true, appleTtml, later)
        rows["${song.id}|${LyricsSource.BINI.name}"] = LyricsEntity(song.id, LyricsSource.BINI.name, true, biniTtml, later)
        settings = AppSettings(
            preferSynced = true,
            lyrics = LyricsPrefs(order = listOf(LyricsSource.APPLE, LyricsSource.BINI)),
        )
        repo.choose(song, LyricsSource.BINI)
        val got = repo.auto(song)!!
        assertEquals(LyricsSource.BINI, got.source)
    }

    @Test
    fun savedKaraokeStillServesOffline() = runBlocking {
        rows["${song.id}|${LyricsSource.BINI.name}"] = LyricsEntity(song.id, LyricsSource.BINI.name, true, biniTtml, later)
        repo.online = { false }
        val got = repo.auto(song)!!
        assertEquals(LyricsSource.BINI, got.source)
        assertTrue("offline must not call network: $asked", asked.isEmpty())
    }
}
