package desktop.spotify

import com.prism.music.data.spotify.SessionFetch
import com.prism.music.data.spotify.SessionFetcher
import com.prism.music.data.spotify.SessionRules
import desktop.web.BrowserWindow
import desktop.web.Cdp
import desktop.web.CdpEvent
import desktop.web.WebBrowser
import desktop.web.obj
import desktop.web.str
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Base64

/**
 * "Sign in to Spotify" on the desktop (milestone 7, B7): the phone's web-player session ([SessionRules], read only),
 * with Edge or Chrome ([WebBrowser]) in place of Android's WebView.
 *
 * - [signIn]: Spotify's own sign-in page in a small browser window of its own (an empty profile). Prism never sees the
 *   password; once Spotify has set its session cookie, Prism takes Spotify's cookies (sealed: [SpotifyCookieJar]) and
 *   closes the window, whose profile is deleted. Signed in, Spotify's page asks for a token to become a player: it gets
 *   an empty answer, so the page can never show up among the listener's Spotify devices.
 * - [fresh] (a [SessionFetcher]): the phone's way to a token without copying Spotify's code. A headless browser with a
 *   new empty profile is given the kept cookies and loads `open.spotify.com`; when the page asks for its token, Prism
 *   sends that one request on with OkHttp, keeps the token, and gives the page an empty answer. Requests to any host
 *   that isn't Spotify's are refused, and so are pictures, sound and fonts (lighter). The browser is closed and its
 *   profile deleted as soon as the token came, or after [limitMs].
 * Nothing here logs a cookie or a token: lengths and codes only.
 */
