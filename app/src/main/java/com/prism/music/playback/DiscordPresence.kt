package com.prism.music.playback

import com.prism.music.R
import com.prism.music.tr
import android.content.Context
import android.util.Log
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Discord Rich Presence: "Listening to Prism" with the song, artist and a progress bar on the listener's Discord
 * profile. Discord has no Android SDK for this, so (as other Android music players do) Prism connects to Discord's
 * gateway as the listener, with the session from signing in to Discord inside Prism, and only ever updates the
 * presence. Off until the listener turns it on; the session stays on this phone (`discord` prefs, never in backups)
 * and nothing is sent anywhere but Discord. While nothing plays, the status is cleared.
 */
class DiscordPresence(
    context: Context,
    http: OkHttpClient,
    private val scope: CoroutineScope,
    private val gatewayUrl: String = GATEWAY,
    /** How long to wait before try number n + 1 (n from 0). */
    private val backoffMs: (Int) -> Long = { n -> (5_000L shl n.coerceAtMost(6)).coerceAtMost(300_000L) },
    /** Discord's REST address (a test points it at its own computer). */
    private val apiBase: String = API,
    /**
     * Seals the sign-in before it's written (1.9.0, I368): the Android Keystore under its own key, as Spotify's tokens are, so
     * the `discord` file holds nothing usable on its own. The tests pass a plain one.
     */
    private val box: com.prism.music.data.spotify.TokenBox = com.prism.music.data.spotify.KeystoreBox(com.prism.music.data.spotify.KeystoreBox.DISCORD_ALIAS),
) {
    private val prefs = context.getSharedPreferences("discord", Context.MODE_PRIVATE)
    private val http = http.newBuilder().pingInterval(java.time.Duration.ZERO).build()

    /** FAILED: [MAX_TRIES] tries in a row didn't get through; [failure] says why, until Try again (#597). */
    enum class State { OFF, CONNECTING, CONNECTED, SIGNED_OUT, FAILED }

    /** Why the last tries failed: what Discord closed the connection with, what it answered instead, or neither (the network). */
    data class Failure(val closeCode: Int? = null, val httpCode: Int? = null)

    private val _state = MutableStateFlow(State.OFF)
    val state: StateFlow<State> = _state

    private val _failure = MutableStateFlow<Failure?>(null)
    val failure: StateFlow<Failure?> = _failure

    /** Starts over after [State.FAILED]: [MAX_TRIES] more tries (Settings → Accounts & sharing → Discord → Try again). */
    fun tryAgain() {
        failures = 0
        retries = 0
        reconnect()
    }

    /** The signed-in Discord user's name, for Settings. */
    val userName = MutableStateFlow(prefs.getString("user", null))

    /** Signed in: a sealed sign-in is kept (or an older Prism's plain one, sealed at its first read). Nothing is unsealed here. */
    val signedIn: Boolean get() = !prefs.getString(SEALED, null).isNullOrBlank() || !prefs.getString(PLAIN, null).isNullOrBlank()

    /** Guards the sign-in's reads and writes: one seal at a time, so two first reads can't both make a key (review of I368). */
    private val tokenLock = Any()

    /** The sign-in once unsealed, so the Keystore is asked once per run, not on every song or reconnect. */
    @Volatile private var cached: String? = null

    init {
        // An older Prism's plain sign-in is sealed now: with presence off nothing else would ever read it (1.9.0 check, P4).
        if (prefs.contains(PLAIN)) scope.launch(kotlinx.coroutines.Dispatchers.IO) { token() }
    }

    fun signIn(token: String) {
        synchronized(tokenLock) {
            // Sealed before it's written; if it can't be sealed it isn't kept at all (never written plain).
            val sealed = runCatching { box.seal(token) }.getOrNull()
            if (sealed == null) AudioDiagnostics.log("discord", "the sign-in couldn't be sealed, so it wasn't kept")
            prefs.edit().remove(PLAIN).apply { if (sealed != null) putString(SEALED, sealed) else remove(SEALED) }.apply()
            cached = if (sealed != null) token else null
        }
        tryAgain()
    }

    /**
     * The sign-in, unsealed. An older Prism's plain one (before 1.9.0) is sealed here, and the plain copy removed once the
     * sealed one has been seen to open; until then it stays, so a Keystore that fails can't lose the sign-in. A sealed one
     * that doesn't open is left as it is (a passing Keystore error mustn't sign anyone out); the next try reads it again.
     */
    private fun token(): String? {
        cached?.let { return it }
        synchronized(tokenLock) {
            cached?.let { return it }
            prefs.getString(SEALED, null)?.let { sealed ->
                val open = runCatching { box.open(sealed) }.getOrNull()?.ifBlank { null }
                cached = open
                return open
            }
            val plain = prefs.getString(PLAIN, null)?.ifBlank { null } ?: return null
            runCatching { box.seal(plain).takeIf { box.open(it) == plain } }.getOrNull()?.let { prefs.edit().putString(SEALED, it).remove(PLAIN).apply() }
            cached = plain
            return plain
        }
    }

    fun signOut() {
        synchronized(tokenLock) {
            cached = null
            prefs.edit().clear().apply()
            (box as? com.prism.music.data.spotify.KeystoreBox)?.forget()
        }
        userName.value = null
        stop()
        _state.value = State.SIGNED_OUT
    }

    private var enabled = false
    private var socket: WebSocket? = null
    private var heartbeat: Job? = null
    private var sequence: Int? = null
    private var ready = false
    private var retries = 0
    /** Connections lost in a row without getting through (READY), for giving up at [MAX_TRIES]. */
    private var failures = 0

    /** What's playing: the last [show]n song and its timing, sent again after a reconnect. */
    private var pending: JsonObject? = null

    /** Turns presence on or off (Settings → Discord). */
    fun setEnabled(on: Boolean) {
        if (on == enabled) return
        enabled = on
        lastKey = null
        if (on) tryAgain() else stop()
    }

    /** The playing song ([positionMs] into [durationMs]); null, or paused, clears the status. */
    fun show(song: Song?, playing: Boolean, positionMs: Long, durationMs: Long) {
        if (!enabled) return
        // Called often (every change and every 15 s while playing): only a new song, a pause or play, or a seek that
        // moved the progress bar by more than a few seconds goes to Discord.
        val start = System.currentTimeMillis() - positionMs
        val key = if (song == null || !playing) "" else "${song.id}|${durationMs / 1000}"
        if (key == lastKey && (key.isEmpty() || kotlin.math.abs(start - lastStart) < 3_000)) return
        val newSong = key.isNotEmpty() && key != lastKey
        lastKey = key
        lastStart = start
        pending = if (key.isEmpty()) null else activity(song!!, positionMs, durationMs)
        if (ready) sendPresence()
        // Given up (a train's tunnel, a network that came back): a new song tries again, so presence returns by itself.
        else if (newSong && _state.value == State.FAILED) tryAgain()
    }

    private var lastKey: String? = null
    private var lastStart = 0L

    /** Covers Discord has taken in (cover URL → "mp:external/…"), so a song's art is asked for once. */
    private val art = java.util.concurrent.ConcurrentHashMap<String, String>()

    private fun activity(song: Song, positionMs: Long, durationMs: Long): JsonObject = buildJsonObject {
        put("name", "Prism")
        // 2: "Listening to", as music apps show.
        put("type", 2)
        // The cover: Discord only shows pictures for an application's activity, through its media proxy (an
        // "external asset" made from the cover's URL). Without Prism's application id, no picture at all.
        if (APP_ID.isNotBlank()) {
            put("application_id", APP_ID)
            val cover = song.thumbnail?.let { coverUrl(it) }
            val asset = cover?.let { art[it] }
            if (asset != null) putJsonObject("assets") {
                put("large_image", asset)
                put("large_text", (song.album?.title ?: song.title).take(128))
            } else if (cover != null) fetchArt(song.id, cover)
        }
        put("details", song.title.take(128))
        put("state", (if (song.isEpisode) song.primaryArtist else tr(R.string.by_2, song.artists.joinToString(", ") { it.name })).take(128).ifBlank { tr(R.string.app_name) })
        if (!song.isLive && durationMs > 0) {
            val start = System.currentTimeMillis() - positionMs.coerceAtLeast(0)
            putJsonObject("timestamps") {
                put("start", start)
                put("end", start + durationMs)
            }
        }
    }

    /** A big enough cover for Discord (YouTube's image hosts take a size in the URL). */
    private fun coverUrl(url: String): String? {
        if (!url.startsWith("https://")) return null // local files' covers live on the phone
        return if ("googleusercontent.com" in url || "ggpht.com" in url) url.replace(Regex("=w\\d+-h\\d+.*$"), "=w512-h512-l90-rj") else url
    }

    /** Asks Discord to take in [cover] for Prism's application, then sends the presence again with it (same song). */
    private fun fetchArt(songId: String, cover: String) {
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            // Read here, off the main thread: the first read asks the Keystore.
            val token = token() ?: return@launch
            val path = try {
                val body = buildJsonObject { put("urls", buildJsonArray { add(kotlinx.serialization.json.JsonPrimitive(cover)) }) }.toString()
                val req = Request.Builder().url("$apiBase/applications/$APP_ID/external-assets")
                    .header("Authorization", token)
                    .post(body.toRequestBody("application/json".toMediaTypeOrNull()))
                    .build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) {
                        Log.w("PrismDiscord", "cover: HTTP ${r.code}")
                        // I286 (1.8.9.6): the playback log says why a cover never showed: the code only, never the token or the URL.
                        AudioDiagnostics.log("discord", "cover: Discord answered HTTP ${r.code}")
                        return@use null
                    }
                    InnerTube.json.parseToJsonElement(r.body.string()).let { it as? kotlinx.serialization.json.JsonArray }
                        ?.firstOrNull()?.jsonObject?.get("external_asset_path")?.jsonPrimitive?.contentOrNull
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // The class only: an exception's own words can carry the address.
                AudioDiagnostics.log("discord", "cover: ${e.javaClass.simpleName}")
                null
            } ?: return@launch
            art[cover] = "mp:$path"
            // Still the same song: send it again, now with its cover.
            if (lastKey?.startsWith("$songId|") == true) {
                val now = pending ?: return@launch
                pending = buildJsonObject {
                    now.forEach { (k, v) -> put(k, v) }
                    putJsonObject("assets") { put("large_image", "mp:$path") }
                }
                if (ready) sendPresence()
            }
        }
    }

    private fun sendPresence() {
        val activities = buildJsonArray { pending?.let { add(it) } }
        send(buildJsonObject {
            put("op", 3)
            putJsonObject("d") {
                put("since", 0)
                put("activities", activities)
                put("status", "online")
                put("afk", false)
            }
        })
    }

    private fun send(msg: JsonObject) { socket?.send(msg.toString()) }

    private fun stop() {
        heartbeat?.cancel()
        // Leaving takes the status with it.
        socket?.close(1000, null)
        socket = null
        ready = false
        if (_state.value != State.SIGNED_OUT) _state.value = State.OFF
        _failure.value = null
    }

    private fun reconnect() {
        stop()
        if (!enabled) return
        val token = token()
        if (token.isNullOrBlank()) return
        _state.value = State.CONNECTING
        AudioDiagnostics.log("discord", "connecting (try ${failures + 1} of $MAX_TRIES)")
        val req = Request.Builder().url(gatewayUrl).build()
        socket = http.newWebSocket(req, Listener(token))
    }

    /** Stops trying and says why (#597); a new song, Try again or turning presence back on starts over. */
    private fun giveUp(why: Failure) {
        Log.w("PrismDiscord", "gave up after $failures tries: $why")
        AudioDiagnostics.log("discord", "gave up after $failures tries: $why")
        stop()
        _failure.value = why
        _state.value = State.FAILED
    }

    private inner class Listener(private val token: String) : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            if (webSocket !== socket) return
            val msg = runCatching { InnerTube.json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
            msg["s"]?.jsonPrimitive?.intOrNull?.let { sequence = it }
            when (msg["op"]?.jsonPrimitive?.int) {
                10 -> { // Hello: start the heartbeat and say who we are.
                    val interval = msg["d"]?.jsonObject?.get("heartbeat_interval")?.jsonPrimitive?.intOrNull?.toLong() ?: 41_250L
                    heartbeat?.cancel()
                    heartbeat = scope.launch {
                        delay((interval * Math.random()).toLong())
                        while (isActive) {
                            webSocket.send(buildJsonObject { put("op", 1); put("d", sequence) }.toString())
                            delay(interval)
                        }
                    }
                    webSocket.send(buildJsonObject {
                        put("op", 2)
                        putJsonObject("d") {
                            put("token", token)
                            put("intents", 0)
                            putJsonObject("properties") {
                                put("os", "Android")
                                put("browser", "Discord Android")
                                put("device", android.os.Build.MODEL)
                            }
                        }
                    }.toString())
                }
                0 -> if (msg["t"]?.jsonPrimitive?.contentOrNull == "READY") {
                    ready = true
                    retries = 0
                    failures = 0
                    _state.value = State.CONNECTED
                    AudioDiagnostics.log("discord", "connected: presence on")
                    val user = msg["d"]?.jsonObject?.get("user")?.jsonObject
                    (user?.get("global_name")?.jsonPrimitive?.contentOrNull ?: user?.get("username")?.jsonPrimitive?.contentOrNull)?.let {
                        userName.value = it
                        prefs.edit().putString("user", it).apply()
                    }
                    sendPresence()
                }
                7, 9 -> { AudioDiagnostics.log("discord", "Discord asked to reconnect (op ${msg["op"]})"); retry() } // Discord asks for a reconnect / the session is no longer valid.
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = run {
            if (webSocket === socket) AudioDiagnostics.log("discord", "closed by Discord: code $code${reason.take(80).let { if (it.isBlank()) "" else " ($it)" }}")
            closed(webSocket, code, null)
        }
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            Log.w("PrismDiscord", "gateway failed: $t (HTTP ${response?.code})")
            // #597: the exception's class and the HTTP code only (never the token, never a message that may carry one).
            if (webSocket === socket) AudioDiagnostics.log("discord", "connection failed: ${t.javaClass.simpleName} (HTTP ${response?.code ?: "-"})")
            closed(webSocket, -1, response?.code)
        }

        private fun closed(webSocket: WebSocket, code: Int, httpCode: Int?) {
            if (webSocket !== socket) return
            heartbeat?.cancel()
            ready = false
            // 4004: the session isn't valid any more (password changed, signed out elsewhere).
            if (code == 4004) { signOut(); return }
            failures++
            if (failures >= MAX_TRIES) { giveUp(Failure(closeCode = code.takeIf { it > 0 }, httpCode = httpCode)); return }
            retry()
        }
    }

    companion object {
        private const val API = "https://discord.com/api/v9"
        private const val GATEWAY = "wss://gateway.discord.gg/?v=10&encoding=json"

        /** The sealed sign-in (1.9.0, I368), and where Prism before 1.9.0 kept it plain (read once, then sealed). */
        const val SEALED = "token_sealed"
        const val PLAIN = "token"

        /** Tries in a row before Prism stops and says it can't reach Discord (#597). */
        const val MAX_TRIES = 3

        /**
         * Prism's Discord application (Discord Developer Portal → New Application "Prism" → Application ID). It names
         * the activity and lets Discord show song covers; blank sends the status without a picture.
         */
        const val APP_ID = "1562457091980132382"
    }

    /** Back off (5 s, 10 s … up to 5 min) and connect again, while presence is on. */
    private fun retry() {
        if (!enabled) return
        val wait = backoffMs(retries)
        retries++
        // A Try again in the meantime starts its own tries: this one is dropped.
        val tryNo = retries
        scope.launch { delay(wait); if (enabled && retries == tryNo && _state.value != State.FAILED) reconnect() }
    }
}
