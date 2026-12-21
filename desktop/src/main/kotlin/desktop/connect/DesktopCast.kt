package desktop.connect

import com.prism.music.R
import com.prism.music.connect.CastFormat
import com.prism.music.connect.CastMedia
import com.prism.music.connect.Describe
import com.prism.music.connect.Didl
import com.prism.music.connect.GoogleCastLink
import com.prism.music.connect.MediaServer
import com.prism.music.connect.PcmBody
import com.prism.music.connect.ProtocolInfo
import com.prism.music.connect.Renderer
import com.prism.music.connect.RendererControl
import com.prism.music.connect.RendererKind
import com.prism.music.connect.RendererLink
import com.prism.music.connect.Ssdp
import com.prism.music.data.model.Song
import com.prism.music.data.model.hiRes
import com.prism.music.tr
import desktop.player.PlayerController
import desktop.player.PlayerState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import kotlin.math.abs
import kotlin.math.roundToInt

/** Where casting is: nowhere, reaching a device, or playing on one ([volume] 0–100 when it says; [loading] a song). */
sealed interface CastState {
    data object Idle : CastState
    data class Connecting(val renderer: Renderer) : CastState
    data class Casting(val renderer: Renderer, val volume: Int?, val loading: Boolean = false) : CastState
}

/**
 * B39 and B40: casting from this computer to speakers and TVs on the home network, UPnP / DLNA and Sonos ([RendererControl])
 * and Google Cast ([GoogleCastLink]), with the phone's own protocol code. The phone's Cast.kt is tied to its player
 * (ExoPlayer); this is the desktop's door to the same thing, through [PlayerController] only (the player's internals
 * are never touched):
 * - the player stays the clock and the queue: while casting it plays on silenced ([PlayerController.setCastSilent], its
 *   volume left as it is), so the queue, lyrics, Up next and the media keys go on as before; its volume (the bar's
 *   slider, the web remote's) is the speaker's while casting, and starts at the speaker's own;
 * - the song it plays is decoded once more here ([CastAudio]) as WAV (or L16) and offered on the [MediaServer], on this
 *   computer's home card only, under a link that's new each session; the device is told to play it;
 * - what the player does (another song, play, pause, a seek) goes to the device; the device's place is read every
 *   [pollMs], and a device that stops answering ends casting.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopCast(
    private val player: PlayerController,
    private val audio: CastAudio,
    private val http: OkHttpClient,
    /** The home card's address: speakers are looked for from it, and fetch songs from it. Null: off the network. */
    private val home: () -> InetAddress?,
    /** Google Cast devices found by mDNS ([Nearby.casts]); none when null. */
    private val nearby: Nearby? = null,
    private val server: MediaServer = MediaServer(),
    private val linkFor: (Renderer) -> RendererLink = { r -> if (r.kind == RendererKind.GOOGLE_CAST) GoogleCastLink(r) else RendererControl(http, r) },
    /** Where SSDP searches go (the multicast group; a fake speaker in tests). */
    private val ssdpTo: InetSocketAddress = InetSocketAddress(Ssdp.ADDRESS, Ssdp.PORT),
    private val pollMs: Long = POLL_MS,
    private val searchEveryMs: Long = SEARCH_EVERY_MS,
    /** How long a device may play something that isn't Prism's before casting counts as over (shorter in tests). */
    private val foreignAfterMs: Long = FOREIGN_AFTER_MS,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    /** The SSDP searches while something looks; cancelled with the rest by [close]. */
    private val searching = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val wire = Mutex()

    private val _state = MutableStateFlow<CastState>(CastState.Idle)
    val state: StateFlow<CastState> = _state.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Things to tell the listener ("Couldn't reach …"). */
    val events: SharedFlow<String> = _events.asSharedFlow()

    private val upnp = MutableStateFlow<List<Renderer>>(emptyList())
    /** Speakers and TVs found while something looks ([look]): UPnP / DLNA and Sonos, then Google Cast. */
    val renderers: StateFlow<List<Renderer>> = combine(upnp, nearby?.casts ?: MutableStateFlow(emptyList())) { a, b ->
        (a + b).distinctBy { it.id }.sortedBy { it.name.lowercase() }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val casting: Boolean get() = _state.value is CastState.Casting

    // ------------------------------------------------------------ Finding

    private var lookers = 0
    private var search: Job? = null
    private var castLook: Closeable? = null

    /** Looks for speakers and TVs until the result is closed (a page with the list is open). */
    @Synchronized fun look(): Closeable {
        if (lookers++ == 0) {
            castLook = nearby?.look()
            val bind = home()
            if (bind != null) search = searching.launch {
                while (isActive) {
                    val job = coroutineContext[Job]
                    runCatching {
                        SsdpOnCard.run(bind, 3_000, ssdpTo, stop = { job?.isActive != true }) { m, _ ->
                            m.location?.let { loc -> launch { describe(loc) } }
                        }
                    }
                    delay(searchEveryMs)
                }
            }
        }
        var closed = false
        return Closeable {
            synchronized(this) {
                if (closed) return@synchronized
                closed = true
                if (--lookers == 0) {
                    search?.cancel(); search = null
                    runCatching { castLook?.close() }; castLook = null
                    upnp.value = emptyList()
                    described.clear()
                }
            }
        }
    }

    private val described = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun describe(location: String) {
        val now = System.currentTimeMillis()
        val last = described[location]
        if (last != null && now - last < REDESCRIBE_MS) return
        // Kept small: a network that answers with many links can't grow it without end.
        if (described.size >= MAX_DESCRIBED) described.entries.removeIf { now - it.value >= REDESCRIBE_MS }
        if (described.size >= MAX_DESCRIBED) return
        described[location] = now
        val r = Describe.fetch(http, location) ?: return
        synchronized(upnp) { upnp.value = upnp.value.filterNot { it.id == r.id } + r }
    }

    // ------------------------------------------------------------ Casting

    private class Loaded(val song: Song, val playKey: Long, val key: String, val format: CastFormat, val startMs: Long) {
        @Volatile var started = false
        @Volatile var loadedAt = System.currentTimeMillis()
    }

    private inner class Session(val renderer: Renderer, val ctl: RendererLink, val host: String, val sink: Set<String>) {
        @Volatile var current: Loaded? = null
        /** The song (and the player's play key) the device is meant to have: sent, being sent, or that couldn't be. */
        @Volatile var target: Pair<String, Long>? = null
        /** [target] couldn't be read to send it, and whether the player has since waited for it too (W7): sent once more when that plays. */
        @Volatile var unsent: Pair<String, Long>? = null
        @Volatile var playerWaited = false
        @Volatile var wantPlaying = false
        @Volatile var volume: Int? = null
        @Volatile var misses = 0
        @Volatile var foreign = 0
        val refused = HashSet<CastFormat>()
        /** The player's own volume before casting, given back after. */
        var localVolume = 1f
        /** The player's volume as last sent to the speaker (a change after it is the listener's). */
        @Volatile var sentVolume = -1f
        var watch: Job? = null
        var poll: Job? = null
        var lastLocal = 0L
        var lastLocalAt = 0L
        var lastCommandAt = 0L
    }

    @Volatile private var session: Session? = null
    private var loadJob: Job? = null
    private var loadGen = 0

    private suspend fun <T> onWire(block: suspend () -> T): T = wire.withLock { block() }

    /** Starts casting to [r]: what's playing goes there, from its place. */
    fun connect(r: Renderer) {
        if (r.kind == RendererKind.PRISM_TV) return
        val now = _state.value
        // Only a device on the local network: a description or an announcement could name any address.
        if (!onLocalNetwork(r)) { _events.tryEmit(tr(R.string.couldn_t_reach_make_sure_it, r.name)); return }
        if (now is CastState.Casting && now.renderer.id == r.id) return
        scope.launch {
            if (session != null) end(null, keepPlaying = true)
            _state.value = CastState.Connecting(r)
            val ctl = runCatching { linkFor(r) }.getOrNull()
            val host = home()?.hostAddress
            val wait = if (r.kind == RendererKind.GOOGLE_CAST) 25_000L else 8_000L
            val reachable = ctl != null && host != null &&
                runCatching { withTimeoutOrNull(wait) { onWire { ctl.transport() } } }.getOrNull() != null
            if (!reachable || !withContext(Dispatchers.IO) { server.start() }) {
                ctl?.let { c -> scope.launch(NonCancellable) { runCatching { c.close() } } }
                if (_state.value == CastState.Connecting(r)) _state.value = CastState.Idle
                _events.tryEmit(tr(R.string.couldn_t_reach_make_sure_it, r.name))
                return@launch
            }
            if (_state.value != CastState.Connecting(r)) { scope.launch(NonCancellable) { runCatching { ctl!!.close() } }; return@launch }
            server.newSession()
            val s = Session(r, ctl!!, host!!, runCatching { onWire { ctl.sinkMimes() } }.getOrDefault(emptySet()))
            s.volume = runCatching { onWire { ctl.volume() } }.getOrNull()
            // The player plays on silenced: the speaker plays instead. Its volume slider becomes the speaker's, from
            // where the speaker is (never 0 from here, which "Volume at zero pauses" would take for a pause).
            s.localVolume = player.state.value.volume
            player.setCastSilent(true)
            s.volume?.takeIf { it > 0 }?.let { v -> player.setVolume(v / 100f) }
            s.sentVolume = player.state.value.volume
            session = s
            publish(s)
            val st = player.state.value
            st.current?.let { song -> load(s, song, st.playKey, player.positionNow(), st.playing) }
            s.watch = scope.launch { player.state.collect { onPlayer(s, it) } }
            s.poll = scope.launch { poll(s) }
        }
    }

    /** Stops casting: the speaker stops, and the music is paused here (or plays on here with [keepPlaying]). */
    fun disconnect(message: String? = null, keepPlaying: Boolean = false) {
        scope.launch { end(message, keepPlaying) }
    }

    /** The speaker's volume, 0–100: the player's volume while casting, so the slider and the web remote show it. */
    fun setVolume(v: Int) {
        if (session == null) return
        player.setVolume(v.coerceIn(0, 100) / 100f)
    }

    /** Sends [v] (0–100) to the speaker. */
    private fun sendVolume(s: Session, v: Int) {
        s.volume = v.coerceIn(0, 100)
        s.lastCommandAt = System.currentTimeMillis()
        publish(s)
        scope.launch { runCatching { onWire { s.ctl.setVolume(v.coerceIn(0, 100)) } } }
    }

    private suspend fun end(message: String?, keepPlaying: Boolean) {
        val s = session ?: run { if (_state.value !is CastState.Idle) _state.value = CastState.Idle; return }
        session = null
        s.watch?.cancel(); s.poll?.cancel(); loadJob?.cancel()
        scope.launch(NonCancellable) {
            withTimeoutOrNull(5_000) { runCatching { onWire { s.ctl.stop() } } }
            runCatching { s.ctl.close() }
        }
        // Links from this session stop working, and what the speaker was still fetching is cut off.
        // No suspending from here on: end() may run inside the poll it just cancelled.
        server.newSession()
        server.stop()
        if (!keepPlaying) player.pause()
        if (player.state.value.volume != s.localVolume) player.setVolume(s.localVolume)
        player.setCastSilent(false)
        _state.value = CastState.Idle
        message?.let { _events.tryEmit(it) }
    }

    private fun publish(s: Session, loading: Boolean? = null) {
        if (session !== s) return
        val was = _state.value as? CastState.Casting
        _state.value = CastState.Casting(s.renderer, s.volume, loading ?: (was?.loading ?: false))
    }

    /** The player changed: another song, play or pause, its volume (which is the speaker's now). */
    private fun onPlayer(s: Session, st: PlayerState) {
        if (session !== s) return
        if (st.volume != s.sentVolume) {
            // The volume slider (or the web remote) while casting: the speaker's volume; the player stays silent.
            s.sentVolume = st.volume
            sendVolume(s, (st.volume * 100).roundToInt())
        }
        val song = st.current
        when {
            song == null -> if (s.target != null) {
                s.target = null
                s.current = null
                scope.launch { runCatching { onWire { s.ctl.stop() } } }
            }
            s.target != (song.id to st.playKey) -> load(s, song, st.playKey, player.positionNow(), st.playing)
            // The network went while the song was being sent: the player waited for it and plays on, so the speaker does too.
            s.unsent == s.target && st.buffering -> s.playerWaited = true
            s.unsent == s.target && s.playerWaited -> load(s, song, st.playKey, player.positionNow(), st.playing)
            st.playing != s.wantPlaying -> {
                s.wantPlaying = st.playing
                s.lastCommandAt = System.currentTimeMillis()
                // Still being sent: it plays (or not) as it arrives.
                if (s.current?.song?.id == song.id) scope.launch { runCatching { onWire { if (st.playing) s.ctl.play() else s.ctl.pause() } } }
            }
        }
    }

    private fun keyFor(song: Song, format: CastFormat) = song.id.replace(Regex("[^A-Za-z0-9_-]"), "_") + "." + format.ext

    private fun format(s: Session): CastFormat {
        if (CastFormat.WAV in s.refused) return CastFormat.L16
        return ProtocolInfo.choose(s.sink, null).first.takeUnless { it == CastFormat.L16 && CastFormat.L16 in s.refused } ?: CastFormat.WAV
    }

    private fun load(s: Session, song: Song, playKey: Long, startMs: Long, play: Boolean) {
        if (session !== s) return
        val gen = ++loadGen
        s.target = song.id to playKey
        s.unsent = null
        s.playerWaited = false
        s.wantPlaying = play
        s.lastCommandAt = System.currentTimeMillis()
        loadJob?.cancel()
        publish(s, loading = true)
        loadJob = scope.launch {
            if (song.isLive) {
                publish(s, loading = false)
                _events.tryEmit(tr(R.string.couldn_t_send_to, song.title, s.renderer.name, tr(R.string.it_didn_t_load)))
                return@launch
            }
            val format = format(s)
            val ready = runCatching { withContext(Dispatchers.IO) { prepare(s, song, format) } }
            if (gen != loadGen || session !== s) return@launch
            val (url, meta, media) = ready.getOrElse { e ->
                if (e is CancellationException) throw e
                s.playerWaited = player.state.value.let { it.playing && it.buffering }
                s.unsent = s.target
                publish(s, loading = false)
                _events.tryEmit(tr(R.string.couldn_t_send_to, song.title, s.renderer.name, e.message ?: tr(R.string.it_didn_t_load)))
                return@launch
            }
            // Played only if it still should be (a pause while it was getting ready counts).
            // Whether Play went out with it: the call is off this thread, so a pause can land while it's on its way.
            var played = false
            val sent = runCatching { onWire { s.ctl.load(url, meta, media); played = s.wantPlaying; if (played) s.ctl.play() } }
            if (gen != loadGen || session !== s) return@launch
            if (sent.isFailure) {
                // The other kind of PCM once, then it isn't sent.
                s.refused += format
                if (format == CastFormat.WAV && CastFormat.L16 !in s.refused) { load(s, song, playKey, startMs, play); return@launch }
                publish(s, loading = false)
                _events.tryEmit(tr(R.string.couldn_t_send_to, song.title, s.renderer.name, sent.exceptionOrNull()?.message ?: tr(R.string.it_didn_t_load)))
                return@launch
            }
            s.current = Loaded(song, playKey, keyFor(song, format), format, startMs)
            // A pause (or play) while it was being sent found no song to send it to: it goes now. From here on (no
            // suspending since s.current was set) onPlayer sends them itself.
            if (s.wantPlaying != played) {
                val play = s.wantPlaying
                scope.launch { runCatching { onWire { if (play) s.ctl.play() else s.ctl.pause() } } }
            }
            s.lastLocal = startMs
            s.lastLocalAt = System.currentTimeMillis()
            if (!s.wantPlaying) publish(s, loading = false)
        }
    }

    /** [song] offered on the media server as decoded PCM: its link, its DIDL-Lite and its details. Blocking. */
    private fun prepare(s: Session, song: Song, format: CastFormat): Triple<String, String, CastMedia> {
        val probe = audio.probe(song)
        val wavMime = s.sink.firstOrNull { it in setOf("audio/wav", "audio/x-wav", "audio/wave", "audio/vnd.wave") } ?: "audio/wav"
        val body = PcmBody(probe.rate, probe.frames, wav = format != CastFormat.L16, wavMime = wavMime) { start -> audio.from(song, start, probe.rate) }
        val url = server.publish(keyFor(song, format), body, s.host)
        val length = probe.frames * 1000 / probe.rate
        val artist = song.artistText.takeUnless { song.artists.isEmpty() }.orEmpty()
        // The cover as YouTube serves it (only a Cast device's player shows it; the phone sends TVs a JPEG of its own).
        val art = song.thumbnail?.takeIf { it.startsWith("https://") }?.let { hiRes(it, 600) ?: it }
        val meta = Didl.song(
            id = song.id, title = song.title, artist = artist, album = song.album?.title, artUrl = null, url = url,
            protocolInfo = ProtocolInfo.of(body.mime, body.converted), durationMs = length, sizeBytes = body.length,
        )
        return Triple(url, meta, CastMedia(song.title, artist, song.album?.title, art.takeIf { s.renderer.kind == RendererKind.GOOGLE_CAST }, body.mime, length))
    }

    private fun keyOf(url: String?): String? {
        val u = url ?: return null
        val marker = "/cast/${server.token}/"
        val i = u.indexOf(marker)
        return if (i < 0) FOREIGN else java.net.URLDecoder.decode(u.substring(i + marker.length), "UTF-8")
    }

    private suspend fun poll(s: Session) {
        while (session === s) {
            val r = runCatching { onWire { s.ctl.transport() to s.ctl.position() } }
            if (session !== s) return
            r.onSuccess { (ti, pi) ->
                s.misses = 0
                val cur = s.current
                val key = keyOf(pi.trackUri)
                if (cur != null && key == FOREIGN && System.currentTimeMillis() - cur.loadedAt > foreignAfterMs) {
                    // Someone else's music on it now (another app, the TV's own menu): casting ends.
                    if (++s.foreign >= 4) { end(tr(R.string.is_playing_something_else_now, s.renderer.name), keepPlaying = false); return }
                } else s.foreign = 0
                if (cur != null && key == cur.key) follow(s, cur, ti.playing, pi.relMs)
            }.onFailure { e ->
                if (e is CancellationException) throw e
                if (++s.misses >= MAX_FAILURES) { end(tr(R.string.lost_the_connection_to, s.renderer.name), keepPlaying = false); return }
            }
            delay(pollMs)
        }
    }

    /** The song is on the device: started (and moved to the player's place), and the player's seeks go there too. */
    private suspend fun follow(s: Session, cur: Loaded, playing: Boolean, relMs: Long?) {
        val now = System.currentTimeMillis()
        val local = player.positionNow()
        if (playing && !cur.started) {
            cur.started = true
            publish(s, loading = false)
            // Sent mid-song (casting started there): the device goes to where the player is.
            if (cur.startMs > 2_500) {
                runCatching { onWire { s.ctl.seek(local + 200) } }
                // The device takes a moment to get there: no drift check until it has.
                s.lastCommandAt = System.currentTimeMillis()
            }
            s.lastLocal = local; s.lastLocalAt = now
            return
        }
        if (!cur.started) return
        // A seek here (the progress bar, a key): the device follows.
        val expected = s.lastLocal + if (player.state.value.playing) now - s.lastLocalAt else 0
        if (abs(local - expected) > SEEK_JUMP_MS) {
            s.lastCommandAt = now
            runCatching { onWire { s.ctl.seek(local) } }
        } else if (playing && relMs != null && now - s.lastCommandAt > GRACE_MS && abs(relMs - local) > DRIFT_MS) {
            // The device fell behind (it buffered): the player follows it, so lyrics and the bar show what's heard.
            player.seekTo(relMs)
            s.lastLocal = relMs; s.lastLocalAt = now
            return
        }
        s.lastLocal = local; s.lastLocalAt = now
    }

    /** Ends casting, the searches and the media server (the app is closing). Blocking, a few seconds at most. */
    fun close() {
        synchronized(this) {
            search?.cancel(); search = null
            runCatching { castLook?.close() }; castLook = null
            lookers = 0
        }
        runBlocking { withTimeoutOrNull(6_000) { scope.launch { end(null, keepPlaying = true) }.join() } }
        server.stop()
        searching.cancel()
        scope.cancel()
    }

    /** Whether [r]'s address is on the local network (its link's host, looked up when it's a name). */
    private fun onLocalNetwork(r: Renderer): Boolean {
        val host = runCatching { java.net.URI(r.location).host }.getOrNull()?.removePrefix("[")?.removeSuffix("]") ?: return false
        val at = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
        return com.prism.music.connect.Lan.isLocal(at)
    }

    companion object {
        const val POLL_MS = 700L
        const val SEARCH_EVERY_MS = 10_000L
        private const val REDESCRIBE_MS = 60_000L
        private const val MAX_DESCRIBED = 64
        const val MAX_FAILURES = 6
        private const val GRACE_MS = 4_000L
        private const val SEEK_JUMP_MS = 2_500L
        private const val DRIFT_MS = 5_000L
        private const val FOREIGN_AFTER_MS = 8_000L
        private const val FOREIGN = "\u0000foreign"
    }
}