class SpotifyWebSession(
    val jar: SpotifyCookieJar,
    private val browser: WebBrowser,
    private val http: OkHttpClient,
    private val now: () -> Long = System::currentTimeMillis,
    private val limitMs: Long = LIMIT_MS,
    private val signInMs: Long = SIGN_IN_MS,
    private val pollMs: Long = 500,
    private val log: (String) -> Unit = { System.err.println("spotify: $it") },
) : SessionFetcher {
    /** A browser to sign in with is on this computer. */
    val available: Boolean get() = browser.available

    /** The browser's user agent, as the last fetch saw it (the GraphQL reads send the same one). */
    @Volatile var userAgent: String = DEFAULT_AGENT
        private set

    sealed interface SignIn {
        /** Signed in: the cookies are sealed in [jar]. */
        data object Done : SignIn
        /** The listener closed the window, or the time ran out, before signing in. */
        data object Closed : SignIn
        /** No Edge or Chrome on this computer. */
        data object NoBrowser : SignIn
        /** The browser didn't start or stopped answering ([why] has no secret in it). */
        data class Failed(val why: String) : SignIn
    }

    /** Opens Spotify's sign-in page and waits (up to [signInMs]) for the listener to sign in. Cancelling closes it. */
    suspend fun signIn(): SignIn = withContext(Dispatchers.IO) {
        val w = browser.open(visible = true) ?: return@withContext if (browser.available) SignIn.Failed("the browser didn't start") else SignIn.NoBrowser
        try {
            val page = w.page()
            // The page signed in asks for a player's token: answered empty, here too.
            w.cdp.call("Fetch.enable", obj("patterns" to listOf(mapOf("urlPattern" to TOKEN_PATTERN))), page)
            w.cdp.call("Page.navigate", obj("url" to SIGN_IN), page)
            val done = withTimeoutOrNull(signInMs) {
                var saved: Boolean? = null
                while (saved == null) {
                    answerHeld(w.cdp)
                    val cookies = if (w.alive) runCatching { cookiesOf(w.cdp) }.getOrNull() else null
                    saved = when {
                        cookies == null -> false
                        SpotifyCookieJar.hasSession(cookies) -> {
                            // A moment more: Spotify sets the rest of its cookies on the way back to the player.
                            delay(pollMs)
                            answerHeld(w.cdp)
                            jar.save(runCatching { cookiesOf(w.cdp) }.getOrDefault(cookies))
                        }
                        else -> { delay(pollMs); null }
                    }
                }
                saved
            } ?: false
            if (done) { log("signed in on Spotify's page"); SignIn.Done } else SignIn.Closed
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!w.alive) SignIn.Closed else SignIn.Failed(e.javaClass.simpleName)
        } finally {
            w.close()
        }
    }

    /** Every token request the sign-in page made since last time gets its empty answer. */
    private suspend fun answerHeld(cdp: Cdp) {
        while (true) {
            val e = cdp.events.tryReceive().getOrNull() ?: return
            if (e.method == "Fetch.requestPaused") runCatching { empty(cdp, e) }
        }
    }

    /**
     * Signs out on this computer: the sealed cookies go, and any browser profile left on disk (each is deleted when its
     * run ends; a crash's is caught here, or before the next start when a window is open now).
     */
    fun signOut() {
        jar.wipe()
        browser.clean()
    }

    override suspend fun fresh(): SessionFetch {
        val cookies = jar.load()?.takeIf(SpotifyCookieJar::hasSession) ?: return SessionFetch.SignedOut
        return fetchWith(cookies)
    }

    /** The hidden page's run with [cookies] (none: Spotify answers for nobody, which the live check uses). */
    internal suspend fun fetchWith(cookies: List<WebCookie>): SessionFetch = withContext(Dispatchers.IO) {
        val started = now()
        val w = browser.open(visible = false) ?: return@withContext SessionFetch.Failed(if (browser.available) "the browser didn't start" else "no browser")
        try {
            val page = w.page()
            userAgent = w.userAgent().ifBlank { DEFAULT_AGENT }
            w.cdp.call("Storage.setCookies", obj("cookies" to cookies.map(::cookieParam)))
            w.cdp.call("Emulation.setUserAgentOverride", obj("userAgent" to userAgent), page)
            w.cdp.call("Fetch.enable", obj("patterns" to listOf(mapOf("urlPattern" to "*"))), page)
            // Not waited for here: its answer comes only once the page's own document request, held, is let through below.
            val navigate = async { runCatching { w.cdp.call("Page.navigate", obj("url" to PLAYER), page) } }
            val got = withTimeoutOrNull(limitMs) {
                for (e in w.cdp.events) {
                    if (e.method != "Fetch.requestPaused") continue
                    val r = held(w.cdp, e, cookies) ?: continue
                    return@withTimeoutOrNull r
                }
                null
            } ?: SessionFetch.Failed("the page asked for no token in ${limitMs / 1000} s")
            navigate.cancel()
            // Spotify may have renewed its cookies on the way: the renewed ones are kept.
            if (got is SessionFetch.Got) runCatching { cookiesOf(w.cdp) }.getOrNull()
                ?.filter { SpotifyCookieJar.isSpotify(it.domain) }
                ?.takeIf { SpotifyCookieJar.hasSession(it) && it.toSet() != cookies.toSet() }
                ?.let { jar.save(it) }
            log("session token: ${got.javaClass.simpleName} in ${now() - started} ms")
            got
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SessionFetch.Failed(e.javaClass.simpleName)
        } finally {
            w.close()
        }
    }

    /** One held request of the hidden page: refused, let through, or (the token request) carried. A result ends it. */
    private suspend fun held(cdp: Cdp, e: CdpEvent, cookies: List<WebCookie>): SessionFetch? {
        val id = e.params["requestId"].str() ?: return null
        val req = e.params["request"] as? JsonObject ?: return null
        val url = req["url"].str().orEmpty()
        return when (decide(url, e.params["resourceType"].str())) {
            // The browser may refuse one of these (the request went away, the page moved on): that request only, not
            // the run. A browser that stopped answering (an IOException) still ends it.
            Decision.REFUSE -> { ignoreRefusal { cdp.call("Fetch.failRequest", obj("requestId" to id, "errorReason" to "BlockedByClient"), e.session) }; null }
            Decision.PASS -> { ignoreRefusal { cdp.call("Fetch.continueRequest", obj("requestId" to id), e.session) }; null }
            Decision.CARRY -> {
                val headers = (req["headers"] as? JsonObject).orEmpty().mapValues { (_, v) -> v.str().orEmpty() }
                val result = carry(url, headers, cookies)
                runCatching { empty(cdp, e) }
                result
            }
        }
    }

    private suspend fun ignoreRefusal(block: suspend () -> Unit) {
        try { block() } catch (e: desktop.web.CdpException) { /* that one request only */ }
    }

    /** The session's cookies go to Spotify's token address only: a redirect is never followed with them. */
    private val carrier: OkHttpClient by lazy { http.newBuilder().followRedirects(false).followSslRedirects(false).build() }

    internal fun carry(url: String, pageHeaders: Map<String, String>, cookies: List<WebCookie>): SessionFetch = runCatching {
        val headers = SessionRules.carried(pageHeaders, SpotifyCookieJar.header(cookies, url))
        val req = Request.Builder().url(url).get().apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        carrier.newCall(req).execute().use { r -> SessionRules.answer(r.code, r.body.string(), now()) }
    }.getOrElse { SessionFetch.Failed(it.javaClass.simpleName) }

    enum class Decision { REFUSE, PASS, CARRY }

    companion object {
        const val PLAYER = "https://open.spotify.com/"
        const val SIGN_IN = "https://accounts.spotify.com/login?continue=https%3A%2F%2Fopen.spotify.com%2F"
        const val LIMIT_MS = 30_000L
        const val SIGN_IN_MS = 10 * 60_000L
        private const val TOKEN_PATTERN = "https://open.spotify.com/api/token*"
        private const val DEFAULT_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        private val HEAVY = setOf("Image", "Media", "Font")

        /** What the hidden page may do with a request ([SessionRules]: Spotify's hosts only; its token request carried). */
        fun decide(url: String, resourceType: String?): Decision {
            val u = url.toHttpUrlOrNull()
            if (u == null) return if (url.startsWith("data:") || url.startsWith("blob:")) Decision.PASS else Decision.REFUSE
            if (!SessionRules.isSpotify(u.host)) return Decision.REFUSE
            if (SessionRules.isTokenRequest(url)) return Decision.CARRY
            if (resourceType in HEAVY) return Decision.REFUSE
            return Decision.PASS
        }

        private suspend fun empty(cdp: Cdp, e: CdpEvent) {
            val id = e.params["requestId"].str() ?: return
            cdp.call("Fetch.fulfillRequest", obj("requestId" to id, "responseCode" to 204, "body" to Base64.getEncoder().encodeToString(ByteArray(0))), e.session)
        }

        /** Every cookie the browser holds, as [WebCookie]s. */
        private suspend fun cookiesOf(cdp: Cdp): List<WebCookie> =
            (cdp.call("Storage.getCookies")["cookies"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(::cookie) }

        internal fun cookie(o: JsonObject): WebCookie? {
            val name = o["name"].str() ?: return null
            val domain = o["domain"].str() ?: return null
            return WebCookie(
                name, o["value"].str().orEmpty(), domain, o["path"].str() ?: "/",
                (o["secure"] as? JsonPrimitive)?.booleanOrNull ?: false, (o["httpOnly"] as? JsonPrimitive)?.booleanOrNull ?: false,
                (o["expires"] as? JsonPrimitive)?.doubleOrNull ?: -1.0, o["sameSite"].str(),
            )
        }

        internal fun cookieParam(c: WebCookie): Map<String, Any?> = buildMap {
            put("name", c.name); put("value", c.value); put("domain", c.domain); put("path", c.path)
            put("secure", c.secure); put("httpOnly", c.httpOnly)
            if (c.expires > 0) put("expires", c.expires)
            c.sameSite?.let { put("sameSite", it) }
        }
    }
}
