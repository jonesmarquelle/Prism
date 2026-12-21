package desktop.services

import com.prism.music.data.lastfm.LastFm
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.signin.Protector
import desktop.test.TestSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Last.fm on the desktop against a made-up Last.fm (an interceptor): never the real one. */
class LastFmDesktopTest {
    private object FakeProtector : Protector {
        override fun protect(plain: ByteArray): ByteArray = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun unprotect(sealed: ByteArray): ByteArray = sealed.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    /** What the fake Last.fm was asked: each request's form fields. */
    private val calls = CopyOnWriteArrayList<Map<String, String>>()
    @Volatile private var offline = false
    @Volatile private var authorized = false

    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        if (offline) throw IOException("offline (test)")
        val form = Buffer().also { req.body?.writeTo(it) }.readUtf8().split('&').filter { it.isNotEmpty() }.associate {
            val (k, v) = it.split('=', limit = 2) + ""
            java.net.URLDecoder.decode(k, "UTF-8") to java.net.URLDecoder.decode(v, "UTF-8")
        }
        calls += form
        val body = when (form["method"]) {
            "auth.getToken" -> """{"token":"tok123"}"""
            "auth.getSession" -> if (authorized) """{"session":{"name":"mina","key":"SESSIONKEY-made-up","subscriber":0}}"""
                else """{"error":14,"message":"Unauthorized Token - This token has not been authorized"}"""
            "track.updateNowPlaying" -> """{"nowplaying":{}}"""
            "track.scrobble" -> """{"scrobbles":{"@attr":{"accepted":1,"ignored":0}}}"""
            else -> """{"error":3,"message":"Invalid Method"}"""
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @AfterTest fun end() = scope.cancel()

    private val dir: File = TestSettings.newDir()
    private var opened: String? = null

    private fun service(): DesktopLastFm {
        val ctx = SealedPrefsContext(File(dir, "accounts")) { FakeProtector }
        return DesktopLastFm(LastFm(ctx, http, scope, "KEY", "SECRET"), http, scope, "KEY", "SECRET", { opened = it; true }, pollMs = 20, timeoutMs = 5_000)
    }

    private fun waitFor(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 5_000
        while (!ok()) {
            check(System.currentTimeMillis() < until) { "timed out waiting for $what" }
            Thread.sleep(10)
        }
    }

    private val song = Song("v1", "Made-up Song", listOf(ArtistRef("Lumen Bay"), ArtistRef("Coastline")), AlbumRef("Made-up Album", "a1"), durationSec = 200)

    private fun connected(): DesktopLastFm {
        authorized = true
        return service().also { s ->
            s.connect()
            waitFor("connected") { s.client.user.value != null }
            calls.clear()
        }
    }

    @Test fun connectingOpensLastFmsPageAndWaitsForTheListener() {
        val s = service()
        assertNull(s.client.user.value)
        s.connect()
        waitFor("the page") { opened != null }
        assertEquals("https://www.last.fm/api/auth/?api_key=KEY&token=tok123", opened)
        assertEquals(DesktopLastFm.Connecting.WAITING, s.connecting.value)
        // The token call is signed with Prism's secret, as Last.fm asks.
        val tokenCall = calls.first { it["method"] == "auth.getToken" }
        assertEquals(LastFm.signature(mapOf("method" to "auth.getToken", "api_key" to "KEY"), "SECRET"), tokenCall["api_sig"])
        waitFor("a few polls") { calls.count { it["method"] == "auth.getSession" } >= 2 }
        assertNull(s.client.user.value)
        authorized = true
        waitFor("connected") { s.client.user.value == "mina" }
        waitFor("idle") { s.connecting.value == DesktopLastFm.Connecting.IDLE }
        assertEquals("tok123", calls.last { it["method"] == "auth.getSession" }["token"])
    }

    @Test fun theSessionIsSealedNeverInPlainFilesAndOutlivesARestart() {
        connected()
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        assertEquals(listOf("lastfm.bin"), files.map { it.name })
        files.forEach { assertFalse("SESSIONKEY" in it.readBytes().decodeToString(), "${it.name} holds the session in plain text") }
        // A new run reads it back (as the same Windows user), and signs with it.
        val again = service()
        assertEquals("mina", again.client.user.value)
        again.client.started(song)
        waitFor("now playing") { calls.any { it["method"] == "track.updateNowPlaying" } }
        assertEquals("SESSIONKEY-made-up", calls.first { it["method"] == "track.updateNowPlaying" }["sk"])
        // Another Windows user (the seal doesn't open): not connected, nothing read.
        val stranger = LastFm(SealedPrefsContext(File(dir, "accounts")) { object : Protector {
            override fun protect(plain: ByteArray) = plain
            override fun unprotect(sealed: ByteArray): ByteArray? = null
        } }, http, scope, "KEY", "SECRET")
        assertNull(stranger.user.value)
    }

    @Test fun halfTheSongIsAScrobbleOnceAndNowPlayingAsItStarts() {
        val s = connected()
        s.client.started(song)
        waitFor("now playing") { calls.any { it["method"] == "track.updateNowPlaying" } }
        val np = calls.first { it["method"] == "track.updateNowPlaying" }
        assertEquals("Lumen Bay, Coastline", np["artist"])
        assertEquals("Made-up Album", np["album"])
        assertEquals("200", np["duration"])
        s.client.heard(song, 99_000)
        Thread.sleep(100)
        assertTrue(calls.none { it["method"] == "track.scrobble" })
        s.client.heard(song, 1_000)
        waitFor("the scrobble") { calls.any { it["method"] == "track.scrobble" } }
        val sc = calls.first { it["method"] == "track.scrobble" }
        assertEquals("Made-up Song", sc["track[0]"])
        assertNotNull(sc["timestamp[0]"])
        // Heard on: still one scrobble for this play.
        s.client.heard(song, 100_000)
        Thread.sleep(100)
        assertEquals(1, calls.count { it["method"] == "track.scrobble" })
    }

    @Test fun aLongSongCountsAfterFourMinutesAndAShortOneNever() {
        val s = connected()
        val long = song.copy(id = "v2", durationSec = 20 * 60)
        s.client.started(long)
        s.client.heard(long, 4 * 60_000L)
        waitFor("the scrobble") { calls.any { it["method"] == "track.scrobble" } }
        calls.clear()
        val short = song.copy(id = "v3", durationSec = 25)
        s.client.started(short)
        s.client.heard(short, 25_000)
        Thread.sleep(150)
        assertTrue(calls.none { it["method"] == "track.scrobble" })
    }

    @Test fun offlineScrobblesWaitAndGoLater() = runBlocking {
        val s = connected()
        offline = true
        s.client.started(song)
        s.client.heard(song, 150_000)
        waitFor("waiting") { s.client.waiting.value == 1 }
        // Kept in the sealed file across a restart.
        assertEquals(1, service().client.waiting.value)
        offline = false
        s.client.flush()
        assertEquals(0, s.client.waiting.value)
        assertEquals(1, calls.count { it["method"] == "track.scrobble" })
    }

    @Test fun theFeedStartsEachListenAndCountsOnlyWhatIsHeard() {
        val started = mutableListOf<String>()
        val heard = mutableListOf<Pair<String, Long>>()
        var t = 0L
        var paused = false
        val feed = ScrobbleFeed({ started += it.id }, { s, ms -> heard += s.id to ms }, { paused }, { t })
        val q = listOf(song, song.copy(id = "v2"))
        feed.onState(PlayerState(queue = q, index = 0, playing = true, playKey = 1))
        t = 10_000
        feed.onState(PlayerState(queue = q, index = 0, playing = true, playKey = 1, buffering = true))
        t = 15_000 // waiting for data: not heard
        feed.onState(PlayerState(queue = q, index = 0, playing = true, playKey = 1))
        t = 20_000
        feed.onState(PlayerState(queue = q, index = 0, playing = false, playKey = 1))
        t = 50_000 // paused: not heard
        // The same song again (Repeat one): a new listen.
        feed.onState(PlayerState(queue = q, index = 0, playing = true, playKey = 2))
        t = 53_000
        feed.onState(PlayerState(queue = q, index = 1, playing = true, playKey = 3))
        assertEquals(listOf("v1", "v1", "v2"), started)
        assertEquals(listOf("v1" to 10_000L, "v1" to 5_000L, "v1" to 3_000L), heard)
        // History paused: no "now playing", nothing heard (the phone's private stretch).
        paused = true
        t = 60_000
        feed.onState(PlayerState(queue = q, index = 0, playing = true, playKey = 4))
        assertEquals(3, started.size)
        assertEquals(3, heard.size)
    }

    @Test fun aBuildWithoutPrismsKeyHasNoLastFm() {
        val s = DesktopServices.create(TestSettings.newDir(), http, scope, { com.prism.music.data.prefs.AppSettings() }, keys = "" to "", pipes = { null })
        assertNull(s.lastFm)
        assertFalse("lastfm_flush" in s.jobs.names)
        s.close()
        val withKey = DesktopServices.create(TestSettings.newDir(), http, scope, { com.prism.music.data.prefs.AppSettings() }, keys = "K" to "S", protector = { FakeProtector }, pipes = { null })
        assertNotNull(withKey.lastFm)
        assertTrue("lastfm_flush" in withKey.jobs.names)
        withKey.close()
    }
}
