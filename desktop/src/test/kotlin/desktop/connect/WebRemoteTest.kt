package desktop.connect

import com.prism.music.connect.RemoteAuth
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.PlayerState
import desktop.player.RepeatMode
import desktop.ui.debug.FakePlayer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import java.util.concurrent.TimeUnit

/**
 * B38: the phone's web remote (its server, pairing and page) driving the desktop's player, over real HTTP on 127.0.0.1.
 * The player is the fake one (no sound), its volume 0.
 */
class WebRemoteTest {
    private val songs = listOf(
        Song("aaaaaaaaaaa", "First made-up song", listOf(ArtistRef("Test Artist")), durationSec = 180),
        Song("bbbbbbbbbbb", "Second made-up song", listOf(ArtistRef("Test Artist")), durationSec = 200),
        Song("ccccccccccc", "Third made-up song", listOf(ArtistRef("Test Artist")), durationSec = 220),
    )
    private val player = FakePlayer(PlayerState(queue = songs, index = 0, volume = 0f))
    private lateinit var dir: File
    private lateinit var remote: WebRemoteDesktop
    private val http = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
    private val json = Json { ignoreUnknownKeys = true }
    private var base = ""

    @Before fun setUp() {
        dir = Files.createTempDirectory("prism-remote").toFile()
        remote = WebRemoteDesktop(
            player, RemoteBrowsersFile(File(dir, "connect-remote.json")), { "Prism on TESTPC" },
            searchSongs = { q -> songs.filter { it.title.contains(q, ignoreCase = true) } },
            port = 0, wrongDelayMs = 0,
        )
        assertTrue(remote.start())
        base = "http://127.0.0.1:${remote.port}"
    }

    @After fun tearDown() {
        remote.stop()
        dir.deleteRecursively()
    }

    private fun get(path: String, cookie: String? = null) = http.newCall(
        Request.Builder().url(base + path).apply { cookie?.let { header("Cookie", it) } }.build(),
    ).execute()

    private fun post(path: String, body: String, cookie: String? = null, header: Boolean = true) = http.newCall(
        Request.Builder().url(base + path).post(body.toRequestBody("application/json".toMediaType()))
            .apply { cookie?.let { header("Cookie", it) }; if (header) header("X-Prism", "1") }.build(),
    ).execute()

    private fun pair(code: String = remote.auth.code): String? = post("/api/pair", """{"code":"$code","name":"Test browser"}""").use { r ->
        if (r.code != 200) null else r.header("Set-Cookie")!!.substringBefore(';')
    }

    @Test
    fun nothingButTheHelloAndThePageWithoutPairing() {
        get("/api/hello").use { r ->
            val o = json.parseToJsonElement(r.body.string()).jsonObject
            assertFalse(o["paired"]!!.jsonPrimitive.boolean)
            assertEquals("Prism on TESTPC", o["name"]!!.jsonPrimitive.content)
        }
        assertEquals(401, get("/api/state").use { it.code })
        assertEquals(401, post("/api/control", """{"action":"pause"}""").use { it.code })
        get("/").use { r -> assertEquals(200, r.code); assertTrue(r.body.string().contains("Prism Remote")) }
        assertEquals(200, get("/remote.js").use { it.code })
        assertEquals(404, get("/..%2Fstrings.xml").use { it.code })
    }

    @Test
    fun aRightCodePairsOneBrowserAndIsThenUsedUp() {
        val code = remote.auth.code
        val cookie = pair(code)
        assertNotNull(cookie)
        assertEquals(1, remote.auth.browsers().size)
        assertEquals("Test browser", remote.auth.browsers().single().name)
        // A code is good for one browser; only the key's hash is kept on disk.
        assertNull(pair(code))
        val stored = File(dir, "connect-remote.json").readText()
        assertFalse(stored.contains(cookie!!.substringAfter('=')))
        assertTrue(stored.contains(RemoteAuth.hash(cookie.substringAfter('='))))
        // Remembered after a restart (the same file).
        val again = RemoteAuth(RemoteBrowsersFile(File(dir, "connect-remote.json")))
        assertNotNull(again.check(cookie.substringAfter('=')))
    }

    @Test
    fun wrongCodesAreLockedOutAndChangesNeedTheHeader() {
        val code = remote.auth.code
        val wrong = if (code == "123456") "654321" else "123456"
        repeat(RemoteAuth.PER_ADDRESS) { assertEquals(403, post("/api/pair", """{"code":"$wrong"}""").use { it.code }) }
        post("/api/pair", """{"code":"$code"}""").use { r -> assertEquals(429, r.code) }
        assertTrue(remote.auth.browsers().isEmpty())
        // A page elsewhere can't post here without the header (it would have to ask first, and isn't answered).
        assertEquals(403, post("/api/pair", """{"code":"$code"}""", header = false).use { it.code })
    }

