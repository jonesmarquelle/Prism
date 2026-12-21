package desktop.connect

import com.prism.music.R
import com.prism.music.connect.HLink
import com.prism.music.connect.Handoff
import com.prism.music.connect.HandoffExpect
import com.prism.music.connect.HandoffKeys
import com.prism.music.connect.HandoffLocal
import com.prism.music.connect.HandoffPeer
import com.prism.music.connect.HandoffRequest
import com.prism.music.connect.HandoffResult
import com.prism.music.connect.HandoffSnapshot
import com.prism.music.connect.Lan
import com.prism.music.connect.LinkGate
import com.prism.music.connect.LinkReach
import com.prism.music.connect.RemoteKey
import com.prism.music.connect.RemoteNow
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.player.PlayerController
import desktop.player.RepeatMode
import desktop.signin.connect.PairingStore
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** A code shown on this computer for [from] to type in, while it pairs. */
data class ShownCode(val code: String, val from: String)

/**
 * B35 and B37: this computer as a Prism Connect device, with the phone's own link ([HandoffPeer], shared as it is):
 * - as the caller: moves what's playing here to another Prism ([moveTo]), brings what's playing there here ([bringFrom]),
 *   and is a Prism TV's remote ([remote], [now]); it pairs first with the code the other device shows;
 * - "Available to other devices" ([setAvailable], the phone's `handoff_available`, off by default): listens on the home
 *   card, announces itself as the phone does (`_prismconnect._tcp`, plus "k=computer"), and takes moves and pulls from
 *   paired devices, a pairing's code shown here ([shownCode]).
 * It says it is a computer ([kind]), never a TV. Its device id and pairings are the sign-in's ([PairingStore]), so a phone
 * paired for one is paired for the other. What today's phones and TVs don't take from a computer (Bring your Prism,
 * playing along) is turned down here too, with the reason; desktop/devices' phone-change-devices.md has the phone's side.
 */
