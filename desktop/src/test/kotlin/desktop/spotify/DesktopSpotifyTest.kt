package desktop.spotify

import android.content.FilePrefs
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.TrackToMatch
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.spotify.SpotifyOAuth
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.data.spotify.SpotifyTokens
import desktop.data.DesktopDatabase
import desktop.services.SealedPrefs
import desktop.signin.Protector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Spotify on the desktop (B6) against a made-up Spotify (an interceptor) and made-up songs: never the real Spotify,
 * YouTube Music or a real token. The sign-in's browser is a test that calls the loopback address the way Spotify's page
 * sends the browser back.
 */
class DesktopSpotifyTest {
    @get:Rule val tmp = TemporaryFolder()

    private object FakeProtector : Protector {
        override fun protect(plain: ByteArray): ByteArray = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun unprotect(sealed: ByteArray): ByteArray = sealed.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    private lateinit var db: DesktopDatabase
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var now = 1_800_000_000_000L

    // ---- The made-up Spotify

    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var refuseRefresh = false
    @Volatile private var snapshotA = "snapA1"
    @Volatile private var songsOfA = listOf("Paper Lanterns", "Glass Harbor", "Quiet Engines")

    private fun track(title: String) =
        """{"type":"track","uri":"spotify:track:${title.replace(" ", "")}","name":"$title","duration_ms":200000,"explicit":false,""" +
            """"is_local":false,"external_ids":{"isrc":"XX${title.length}"},"artists":[{"name":"The Velvet Orchard"}],"album":{"name":"Made-up Album","images":[]}}"""

    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        val url = req.url
        asked += "${req.method} ${url.host}${url.encodedPath}"
        val (code, body) = when {
            url.host == "accounts.spotify.com" && url.encodedPath == "/api/token" -> {
                val form = Buffer().also { req.body?.writeTo(it) }.readUtf8()
                when {
                    "grant_type=authorization_code" in form && "code=made-up-code" in form && "code_verifier=" in form ->
                        200 to """{"access_token":"ACCESS-made-up-1","token_type":"Bearer","expires_in":3600,"refresh_token":"REFRESH-made-up","scope":"playlist-read-private"}"""
                    "grant_type=refresh_token" in form && refuseRefresh -> 400 to """{"error":"invalid_grant","error_description":"Refresh token revoked"}"""
                    "grant_type=refresh_token" in form -> 200 to """{"access_token":"ACCESS-made-up-2","token_type":"Bearer","expires_in":3600}"""
                    else -> 400 to """{"error":"invalid_request"}"""
                }
            }
            url.host != "api.spotify.com" -> throw IOException("only Spotify is asked in this test: ${url.host}")
            url.encodedPath == "/v1/me" -> 200 to """{"id":"mina-made-up","display_name":"Mina"}"""
            url.encodedPath == "/v1/me/playlists" -> 200 to """{"next":null,"total":3,"items":[
                {"id":"plA","name":"Road Songs","owner":{"id":"mina-made-up","display_name":"Mina"},"collaborative":false,"snapshot_id":"$snapshotA","tracks":{"total":${songsOfA.size}},"images":[],"description":""},
                {"id":"plB","name":"Shared Mix","owner":{"id":"someone-else","display_name":"Sam"},"collaborative":true,"snapshot_id":"snapB1","tracks":{"total":1},"images":[],"description":"made together"},
                {"id":"plC","name":"Someone's Hits","owner":{"id":"label","display_name":"A Label"},"collaborative":false,"snapshot_id":"snapC1","tracks":{"total":9},"images":[],"description":""}]}"""
            url.encodedPath == "/v1/playlists/plA/items" -> 200 to """{"next":null,"total":${songsOfA.size},"items":[${songsOfA.joinToString(",") { """{"is_local":false,"item":${track(it)}}""" }}]}"""
            url.encodedPath == "/v1/playlists/plB/items" -> 200 to """{"next":null,"total":1,"items":[{"is_local":false,"item":${track("Shared Light")}}]}"""
            url.encodedPath == "/v1/playlists/plA" -> 200 to """{"snapshot_id":"$snapshotA","name":"Road Songs","description":""}"""
            else -> 404 to """{"error":{"status":404,"message":"Not found"}}"""
        }
        val isToken = req.header("Authorization")
        if (url.host == "api.spotify.com" && isToken?.startsWith("Bearer ACCESS-made-up") != true) error("no token on ${url.encodedPath}")
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    /** Made-up YouTube Music matches: every song but [unmatched] has one. */
    private var unmatched = setOf<String>()
    private val matchedAsked = CopyOnWriteArrayList<String>()
    private fun song(title: String) = Song("yt" + title.replace(" ", ""), title, listOf(ArtistRef("The Velvet Orchard")), durationSec = 200)