    @Test
    fun aPageThatNamesThisComputerByAnotherNameIsTurnedAway() {
        Socket(InetAddress.getLoopbackAddress(), remote.port).use { s ->
            s.getOutputStream().write("GET /api/hello HTTP/1.1\r\nHost: evil.example.com\r\nConnection: close\r\n\r\n".toByteArray())
            assertTrue(s.getInputStream().bufferedReader().readLine().contains("403"))
        }
    }

    @Test
    fun aPairedBrowserSeesAndDrivesThePlayer() {
        val cookie = pair()!!
        val state = json.parseToJsonElement(get("/api/state", cookie).use { it.body.string() }).jsonObject
        assertEquals("First made-up song", state["song"]!!.jsonObject["title"]!!.jsonPrimitive.content)
        assertEquals(0, state["volume"]!!.jsonPrimitive.int)
        assertEquals("This computer", state["output"]!!.jsonPrimitive.content)
        assertEquals(listOf("now", "next", "next"), state["queue"]!!.jsonArray.map { it.jsonObject["at"]!!.jsonPrimitive.content })

        assertEquals(403, post("/api/control", """{"action":"play"}""", cookie, header = false).use { it.code })
        assertEquals(200, post("/api/control", """{"action":"play"}""", cookie).use { it.code })
        assertTrue(player.state.value.playing)
        assertEquals(200, post("/api/control", """{"action":"toggle"}""", cookie).use { it.code })
        assertFalse(player.state.value.playing)
        post("/api/control", """{"action":"next"}""", cookie).close()
        assertEquals(1, player.state.value.index)
        post("/api/control", """{"action":"repeat"}""", cookie).close()
        assertEquals(RepeatMode.ALL, player.state.value.repeat)
        post("/api/control", """{"action":"volume","value":0}""", cookie).close()
        assertEquals(0f, player.state.value.volume)
        assertEquals(409, post("/api/control", """{"action":"explode"}""", cookie).use { it.code })

        // The song playing can't be removed from the page; others can, and moved.
        assertEquals(409, post("/api/queue", """{"action":"remove","index":1}""", cookie).use { it.code })
        assertEquals(200, post("/api/queue", """{"action":"jump","index":2}""", cookie).use { it.code })
        assertEquals(2, player.state.value.index)
        assertEquals(409, post("/api/queue", """{"action":"move","index":0,"to":9}""", cookie).use { it.code })

        val found = json.parseToJsonElement(get("/api/search?q=second", cookie).use { it.body.string() }).jsonObject["songs"]!!.jsonArray
        assertEquals(1, found.size)
        assertEquals(200, post("/api/play", """{"song":${found[0]},"mode":"next"}""", cookie).use { it.code })
        assertEquals("bbbbbbbbbbb", player.state.value.queue[player.state.value.index + 1].id)
        // A song that isn't a YouTube id isn't played.
        assertEquals(409, post("/api/play", """{"song":{"id":"../../x","title":"x"},"mode":"now"}""", cookie).use { it.code })

        // Forgetting this browser locks it out again.
        post("/api/forget", "{}", cookie).close()
        assertEquals(401, get("/api/state", cookie).use { it.code })
    }

    /** Review #3: a browser's event stream (open until the page goes) ends when the remote is switched off. */
    @Test
    fun stoppingEndsTheEventStreamsOpenToBrowsers() {
        val cookie = pair()!!
        val s = Socket(InetAddress.getLoopbackAddress(), remote.port)
        s.soTimeout = 5_000
        s.getOutputStream().write("GET /api/events HTTP/1.1\r\nHost: 127.0.0.1:${remote.port}\r\nCookie: $cookie\r\n\r\n".toByteArray())
        val input = s.getInputStream()
        val head = ByteArray(12)
        var got = 0
        while (got < head.size) got += input.read(head, got, head.size - got).also { check(it > 0) }
        assertEquals("HTTP/1.1 200", String(head))
        remote.stop()
        val ended = System.currentTimeMillis()
        // Whatever was in flight, then the end of the stream (not a 5 s read timeout).
        while (input.read() >= 0) Unit
        assertTrue("the stream ended at once", System.currentTimeMillis() - ended < 3_000)
        s.close()
    }

    @Test
    fun stoppedMeansNothingListens() {
        val port = remote.port
        remote.stop()
        assertFalse(remote.running.value)
        assertTrue(runCatching { Socket(InetAddress.getLoopbackAddress(), port).close() }.isFailure)
    }
}
