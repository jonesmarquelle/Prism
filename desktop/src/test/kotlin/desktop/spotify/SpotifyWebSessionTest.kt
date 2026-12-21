package desktop.spotify

import com.prism.music.data.spotify.SessionFetch
import desktop.signin.Protector
import desktop.web.FakeBrowser
import desktop.web.obj
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Spotify sign-in's browser part (B7) with a made-up browser ([FakeBrowser]) and a made-up Spotify: no real
 * account, cookie or token anywhere. Every value below is invented.
 */
class SpotifyWebSessionTest {
    @get:Rule val tmp = TemporaryFolder()

    object XorProtector : Protector {
        override fun protect(plain: ByteArray): ByteArray = plain.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
        override fun unprotect(sealed: ByteArray): ByteArray = sealed.map { (it.toInt() xor 0x5a).toByte() }.toByteArray()
    }

    private val session = WebCookie("sp_dc", "MADEUP-SESSION-COOKIE-123", ".spotify.com", httpOnly = true, expires = 1_900_000_000.0)
    private val other = WebCookie("sp_t", "MADEUP-T", ".spotify.com")
    private val google = WebCookie("NID", "MADEUP-GOOGLE", ".google.com")

    private fun cookieJson(c: WebCookie) = mapOf(
        "name" to c.name, "value" to c.value, "domain" to c.domain, "path" to c.path, "secure" to c.secure,
        "httpOnly" to c.httpOnly, "expires" to c.expires,
    )

    private fun jar() = SpotifyCookieJar(File(tmp.root, "accounts/spotify_web.bin"), XorProtector)

    // ---- The made-up Spotify token address

    private val carried = CopyOnWriteArrayList<Request>()
    @Volatile private var tokenAnswer = """{"clientId":"x","accessToken":"MADEUP-ACCESS-TOKEN","accessTokenExpirationTimestampMs":1800003600000,"isAnonymous":false}"""
    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        carried += req
        check(req.url.host == "open.spotify.com" && req.url.encodedPath == "/api/token") { "only the token address is carried" }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(tokenAnswer.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private val logs = CopyOnWriteArrayList<String>()

    private fun web(browser: FakeBrowser, jar: SpotifyCookieJar = jar(), limitMs: Long = 2_000) =
        SpotifyWebSession(jar, browser, http, now = { 1_800_000_000_000L }, limitMs = limitMs, signInMs = 3_000, pollMs = 5, log = { logs += it })

    private val tokenUrl = "https://open.spotify.com/api/token?reason=init&productType=web-player&totp=000000&totpVer=5"

    /** A hidden page that asks for what a real one would: an outside tracker, a picture, its own script, its token. */
    private fun page(extra: FakeBrowser.() -> Unit = {}, before: (String) -> Unit = {}) = FakeBrowser { method, _ ->
        before(method)
        if (method == "Page.navigate") {
            fun held(id: String, url: String, type: String, headers: Map<String, String> = emptyMap()) =
                emit("Fetch.requestPaused", obj("requestId" to id, "resourceType" to type, "request" to mapOf("url" to url, "method" to "GET", "headers" to headers)))
            held("r1", "https://www.google-analytics.example/collect", "Script")
            held("r2", "https://i.scdn.co/image/madeup", "Image")
            held("r3", "https://open.spotifycdn.com/cdn/build/web-player.js", "Script")
            held("r4", tokenUrl, "Fetch", mapOf("app-platform" to "WebPlayer", "Accept-Encoding" to "gzip, br", "Cookie" to "not-this"))
            extra()
        }
        if (method == "Storage.getCookies") obj("cookies" to listOf(cookieJson(session), cookieJson(other))) else obj()
    }

    // ---- The jar

    @Test fun theCookiesAreSealedAndOnlySpotifysAreKept() {
        val j = jar()
        assertTrue(j.save(listOf(session, other, google)))
        val file = File(tmp.root, "accounts/spotify_web.bin")
        val raw = file.readBytes().decodeToString()
        assertFalse("MADEUP-SESSION-COOKIE-123" in raw, "never readable in the file")
        assertEquals(listOf(session, other), jar().load())
        assertFalse(session.toString().contains(session.value), "a cookie never prints its value")
    }

    @Test fun cookiesWithoutASessionAreNotKept() {
        val j = jar()
        assertFalse(j.save(listOf(other, google)))
        assertNull(j.load())
        assertFalse(j.held)
    }

    @Test fun signingOutWipesTheCookies() {
        val j = jar()
        j.save(listOf(session))
        web(FakeBrowser()).also { assertTrue(it.jar.held) }.signOut()
        assertFalse(File(tmp.root, "accounts/spotify_web.bin").exists())
        assertNull(jar().load())
    }

    @Test fun theCookieHeaderIsWhatABrowserWouldSend() {
        val path = WebCookie("p", "1", "open.spotify.com", path = "/api")
        val header = SpotifyCookieJar.header(listOf(session, other, google, path), "https://open.spotify.com/api/token")
        assertEquals("p=1; sp_dc=MADEUP-SESSION-COOKIE-123; sp_t=MADEUP-T", header)
        assertEquals("sp_dc=MADEUP-SESSION-COOKIE-123; sp_t=MADEUP-T", SpotifyCookieJar.header(listOf(session, other, path), "https://open.spotify.com/"))
        assertEquals("", SpotifyCookieJar.header(listOf(session), "http://open.spotify.com/"), "a secure cookie never goes over http")
    }

    @Test fun signingOutAlsoCleansLeftBrowserProfiles() {
        val b = FakeBrowser()
        web(b).signOut()
        assertEquals(1, b.cleans)
    }

    /** The session's cookies never follow a redirect away from the token address (a client of its own). */
    @Test fun theCarriedRequestFollowsNoRedirect() {
        val hits = CopyOnWriteArrayList<String>()
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            hits += ex.requestURI.path + " " + ex.requestHeaders.getFirst("Cookie").orEmpty()
            if (ex.requestURI.path == "/api/token") ex.responseHeaders.add("Location", "/elsewhere")
            ex.sendResponseHeaders(if (ex.requestURI.path == "/api/token") 302 else 200, -1)
            ex.close()
        }
        server.start()
        try {
            val local = WebCookie("sp_dc", "MADEUP-LOCAL", "127.0.0.1", secure = false)
            val got = SpotifyWebSession(jar(), FakeBrowser(), OkHttpClient(), log = {})
                .carry("http://127.0.0.1:${server.address.port}/api/token", emptyMap(), listOf(local))
            assertIs<SessionFetch.Failed>(got)
            assertEquals(listOf("/api/token sp_dc=MADEUP-LOCAL"), hits.toList())
        } finally {
            server.stop(0)
        }
    }