    private lateinit var authFile: File
    private lateinit var prefsFile: File

    private fun store() = SpotifyStore(
        SealedPrefs(authFile, FakeProtector), FilePrefs(prefsFile), DesktopSpotify.PlainBox,
    )

    private fun spotify(
        store: SpotifyStore = store(),
        openBrowser: (String) -> Boolean = { true },
    ) = DesktopSpotify(
        store, http, File(tmp.root, "spotify"), { db.db }, HistoryImporter(db), search = { emptyList() }, scope = scope,
        openBrowser = openBrowser, port = 0, now = { now }, apiPause = {}, matchPause = {},
        matchForTest = { t: TrackToMatch -> matchedAsked += t.title; if (t.title in unmatched) null else song(t.title) },
    )

    @Before fun open() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        authFile = File(tmp.root, "accounts/spotify_auth.bin")
        prefsFile = File(tmp.root, "prefs/spotify.json")
    }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    /** Connected as Mina without the browser (the sign-in has its own tests below). */
    private fun connected(): DesktopSpotify {
        val st = store()
        st.saveTokens(SpotifyTokens("ACCESS-made-up-1", "REFRESH-made-up", now + 3_600_000))
        st.userId = "mina-made-up"
        st.userName = "Mina"
        return spotify(st)
    }

    /** What the browser does after the listener agrees: Spotify's page sends it to the redirect with [query]. */
    private fun comeBack(authorizeUrl: String, query: (state: String) -> String): String {
        val q = SpotifyOAuth.parseQuery(URI(authorizeUrl).rawQuery)
        val c = URL(q.getValue("redirect_uri") + "?" + query(q.getValue("state"))).openConnection() as HttpURLConnection
        return try { c.inputStream.bufferedReader().readText() } finally { c.disconnect() }
    }

    private suspend fun until(what: String, check: () -> Boolean) = withTimeout(10_000) {
        while (!check()) delay(20)
    }.also { assertTrue(check(), what) }

    @Test fun signingInGoesThroughTheLoopbackAndKeepsTheTokensSealed() = runBlocking<Unit> {
        var page = ""
        var opened = ""
        val s = spotify(openBrowser = { url ->
            opened = url
            // Another page's answer first (a wrong state): ignored, the wait goes on.
            Thread {
                comeBack(url) { "code=other&state=not-this-one" }
                page = comeBack(url) { state -> "code=made-up-code&state=$state" }
            }.start()
            true
        })
        assertTrue(s.connect("0123456789abcdef0123456789ABCDEF"))
        until("connected") { s.connection.value is DesktopSpotify.Connection.Connected }
        assertEquals(DesktopSpotify.Connection.Connected("Mina"), s.connection.value)
        // Spotify's authorize page, with PKCE, asked only to read playlists and likes (the phone's scopes).
        assertTrue(opened.startsWith(SpotifyOAuth.AUTHORIZE + "?"))
        val q = SpotifyOAuth.parseQuery(URI(opened).rawQuery)
        assertEquals("S256", q["code_challenge_method"])
        assertTrue(q.getValue("redirect_uri").matches(Regex("http://127\\.0\\.0\\.1:\\d+/callback")))
        assertEquals(SpotifyOAuth.SCOPES.joinToString(" "), q["scope"])
        // The browser is told to close the tab (a computer has no prism:// to go back to).
        assertTrue("close this tab" in page, page)
        // The Client ID is kept in the plain prefs; the tokens only in the sealed file, never readable on disk.
        assertTrue(prefsFile.readText().contains("0123456789abcdef0123456789ABCDEF"))
        assertFalse(prefsFile.readText().contains("made-up-1"))
        val sealedBytes = authFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse("ACCESS-made-up" in sealedBytes)
        assertFalse("REFRESH-made-up" in sealedBytes)
        // Read back after a restart: still connected, the same tokens.
        val again = store()
        assertTrue(again.connected)
        assertEquals("ACCESS-made-up-1", again.tokens()?.access)
        assertEquals("Mina", again.userName)
    }

