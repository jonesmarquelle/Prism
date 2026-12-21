package desktop.services

import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.Executors

/**
 * "Listening to" on Discord (B5), the phone's DiscordPresence rules on the desktop's own way in: Prism talks to the
 * Discord app running on this computer through its local pipe ([DiscordIpc]), so there's no Discord sign-in in Prism
 * and no token anywhere. Off until the listener turns it on (Settings → Accounts & sharing, the phone's
 * `discord_presence` switch). As on the phone: the song, "by" its artists, its cover and a progress bar; only a new
 * song, a pause or play, or a seek that moves the bar by more than a few seconds is sent; paused or nothing playing
 * clears the status. With no Discord app open it waits quietly and tries again every [retryMs] while something plays.
 */
class DiscordStatus(
    private val ipc: DiscordIpc,
    private val scope: CoroutineScope,
    private val retryMs: Long = 20_000L,
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    enum class State { OFF, CONNECTING, CONNECTED, NO_DISCORD }

    private val _state = MutableStateFlow(State.OFF)
    val state: StateFlow<State> = _state

    /** The Discord app's signed-in user's name, once connected. */
    private val _userName = MutableStateFlow<String?>(null)
    val userName: StateFlow<String?> = _userName

    /** One thread talks to the pipe, in order. */
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-discord").apply { isDaemon = true } }
    private val pipeThread = executor.asCoroutineDispatcher()

    @Volatile private var enabled = false
    private var pending: JsonObject? = null
    /** [pending] isn't on Discord yet. */
    private var dirty = false
    private var lastKey: String? = null
    private var lastStart = 0L
    private var retry: Job? = null

    /** Turns the status on or off (the `discord_presence` setting). Off clears it and lets go of the pipe. */
    fun setEnabled(on: Boolean) {
        synchronized(this) {
            if (on == enabled) return
            enabled = on
            lastKey = null
            dirty = true
        }
        sync()
    }

    /** The playing song ([positionMs] into [durationMs]); null, or paused, clears the status. */
    fun show(song: Song?, playing: Boolean, positionMs: Long, durationMs: Long) {
        synchronized(this) {
            if (!enabled) return
            val start = now() - positionMs.coerceAtLeast(0)
            val key = if (song == null || !playing) "" else "${song.id}|${durationMs / 1000}"
            if (key == lastKey && (key.isEmpty() || kotlin.math.abs(start - lastStart) < 3_000)) return
            lastKey = key
            lastStart = start
            pending = if (key.isEmpty()) null else activity(song!!, positionMs, durationMs, now())
            dirty = true
        }
        sync()
    }

    /** Follows the player and the switch until [scope] ends. */
    fun watch(player: PlayerController, enabled: Flow<Boolean>): Job = scope.launch {
        launch { enabled.distinctUntilChanged().collect { setEnabled(it) } }
        launch {
            // Every change, and every 15 s while playing (the phone's widget update): show() sends only what changed.
            launch { while (true) { delay(15_000L); player.state.value.let { s -> show(s.current, s.playing, s.positionMs, s.durationMs) } } }
            player.state.collect { s -> show(s.current, s.playing, s.positionMs, s.durationMs) }
        }
    }

    /** Brings Discord in line with what should show, on the pipe's thread. */
    private fun sync() {
        scope.launch(pipeThread) { syncNow() }
    }

    internal fun syncNow() {
        val (on, activity, send) = synchronized(this) { Triple(enabled, pending, dirty) }
        if (!on) {
            if (ipc.connected) {
                runCatching { ipc.setActivity(null) }
                ipc.close()
            }
            _state.value = State.OFF
            return
        }
        if (!send && ipc.connected) return
        if (!ipc.connected) {
            // Nothing to show and nothing shown: no need to look for Discord yet.
            if (activity == null && !send) return
            _state.value = State.CONNECTING
            val user = runCatching { ipc.connect() }.getOrElse {
                System.err.println("discord: connection refused: ${it.javaClass.simpleName}")
                null
            }
            if (user == null) {
                _state.value = State.NO_DISCORD
                retryLater()
                return
            }
            _userName.value = user.takeIf { it.isNotBlank() }
            _state.value = State.CONNECTED
        }
        val ok = runCatching { ipc.setActivity(activity) }.onFailure {
            System.err.println("discord: status not sent: ${it.javaClass.simpleName}")
        }.isSuccess
        if (ok) {
            synchronized(this) { if (pending === activity) dirty = false }
        } else if (!ipc.connected) {
            _state.value = State.NO_DISCORD
            retryLater()
        }
    }

    private fun retryLater() {
        synchronized(this) {
            if (retry?.isActive == true) return
            retry = scope.launch(pipeThread) {
                delay(retryMs)
                synchronized(this@DiscordStatus) { retry = null; dirty = true }
                if (enabled && pending != null) syncNow()
            }
        }
    }

    override fun close() {
        synchronized(this) { enabled = false; retry?.cancel() }
        runCatching { executor.submit { if (ipc.connected) { runCatching { ipc.setActivity(null) }; ipc.close() } }.get(2, java.util.concurrent.TimeUnit.SECONDS) }
        executor.shutdown()
    }

    companion object {
        /**
         * Prism's Discord application, the phone's (playback/DiscordPresence.APP_ID; DiscordStatusTest checks they
         * match): it names the status "Prism" and lets Discord show song covers.
         */
        const val APP_ID = "1562457091980132382"

        /** What Discord shows for [song], as the phone's DiscordPresence.activity builds it. */
        fun activity(song: Song, positionMs: Long, durationMs: Long, now: Long): JsonObject = buildJsonObject {
            // 2: "Listening to", as music apps show.
            put("type", 2)
            put("details", song.title.take(128))
            put(
                "state",
                (if (song.isEpisode) song.primaryArtist else tr(R.string.by_2, song.artists.joinToString(", ") { it.name }))
                    .take(128).ifBlank { tr(R.string.app_name) },
            )
            // The Discord app takes a cover's address as it is (no upload, unlike the phone's gateway).
            song.thumbnail?.let { coverUrl(it) }?.let { cover ->
                putJsonObject("assets") {
                    put("large_image", cover)
                    put("large_text", (song.album?.title ?: song.title).take(128))
                }
            }
            if (!song.isLive && durationMs > 0) {
                val start = now - positionMs.coerceAtLeast(0)
                putJsonObject("timestamps") {
                    put("start", start)
                    put("end", start + durationMs)
                }
            }
        }

        /** A big enough cover for Discord (YouTube's image hosts take a size in the URL); only web covers. */
        fun coverUrl(url: String): String? {
            if (!url.startsWith("https://")) return null
            return if ("googleusercontent.com" in url || "ggpht.com" in url) url.replace(Regex("=w\\d+-h\\d+.*$"), "=w512-h512-l90-rj") else url
        }
    }
}
