package desktop.connect

import com.prism.music.R
import com.prism.music.connect.ClosingServerSocket
import com.prism.music.connect.Lan
import com.prism.music.connect.LinkGate
import com.prism.music.data.model.Song
import com.prism.music.playback.together.ClockSync
import com.prism.music.playback.together.Link
import com.prism.music.playback.together.Msg
import com.prism.music.playback.together.fromPeer
import com.prism.music.tr
import desktop.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/** Where this computer is in a Listen Together session (the phone's TogetherState). */
sealed interface TogetherState {
    data object Idle : TogetherState
    /** This computer is the session: guests join with [code]; [address] is for joining by hand. */
    data class Hosting(val code: String, val address: String?, val port: Int, val guests: List<String>, val guestsControl: Boolean) : TogetherState
    data class Joining(val hostName: String) : TogetherState
    /** In someone else's session; with [listenHere] the same music plays here, in step ([inSync] false: the listener went their own way). */
    data class Guest(val hostName: String, val now: Msg.State?, val listenHere: Boolean, val inSync: Boolean) : TogetherState
}

/** A session found on the home network. */
data class NearbySession(val name: String, val host: String, val port: Int, val key: String)

/**
 * Listen Together on the computer (B41), over the phone's own protocol ([Msg], [Link], [ClockSync] are the phone's
 * shared files): a computer hosts a session phones and other computers join with its four-digit code, or joins a
 * phone's. Phones already speak to any Prism that says the protocol; nothing on the phone changes.
 *
 * Kept tighter than the phone: the session listens on the home network card only, takes guests from the home
 * network only, at most [MAX_GUESTS], through a gate of [MAX_LINKS] connections ([MAX_LINKS_PER_ADDRESS] from one
 * address). After [MAX_WRONG] wrong codes in a minute from one address it stops checking that address's codes for the
 * rest of the minute, and after [MAX_WRONG_ALL] from anyone the session gets a new code (shown on this computer).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DesktopTogether(
    private val player: PlayerController,
    /** How this computer introduces itself (the account's first name, or the computer's name). */
    private val myName: () -> String,
    private val sourceTitle: () -> String = { "" },
    private val home: () -> NetworkCard.Home? = { NetworkCard.home() },
    private val finder: () -> ServiceFinder? = { null },
    /** Connections from this computer itself: only tests take them. */
    private val allowLoopback: Boolean = false,
    private val port: Int = PORT,
    private val openServer: (InetAddress, Int) -> ServerSocket = { at, p -> ClosingServerSocket(p, 50, at) },
    private val wrongDelayMs: Long = 700,
    private val retryMs: Long = 1_500,
) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Following the host happens here, one step at a time. */
    private val steer = Dispatchers.IO.limitedParallelism(1)
    private val _state = MutableStateFlow<TogetherState>(TogetherState.Idle)
    val state: StateFlow<TogetherState> = _state.asStateFlow()
    private val _nearby = MutableStateFlow<List<NearbySession>>(emptyList())
    val nearby: StateFlow<List<NearbySession>> = _nearby.asStateFlow()
    private val _events = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** One-off news ("Sam joined", "Alex added Espresso"). */
    val events = _events.asSharedFlow()

    private fun now(): Long = System.nanoTime() / 1_000_000

    // ------------------------------------------------------------ Hosting

    private class GuestLink(val link: Link, val name: String)

    @Volatile private var server: ServerSocket? = null
    private val guests = CopyOnWriteArrayList<GuestLink>()
    private val hostJobs = CopyOnWriteArrayList<Job>()
    private var ad: Closeable? = null
    private var adFinder: ServiceFinder? = null
    @Volatile private var code = ""
    @Volatile private var guestsControl = false
    @Volatile private var admitted: List<Pair<InetAddress, Int>> = emptyList()
    private var pending: Job? = null
    /** Wrong codes and admitting guests: all under this one lock. */
    private val guard = Any()
    private val wrongFrom = HashMap<String, ArrayDeque<Long>>()
    private val wrongAll = ArrayDeque<Long>()
    private val gate = LinkGate(MAX_LINKS, MAX_LINKS_PER_ADDRESS) { s -> serveGuest(s) }

    /** Starts a session; false (with a message in [events]) when it can't listen on the home network. */
    @Synchronized fun host(): Boolean {
        if (_state.value !is TogetherState.Idle) return false
        val h = home()
        val ss = h?.let { runCatching { openServer(it.address, port) }.getOrNull() ?: runCatching { openServer(it.address, 0) }.getOrNull() }
        if (h == null || ss == null) { _events.tryEmit(tr(R.string.couldn_t_start_a_session_on)); return false }
        code = newCode()
        server = ss
        admitted = h.networks
        synchronized(guard) { wrongFrom.clear(); wrongAll.clear() }
        _state.value = TogetherState.Hosting(code, h.host, ss.localPort, emptyList(), guestsControl)
        adFinder = runCatching { finder() }.getOrNull()
        ad = runCatching { adFinder?.advertise(SERVICE, NAME_PREFIX + myName().take(40), ss.localPort, emptyMap()) }.getOrNull()
        Thread({ acceptLoop(ss) }, "prism-together-accept").apply { isDaemon = true }.start()
        hostJobs += scope.launch { watchPlayer() }
        return true
    }

    fun setGuestsControl(on: Boolean) {
        guestsControl = on
        updateHosting()
        broadcastSoon()
    }

    private fun updateHosting() {
        val h = _state.value as? TogetherState.Hosting ?: return
        _state.value = h.copy(guests = guests.map { it.name }, guestsControl = guestsControl)
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val socket = runCatching { ss.accept() }.getOrNull() ?: break
            if (!DesktopHandoff.admits(socket.inetAddress, admitted, allowLoopback) || guests.size >= MAX_GUESTS) {
                runCatching { socket.close() }
                continue
            }
            // A thread each, at most MAX_LINKS (MAX_LINKS_PER_ADDRESS from one address); more are closed at once.
            gate.take(socket)
        }
    }

    private fun newCode(): String = (1000 + RANDOM.nextInt(9000)).toString()

    /**
     * Whether [typed] is the session's code for [from], counting a wrong one, all under one lock: [from] is refused
     * outright after [MAX_WRONG] wrong codes in a minute, and after [MAX_WRONG_ALL] from anyone the code changes.
     */
    private fun codeOk(from: String, typed: String): Boolean = synchronized(guard) {
        val t = now()
        wrongFrom.values.forEach { q -> while (q.isNotEmpty() && t - q.first() > 60_000) q.removeFirst() }
        wrongFrom.values.removeAll { it.isEmpty() }
        while (wrongAll.isNotEmpty() && t - wrongAll.first() > 60_000) wrongAll.removeFirst()
        val mine = wrongFrom.getOrPut(from) { ArrayDeque() }
        if (mine.size < MAX_WRONG && typed == code) return@synchronized true
        mine.addLast(t)
        wrongAll.addLast(t)
        if (wrongAll.size >= MAX_WRONG_ALL) {
            // Someone is going through the codes: this one is done with; the listener reads out the new one.
            code = newCode()
            wrongAll.clear()
            wrongFrom.clear()
            (_state.value as? TogetherState.Hosting)?.let { _state.value = it.copy(code = code) }
        }
        false
    }

    private fun serveGuest(socket: Socket) {
        socket.tcpNoDelay = true
        val link = Link(socket)
        val from = socket.inetAddress
        socket.soTimeout = 8_000
        val hello = runCatching { link.read() }.getOrNull() as? Msg.Hello
        socket.soTimeout = 0
        when {
            hello == null -> { link.close(); return }
            hello.version != Msg.VERSION -> { link.send(Msg.Denied(tr(R.string.both_phones_need_the_latest_prism))); link.close(); return }
            !codeOk(from.hostAddress ?: "?", hello.code.trim()) -> {
                Thread.sleep(wrongDelayMs) // makes guessing codes slow
                link.send(Msg.Denied(tr(R.string.that_code_doesn_t_match_check)))
                link.close()
                return
            }
        }
        val g = GuestLink(link, hello.name.trim().take(32).ifBlank { tr(R.string.a_guest) })
        val admitted = synchronized(guard) {
            (_state.value is TogetherState.Hosting && guests.size < MAX_GUESTS).also { if (it) guests += g }
        }
        if (!admitted) { link.close(); return }
        link.send(Msg.Welcome(myName()))
        updateHosting()
        _events.tryEmit(tr(R.string.joined, g.name))
        broadcastSoon()
        try {
            while (true) {
                when (val m = link.read() ?: break) {
                    is Msg.Ping -> link.send(Msg.Pong(m.t0, now()))
                    is Msg.Add -> onGuestAdd(g, m)
                    is Msg.Control -> if (guestsControl) onGuestControl(m)
                    is Msg.Bye -> break
                    else -> Unit
                }
            }
        } finally {
            val was = guests.remove(g)
            link.close()
            if (was && _state.value is TogetherState.Hosting) {
                updateHosting()
                _events.tryEmit(tr(R.string.left_2, g.name))
                broadcastSoon()
            }
        }
    }

    private fun onGuestAdd(g: GuestLink, m: Msg.Add) {
        val song = m.song.fromPeer() ?: return
        if (m.next) player.playNext(listOf(song)) else player.addToQueue(listOf(song))
        _events.tryEmit(tr(R.string.added_2, g.name, song.title))
        val added = Msg.Added(song, g.name)
        guests.forEach { it.link.send(added) }
        broadcastSoon()
    }

    private fun onGuestControl(m: Msg.Control) {
        when (m.action) {
            "play" -> player.play()
            "pause" -> player.pause()
            "next" -> player.next()
            "previous" -> player.previous()
            "seek" -> player.seekTo(m.positionMs.coerceAtLeast(0))
        }
    }

    /** Sends the state whenever playback changes, and every few seconds anyway (seeks show up as jumps). */
    private suspend fun watchPlayer() {
        val changes = scope.launch {
            player.state.map { s -> listOf(s.current?.id, s.playing, s.buffering, s.index, s.queue.map { it.id }) }
                .distinctUntilChanged().collect { broadcastSoon() }
        }
        try {
            var last = 0L
            var lastPos = -1L
            var lastAt = 0L
            while (scope.isActive && _state.value is TogetherState.Hosting) {
                delay(500)
                val pos = player.positionNow()
                val playing = player.state.value.playing
                val t = now()
                val expected = if (playing && lastPos >= 0) lastPos + (t - lastAt) else lastPos
                val jumped = lastPos >= 0 && abs(pos - expected) > 1_500
                lastPos = pos; lastAt = t
                if (jumped || t - last > 3_000) { broadcast(); last = t }
            }
        } finally { changes.cancel() }
    }

    @Synchronized private fun broadcastSoon() {
        if (_state.value !is TogetherState.Hosting) return
        pending?.cancel()
        pending = scope.launch { delay(120); broadcast() }
    }

    private fun broadcast() {
        if (guests.isEmpty()) return
        val s = snapshot()
        guests.forEach { it.link.send(s) }
    }

    /** What's playing here, as guests see it: the song, then what plays next (the desktop's queue is in play order). */
    internal fun snapshot(): Msg.State {
        val s = player.state.value
        val current = s.current
        val upcoming = if (current == null) emptyList() else s.queue.drop(s.index + 1).take(24)
        return Msg.State(
            songs = listOfNotNull(current) + upcoming,
            positionMs = player.positionNow(),
            playing = s.playing,
            buffering = s.buffering,
            sentAt = now(),
            title = sourceTitle(),
            guests = guests.map { it.name },
            canControl = guestsControl,
        )
    }

    @Synchronized private fun stopHosting(reason: String) {
        val bye = Msg.Bye(reason)
        val leaving = synchronized(guard) { guests.toList().also { guests.clear() } }
        // Said and closed now, not later: the app may be closing.
        leaving.forEach { runCatching { it.link.send(bye) }; it.link.close() }
        runCatching { ad?.close() }
        ad = null
        runCatching { adFinder?.close() }
        adFinder = null
        runCatching { server?.close() }
        server = null
        hostJobs.forEach { it.cancel() }
        hostJobs.clear()
        pending?.cancel()
    }

    // ------------------------------------------------------------ Finding sessions

    /** Looks for sessions on the home network ([nearby] fills in) until the result is closed. */
    fun look(): Closeable {
        val f = runCatching { finder() }.getOrNull() ?: return Closeable {}
        _nearby.value = emptyList()
        val browse = runCatching {
            f.browse(SERVICE, { s ->
                val ownHost = (_state.value as? TogetherState.Hosting)?.address
                val host = s.hosts.firstOrNull()?.hostAddress ?: return@browse
                if (host == ownHost) return@browse
                val found = NearbySession(s.name.removePrefix(NAME_PREFIX).take(40), host, s.port, s.name)
                _nearby.value = _nearby.value.filterNot { it.key == found.key } + found
            }, { name -> _nearby.value = _nearby.value.filterNot { it.key == name } })
        }.getOrNull()
        return Closeable { runCatching { browse?.close() }; runCatching { f.close() } }
    }

    // ------------------------------------------------------------ Joining

    @Volatile private var hostLink: Link? = null
    private val guestJobs = CopyOnWriteArrayList<Job>()
    private var clock = ClockSync()
    @Volatile private var leaving = false
    @Volatile private var listenHere = true
    @Volatile private var inSync = true
    @Volatile private var lastState: Msg.State? = null
    @Volatile private var hostName = ""
    /** Where to reconnect after a dropped connection: host, port, code. */
    @Volatile private var target: Triple<String, Int, String>? = null

    /** Joins the session at [host]:[port] with its [code]. Returns why not, or null once in. */
    suspend fun join(host: String, port: Int, code: String, label: String): String? = withContext(Dispatchers.IO) {
        if (_state.value !is TogetherState.Idle) return@withContext tr(R.string.leave_this_session_first)
        if (port !in 1..65535) return@withContext tr(R.string.couldn_t_reach_make_sure_both, label)
        _state.value = TogetherState.Joining(label)
        val (link, reply) = connect(host, port, code)
        when (reply) {
            is Msg.Welcome -> {
                target = Triple(host, port, code)
                startGuest(link!!, reply.hostName.take(32))
                null
            }
            is Msg.Denied -> { _state.value = TogetherState.Idle; reply.reason.take(200) }
            null -> { _state.value = TogetherState.Idle; tr(R.string.couldn_t_reach_make_sure_both, label) }
            else -> { _state.value = TogetherState.Idle; tr(R.string.didn_t_answer, label) }
        }
    }

    private fun connect(host: String, port: Int, code: String): Pair<Link?, Msg?> {
        // Only a device on the local network (a typed address could name anywhere).
        val at = runCatching { InetAddress.getByName(host) }.getOrNull()
        if (at == null || !Lan.isLocal(at)) return null to null
        val socket = runCatching { Socket().apply { connect(InetSocketAddress(at, port), 5_000); tcpNoDelay = true } }.getOrNull()
            ?: return null to null
        val link = Link(socket)
        link.send(Msg.Hello(myName(), code.trim()))
        socket.soTimeout = 8_000
        val reply = runCatching { link.read() }.getOrNull()
        socket.soTimeout = 0
        if (reply !is Msg.Welcome) link.close()
        return (if (reply is Msg.Welcome) link else null) to reply
    }

    private fun startGuest(link: Link, name: String) {
        hostLink = link
        hostName = name
        leaving = false
        inSync = true
        clock = ClockSync()
        appliedSong = null
        _state.value = TogetherState.Guest(name, lastState, listenHere, inSync)
        guestJobs += scope.launch { readHost(link) }
        guestJobs += scope.launch {
            while (isActive) {
                val l = hostLink ?: break
                l.send(Msg.Ping(now()))
                delay(if (clock.samples < 5) 300 else 5_000)
            }
        }
    }

    private suspend fun readHost(link: Link) {
        while (true) {
            when (val m = link.read() ?: break) {
                is Msg.Pong -> clock.onPong(m, now())
                is Msg.State -> {
                    val s = m.copy(songs = m.songs.take(25).mapNotNull { it.fromPeer() }, guests = m.guests.take(50).map { it.take(32) }, title = m.title.take(200))
                    lastState = s
                    withContext(steer) { onHostState(s) }
                }
                is Msg.Added -> if (m.by != myName()) _events.tryEmit(tr(R.string.added_2, m.by.take(32), m.song.title.take(120)))
                is Msg.Bye -> { endGuest(link, tr(R.string.ended_the_session, hostName)); return }
                else -> Unit
            }
        }
        if (leaving || hostLink !== link) return
        // Dropped (Wi-Fi blip, the host's screen went off…): try to get back in.
        val t = target
        repeat(3) { attempt ->
            delay(retryMs * (attempt + 1))
            if (leaving || t == null || hostLink !== link) return
            val (again, reply) = connect(t.first, t.second, t.third)
            if (again != null && reply is Msg.Welcome) {
                if (leaving || hostLink !== link) { again.close(); return }
                guestJobs.forEach { if (it !== kotlinx.coroutines.currentCoroutineContext()[Job]) it.cancel() }
                guestJobs.clear()
                startGuest(again, reply.hostName.take(32))
                return
            }
        }
        endGuest(link, tr(R.string.lost_the_connection_to, hostName))
    }

    @Synchronized private fun endGuest(link: Link, message: String) {
        if (hostLink !== link) return
        link.close()
        hostLink = null
        guestJobs.forEach { it.cancel() }
        guestJobs.clear()
        target = null
        lastState = null
        _state.value = TogetherState.Idle
        _events.tryEmit(message)
    }

    /** Guest: play along on this computer, or only add songs to the host's queue. */
    fun setListenHere(on: Boolean) {
        listenHere = on
        if (on) resync() else (_state.value as? TogetherState.Guest)?.let { _state.value = it.copy(listenHere = false) }
    }

    /** Guest: back in step with the host. */
    fun resync() {
        val g = _state.value as? TogetherState.Guest ?: return
        inSync = true
        appliedSong = null
        _state.value = g.copy(listenHere = listenHere, inSync = true)
        lastState?.let { s -> scope.launch(steer) { apply(s) } }
    }

    /** Guest: put [song] in the host's queue. */
    fun suggest(song: Song, next: Boolean) {
        val l = hostLink ?: return
        scope.launch { l.send(Msg.Add(song, next)) }
    }

    /** Guest, when the host allows it: play, pause, next, previous or seek on the host. */
    fun control(action: String, positionMs: Long = 0) {
        val l = hostLink ?: return
        scope.launch { l.send(Msg.Control(action, positionMs)) }
    }

    /** Ends hosting, or leaves the session. */
    fun leave() {
        when (_state.value) {
            is TogetherState.Hosting -> {
                stopHosting(tr(R.string.ended_the_session, myName()))
                _state.value = TogetherState.Idle
            }
            is TogetherState.Guest, is TogetherState.Joining -> {
                leaving = true
                val l = hostLink
                runCatching { l?.send(Msg.Bye()) }
                l?.close()
                hostLink = null
                guestJobs.forEach { it.cancel() }
                guestJobs.clear()
                target = null
                lastState = null
                _state.value = TogetherState.Idle
            }
            TogetherState.Idle -> Unit
        }
    }

    override fun close() {
        leave()
        scope.cancel()
    }

    // ------------------------------------------------------------ Following the host

    private var appliedSong: String? = null
    private var appliedNext: List<String> = emptyList()
    private var appliedPlaying = false
    private var appliedAt = 0L
    private var lastSeekAt = 0L

    private fun onHostState(s: Msg.State) {
        val g = _state.value as? TogetherState.Guest ?: return
        _state.value = g.copy(now = s)
        if (!listenHere || !inSync) return
        // The listener paused, skipped or played something else here: stop steering until they resync.
        if (appliedSong != null && now() - appliedAt > 2_000 && deviated()) {
            inSync = false
            _state.value = g.copy(now = s, inSync = false)
            return
        }
        apply(s)
    }

    private fun deviated(): Boolean {
        val st = player.state.value
        val cur = st.current?.id
        val songOk = cur == appliedSong || cur in appliedNext
        val playOk = st.playing == appliedPlaying || cur == null
        return !(songOk && playOk)
    }

    private fun apply(s: Msg.State) {
        val first = s.songs.firstOrNull() ?: return
        val t = now()
        val pos = clock.hostPosition(s, t)
        val st = player.state.value
        if (st.current?.id != first.id) {
            if (st.shuffle) player.setShuffle(false)
            player.playQueue(s.songs, 0, pos)
            if (!s.playing) player.pause()
            lastSeekAt = t
            appliedAt = t
        } else {
            val upcoming = st.queue.drop(st.index + 1).map { it.id }
            val wanted = s.songs.drop(1)
            if (upcoming != wanted.map { it.id }) {
                for (i in st.queue.lastIndex downTo st.index + 1) player.removeAt(i)
                if (wanted.isNotEmpty()) player.addToQueue(wanted)
            }
            if (st.playing != s.playing) { if (s.playing) player.play() else player.pause(); appliedAt = t }
            val drift = player.positionNow() - pos
            val tolerance = if (s.playing) 650 else 1_500
            if (!st.buffering && t - lastSeekAt > 2_500 && abs(drift) > tolerance) {
                // A little ahead, since the seek itself takes a moment to come back.
                player.seekTo(pos + if (s.playing) 180 else 0)
                lastSeekAt = t
                appliedAt = t
            }
        }
        appliedSong = first.id
        appliedNext = s.songs.drop(1).take(2).map { it.id }
        appliedPlaying = s.playing
    }

    companion object {
        /** The phone's port and service, so phones and computers find and join each other. */
        const val PORT = 47312
        const val SERVICE = "_prismlisten._tcp"
        const val NAME_PREFIX = "Prism · "
        const val MAX_GUESTS = 16
        const val MAX_WRONG = 5
        const val MAX_WRONG_ALL = 10
        const val MAX_LINKS = MAX_GUESTS + 4
        const val MAX_LINKS_PER_ADDRESS = 3
        private val RANDOM = SecureRandom()
    }
}
