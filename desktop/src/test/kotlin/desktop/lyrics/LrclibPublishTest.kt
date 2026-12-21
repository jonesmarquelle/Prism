package desktop.lyrics

import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The desktop's LRCLIB publishing (B32), the phone's flow: a challenge, the proof-of-work solved here, then the publish
 * with its token and the six fields. Only ever against a fake server (an interceptor answering for `lrclib.test`): no
 * request leaves this computer. Made-up lines only.
 */
class LrclibPublishTest {
    private class Seen(val method: String, val path: String, val headers: okhttp3.Headers, val body: String, val type: String?)

    /** A fake LRCLIB: [challenge] answers request-challenge, [publish] answers publish; everything asked is kept. */
    private class FakeLrclib(
        val challenge: Pair<Int, String> = 200 to """{"prefix":"madeupprefix","target":"0fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"}""",
        val publish: Pair<Int, String> = 201 to "",
    ) : Interceptor {
        val seen = ArrayList<Seen>()
        override fun intercept(chain: Interceptor.Chain): Response {
            val req = chain.request()
            check(req.url.host == "lrclib.test") { "a request left for ${req.url.host}" }
            val body = req.body?.let { Buffer().also { b -> it.writeTo(b) }.readUtf8() }.orEmpty()
            seen += Seen(req.method, req.url.encodedPath, req.headers, body, req.body?.contentType()?.toString())
            val (code, text) = when (req.url.encodedPath) {
                "/api/request-challenge" -> challenge
                "/api/publish" -> publish
                else -> 404 to ""
            }
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("fake")
                .body(text.toResponseBody("application/json".toMediaType())).build()
        }
    }

    private fun publisher(fake: FakeLrclib) =
        LrclibPublisher(OkHttpClient.Builder().addInterceptor(fake).build(), baseUrl = "https://lrclib.test/", userAgent = "Prism-Desktop/test")

    private val lrc = "[00:01.00]A made-up first line\n[00:04.50]A made-up second line\n[00:09.25]And a made-up third"
    private val song = Song("vid1", "Made-up Song", listOf(ArtistRef("Made-up Artist"), ArtistRef("Guest")), AlbumRef("Made-up Album", "al1"), durationSec = 201)

    @Test fun payloadIsTheSixFieldsWithPlainLinesFromTheSynced() {
        val p = LrclibPayload.from(song, "  $lrc\n ", durationSecOverride = 203)
        assertEquals("Made-up Song", p.trackName)
        assertEquals("Made-up Artist", p.artistName)
        assertEquals("Made-up Album", p.albumName)
        assertEquals(203, p.duration)
        assertEquals(lrc, p.syncedLyrics)
        assertEquals("A made-up first line\nA made-up second line\nAnd a made-up third", p.plainLyrics)
        assertEquals(setOf("trackName", "artistName", "albumName", "duration", "plainLyrics", "syncedLyrics"), p.toJson().keys)
        assertEquals(201, LrclibPayload.from(song, lrc).duration)
    }

    @Test fun publishAsksForAChallengeSolvesItAndSendsTheTokenAndBody() = runBlocking {
        val fake = FakeLrclib()
        val steps = ArrayList<LrclibPublisher.Step>()
        val payload = LrclibPayload.from(song, lrc)
        val result = publisher(fake).publish(payload) { steps += it }

        assertEquals(LrclibPublisher.Result.Published, result)
        assertEquals(listOf("/api/request-challenge", "/api/publish"), fake.seen.map { it.path })
        assertTrue(fake.seen.all { it.method == "POST" && it.headers["User-Agent"] == "Prism-Desktop/test" })
        assertEquals("", fake.seen[0].body)

        val token = fake.seen[1].headers["X-Publish-Token"]!!
        val (prefix, nonce) = token.split(':')
        assertEquals("madeupprefix", prefix)
        val target = LrclibPow.hexToBytes("0fffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff")!!
        assertTrue("the nonce meets the target", LrclibPow.verifyNonce(LrclibPow.hash(prefix, nonce), target))
        // The smallest such nonce: none below it would do.
        for (n in 0 until nonce.toInt()) assertFalse(LrclibPow.verifyNonce(LrclibPow.hash(prefix, n.toString()), target))

        val body = Json.parseToJsonElement(fake.seen[1].body) as JsonObject
        assertEquals(payload.toJson(), body)
        assertEquals(201, body["duration"]!!.jsonPrimitive.int)
        assertTrue(fake.seen[1].type!!.startsWith("application/json"))

        assertEquals(LrclibPublisher.Step.RequestingChallenge, steps.first())
        assertEquals(LrclibPublisher.Step.Publishing, steps.last())
        assertTrue(steps.any { it is LrclibPublisher.Step.Solving })
    }

    @Test fun lrclibsOwnMessageComesBackWhenItRefuses() = runBlocking {
        val fake = FakeLrclib(publish = 400 to """{"code":400,"name":"IncorrectPublishToken","message":"The provided publish token is incorrect"}""")
        val result = publisher(fake).publish(LrclibPayload.from(song, lrc))
        assertEquals(LrclibPublisher.Result.Failed("The provided publish token is incorrect"), result)
    }

    @Test fun aBrokenChallengeFailsWithoutPublishing() = runBlocking {
        val fake = FakeLrclib(challenge = 200 to """{"prefix":"x"}""")
        val result = publisher(fake).publish(LrclibPayload.from(song, lrc))
        assertTrue(result is LrclibPublisher.Result.Failed)
        assertEquals(listOf("/api/request-challenge"), fake.seen.map { it.path })
        val down = FakeLrclib(challenge = 503 to "")
        assertEquals(LrclibPublisher.Result.Failed("HTTP 503"), publisher(down).publish(LrclibPayload.from(song, lrc)))
    }

    @Test fun missingTrackInformationSendsNothing() = runBlocking {
        val fake = FakeLrclib()
        val noLength = LrclibPayload.from(song.copy(durationSec = 0), lrc)
        assertFalse(noLength.canPublish)
        assertTrue(publisher(fake).publish(noLength) is LrclibPublisher.Result.Failed)
        assertTrue(fake.seen.isEmpty())
    }

    @Test fun proofOfWorkHelpers() {
        assertEquals(null, LrclibPow.hexToBytes("abc"))
        assertEquals(null, LrclibPow.hexToBytes("zz".repeat(32)))
        val max = ByteArray(32) { 0xFF.toByte() }
        val low = ByteArray(32).also { it[0] = 0x0F }
        assertTrue(LrclibPow.verifyNonce(low, max))
        assertFalse(LrclibPow.verifyNonce(max, low))
        assertTrue(LrclibPow.verifyNonce(low, low.copyOf()))
        assertFalse(LrclibPow.verifyNonce(ByteArray(31), max))
        // The real default is LRCLIB's own site; tests never reach it.
        assertEquals("https://lrclib.net", LrclibPublisher.DEFAULT_BASE_URL)
    }
}
