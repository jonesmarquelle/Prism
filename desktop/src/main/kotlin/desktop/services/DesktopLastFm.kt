package desktop.services

import com.prism.music.data.lastfm.LastFm
import com.prism.music.data.model.Song
import desktop.player.PlayerController
import desktop.player.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Last.fm on the desktop (B4): the phone's own client ([LastFm], shared as it is: the same scrobble rules, half the
 * song or 4 minutes, never under 30 s, "Now playing", the offline queue, love on like), with its prefs (the session
 * key, the queue) in a sealed file ([SealedPrefsContext]), never the settings file.
 *
 * Connecting: the phone's page comes back to `prism://lastfm`, which a computer doesn't open, so the desktop uses
 * Last.fm's flow for desktop apps: it asks Last.fm for a token, opens Last.fm's own page in the browser for the
 * listener to allow Prism, and meanwhile asks every [pollMs] whether they have ([LastFm.finishSignIn], the phone's
 * swap of the token for a session). Prism never sees the password.
 */
class DesktopLastFm(
    val client: LastFm,
    private val http: OkHttpClient,
    private val scope: CoroutineScope,
    private val apiKey: String,
    private val apiSecret: String,
    /** Opens a page in the listener's browser; false when it couldn't. */
    private val openBrowser: (String) -> Boolean,
    private val api: String = API,
    private val pollMs: Long = 3_000L,
    private val timeoutMs: Long = 5 * 60_000L,
) {
    enum class Connecting { IDLE, WAITING, FAILED }

    private val _connecting = MutableStateFlow(Connecting.IDLE)
    /** Where connecting stands: waiting for the listener on Last.fm's page, or it didn't work. */
    val connecting: StateFlow<Connecting> = _connecting

    private var job: Job? = null

    /** Starts connecting: Last.fm's page opens in the browser; [connecting] says how it goes. */
    @Synchronized
    fun connect() {
        if (!client.available) return
        job?.cancel()
        _connecting.value = Connecting.WAITING
        job = scope.launch {
            val ok = runCatching {
                val token = token() ?: return@runCatching false
                if (!openBrowser(authPage(token))) return@runCatching false
                val until = System.currentTimeMillis() + timeoutMs
                while (isActive && System.currentTimeMillis() < until) {
                    delay(pollMs)
                    if (client.finishSignIn(token)) return@runCatching true
                }
                false
            }.getOrElse { e ->
                if (e is kotlinx.coroutines.CancellationException) throw e
                System.err.println("lastfm: connecting failed: ${e.javaClass.simpleName}")
                false
            }
            _connecting.value = if (ok) Connecting.IDLE else Connecting.FAILED
        }
    }

    /** Stops waiting for Last.fm's page. */
    @Synchronized
    fun cancel() {
        job?.cancel()
        job = null
        _connecting.value = Connecting.IDLE
    }

    /** Last.fm's page asking the listener to let Prism scrobble, for [token]. */
    fun authPage(token: String): String =
        "https://www.last.fm/api/auth/?api_key=" + enc(apiKey) + "&token=" + enc(token)

    /** A token for connecting (`auth.getToken`, signed with Prism's secret), or null when Last.fm gave none. */
    internal suspend fun token(): String? = withContext(Dispatchers.IO) {
        val params = mapOf("method" to "auth.getToken", "api_key" to apiKey)
        val form = FormBody.Builder().apply {
            params.forEach { (k, v) -> add(k, v) }
            add("api_sig", LastFm.signature(params, apiSecret))
            add("format", "json")
        }.build()
        val req = Request.Builder().url(api).post(form).header("User-Agent", "Prism/${desktop.app.BuildInfo.VERSION}").build()
        http.newCall(req).execute().use { r ->
            runCatching { JSON.parseToJsonElement(r.body.string()).jsonObject["token"]?.jsonPrimitive?.contentOrNull }.getOrNull()
                ?.takeIf { it.isNotBlank() }
        }
    }

    /** Follows the player ([ScrobbleFeed]) until [scope] ends; nothing is fed while history is paused, as on the phone. */
    fun watch(player: PlayerController, historyPaused: () -> Boolean): Job =
        ScrobbleFeed({ client.started(it) }, { song, ms -> client.heard(song, ms) }, historyPaused).watch(player, scope)

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")

    companion object {
        const val API = "https://ws.audioscrobbler.com/2.0/"
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}

/**
 * The player's plays for Last.fm, as the phone's PlaybackService feeds them: [started] as each new listen starts
 * (another song, or the same one again; not a seek), and [heard] with each stretch of it heard (playing, not waiting
 * for data or a failed song's skip), so the client scrobbles once enough was heard. While history is paused nothing
 * goes (no "Now playing" either).
 */
class ScrobbleFeed(
    private val started: (Song) -> Unit,
    private val heard: (Song, Long) -> Unit,
    private val historyPaused: () -> Boolean,
    /** A clock that only goes forward, in ms. */
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var tracked: Song? = null
    private var trackedKey = 0L
    private var heardSince = -1L

    /** Follows [player] in [scope]: each state, and every few seconds while nothing changes (so a long song is counted as it plays). */
    fun watch(player: PlayerController, scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        launch { while (isActive) { delay(TICK_MS); onState(player.state.value) } }
        player.state.collect { onState(it) }
    }

    @Synchronized
    fun onState(s: PlayerState) {
        val t = elapsedMs()
        val before = tracked
        if (heardSince >= 0 && before != null) {
            val ms = t - heardSince
            if (ms > 0 && !historyPaused()) heard(before, ms)
        }
        heardSince = -1
        val song = s.current
        if (song?.id != before?.id || (song != null && s.playKey != trackedKey)) {
            tracked = song
            trackedKey = s.playKey
            if (song != null && !historyPaused()) started(song)
        }
        if (song != null && s.playing && !s.buffering && !s.skipping) heardSince = t
    }

    private companion object { const val TICK_MS = 5_000L }
}
