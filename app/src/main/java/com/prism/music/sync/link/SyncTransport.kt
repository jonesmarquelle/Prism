package com.prism.music.sync.link

import com.prism.music.connect.Lan
import com.prism.music.connect.LinkGate
import com.prism.music.connect.LinkKeys
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * A device this one keeps in sync with: a sync pairing (a Prism Connect pairing the setup marked for sync), found on the
 * home network now. [name] is the pairing's, kept here (never read off the network). [endpoints]: every address and port
 * an announcement that proved to be for it named, tried in turn (one that refuses, or fails to prove the pairing, is
 * someone else's: the next is tried). [heard]: when its newest announcement was heard (a new one: it came back).
 */
data class SyncPeer(val device: String, val name: String, val endpoints: List<InetSocketAddress> = emptyList(), val heard: Long = 0)

/** A sync pairing with its key (hex). Its [toString] leaves the key out, so it never lands in a log. */
data class SyncPairing(val device: String, val name: String, val key: String) {
    override fun toString(): String = "SyncPairing(device=$device, name=$name)"
}

/** The home network a device syncs on: its own address there and the network's prefix length. */
data class SyncHome(val address: InetAddress, val prefix: Int) {
    val networks: List<Pair<InetAddress, Int>> get() = listOf(address to prefix)
}

/** One open session with a peer: requests and their answers, in turn, over one connection. */
fun interface SyncConversation {
    suspend fun exchange(request: ByteArray): ByteArray

    /** A key both ends of this session hold (never sent), for checks made inside it: the account check. */
    val sessionKey: ByteArray? get() = null
}

/**
 * The session a peer's request came in on, for its [SyncHandler] (`coroutineContext[SyncSessionContext]`): the key both
 * ends hold, and [state] the handler keeps for as long as the session lasts (the account check's outcome).
 */
class SyncSessionContext(val sessionKey: ByteArray) : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    companion object Key : kotlin.coroutines.CoroutineContext.Key<SyncSessionContext>

    @Volatile var state: Any? = null
}

/**
 * What answers a peer's requests: the sync engine. Called only for a peer that proved its pairing, with a request
 * that arrived whole and opened. Its answer goes back sealed; a throw goes back as an error code (never the message).
 * An answer may be lost after this returns (the connection dropped): a request can come again, so answering it twice
 * must do no harm.
 */
fun interface SyncHandler {
    suspend fun onRequest(peer: SyncPeer, request: ByteArray): ByteArray
}

/**
 * Home-network sync's transport, as the sync engine uses it: opaque bytes to and from paired devices on the home
 * network. Independent of what the bytes mean.
 */
interface SyncTransport {
    /** Sync pairings found on the home network now, as they come and go. */
    fun peers(): StateFlow<List<SyncPeer>>

    /** One request to [peer] and its answer, on a connection of its own. Throws [SyncException]. */
    suspend fun exchange(peer: SyncPeer, request: ByteArray): ByteArray = session(peer) { it.exchange(request) }

    /**
     * A session with [peer]: [block] exchanges as many requests as it needs over one connection (one handshake), which
     * closes when it returns. Throws [SyncException]; after one, the session is over (nothing is retried by itself).
     * A pairing forgotten here meanwhile ends it at its next request.
     */
    suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T
}

/** Names on the network: the service, and the announcement's keyed tags (all its TXT record carries). */
object SyncIds {
    const val SERVICE = "_prismsync._tcp"
    /** TXT: a fresh random number for this announcement (hex). */
    const val TXT_NONCE = "n"
    /** TXT: one tag per sync pairing ([tag]), [TAG_HEX] hex digits each, run together, padded with random ones. */
    const val TXT_TAGS = "t"
    const val TAG_HEX = 12
    /** The most tags one announcement carries (a computer keeps 16 pairings at most). */
    const val MAX_TAGS = 20
    const val KIND_PHONE = "phone"
    const val KIND_COMPUTER = "computer"
    /** The port tried first (Prism Connect is 47321; 47322, 47324 and 47325 are Connect's others). */
    const val PORT = 47323

    /**
     * The tag a [kind] device puts in its announcement for one pairing: the pairing's key over the announcement's fresh
     * [nonce]. Only the other end of that pairing can tell it from noise; nobody else can link two announcements (a new
     * number each time), and no id or name is ever in the clear.
     */
    fun tag(key: ByteArray, kind: String, nonce: String): String =
        LinkKeys.hex(LinkKeys.hmac(key, "prism-sync-tag|$kind|$nonce".toByteArray())).take(TAG_HEX)

