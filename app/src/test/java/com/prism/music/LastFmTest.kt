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
}
