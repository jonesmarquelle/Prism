package desktop.spotify

import android.content.FilePrefs
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.TrackToMatch
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.data.spotify.SpotifyTokens
import desktop.data.DesktopDatabase
import desktop.services.SealedPrefs
import desktop.web.FakeBrowser
import desktop.web.obj
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * "Sign in to Spotify" on the desktop (B7) end to end, against a made-up browser ([FakeBrowser]) and a made-up Spotify
 * (an interceptor answering the web player's token address and its GraphQL reads with invented JSON). No real
 * account, cookie, token, song or network anywhere.
 */
class DesktopSpotifyWebTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: DesktopDatabase
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var now = 1_800_000_000_000L

    private val cookie = WebCookie("sp_dc", "MADEUP-SESSION-COOKIE-9", ".spotify.com", httpOnly = true, expires = 1_900_000_000.0)
    private val tokenUrl = "https://open.spotify.com/api/token?reason=init&productType=web-player&totp=000000"
    private val accessToken = "MADEUP-ACCESS-7"

    // ---- The made-up Spotify

    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var anonymous = false
    @Volatile private var tokenCode = 200
    private val json = Json { ignoreUnknownKeys = true }

    private fun track(title: String) =
        """{"uri":"spotify:track:${title.replace(" ", "")}","name":"$title","artists":{"items":[{"profile":{"name":"The Velvet Orchard"}}]},""" +
            """"albumOfTrack":{"name":"Made-up Album"},"trackDuration":{"totalMilliseconds":200000},"duration":{"totalMilliseconds":200000}}"""

    private fun playlistJson(id: String, name: String, owner: String) =
        """{"item":{"_uri":"spotify:playlist:$id","data":{"__typename":"Playlist","uri":"spotify:playlist:$id","name":"$name","description":"",""" +
            """"ownerV2":{"data":{"uri":"spotify:user:$owner","name":"$owner"}},"images":{"items":[]}}}}"""

    private val songsOf = mapOf(
        "plMine" to listOf("Paper Lanterns", "Glass Harbor"),
        "plFollowed" to listOf("Quiet Engines"),
    )
    private val liked = listOf("Velvet Rain", "Copper Sky", "Glass Harbor")

    private fun graph(op: String, vars: JsonObject): String = when (op) {
        "profileAttributes" -> """{"data":{"me":{"profile":{"uri":"spotify:user:mina-made-up","name":"Mina"}}}}"""
        "libraryV3" -> """{"data":{"me":{"libraryV3":{"totalCount":2,"items":[${playlistJson("plMine", "Road Songs", "mina-made-up")},${playlistJson("plFollowed", "Someone's Hits", "a-label")}]}}}}"""
        "fetchPlaylist" -> {
            val id = (vars["uri"] as JsonPrimitive).content.substringAfterLast(':')
            val limit = (vars["limit"] as JsonPrimitive).content.toInt()
            val songs = songsOf.getValue(id)
            val items = songs.take(limit).joinToString(",") { """{"itemV2":{"__typename":"TrackResponseWrapper","_uri":"spotify:track:${it.replace(" ", "")}","data":${track(it)}}}""" }
            """{"data":{"playlistV2":{"name":"x","content":{"totalCount":${songs.size},"items":[$items]}}}}"""
        }
        "fetchLibraryTracks" -> {
            val limit = (vars["limit"] as JsonPrimitive).content.toInt()
            val items = liked.take(limit).joinToString(",") { """{"track":{"_uri":"spotify:track:${it.replace(" ", "")}","data":${track(it)}},"addedAt":{"isoString":"2026-11-01T10:00:00Z"}}""" }
            """{"data":{"me":{"library":{"tracks":{"totalCount":${liked.size},"items":[$items]}}}}}"""
        }
        else -> """{"errors":[{"message":"PersistedQueryNotFound"}]}"""
    }

    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        val url = req.url
        val body = Buffer().also { req.body?.writeTo(it) }.readUtf8()
        val (code, text) = when {
            url.host == "open.spotify.com" && url.encodedPath == "/api/token" -> {
                asked += "${req.method} token"
                check(req.header("Cookie")?.contains("sp_dc=${cookie.value}") == true) { "the session's cookie is carried" }
                tokenCode to """{"accessToken":"$accessToken","accessTokenExpirationTimestampMs":${now + 3_600_000},"isAnonymous":$anonymous}"""
            }
            url.host == "api-partner.spotify.com" && url.encodedPath == "/pathfinder/v2/query" -> {
                val o = json.parseToJsonElement(body) as JsonObject
                val op = (o["operationName"] as JsonPrimitive).content
                asked += "${req.method} $op"
                check(req.header("Authorization") == "Bearer $accessToken") { "the session's token on every read" }
                200 to graph(op, o["variables"] as JsonObject)
            }
            url.host == "accounts.spotify.com" && url.encodedPath == "/api/token" -> {
                asked += "POST own-key token"
                200 to """{"access_token":"ACCESS-OWN-made-up","token_type":"Bearer","expires_in":3600,"refresh_token":"REFRESH-OWN-made-up","scope":"playlist-read-private"}"""
            }
            url.host == "api.spotify.com" && url.encodedPath == "/v1/me" -> 200 to """{"id":"mina-made-up","display_name":"Mina"}"""
            else -> { asked += "${req.method} ${url.host}${url.encodedPath}"; 404 to "{}" }
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(text.toResponseBody("application/json".toMediaType())).build()
    }).build()

    /** Holds the [holdPlayer]-th hidden page's navigation until [release] (0: none held). */
    @Volatile private var holdPlayer = 0
    private val playerLoads = java.util.concurrent.atomic.AtomicInteger()
    private val release = java.util.concurrent.CountDownLatch(1)

    /** The browser: Spotify's sign-in page sets the session cookie; the player page asks for its token. */
    private val browser = FakeBrowser { method, p ->
        when (method) {
            "Page.navigate" -> {
                if ((p["url"] as JsonPrimitive).content == SpotifyWebSession.PLAYER) {
                    if (playerLoads.incrementAndGet() == holdPlayer) release.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    emit("Fetch.requestPaused", obj("requestId" to "tok", "resourceType" to "Fetch", "request" to mapOf("url" to tokenUrl, "headers" to mapOf("app-platform" to "WebPlayer"))))
                }
                obj()
            }
            "Storage.getCookies" -> obj("cookies" to listOf(mapOf("name" to cookie.name, "value" to cookie.value, "domain" to cookie.domain, "path" to "/", "secure" to true, "httpOnly" to true, "expires" to cookie.expires)))
            else -> obj()
        }
    }

    private fun song(title: String) = Song("yt" + title.replace(" ", ""), title, listOf(ArtistRef("The Velvet Orchard")), durationSec = 200)

    private lateinit var authFile: File
    private lateinit var prefsFile: File
    private lateinit var jarFile: File

    private fun store() = SpotifyStore(SealedPrefs(authFile, SpotifyWebSessionTest.XorProtector), FilePrefs(prefsFile), DesktopSpotify.PlainBox)

    private fun spotify(store: SpotifyStore = store(), b: FakeBrowser = browser) = DesktopSpotify(
        store, http, File(tmp.root, "spotify"), { db.db }, HistoryImporter(db), search = { emptyList() }, scope = scope,
        openBrowser = { true }, port = 0, now = { now }, apiPause = {}, matchPause = {},
        matchForTest = { t: TrackToMatch -> song(t.title) },
        web = SpotifyWebSession(SpotifyCookieJar(jarFile, SpotifyWebSessionTest.XorProtector), b, http, now = { now }, limitMs = 2_000, signInMs = 3_000, pollMs = 5, log = {}),
    )

    @Before fun open() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        authFile = File(tmp.root, "accounts/spotify_auth.bin")
        prefsFile = File(tmp.root, "prefs/spotify.json")
        jarFile = File(tmp.root, "accounts/spotify_web.bin")
    }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    private suspend fun until(what: String, check: () -> Boolean) = withTimeout(10_000) {
        while (!check()) delay(20)
    }.also { assertTrue(check(), what) }

    private suspend fun signedIn(s: DesktopSpotify = spotify()): DesktopSpotify {
        assertTrue(s.signIn())
        until("connected") { s.connection.value is DesktopSpotify.Connection.Connected }
        return s
    }

    private fun secrets() = listOf(cookie.value, accessToken)

    @Test fun signingInConnectsAsTheAccountAndKeepsTheSessionSealed() = runBlocking<Unit> {
        val s = signedIn()
        assertEquals(DesktopSpotify.Connection.Connected("Mina"), s.connection.value)
        assertTrue(s.bySession)
        assertEquals(1, browser.visibleOpens, "Spotify's page in a window of its own")
        assertTrue(browser.opened >= 2, "then the hidden page for the first token")
        assertEquals(browser.opened, browser.closed, "every browser closed")
        // Sealed: neither the cookie nor the token is readable in any file; the settings-side prefs hold neither.
        for (f in tmp.root.walkTopDown().filter { it.isFile }) {
            val text = f.readBytes().decodeToString()
            secrets().forEach { assertFalse(it in text, "$it readable in ${f.name}") }
        }
        assertTrue(SpotifyCookieJar(jarFile, SpotifyWebSessionTest.XorProtector).held)
        assertEquals(accessToken, store().sessionToken()?.access)
        // Only reads: the token (GET) and the GraphQL reads; nothing else was asked.
        assertEquals(listOf("GET token", "POST profileAttributes"), asked.toList())
    }

    @Test fun likedSongsAndOwnPlaylistsComeIntoLibraryMatched() = runBlocking<Unit> {
        val s = signedIn()
        s.setPlaylists(true).join()
        s.setLikes(true).join()
        until("both in Library") { s.shown.value.size == 2 }
        val shown = s.shown.value
        assertEquals(listOf("Liked Songs", "Road Songs"), shown.map { it.item.title })
        // Opening one matches its first songs now (the shared mirror's way) and fills it in Spotify's order.
        shown.forEach { s.opened(it.item.id)!!.join() }
        val likedList = s.page(shown[0].item.id)!!
        assertEquals(liked.map { "yt" + it.replace(" ", "") }, likedList.songs.map { it.id })
        assertEquals(listOf("ytPaperLanterns", "ytGlassHarbor"), s.page(shown[1].item.id)!!.songs.map { it.id })
        // The followed playlist stays out until "Followed playlists too".
        assertFalse(shown.any { it.item.title == "Someone's Hits" })
        // Never anything but reads, and only Spotify's own addresses.
        assertTrue(asked.all { it == "GET token" || it.startsWith("POST ") && it.substringAfter(' ') in com.prism.music.data.spotify.SpotifyWeb.READS }, asked.toString())
    }

    @Test fun followedPlaylistsTooBringsTheOnesTheListenerFollows() = runBlocking<Unit> {
        val s = signedIn()
        s.setPlaylists(true).join()
        until("own playlist") { s.shown.value.size == 1 }
        s.setFollowedToo(true).join()
        until("followed one too") { s.shown.value.size == 2 }
        val followed = s.shown.value.first { it.item.title == "Someone's Hits" }.item.id
        s.opened(followed)!!.join()
        assertEquals(listOf("ytQuietEngines"), s.page(followed)!!.songs.map { it.id })
    }

    @Test fun turningLikesOffTakesThemOutOfLibraryAndKeepsThePlaylists() = runBlocking<Unit> {
        val s = signedIn()
        s.setPlaylists(true).join()
        s.setLikes(true).join()
        until("both") { s.shown.value.size == 2 }
        s.setLikes(false).join()
        until("liked gone") { s.shown.value.map { it.item.title } == listOf("Road Songs") }
        s.setPlaylists(false).join()
        until("all gone") { s.shown.value.isEmpty() && s.shelf.lists.value.isEmpty() }
    }

    @Test fun disconnectingWipesTheTokenTheCookiesAndTheLists() = runBlocking<Unit> {
        val s = signedIn()
        s.setLikes(true).join()
        until("liked in") { s.shown.value.size == 1 }
        s.disconnect(clientIdToo = false)
        assertEquals(DesktopSpotify.Connection.None, s.connection.value)
        assertFalse(jarFile.exists(), "the cookies are gone")
        val st = store()
        assertNull(st.sessionToken())
        assertFalse(st.sessionOn)
        assertTrue(s.shelf.lists.value.isEmpty())
        assertFalse(store().prefs.getBoolean("on_likes", false), "the switches go with the connection")
    }

    @Test fun signingInGivesUpAnOwnKeyConnection() = runBlocking<Unit> {
        val st = store()
        st.saveTokens(SpotifyTokens("ACCESS-OWN-made-up", "REFRESH-OWN-made-up", now + 3_600_000))
        st.userId = "someone-else"
        val s = signedIn(spotify(st))
        assertNull(store().tokens(), "one route at a time")
        assertEquals("mina-made-up", store().userId)
        assertTrue(s.bySession)
    }

    @Test fun aSignInWhoseTokenNeverComesKeepsNothing() = runBlocking<Unit> {
        tokenCode = 500
        val s = spotify()
        s.signIn()
        until("failed") { s.connection.value is DesktopSpotify.Connection.Failed }
        val f = s.connection.value as DesktopSpotify.Connection.Failed
        assertTrue(f.signIn)
        until("cookies wiped") { !jarFile.exists() }
        assertFalse(store().sessionOn)
        assertNull(store().sessionToken())
    }

    @Test fun cancellingTheSignInClosesItsWindowAndKeepsNothing() = runBlocking<Unit> {
        val slow = FakeBrowser { _, _ -> obj("cookies" to emptyList<Any>()) }
        val s = spotify(b = slow)
        s.signIn()
        until("window open") { slow.visibleOpens == 1 }
        assertEquals(DesktopSpotify.Connection.SigningIn, s.connection.value)
        s.cancelConnect()
        assertEquals(DesktopSpotify.Connection.None, s.connection.value)
        until("closed") { slow.closed == 1 }
        assertFalse(jarFile.exists())
    }

    @Test fun withNoBrowserTheSignInSaysSoAndNothingStarts() = runBlocking<Unit> {
        val none = FakeBrowser(available = false)
        val s = spotify(b = none)
        assertFalse(s.canSignIn)
        s.signIn()
        until("failed") { s.connection.value is DesktopSpotify.Connection.Failed }
        assertEquals(0, none.opened)
    }

    @Test fun whenSpotifyEndsTheSessionTheCardAsksToSignInAgain() = runBlocking<Unit> {
        val s = signedIn()
        s.setPlaylists(true).join()
        until("in") { s.shown.value.size == 1 }
        anonymous = true
        now += 2 * 3_600_000L
        s.refreshNow().join()
        until("ended") { s.connection.value == DesktopSpotify.Connection.Revoked }
        assertTrue(store().sessionEnded)
        // A new DesktopSpotify (the next start) says the same.
        assertEquals(DesktopSpotify.Connection.Revoked, spotify().connection.value)
    }

    @Test fun noCookieOrTokenReachesTheLog() = runBlocking<Unit> {
        val err = ByteArrayOutputStream()
        val was = System.err
        System.setErr(PrintStream(err, true))
        try {
            val s = signedIn()
            s.setLikes(true).join()
            until("liked in") { s.shown.value.size == 1 }
            s.disconnect(clientIdToo = false)
        } finally {
            System.setErr(was)
        }
        val text = err.toString()
        secrets().forEach { assertFalse(it in text, "$it in the log") }
    }

    @Test fun spotifysCanvasIsOffUntilTurnedOnAndAsksNothingWhileOff() = runBlocking<Unit> {
        val s = signedIn()
        val finder = assertNotNull(s.canvas)
        assertFalse(s.options.value.canvas, "off by default")
        val before = asked.size
        assertNull(finder.find(song("Paper Lanterns")))
        assertEquals(before, asked.size, "nothing asked while off")
        s.setCanvas(true)
        assertTrue(s.options.value.canvas)
    }

    /** A second sign-in started while the first is still fetching its token is never wiped by the first's cleanup. */
    @Test fun aSecondSignInIsntUndoneByTheFirst() = runBlocking<Unit> {
        holdPlayer = 1
        val s = spotify()
        s.signIn()
        until("first fetching its token") { playerLoads.get() == 1 }
        s.signIn()
        delay(300)
        release.countDown()
        until("connected") { s.connection.value is DesktopSpotify.Connection.Connected }
        delay(300)
        assertEquals(DesktopSpotify.Connection.Connected("Mina"), s.connection.value)
        assertTrue(store().sessionOn, "the second sign-in's session stays")
        assertTrue(SpotifyCookieJar(jarFile, SpotifyWebSessionTest.XorProtector).held, "its cookies stay")
        assertEquals(browser.opened, browser.closed)
    }

    /** Disconnect during a sign-in waits for it: nothing the sign-in does lands afterwards. */
    @Test fun disconnectingDuringASignInLeavesNothing() = runBlocking<Unit> {
        holdPlayer = 1
        val s = spotify()
        s.signIn()
        until("fetching its token") { playerLoads.get() == 1 }
        val gone = scope.launch(Dispatchers.IO) { s.disconnect(clientIdToo = false) }
        delay(200)
        release.countDown()
        gone.join()
        delay(300)
        assertEquals(DesktopSpotify.Connection.None, s.connection.value)
        assertFalse(jarFile.exists())
        assertFalse(store().sessionOn)
        assertNull(store().sessionToken())
    }

    /** Ended web session, then the own developer app: the session's marks, cookies and canvases all go. */
    @Test fun connectingYourOwnAppClearsAnEndedSession() = runBlocking<Unit> {
        val st = store()
        st.saveSession(com.prism.music.data.spotify.SessionToken("MADEUP-OLD", now + 1000))
        st.sessionEnded = true
        SpotifyCookieJar(jarFile, SpotifyWebSessionTest.XorProtector).save(listOf(cookie))
        var opened = ""
        val s = DesktopSpotify(
            st, http, File(tmp.root, "spotify"), { db.db }, HistoryImporter(db), search = { emptyList() }, scope = scope,
            openBrowser = { url -> opened = url; true }, port = 0, now = { now }, apiPause = {}, matchPause = {},
            web = SpotifyWebSession(SpotifyCookieJar(jarFile, SpotifyWebSessionTest.XorProtector), browser, http, log = {}),
        )
        assertEquals(DesktopSpotify.Connection.Revoked, s.connection.value)
        assertTrue(s.connect("0123456789abcdef0123456789ABCDEF"))
        val q = com.prism.music.data.spotify.SpotifyOAuth.parseQuery(java.net.URI(opened).rawQuery)
        Thread {
            val c = java.net.URL(q.getValue("redirect_uri") + "?code=made-up-code&state=" + q.getValue("state")).openConnection() as java.net.HttpURLConnection
            runCatching { c.inputStream.readBytes() }; c.disconnect()
        }.start()
        until("connected") { s.connection.value is DesktopSpotify.Connection.Connected }
        val after = store()
        assertFalse(after.sessionOn)
        assertFalse(after.sessionEnded)
        assertNull(after.sessionToken())
        assertFalse(jarFile.exists(), "the session's cookies are gone")
        assertFalse(s.bySession)
    }

    /** A data download's lists show in Library connected or not, and Disconnect leaves them. */
    @Test fun aDownloadsListsShowWithoutAConnectionAndStayAfterDisconnect() = runBlocking<Unit> {
        val downloads = SpotifyShelf(File(tmp.root, "imports/spotify-library.json"))
        downloads.append(desktop.data.imports.DownloadLibrary.LIKED_ID, "Liked Songs", listOf(song("Velvet Rain")))
        val s = DesktopSpotify(
            store(), http, File(tmp.root, "spotify"), { db.db }, HistoryImporter(db), search = { emptyList() }, scope = scope,
            openBrowser = { true }, port = 0, now = { now }, apiPause = {}, matchPause = {}, downloads = downloads,
        )
        assertEquals(listOf("Liked Songs"), s.shown.value.map { it.item.title })
        assertEquals("From your Spotify data download", s.shown.value.single().item.subtitle)
        assertEquals(listOf("ytVelvetRain"), s.page(desktop.data.imports.DownloadLibrary.LIKED_ID)!!.songs.map { it.id })
        // It fills as matching goes on: Library follows.
        downloads.create("Rainy Mornings", emptyList(), "")
        until("the new list shows") { s.shown.value.size == 2 }
        s.disconnect(clientIdToo = false)
        assertEquals(2, s.shown.value.size)
        assertEquals(2, downloads.lists.value.size)
    }

    @Test fun theOwnKeyRouteIsUnchangedWithoutTheSignIn() = runBlocking<Unit> {
        val s = spotify()
        assertFalse(s.bySession)
        assertTrue(s.canSignIn)
        assertIs<DesktopSpotify.Connection.None>(s.connection.value)
    }
}