    /** An announcement's TXT record for [keys]: a fresh number and a tag per key, padded to a multiple of four. */
    fun announcement(keys: List<ByteArray>, kind: String, nonce: String = LinkKeys.hex(LinkKeys.nonce())): Map<String, String> {
        val tags = keys.take(MAX_TAGS).map { tag(it, kind, nonce) }.toMutableList()
        while (tags.size % 4 != 0 || tags.isEmpty()) tags += LinkKeys.hex(LinkKeys.nonce()).take(TAG_HEX)
        return mapOf(TXT_NONCE to nonce, TXT_TAGS to tags.shuffled().joinToString(""))
    }

    /** Whether an announcement ([attrs]) is from the [kind] device at the other end of the pairing with [key]. */
    fun announces(attrs: Map<String, String>, key: ByteArray, kind: String): Boolean {
        val nonce = attrs[TXT_NONCE]?.takeIf { it.length in 16..64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } } ?: return false
        val tags = attrs[TXT_TAGS] ?: return false
        if (tags.length % TAG_HEX != 0 || tags.length > MAX_TAGS * TAG_HEX) return false
        val mine = tag(key, kind, nonce)
        return tags.chunked(TAG_HEX).any { LinkKeys.same(it.toByteArray(), mine.toByteArray()) }
    }

    /** The service's instance name: random, from the announcement's number. */
    fun instanceName(nonce: String): String = "prism-" + nonce.take(12)

    /** The kind of device a [kind] keeps in sync with: a phone with computers, a computer with phones. */
    fun partnerOf(kind: String): String? = when (kind) {
        KIND_PHONE -> KIND_COMPUTER
        KIND_COMPUTER -> KIND_PHONE
        else -> null
    }
}

/** Which addresses sync talks to: local ones only (private, link-local, unique local), never loopback or multicast. */
object SyncAddresses {
    fun isLocalPeer(a: InetAddress): Boolean =
        !a.isLoopbackAddress && !a.isAnyLocalAddress && !a.isMulticastAddress && Lan.isLocal(a)

    /**
     * Whether [a] may be called or answered with [home] as the home network: a local address on that very subnet
     * (this device itself only when [allowLoopback], in tests).
     */
    fun onHome(a: InetAddress, home: SyncHome?, allowLoopback: Boolean = false): Boolean {
        if (a.isLoopbackAddress) return allowLoopback
        home ?: return false
        return isLocalPeer(a) && Lan.sameNetwork(a, home.networks)
    }

    /** Ports a sync service may be on (never a system port). */
    fun portOk(port: Int): Boolean = port in 1_024..65_535
}

/** Blocking socket work off the caller's thread; cancelling the caller closes what it works on ([onCancel]). */
internal object SyncIo {
    private val threads = Executors.newCachedThreadPool { r -> Thread(r, "prism-sync-io").apply { isDaemon = true } }

    suspend fun <T> run(onCancel: () -> Unit, block: () -> T): T = suspendCancellableCoroutine { cont ->
        val task = threads.submit(Runnable { cont.resumeWith(runCatching(block)) })
        cont.invokeOnCancellation { runCatching(onCancel); task.cancel(true) }
    }
}

/**
 * The calling side: opens a session with a peer ([session]): tries its endpoints in turn (only those [reach] allows),
 * proves the pairing [pairingOf] gives for it, and expects that very device to prove it back. A pairing forgotten here
 * meanwhile ends a running session at its next request.
 */