    @Test fun aRequestTheBrowserRefusesToReleaseDoesntEndTheRun() = runBlocking<Unit> {
        val refusing = page(before = { method ->
            if (method == "Fetch.failRequest" || method == "Fetch.continueRequest") throw desktop.web.CdpException(-32602, "Invalid InterceptionId.")
        })
        assertIs<SessionFetch.Got>(web(refusing, jar().apply { save(listOf(session)) }).fresh())
    }

    @Test fun aBrowserThatStopsAnsweringEndsTheRun() = runBlocking<Unit> {
        val gone = page(before = { method -> if (method == "Fetch.continueRequest") throw java.io.IOException("the browser closed") })
        assertIs<SessionFetch.Failed>(web(gone, jar().apply { save(listOf(session)) }).fresh())
    }

    // ---- Signing in

    @Test fun signingInWaitsForTheSessionCookieThenSealsItAndClosesTheWindow() = runBlocking<Unit> {
        var asks = 0
        val b = FakeBrowser { method, _ ->
            if (method == "Page.navigate") emit("Fetch.requestPaused", obj("requestId" to "t1", "request" to mapOf("url" to tokenUrl)))
            if (method != "Storage.getCookies") return@FakeBrowser obj()
            asks++
            // The listener is still typing for the first few looks.
            obj("cookies" to if (asks < 4) listOf(cookieJson(other)) else listOf(cookieJson(session), cookieJson(other), cookieJson(google)))
        }
        val w = web(b)
        assertEquals(SpotifyWebSession.SignIn.Done, w.signIn())
        assertEquals(1, b.visibleOpens)
        assertEquals(1, b.closed, "the window closes once signed in")
        assertEquals(listOf(session, other), w.jar.load())
        // Spotify's sign-in page, and the page's token request answered empty (it never becomes a player).
        assertTrue(b.params.any { (m, p) -> m == "Page.navigate" && p["url"].toString().contains("accounts.spotify.com/login") })
        assertTrue(b.params.any { (m, p) -> m == "Fetch.fulfillRequest" && (p["responseCode"] as JsonPrimitive).content == "204" })
        assertTrue(carried.isEmpty(), "nothing is carried while signing in")
    }