    @Test fun saidNoOnSpotifysPageConnectsNothing() = runBlocking<Unit> {
        val s = spotify(openBrowser = { url -> Thread { comeBack(url) { state -> "error=access_denied&state=$state" } }.start(); true })
        assertTrue(s.connect("0123456789abcdef0123456789abcdef"))
        until("failed") { s.connection.value is DesktopSpotify.Connection.Failed }
        assertFalse(s.connected)
        assertTrue((s.connection.value as DesktopSpotify.Connection.Failed).message.isNotBlank())
        assertFalse(asked.any { "api/token" in it })
    }

    @Test fun aClientIdThatCantBeOneIsRefusedAndNoBrowserOpens() {
        var opened = false
        val s = spotify(openBrowser = { opened = true; true })
        assertFalse(s.connect("not-a-client-id"))
        assertFalse(opened)
        assertEquals(DesktopSpotify.Connection.None, s.connection.value)
    }

    @Test fun cancellingClosesTheListener() = runBlocking<Unit> {
        var redirect = ""
        val s = spotify(openBrowser = { url -> redirect = SpotifyOAuth.parseQuery(URI(url).rawQuery).getValue("redirect_uri"); true })
        s.connect("0123456789abcdef0123456789abcdef")
        assertEquals(DesktopSpotify.Connection.Waiting, s.connection.value)
        s.cancelConnect()
        assertEquals(DesktopSpotify.Connection.None, s.connection.value)
        // Nothing listens on that port any more.
        val refused = runCatching { (URL(redirect).openConnection() as HttpURLConnection).apply { connectTimeout = 2000 }.inputStream.close() }.isFailure
        assertTrue(refused)
    }

    @Test fun browserOpenFailureKeepsFailedStateAndClosesListener() = runBlocking<Unit> {
        var redirect = ""
        val s = spotify(openBrowser = { url -> redirect = SpotifyOAuth.parseQuery(URI(url).rawQuery).getValue("redirect_uri"); false })
        assertTrue(s.connect("0123456789abcdef0123456789abcdef"))
        assertTrue(s.connection.value is DesktopSpotify.Connection.Failed)
        // Port was closed immediately when openBrowser returned false.
        val refused = runCatching { (URL(redirect).openConnection() as HttpURLConnection).apply { connectTimeout = 2000 }.inputStream.close() }.isFailure
        assertTrue(refused)
    }

    @Test fun yourPlaylistsComeIntoLibraryInSpotifysOrder() = runBlocking<Unit> {
        val s = connected()
        s.setPlaylists(true).join()
        // Own and collaborative playlists are mirrored; the followed one (its songs are Spotify's to keep) is only counted.
        val shelf = s.shelf.lists.value
        assertEquals(listOf("Road Songs", "Shared Mix"), shelf.map { it.title })
        assertEquals(1, s.notYours)
        assertFalse(asked.any { "plC/items" in it })
        // Songs are lined up for matching; opening a playlist matches its first ones now and fills it in Spotify's order.
        val road = shelf.first { it.title == "Road Songs" }
        s.opened(road.id)!!.join()
        assertEquals(listOf("Paper Lanterns", "Glass Harbor", "Quiet Engines"), s.shelf.get(road.id)!!.songs.map { it.title })
        val shown = s.shown.value.map { it.item }
        assertEquals(listOf(road.id, shelf[1].id), shown.map { it.id })
        assertTrue(shown.all { SpotifyShelf.isShelf(it.id) })
        assertEquals("Spotify · Mina", shown[0].subtitle)
        // Its page: the songs, ready to play.
        assertEquals(3, s.page(road.id)!!.songs.size)
        assertNull(s.page("VLnot-a-shelf-one"))
        // The shelf survives a restart.
        assertEquals(shelf.map { it.id }, SpotifyShelf(File(tmp.root, "spotify/shelf.json")).lists.value.map { it.id })
    }