class SyncClient(
    private val me: () -> String,
    private val kind: String,
    private val pairingOf: (String) -> SyncPairing?,
    private val limits: SyncLimits = SyncLimits(),
    private val reach: (InetAddress) -> Boolean = SyncAddresses::isLocalPeer,
    private val budget: SyncBudget = SyncBudget(limits.inFlightBytes),
    /** Ties each calling socket to the home network before it connects ([SyncNode]'s bind). */
    private val bind: (Socket) -> Unit = {},
    /** A session with a device opened at an address ([SyncNode] keeps it as that device's last good one). */
    private val onGood: (String, InetSocketAddress) -> Unit = { _, _ -> },
) {
    private val good = java.util.concurrent.ConcurrentHashMap<String, InetSocketAddress>()

    /** Each peer's last address that worked: tried first next time. */
    val lastGood: Collection<InetSocketAddress> get() = good.values

    suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T {
        val key = keyOf(peer.device)
        val opening = AtomicReference<Socket?>()
        val session = SyncIo.run({ opening.get()?.close() }) { open(peer, key, opening) }
        return session.use { s -> block(Conversation(s, peer.device)) }
    }

    private fun keyOf(device: String): ByteArray {
        val pairing = pairingOf(device) ?: throw SyncException(SyncException.Reason.REFUSED, "not paired for sync")
        return LinkKeys.unhex(pairing.key)?.takeIf { it.size == 32 } ?: throw SyncException(SyncException.Reason.REFUSED, "no usable key")
    }

    private fun open(peer: SyncPeer, key: ByteArray, opening: AtomicReference<Socket?>): SyncSession {
        val usable = peer.endpoints.filter { reach(it.address) && SyncAddresses.portOk(it.port) }.distinct()
        // The last address that worked first, then the peer's own order (newest announcement first).
        val endpoints = good[peer.device]?.takeIf { it in usable }.let { g -> if (g == null) usable else listOf(g) + (usable - g) }.take(MOST_ENDPOINTS)
        if (endpoints.isEmpty()) throw SyncException(SyncException.Reason.UNREACHABLE, "no address on the home network")
        var refused: SyncException? = null
        for (e in endpoints) {
            val s = Socket()
            opening.set(s)
            try {
                bind(s)
                s.connect(e, limits.connectMs)
            } catch (_: Exception) {
                runCatching { s.close() }
                continue
            }
            try {
                return SyncHandshake.call(s, me(), kind, peer.device, key, limits, budget).also {
                    good[peer.device] = e
                    runCatching { onGood(peer.device, e) }
                }
            } catch (x: SyncException) {
                // Someone else at that address (or one pretending): the next announcement's address is tried.
                if (x.reason == SyncException.Reason.REFUSED || x.reason == SyncException.Reason.TIMEOUT) { refused = x; continue }
                throw x
            }
        }
        throw refused ?: SyncException(SyncException.Reason.UNREACHABLE, "no answer on ${endpoints.size} address(es)")
    }

    private inner class Conversation(private val s: SyncSession, private val device: String) : SyncConversation {
        override val sessionKey: ByteArray get() = s.key

        override suspend fun exchange(request: ByteArray): ByteArray {
            if (s.closed) throw SyncException(SyncException.Reason.BROKEN, "the session is over")
            // Forgotten here since the session opened: it ends now.
            if (pairingOf(device) == null) { s.close(); throw SyncException(SyncException.Reason.REFUSED, "not paired for sync any more") }
            if (request.size > limits.maxMessage) throw SyncException(SyncException.Reason.TOO_BIG, "${request.size} bytes (limit ${limits.maxMessage})")
            return SyncIo.run(s::close) {
                val deadline = SyncDeadlines.after(limits.exchangeMs) { s.close() }
                try {
                    s.send(SyncWire.REQUEST, request)
                    val (type, body) = s.receive(limits.exchangeMs)
                    when (type) {
                        SyncWire.ANSWER -> body
                        SyncWire.ERROR -> throw SyncException(SyncException.Reason.REMOTE, body.decodeToString().take(40))
                        else -> { s.close(); throw SyncException(SyncException.Reason.BROKEN, "an unexpected message") }
                    }
                } catch (e: SyncException) {
                    // An error answer leaves the session usable; anything else has closed it. The exchange's deadline
                    // closing the connection under a read is a time-out, not a break.
                    throw if (e.reason == SyncException.Reason.BROKEN && deadline.isDone && !deadline.isCancelled) {
                        SyncException(SyncException.Reason.TIMEOUT, "no answer in time")
                    } else e
                } finally {
                    deadline.cancel(false)
                }
            }
        }
    }

    private companion object { const val MOST_ENDPOINTS = 8 }
}

/**
 * Handshakes started per address and in all, in the last minute: past the limit a connection is closed at once, before
 * its hello is read.
 */
class HandshakeLimiter(
    private val perAddress: Int,
    private val all: Int,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val times = HashMap<String, java.util.ArrayDeque<Long>>()

    @Synchronized fun allow(from: String): Boolean {
        val now = clock()
        val it = times.values.iterator()
        while (it.hasNext()) {
            val q = it.next()
            while (q.isNotEmpty() && q.first < now - 60_000) q.removeFirst()
            if (q.isEmpty()) it.remove()
        }
        if ((times[from]?.size ?: 0) >= perAddress || times.values.sumOf { it.size } >= all) return false
        times.getOrPut(from) { java.util.ArrayDeque() }.addLast(now)
        return true
    }
}

/**
 * The answering side: listens ([start]) and serves each connection on a thread of its own ([LinkGate]: a few at a time,
 * at most two from one address). Takes connections only from addresses [admit] allows, and only so many handshakes a
 * minute from one address ([HandshakeLimiter]); answers only callers that are a sync pairing now ([pairingOf], asked
 * again before every request, so a pairing forgotten mid-session gets no more answers), and hands each request to
 * [handler].
 */