    @Test fun closingTheWindowBeforeSigningInKeepsNothing() = runBlocking<Unit> {
        val b = FakeBrowser { method, _ ->
            if (method == "Storage.getCookies") { alive = false; obj("cookies" to listOf(cookieJson(other))) } else obj()
        }
        val w = web(b)
        assertEquals(SpotifyWebSession.SignIn.Closed, w.signIn())
        assertNull(w.jar.load())
        assertEquals(1, b.closed)
    }

    @Test fun withNoBrowserTheSignInSaysSo() = runBlocking<Unit> {
        assertEquals(SpotifyWebSession.SignIn.NoBrowser, web(FakeBrowser(available = false)).signIn())
        assertIs<SpotifyWebSession.SignIn.Failed>(web(FakeBrowser().apply { starts = false }).signIn())
    }

    // ---- A token

    @Test fun withoutCookiesThereIsNoSessionAndNoBrowserStarts() = runBlocking<Unit> {
        val b = page()
        assertEquals(SessionFetch.SignedOut, web(b).fresh())
        assertEquals(0, b.opened)
    }

    @Test fun theHiddenPagesTokenRequestIsCarriedWithTheSealedCookies() = runBlocking<Unit> {
        val j = jar().apply { save(listOf(session, other)) }
        val b = page()
        val w = web(b, j)
        val got = w.fresh()
        assertIs<SessionFetch.Got>(got)
        assertEquals("MADEUP-ACCESS-TOKEN", got.token.access)
        assertEquals(1_800_003_600_000L, got.token.expiresAt)
        assertEquals(0, b.visibleOpens, "never shown")
        assertEquals(1, b.closed)
        // The cookies went into the browser before the page loaded.
        val order = b.calls.toList()
        assertTrue(order.indexOf("Storage.setCookies") < order.indexOf("Page.navigate"))
        val set = b.params.first { it.first == "Storage.setCookies" }.second["cookies"] as JsonArray
        assertEquals(2, set.size)
        // The page's own request, sent on: its address and headers, the session's cookies; not its packing or cookie.
        val r = carried.single()
        assertEquals(tokenUrl, r.url.toString())
        assertEquals("WebPlayer", r.header("app-platform"))
        assertEquals("sp_dc=MADEUP-SESSION-COOKIE-123; sp_t=MADEUP-T", r.header("Cookie"))
        assertFalse(r.headers.names().any { it.equals("Accept-Encoding", true) && r.header(it) == "gzip, br" })
        // The outside host and the picture were refused, the script let through, the token request answered empty.
        val failed = b.params.filter { it.first == "Fetch.failRequest" }.map { (it.second["requestId"] as JsonPrimitive).content }
        assertEquals(listOf("r1", "r2"), failed)
        assertEquals(listOf("r3"), b.params.filter { it.first == "Fetch.continueRequest" }.map { (it.second["requestId"] as JsonPrimitive).content })
        assertEquals(listOf("r4"), b.params.filter { it.first == "Fetch.fulfillRequest" }.map { (it.second["requestId"] as JsonPrimitive).content })
        // The page sees an ordinary browser, not a headless one.
        val agent = (b.params.first { it.first == "Emulation.setUserAgentOverride" }.second["userAgent"] as JsonPrimitive).content
        assertFalse("Headless" in agent)
        assertEquals(agent, w.userAgent)
    }

    /** As in real Edge: with every request held, the page's navigation answers only once its document is let through. */
    @Test fun theNavigationIsNotWaitedForBeforeHeldRequestsAreAnswered() = runBlocking<Unit> {
        val released = java.util.concurrent.CountDownLatch(1)
        val b = FakeBrowser { method, p ->
            when (method) {
                "Page.navigate" -> {
                    emit("Fetch.requestPaused", obj("requestId" to "doc", "resourceType" to "Document", "request" to mapOf("url" to "https://open.spotify.com/")))
                    emit("Fetch.requestPaused", obj("requestId" to "tok", "resourceType" to "Fetch", "request" to mapOf("url" to tokenUrl)))
                    if (!released.await(3, java.util.concurrent.TimeUnit.SECONDS)) throw java.io.IOException("the navigation never committed")
                    obj("frameId" to "f1")
                }
                "Fetch.continueRequest" -> { if ((p["requestId"] as JsonPrimitive).content == "doc") released.countDown(); obj() }
                else -> obj()
            }
        }
        val started = System.currentTimeMillis()
        assertIs<SessionFetch.Got>(web(b, jar().apply { save(listOf(session)) }).fresh())
        assertTrue(System.currentTimeMillis() - started < 2_500, "not stuck behind the navigation")
    }

