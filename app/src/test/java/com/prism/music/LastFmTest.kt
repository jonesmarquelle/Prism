package com.prism.music

import android.content.Context
import com.prism.music.data.lastfm.LastFm
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Q9 (#133), C6 (I190) & C8 (I172): Last.fm request signing, error JSON parsing, and error-33 love handling. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LastFmTest {
    @Test fun signatureFollowsLastFmsRule() {
        // Every parameter but format and callback, sorted by name, "name" + "value" joined, then the secret, MD5.
        val params = mapOf("method" to "auth.getSession", "api_key" to "xxx", "token" to "yyy", "format" to "json")
        val expected = java.security.MessageDigest.getInstance("MD5")
            .digest("api_keyxxxmethodauth.getSessiontokenyyysecret".toByteArray()).joinToString("") { "%02x".format(it) }
        assertEquals(expected, LastFm.signature(params, "secret"))
        // Batches use bracketed names, sorted as text: artist[0] before artist[1] before method.
        val batch = mapOf("method" to "track.scrobble", "artist[1]" to "B", "artist[0]" to "A", "api_key" to "k")
        val text = "api_keykartist[0]Aartist[1]Bmethodtrack.scrobbles"
        assertEquals(java.security.MessageDigest.getInstance("MD5").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }, LastFm.signature(batch, "s"))
    }

    @Test fun error33MarksLoveUnavailableOnceWithNoRetryLoop() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("lastfm", Context.MODE_PRIVATE).edit()
            .clear()
            .putString("user", "alice")
            .putString("session", "sess_key")
            .putBoolean("love", true)
            .commit()

        val calls = AtomicInteger(0)
        val firstCallDone = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            val body = """{"error":33,"message":"This feature is only available to Last.fm Pro subscribers"}"""
                .toResponseBody("application/json".toMediaType())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(403)
                .message("Forbidden")
                .body(body)
                .build()
                .also { firstCallDone.countDown() }
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val lfm = LastFm(ctx, http, scope, apiKey = "k", apiSecret = "s")
            assertFalse(lfm.loveUnavailable.value)

            val song = Song("id1", "Track 1", listOf(ArtistRef("Artist 1")), null, 180)
            lfm.liked(song, liked = true)
            assertTrue("first track.love request ran", firstCallDone.await(5, TimeUnit.SECONDS))
            // Wait briefly for coroutine onFailure handler to mark loveUnavailable.
            val deadline = System.currentTimeMillis() + 5_000
            while (!lfm.loveUnavailable.value && System.currentTimeMillis() < deadline) Thread.sleep(10)

            assertTrue("error 33 marks love unavailable", lfm.loveUnavailable.value)
            assertEquals(1, calls.get())

            // Subsequent likes/unlikes do not hit the network again.
            lfm.liked(song, liked = false)
            lfm.liked(Song("id2", "Track 2", listOf(ArtistRef("Artist 2")), null, 200), liked = true)
            assertEquals("no retry loop after error 33", 1, calls.get())

            // Persisted across restarts.
            val lfm2 = LastFm(ctx, http, scope, apiKey = "k", apiSecret = "s")
            assertTrue("persisted loveUnavailable", lfm2.loveUnavailable.value)
            lfm2.liked(song, liked = true)
            assertEquals(1, calls.get())

            // A week later love is tried once more (the listener may have taken Pro since): not off for good.
            ctx.getSharedPreferences("lastfm", Context.MODE_PRIVATE).edit()
                .putLong("love_unavailable_at", System.currentTimeMillis() - 8L * 24 * 60 * 60_000).commit()
            val lfm3 = LastFm(ctx, http, scope, apiKey = "k", apiSecret = "s")
            assertFalse("a week on, love is tried again", lfm3.loveUnavailable.value)
            lfm3.liked(song, liked = true)
            val retryBy = System.currentTimeMillis() + 5_000
            while (calls.get() < 2 && System.currentTimeMillis() < retryBy) Thread.sleep(10)
            assertEquals(2, calls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test fun anOddErrorAnswerIsNotAnErrorCodeAndNeverThrows() {
        assertEquals(null, LastFm.parseError("""{"error":{"code":6},"message":["x"]}"""))
        assertEquals(6 to "error", LastFm.parseError("""{"error":6,"message":{"text":"x"}}"""))
        assertEquals(null, LastFm.parseError("""{"recenttracks":{"track":[]}}"""))
    }

    @Test fun recentTracksPagePreservesLastFmErrorCodeOnHttpError() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("lastfm", Context.MODE_PRIVATE).edit()
            .clear()
            .putString("user", "alice")
            .putString("session", "sess_key")
            .commit()

        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val body = """{"error":17,"message":"Login: User required to be logged in"}"""
                .toResponseBody("application/json".toMediaType())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(403)
                .message("Forbidden")
                .body(body)
                .build()
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val lfm = LastFm(ctx, http, scope, apiKey = "k", apiSecret = "s")
            try {
                lfm.recentTracksPage(1, 2)
                fail("expected LastFmError")
            } catch (e: LastFm.LastFmError) {
                assertEquals(17, e.code)
                assertEquals("Login: User required to be logged in", e.apiMessage)
            }
        } finally {
            scope.cancel()
        }
    }

    // I339 review: the mark expires like love's, so a key that gets Pro (or Last.fm opening the call again) is noticed.
    @Test fun error33OnRecentTracksIsAskedAgainAfterAWeek() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val prefs = ctx.getSharedPreferences("lastfm", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("user", "alice").putString("session", "sess_key").commit()
        val calls = AtomicInteger(0)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(403).message("Forbidden")
                .body("""{"error":33,"message":"Pro Required"}""".toResponseBody("application/json".toMediaType())).build()
        }.build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val lfm = LastFm(ctx, http, scope, apiKey = "week-key", apiSecret = "s")
            runCatching { lfm.recentTracksPage(1, 2) }
            assertTrue(lfm.historyUnavailable.value)
            assertEquals(1, calls.get())
            // Eight days later.
            prefs.edit().putLong("history_pro_at", System.currentTimeMillis() - 8L * 24 * 60 * 60_000).commit()
            assertFalse("a week-old mark doesn't hold at start", LastFm(ctx, http, scope, apiKey = "week-key", apiSecret = "s").historyUnavailable.value)
            runCatching { lfm.recentTracksPage(1, 2) }
            assertEquals("a week-old mark lets the running copy ask again", 2, calls.get())
            assertTrue("and marks it afresh", lfm.historyUnavailable.value)
        } finally {
            scope.cancel()
        }
    }

    @Test fun error33OnRecentTracksParsedForHttp200AndHttp403AndStopsHammering() = runBlocking {
        for (httpCode in listOf(200, 403)) {
            val ctx = RuntimeEnvironment.getApplication()
            ctx.getSharedPreferences("lastfm", Context.MODE_PRIVATE).edit()
                .clear()
                .putString("user", "alice")
                .putString("session", "sess_key")
                .commit()

            val calls = AtomicInteger(0)
            val http = OkHttpClient.Builder().addInterceptor { chain ->
                calls.incrementAndGet()
                val body = """{"error":33,"message":"Pro Required - The owner of this API key must have an active Pro subscription to call this method"}"""
                    .toResponseBody("application/json".toMediaType())
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(httpCode)
                    .message(if (httpCode == 200) "OK" else "Forbidden")
                    .body(body)
                    .build()
            }.build()

            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val lfm = LastFm(ctx, http, scope, apiKey = "key-$httpCode", apiSecret = "s")
                assertFalse(lfm.historyUnavailable.value)

                try {
                    lfm.recentTracksPage(1, 2)
                    fail("expected LastFmError(33) on HTTP $httpCode")
                } catch (e: LastFm.LastFmError) {
                    assertEquals(LastFm.ERROR_PRO_REQUIRED, e.code)
                }
                assertTrue("HTTP $httpCode error 33 marks history unavailable", lfm.historyUnavailable.value)
                assertEquals(1, calls.get())

                // Subsequent calls fail immediately without hitting the network.
                try {
                    lfm.recentTracksPage(1, 2)
                    fail("expected cached LastFmError(33)")
                } catch (e: LastFm.LastFmError) {
                    assertEquals(LastFm.ERROR_PRO_REQUIRED, e.code)
                }
                assertEquals("no hammering after error 33 on HTTP $httpCode", 1, calls.get())

                // Persisted across restarts for the same key.
                val lfm2 = LastFm(ctx, http, scope, apiKey = "key-$httpCode", apiSecret = "s")
                assertTrue(lfm2.historyUnavailable.value)
                try {
                    lfm2.recentTracksPage(1, 2)
                    fail("expected persisted LastFmError(33)")
                } catch (e: LastFm.LastFmError) {
                    assertEquals(LastFm.ERROR_PRO_REQUIRED, e.code)
                }
                assertEquals(1, calls.get())

                // A different API key is not blocked by the old key's flag.
                val lfmNewKey = LastFm(ctx, http, scope, apiKey = "other-key-$httpCode", apiSecret = "s")
                assertFalse(lfmNewKey.historyUnavailable.value)
            } finally {
                scope.cancel()
            }
        }
    }

    @Test fun error33OnLoveWithHttp200MarksLoveUnavailable() {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("lastfm", Context.MODE_PRIVATE).edit()
            .clear()
            .putString("user", "alice")
            .putString("session", "sess_key")
            .putBoolean("love", true)
            .commit()

        val calls = AtomicInteger(0)
        val firstCallDone = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            calls.incrementAndGet()
            val body = """{"error":33,"message":"Pro Required - The owner of this API key must have an active Pro subscription to call this method"}"""
                .toResponseBody("application/json".toMediaType())
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(body)
                .build()
                .also { firstCallDone.countDown() }
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val lfm = LastFm(ctx, http, scope, apiKey = "k", apiSecret = "s")
            val song = Song("id1", "Track 1", listOf(ArtistRef("Artist 1")), null, 180)
            lfm.liked(song, liked = true)
            assertTrue(firstCallDone.await(5, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 5_000
            while (!lfm.loveUnavailable.value && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertTrue("HTTP 200 error 33 marks love unavailable", lfm.loveUnavailable.value)
            lfm.liked(song, liked = false)
            assertEquals("no retry after HTTP 200 error 33", 1, calls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test fun scrobbleAndNowPlayingKeepWorkingAfterError33() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        ctx.getSharedPreferences("lastfm", Context.MODE_PRIVATE).edit()
            .clear()
            .putString("user", "alice")
            .putString("session", "sess_key")
            .putBoolean("scrobble", true)
            .putBoolean("love", true)
            .commit()

        val methods = java.util.Collections.synchronizedList(ArrayList<String>())
        val nowPlayingDone = CountDownLatch(1)
        val scrobbleDone = CountDownLatch(1)
        val loveDone = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            val method = req.url.queryParameter("method") ?: run {
                val buf = okio.Buffer()
                req.body?.writeTo(buf)
                buf.readUtf8().split('&').firstNotNullOfOrNull { part ->
                    val kv = part.split('=', limit = 2)
                    if (kv.size == 2 && kv[0] == "method") java.net.URLDecoder.decode(kv[1], "UTF-8") else null
                }
            }.orEmpty()
            methods += method
            val (code, json) = when (method) {
                "user.getrecenttracks", "track.love" -> {
                    if (method == "track.love") loveDone.countDown()
                    403 to """{"error":33,"message":"Pro Required - The owner of this API key must have an active Pro subscription to call this method"}"""
                }
                "track.updateNowPlaying" -> {
                    nowPlayingDone.countDown()
                    200 to """{"nowplaying":{"track":{"#text":"Track 1"}}}"""
                }
                "track.scrobble" -> {
                    scrobbleDone.countDown()
                    200 to """{"scrobbles":{"@attr":{"accepted":1,"ignored":0}}}"""
                }
                else -> 200 to "{}"
            }
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Forbidden")
                .body(json.toResponseBody("application/json".toMediaType()))
                .build()
        }.build()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val lfm = LastFm(ctx, http, scope, apiKey = "k", apiSecret = "s")
            val song = Song("id1", "Track 1", listOf(ArtistRef("Artist 1")), null, 180)

            // Trigger error 33 on both history import and love.
            runCatching { lfm.recentTracksPage(1, 2) }
            lfm.liked(song, liked = true)
            assertTrue(loveDone.await(5, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 5_000
            while (!lfm.loveUnavailable.value && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertTrue(lfm.historyUnavailable.value)
            assertTrue(lfm.loveUnavailable.value)

            // Scrobbling and now playing continue working untouched.
            lfm.started(song)
            assertTrue("track.updateNowPlaying sent", nowPlayingDone.await(5, TimeUnit.SECONDS))
            lfm.heard(song, 95_000L)
            assertTrue("track.scrobble sent", scrobbleDone.await(5, TimeUnit.SECONDS))
            lfm.flush()
            assertEquals("scrobble queue drained cleanly", 0, lfm.waiting.value)
            assertTrue("now playing called", "track.updateNowPlaying" in methods)
            assertTrue("scrobble called", "track.scrobble" in methods)
        } finally {
            scope.cancel()
        }
    }
}