class SyncServer(
    private val me: () -> String,
    private val kind: String,
    private val pairingOf: (String) -> SyncPairing?,
    private val handler: () -> SyncHandler?,
    private val limits: SyncLimits = SyncLimits(),
    private val admit: (InetAddress) -> Boolean = SyncAddresses::isLocalPeer,
    private val budget: SyncBudget = SyncBudget(limits.inFlightBytes),
    private val limiter: HandshakeLimiter = HandshakeLimiter(HANDSHAKES_PER_ADDRESS, HANDSHAKES_ALL),
    /** A paired device called in from an address and proved its pairing ([SyncNode] keeps it as where it is now). */
    private val onIn: (String, InetAddress) -> Unit = { _, _ -> },
) {
    @Volatile private var server: ServerSocket? = null
    private val live = ConcurrentHashMap.newKeySet<Socket>()
    private val gate = LinkGate(MAX_LINKS, MAX_LINKS_PER_ADDRESS) { s -> serve(s) }

    /** The port it listens on, or null. */
    val port: Int? get() = server?.localPort

    /** The address it listens on, or null. */
    val address: InetAddress? get() = server?.inetAddress

    /** Connections being served now (handshakes included). */
    val connections: Int get() = live.size

    /** Starts listening with [open] on [port] (any free one when that's taken); the port, or null when it couldn't. */
    @Synchronized fun start(port: Int, open: (Int) -> ServerSocket): Int? {
        server?.let { return it.localPort }
        val ss = runCatching { open(port) }.getOrNull() ?: runCatching { open(0) }.getOrNull() ?: return null
        server = ss
        Thread({ acceptLoop(ss) }, "prism-sync-accept").apply { isDaemon = true }.start()
        return ss.localPort
    }

    /** Stops listening and ends every connection it is serving. */
    @Synchronized fun stop() {
        runCatching { server?.close() }
        server = null
        live.toList().forEach { runCatching { it.close() } }
    }

    private fun acceptLoop(ss: ServerSocket) {
        while (!ss.isClosed) {
            val s = runCatching { ss.accept() }.getOrNull() ?: break
            val from = s.inetAddress
            if (from == null || !admit(from) || !limiter.allow(from.hostAddress ?: "?")) { runCatching { s.close() }; continue }
            gate.take(s)
        }
    }

    private fun serve(s: Socket) {
        live += s
        try {
            if (server == null) return
            val answered = SyncHandshake.answer(s, me(), kind, { device ->
                pairingOf(device)?.let { p -> LinkKeys.unhex(p.key)?.takeIf { it.size == 32 }?.let { p to it } }
            }, limits, budget) ?: return
            val peer = answered.pairing.let { p -> SyncPeer(p.device, p.name, listOfNotNull(s.remoteSocketAddress as? InetSocketAddress)) }
            s.inetAddress?.let { from -> runCatching { onIn(peer.device, from) } }
            val context = SyncSessionContext(answered.session.key)
            answered.session.use { session ->
                while (!session.closed) {
                    val (type, body) = runCatching { session.receive(limits.idleMs) }.getOrNull() ?: return
                    if (type != SyncWire.REQUEST) return
                    // Forgotten since (on either side's word): nothing more for it.
                    if (pairingOf(peer.device) == null) return
                    val (answerType, answer) = answerOf(peer, body, context)
                    runCatching { session.send(answerType, answer) }.getOrNull() ?: return
                }
            }
        } catch (_: Throwable) {
            // A dropped or junk connection: nothing to do.
        } finally {
            live -= s
            runCatching { s.close() }
        }
    }

    private fun answerOf(peer: SyncPeer, request: ByteArray, context: SyncSessionContext): Pair<Byte, ByteArray> {
        val h = handler() ?: return SyncWire.ERROR to "unavailable".toByteArray()
        val out = runCatching { runBlocking(context) { withTimeout(limits.handlerMs) { h.onRequest(peer, request) } } }.getOrNull()
            ?: return SyncWire.ERROR to "failed".toByteArray()
        if (out.size > limits.maxMessage) return SyncWire.ERROR to "too-big".toByteArray()
        return SyncWire.ANSWER to out
    }

    companion object {
        /** Eight at a time, two from one address: it takes four addresses to fill them. */
        const val MAX_LINKS = 8
        const val MAX_LINKS_PER_ADDRESS = 2
        const val HANDSHAKES_PER_ADDRESS = 20
        const val HANDSHAKES_ALL = 60
    }
}