class DesktopHandoff(
    private val player: PlayerController,
    private val pairings: PairingStore,
    override val name: String,
    /** The queue's name (what's playing came from), sent with a move. */
    private val sourceTitle: () -> String = { "" },
    /** The home card's address and network (null: off the network; tests pass 127.0.0.1). */
    private val home: () -> NetworkCard.Home? = { NetworkCard.home() },
    private val finder: () -> ServiceFinder? = { null },
    private val handshakeMs: Long = HandoffPeer.HANDSHAKE_MS,
    /** Connections from this computer itself: only tests take them. */
    private val allowLoopback: Boolean = false,
    private val openServer: (InetAddress, Int) -> ServerSocket = { at, port -> com.prism.music.connect.ClosingServerSocket(port, 50, at) },
) : HandoffLocal {
    override val kind: String get() = KIND
    override val device: String get() = pairings.device
    // One for every connection: its pairing tries are counted per address across them (5 a minute, 20 in all).
    private val peer by lazy { HandoffPeer(this, handshakeMs) }

    private val _shown = MutableStateFlow<ShownCode?>(null)
    /** The pairing code this computer is showing, while another device pairs with it. */
    val shownCode: StateFlow<ShownCode?> = _shown.asStateFlow()
    private val _asking = MutableStateFlow<String?>(null)
    /** The device whose code the listener is asked for (a move or a remote pairing first). */
    val askingCodeFor: StateFlow<String?> = _asking.asStateFlow()
    private val _busy = MutableStateFlow<String?>(null)
    /** "Moving to Pixel…" while a move is under way. */
    val busy: StateFlow<String?> = _busy.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val events: SharedFlow<String> = _events.asSharedFlow()

    // ------------------------------------------------------------ Pairings (the sign-in's)

    override fun secretFor(device: String): String? = pairings.secretFor(device)
    override fun savePairing(device: String, name: String, secret: String) = pairings.save(device, name, secret)
    override fun forget(device: String) = pairings.forget(device)
    override fun kindOf(device: String): String? = pairings.kindOf(device)
    override fun pairedKind(device: String, kind: String) = pairings.pairedKind(device, kind)
    // One pairing at a time, owned by the connection it came in on ([serving] is the connection a link thread serves):
    // a second device asking meanwhile is told pairing is closed, and only the owner's end takes the code away.
    private val pairingLock = Any()
    private var pairingSocket: Socket? = null
    private val serving = ThreadLocal<Socket?>()

    override fun showCode(code: String?, from: String) = synchronized(pairingLock) {
        val me = serving.get()
        if (me == null || me !== pairingSocket) return@synchronized
        if (code == null) { pairingSocket = null; _shown.value = null } else _shown.value = ShownCode(code, from)
    }

    override fun pairingCode(from: String): String? = synchronized(pairingLock) {
        val me = serving.get() ?: return@synchronized null
        if (pairingSocket != null) return@synchronized null
        pairingSocket = me
        HandoffKeys.newCode().also { _shown.value = ShownCode(it, from) }
    }

    /** The listener cancelled the pairing shown: its connection is closed, and its code goes. */
    fun cancelPairing() {
        val s = synchronized(pairingLock) { pairingSocket.also { pairingSocket = null; _shown.value = null } }
        runCatching { s?.close() }
    }
    /** Only while available: a stranger can't make a code appear otherwise. */
    override fun takesPairing(): Boolean = server != null

    // ------------------------------------------------------------ The player

    override fun snapshot(): HandoffSnapshot? {
        val s = player.state.value
        if (s.queue.isEmpty() || s.index !in s.queue.indices) return null
        // The desktop's queue is in the order it plays; shuffled, that order is said outright so it stays.
        return HandoffSnapshot(
            songs = s.queue, index = s.index, positionMs = player.positionNow(), playing = s.playing,
            shuffle = s.shuffle, order = if (s.shuffle) s.queue.indices.toList() else emptyList(),
            repeat = repeatOf(s.repeat), title = sourceTitle(),
        )
    }

    override fun takeOver(s: HandoffSnapshot, from: String): String? {
        // Played in the order it played there.
        val songs = if (s.shuffle && s.order.size == s.songs.size) s.order.map { s.songs[it] } else s.songs
        val index = if (s.shuffle && s.order.size == s.songs.size) s.order.indexOf(s.index).coerceAtLeast(0) else s.index
        player.playQueue(songs, index, s.positionMs)
        player.setRepeat(repeatModeOf(s.repeat))
        if (!s.playing) player.pause()
        _events.tryEmit(tr(R.string.playing_here_from, from))
        return null
    }

    override fun stepAside() { player.pause() }

    override fun remote(key: RemoteKey, value: Long): String? {
        when (key) {
            RemoteKey.TOGGLE -> player.togglePlay()
            RemoteKey.PLAY -> player.play()
            RemoteKey.PAUSE -> player.pause()
            RemoteKey.NEXT -> player.next()
            RemoteKey.PREVIOUS -> player.previous()
            RemoteKey.SEEK_TO -> player.seekTo(value.coerceAtLeast(0))
            RemoteKey.SEEK_BY -> player.seekTo((player.positionNow() + value).coerceAtLeast(0))
            // The app's own volume, never the computer's.
            RemoteKey.VOLUME_UP -> player.setVolume((player.state.value.volume + 0.1f).coerceAtMost(1f))
            RemoteKey.VOLUME_DOWN -> player.setVolume((player.state.value.volume - 0.1f).coerceAtLeast(0f))
        }
        return null
    }

    override fun nowPlaying(): RemoteNow? {
        val s = player.state.value
        val song = s.current ?: return null
        return RemoteNow(song.title, song.artistText, song.thumbnail, s.playing, player.positionNow(), s.durationMs, (s.volume * 100).toInt())
    }

    override fun addSongs(songs: List<Song>, next: Boolean, from: String): String? {
        when {
            player.state.value.queue.isEmpty() -> player.playQueue(songs, 0)
            next -> player.playNext(songs)
            else -> player.addToQueue(songs)
        }
        return null
    }

    /** A sign-in comes through the sign-in page's own pairing (desktop.signin.connect.ConnectReceiver), not here. */
    override fun signIn(values: Map<String, String>, account: String, from: String): String? = tr(R.string.d_connect_sign_in_there)

    // ------------------------------------------------------------ Being available

    @Volatile private var server: ServerSocket? = null
    private var ad: Closeable? = null
    private var adFinder: ServiceFinder? = null
    @Volatile private var admitted: List<Pair<InetAddress, Int>> = emptyList()
    private val links = LinkGate(MAX_LINKS, MAX_LINKS_PER_ADDRESS) { s ->
        serving.set(s)
        try {
            HLink(s.apply { tcpNoDelay = true }).use { link -> runCatching { peer.serve(link) } }
        } finally {
            serving.remove()
            // A pairing that didn't finish: its code goes (only this connection's).
            synchronized(pairingLock) { if (pairingSocket === s) { pairingSocket = null; _shown.value = null } }
        }
    }

    /** The port it listens on while available, or null. */
    val port: Int? get() = server?.localPort

    /** Available to other devices on the home network ([on]), or not; false when it couldn't listen. */
    @Synchronized fun setAvailable(on: Boolean, port: Int = Handoff.PORT): Boolean {
        if (!on) { stop(); return true }
        if (server != null) return true
        val h = home() ?: return false
        val ss = runCatching { openServer(h.address, port) }.getOrNull() ?: runCatching { openServer(h.address, 0) }.getOrNull() ?: return false
        server = ss
        admitted = h.networks
        Thread({ acceptLoop(ss) }, "prism-handoff-accept").apply { isDaemon = true }.start()
        adFinder = runCatching { finder() }.getOrNull()
        ad = runCatching {
            adFinder?.advertise(Nearby.PRISM, Nearby.NAME_PREFIX + name.take(40), ss.localPort, mapOf(
                "id" to device, "v" to Handoff.VERSION.toString(), "a" to h.host, Nearby.KIND to Nearby.KIND_COMPUTER,
            ))
        }.getOrNull()
        return true
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = runCatching { ss.accept() }.getOrNull() ?: break
            if (!admits(s.inetAddress, admitted, allowLoopback)) { runCatching { s.close() }; continue }
            links.take(s)
        }
    }

    @Synchronized private fun stop() {
        runCatching { ad?.close() }
        ad = null
        runCatching { adFinder?.close() }
        adFinder = null
        // Closing it closes every connection it took too (a ClosingServerSocket): nobody finishes pairing afterwards.
        runCatching { server?.close() }
        server = null
        cancelPairing()
    }

    // ------------------------------------------------------------ Asking another Prism

    @Volatile private var code: CompletableFuture<String?>? = null

    /** The code the listener typed for [askingCodeFor] (null: cancelled). */
    fun submitCode(value: String?) {
        code?.complete(value?.filter { it.isDigit() }?.takeIf { it.length == 6 })
    }

    /** What's playing here goes to [d]. Blocking; call it off the main thread. */
    fun moveTo(d: NearbyPrism): HandoffResult = run(d, HandoffRequest.Move, tr(R.string.moving_to, d.name))

    /** What's playing on [d] comes here. Blocking. */
    fun bringFrom(d: NearbyPrism): HandoffResult = run(d, HandoffRequest.Pull, tr(R.string.bringing_it_over_from, d.name))

    /** A Prism TV's (or phone's) remote button. Blocking. */
    fun remote(d: NearbyPrism, key: RemoteKey, value: Long = 0): HandoffResult = ask(d, HandoffRequest.Remote(key, value))

    /** What [d] is playing. Blocking. */
    fun now(d: NearbyPrism): RemoteNow? = (ask(d, HandoffRequest.Now) as? HandoffResult.Playing)?.now

    private fun run(d: NearbyPrism, request: HandoffRequest, label: String): HandoffResult {
        if (_busy.value != null) return HandoffResult.Cancelled
        _busy.value = label
        try {
            val r = ask(d, request)
            when (r) {
                is HandoffResult.Done -> _events.tryEmit(
                    (if (request == HandoffRequest.Move) tr(R.string.playing_on, d.name) else tr(R.string.playing_here)) + (r.note?.let { " · $it" } ?: ""),
                )
                is HandoffResult.Failed -> _events.tryEmit(r.reason)
                HandoffResult.Unpaired -> _events.tryEmit(tr(R.string.didn_t_accept_the_pairing_try, d.name))
                else -> Unit
            }
            return r
        } finally {
            _busy.value = null
        }
    }

    /** [request] of [d], pairing first when they aren't yet; a key it refused is replaced by a new pairing once. Blocking. */
    fun ask(d: NearbyPrism, request: HandoffRequest): HandoffResult {
        val r = attempt(d, request, repair = false)
        return if (r == HandoffResult.Unpaired) attempt(d, request, repair = true) else r
    }

    private fun attempt(d: NearbyPrism, request: HandoffRequest, repair: Boolean): HandoffResult {
        val failures = ArrayList<LinkReach.Failure>()
        for (h in d.hosts.take(LinkReach.MOST)) {
            val s = Socket()
            try {
                s.connect(InetSocketAddress(h, d.port), LinkReach.CONNECT_MS)
            } catch (t: Throwable) {
                runCatching { s.close() }
                failures += LinkReach.failure(t)
                continue
            }
            return HLink(s.apply { tcpNoDelay = true }).use { link ->
                runCatching { peer.request(link, request, HandoffExpect(device = d.id, repair = repair), ::askCode) }
                    .getOrElse { HandoffResult.Failed(tr(R.string.lost_the_connection_to, d.name)) }
            }
        }
        return HandoffResult.Failed(LinkReach.why(d.name, failures))
    }

    /** Asks the listener for [them]'s code; one question at a time (a second pairing meanwhile gets none). */
    private fun askCode(them: String): String? {
        val wait = CompletableFuture<String?>()
        synchronized(this) {
            if (code != null) return null
            code = wait
            _asking.value = them
        }
        return try {
            wait.get(HandoffPeer.PAIR_WAIT_MS - 5_000L, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            null
        } finally {
            synchronized(this) {
                if (code === wait) { code = null; _asking.value = null }
            }
        }
    }

    companion object {
        const val KIND = "computer"
        private const val MAX_LINKS = 6
        private const val MAX_LINKS_PER_ADDRESS = 3

        fun repeatOf(m: RepeatMode): Int = WebRemoteDesktop.repeatOf(m)
        fun repeatModeOf(v: Int): RepeatMode = when (v) { 1 -> RepeatMode.ONE; 2 -> RepeatMode.ALL; else -> RepeatMode.OFF }

        /** Who may connect: the home card's own network (and this computer itself only in tests). */
        internal fun admits(from: InetAddress?, nets: List<Pair<InetAddress, Int>>, allowLoopback: Boolean): Boolean {
            from ?: return false
            if (from.isLoopbackAddress) return allowLoopback
            return Lan.isLocal(from) && Lan.sameNetwork(from, nets)
        }
    }
}