    @Test fun songsMatchedLaterArePlacedWithoutAskingSpotify() = runBlocking<Unit> {
        unmatched = setOf("Glass Harbor")
        val s = connected()
        s.setPlaylists(true).join()
        val road = s.shelf.lists.value.first { it.title == "Road Songs" }
        s.opened(road.id)!!.join()
        assertEquals(listOf("Paper Lanterns", "Quiet Engines"), s.shelf.get(road.id)!!.songs.map { it.title })
        // Bring your history's matching finds it later: placed at the next look, Spotify isn't asked.
        val key = com.prism.music.data.spotify.SpotifyQueue.key(com.prism.music.data.spotify.SpotifyTrack("spotify:track:GlassHarbor", "Glass Harbor", listOf("The Velvet Orchard")))
        val row = db.read { it.imports().match(key) }!!
        HistoryImporter(db).applyMatch(row, com.prism.music.data.imports.MatchResult(com.prism.music.data.imports.MatchStatus.SURE, song("Glass Harbor"), emptyList()))
        asked.clear()
        s.placeMatched()
        assertEquals(listOf("Paper Lanterns", "Glass Harbor", "Quiet Engines"), s.shelf.get(road.id)!!.songs.map { it.title })
        assertTrue(asked.isEmpty(), asked.toString())
    }

    @Test fun theBackgroundJobReadsThePlaylistsOnceADay() = runBlocking<Unit> {
        val s = connected()
        s.setPlaylists(true).join()
        asked.clear()
        now += 3 * 3_600_000L
        s.runScheduled()
        assertFalse(asked.any { "me/playlists" in it }, "read again within the day")
        now += DesktopSpotify.DAILY_MS
        s.runScheduled()
        assertTrue(asked.any { "me/playlists" in it }, "read again after a day")
    }

    @Test fun keepInStepReadsAnOpenedPlaylistAgainOnlyWhenSpotifySaysItChanged() = runBlocking<Unit> {
        val s = connected()
        s.setPlaylists(true).join()
        val road = s.shelf.lists.value.first { it.title == "Road Songs" }
        s.opened(road.id)!!.join()
        asked.clear()
        s.opened(road.id)!!.join()
        assertFalse(asked.any { "plA/items" in it }, "unchanged: not read again")
        snapshotA = "snapA2"
        songsOfA = listOf("Quiet Engines", "Paper Lanterns")
        s.opened(road.id)!!.join()
        assertEquals(listOf("Quiet Engines", "Paper Lanterns"), s.shelf.get(road.id)!!.songs.map { it.title })
        // Keep in step off: opening doesn't ask whether it changed.
        s.setKeepInStep(false)
        asked.clear()
        snapshotA = "snapA3"
        s.opened(road.id)!!.join()
        assertTrue(asked.none { "plA" in it }, asked.toString())
    }

    @Test fun accessTakenBackAsksToReconnect() = runBlocking<Unit> {
        val st = store()
        st.saveTokens(SpotifyTokens("ACCESS-made-up-old", "REFRESH-made-up", now - 1))
        st.userId = "mina-made-up"
        refuseRefresh = true
        val s = spotify(st)
        s.setPlaylists(true).join()
        assertEquals(DesktopSpotify.Connection.Revoked, s.connection.value)
        assertTrue(s.shelf.lists.value.isEmpty())
    }

    @Test fun turningPlaylistsOffOrDisconnectingTakesThemOutOfLibrary() = runBlocking<Unit> {
        val s = connected()
        s.setPlaylists(true).join()
        assertEquals(2, s.shown.value.size)
        s.setPlaylists(false).join()
        assertTrue(s.shelf.lists.value.isEmpty())
        assertTrue(s.shown.value.isEmpty())
        s.setPlaylists(true).join()
        assertEquals(2, s.shelf.lists.value.size)
        s.disconnect(clientIdToo = false)
        assertEquals(DesktopSpotify.Connection.None, s.connection.value)
        assertTrue(s.shelf.lists.value.isEmpty())
        assertTrue(s.shown.value.isEmpty())
        assertFalse(s.store.connected)
        assertNull(store().tokens())
        assertFalse(File(tmp.root, "spotify/playlists.json").exists())
    }

    @Test fun nothingIsAskedWhileNotConnectedOrOff() = runBlocking<Unit> {
        val s = spotify()
        s.run()
        s.runScheduled()
        assertNull(s.opened(SpotifyShelf.PREFIX + "x"))
        val on = connected()
        on.run()
        assertTrue(asked.isEmpty(), asked.toString())
        assertNotNull(on.store.tokens())
    }
}
