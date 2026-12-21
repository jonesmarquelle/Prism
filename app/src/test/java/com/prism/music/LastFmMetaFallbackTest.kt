package com.prism.music

import com.prism.music.data.db.GenreEntity
import com.prism.music.data.db.MetaDao
import com.prism.music.data.db.MotionArtEntity
import com.prism.music.data.meta.MetaRepository
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * Error 33 (Pro Required) on Last.fm `artist.gettoptags`: MetaRepository must fall back quietly to Deezer,
 * log once, and stop calling Last.fm for subsequent artists (both HTTP 200 and HTTP 403 error bodies).
 */
class LastFmMetaFallbackTest {
    private fun fakeDao() = object : MetaDao {
        val g = Collections.synchronizedMap(HashMap<String, GenreEntity>())
        override suspend fun genre(key: String) = g[key]
        override suspend fun genres(keys: List<String>) = keys.mapNotNull { g[it] }
        override suspend fun putGenre(e: GenreEntity) { g[e.key] = e }
        override suspend fun clearGenresBefore(before: Long) {}
        override suspend fun motion(key: String): MotionArtEntity? = null
        override suspend fun putMotion(e: MotionArtEntity) {}
    }

    private fun stubHttp(lastFmHttpCode: Int, lastFmCalls: AtomicInteger): OkHttpClient =
        OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val (code, json) = when {
                url.host == "ws.audioscrobbler.com" -> {
                    lastFmCalls.incrementAndGet()
                    lastFmHttpCode to """{"error":33,"message":"Pro Required - The owner of this API key must have an active Pro subscription to call this method"}"""
                }
                url.host == "api.deezer.com" && url.encodedPath == "/search/artist" -> {
                    val q = url.queryParameter("q").orEmpty()
                    200 to """{"data":[{"id":"42","name":"$q","nb_fan":100000}]}"""
                }
                url.host == "api.deezer.com" && url.encodedPath == "/artist/42/albums" -> {
                    // 2 Pop albums (weight 4) + 2 Rock albums (weight 4): primary=Pop -> extra=["Rock"].
                    200 to """{"data":[
                        {"genre_id":132,"record_type":"album"},
                        {"genre_id":132,"record_type":"album"},
                        {"genre_id":152,"record_type":"album"},
                        {"genre_id":152,"record_type":"album"}
                    ]}"""
                }
                else -> 404 to "{}"
            }
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Forbidden")
                .body(json.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

    @Test fun http200Error33FallsBackToDeezerAndStopsCallingLastFm() = runBlocking {
        val dao = fakeDao()
        val lastFmCalls = AtomicInteger(0)
        val traces = Collections.synchronizedList(ArrayList<String>())
        val meta = MetaRepository(stubHttp(200, lastFmCalls), dao, lastFmKey = "test-key").apply { trace = { traces += it } }

        val first = meta.artistExtraGenres("Artist One", "Pop")
        val second = meta.artistExtraGenres("Artist Two", "Pop")

        assertEquals("first artist falls back to Deezer instead of empty", listOf("Rock"), first)
        assertEquals("second artist falls back to Deezer", listOf("Rock"), second)
        assertEquals("Last.fm called once, then permanently skipped", 1, lastFmCalls.get())
        assertEquals("logged once", 1, traces.count { "error 33" in it })

        // Persisted in MetaDao across restarts: a fresh MetaRepository with the same key does not call Last.fm again.
        val meta2 = MetaRepository(stubHttp(200, lastFmCalls), dao, lastFmKey = "test-key")
        val third = meta2.artistExtraGenres("Artist Three", "Pop")
        assertEquals(listOf("Rock"), third)
        assertEquals("persisted Pro-required state avoids hammering after restart", 1, lastFmCalls.get())

        // A different API key (e.g. a future Pro key) is not blocked by the old key's cached error 33.
        val metaNewKey = MetaRepository(stubHttp(200, lastFmCalls), dao, lastFmKey = "other-key")
        metaNewKey.artistExtraGenres("Artist Four", "Pop")
        assertEquals("new key tries once", 2, lastFmCalls.get())
    }

    // I339 review: a mark older than a week is asked again (as love's), in case Prism's key gets Pro.
    @Test fun aWeekOldProMarkIsAskedAgain() = runBlocking {
        val dao = fakeDao()
        val week = com.prism.music.data.lastfm.LastFm.PRO_RETRY_MS
        dao.putGenre(GenreEntity("lastfm:pro_required", com.prism.music.data.lastfm.LastFm.keyHash("test-key"), System.currentTimeMillis() - week - 60_000))
        val lastFmCalls = AtomicInteger(0)
        MetaRepository(stubHttp(200, lastFmCalls), dao, lastFmKey = "test-key").artistExtraGenres("Artist One", "Pop")
        assertEquals("an old mark doesn't stop the call", 1, lastFmCalls.get())
        // A fresh one (just written by that call) does.
        MetaRepository(stubHttp(200, lastFmCalls), dao, lastFmKey = "test-key").artistExtraGenres("Artist Two", "Pop")
        assertEquals(1, lastFmCalls.get())
    }

    @Test fun http403Error33FallsBackToDeezerAndStopsCallingLastFm() = runBlocking {
        val dao = fakeDao()
        val lastFmCalls = AtomicInteger(0)
        val traces = Collections.synchronizedList(ArrayList<String>())
        val meta = MetaRepository(stubHttp(403, lastFmCalls), dao, lastFmKey = "test-key").apply { trace = { traces += it } }

        val first = meta.artistExtraGenres("Artist One", "Pop")
        val second = meta.artistExtraGenres("Artist Two", "Pop")

        assertEquals(listOf("Rock"), first)
        assertEquals(listOf("Rock"), second)
        assertEquals("Last.fm called once on HTTP 403 error 33, then skipped", 1, lastFmCalls.get())
        assertTrue("logged once", traces.count { "error 33" in it } == 1)
    }
}