    @Test fun anAnswerForNobodyMeansSignedOut() = runBlocking<Unit> {
        tokenAnswer = """{"accessToken":"MADEUP-ANON","accessTokenExpirationTimestampMs":1800003600000,"isAnonymous":true}"""
        assertEquals(SessionFetch.SignedOut, web(page(), jar().apply { save(listOf(session)) }).fresh())
    }

    @Test fun aPageThatAsksForNoTokenGivesUpInTimeAndCloses() = runBlocking<Unit> {
        val b = FakeBrowser()
        val got = web(b, jar().apply { save(listOf(session)) }, limitMs = 200).fresh()
        assertIs<SessionFetch.Failed>(got)
        assertEquals(1, b.closed)
    }

    @Test fun cookiesSpotifyRenewedAreKept() = runBlocking<Unit> {
        val renewed = session.copy(value = "MADEUP-RENEWED")
        val b = FakeBrowser { method, _ ->
            if (method == "Page.navigate") emit("Fetch.requestPaused", obj("requestId" to "t", "request" to mapOf("url" to tokenUrl)))
            if (method == "Storage.getCookies") obj("cookies" to listOf(cookieJson(renewed), cookieJson(google))) else obj()
        }
        val j = jar().apply { save(listOf(session)) }
        assertIs<SessionFetch.Got>(web(b, j).fresh())
        assertEquals(listOf(renewed), jar().load())
    }

    @Test fun noCookieOrTokenEverReachesTheLog() = runBlocking<Unit> {
        val j = jar()
        val b = FakeBrowser { method, _ ->
            if (method == "Page.navigate") emit("Fetch.requestPaused", obj("requestId" to "t1", "request" to mapOf("url" to tokenUrl)))
            if (method == "Storage.getCookies") obj("cookies" to listOf(cookieJson(session))) else obj()
        }
        val w = web(b, j)
        w.signIn()
        w.fresh()
        assertTrue(logs.isNotEmpty())
        val all = logs.joinToString("\n")
        listOf(session.value, "MADEUP-ACCESS-TOKEN", other.value).forEach { assertFalse(it in all, "$it in the log") }
    }

    @Test fun theHiddenPageReachesSpotifyOnly() {
        val d = SpotifyWebSession::decide
        assertEquals(SpotifyWebSession.Decision.CARRY, d(tokenUrl, "Fetch"))
        assertEquals(SpotifyWebSession.Decision.PASS, d("https://open.spotify.com/", "Document"))
        assertEquals(SpotifyWebSession.Decision.PASS, d("https://open.spotifycdn.com/cdn/x.js", "Script"))
        assertEquals(SpotifyWebSession.Decision.REFUSE, d("https://i.scdn.co/image/x", "Image"))
        assertEquals(SpotifyWebSession.Decision.REFUSE, d("https://p.scdn.co/mp3-preview/x", "Media"))
        assertEquals(SpotifyWebSession.Decision.REFUSE, d("https://www.google.com/recaptcha/api.js", "Script"))
        assertEquals(SpotifyWebSession.Decision.REFUSE, d("https://spotify.com.example.invalid/", "Document"))
        assertEquals(SpotifyWebSession.Decision.PASS, d("data:image/png;base64,AA", "Image"))
    }

    @Test fun aKeptCookieGoesBackAsTheBrowserGaveIt() {
        val o = obj(*cookieJson(session).map { it.key to it.value }.toTypedArray())
        assertEquals(session, SpotifyWebSession.cookie(o))
        val p = SpotifyWebSession.cookieParam(session)
        assertEquals(true, p["httpOnly"])
        assertEquals(1_900_000_000.0, p["expires"])
        assertNull(SpotifyWebSession.cookie(JsonObject(mapOf("name" to JsonPrimitive("x")))))
    }
}
