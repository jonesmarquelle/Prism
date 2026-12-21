package desktop.sync

import com.prism.music.connect.LinkKeys
import com.prism.music.connect.SealedChannel
import com.prism.music.connect.X25519
import com.prism.music.sync.link.SyncDiscovery
import com.prism.music.sync.link.SyncFound
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncWire
import desktop.connect.FoundService
import desktop.connect.ServiceFinder
import java.io.Closeable
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** Waits (briefly) for [cond]; whether it came true. */
internal fun until(ms: Long = 4_000, cond: () -> Boolean): Boolean {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(15) }
    return cond()
}

/**
 * A home network in a test, for sync: what one side announces reaches every browser at once, at 127.0.0.1. Nothing goes
 * out on a real network. [discovery] is the phone's view of it, [finder] the desktop's (its ServiceFinder).
 */
internal class FakeSyncNetwork {
    private class Browser(val found: (SyncFound) -> Unit, val lost: (String) -> Unit)

    private val ads = LinkedHashMap<String, SyncFound>()
    private val browsers = CopyOnWriteArrayList<Browser>()
    private val loopback = InetAddress.getLoopbackAddress()
    /** Every announcement made (also those taken back), as made. */
    val everAnnounced = CopyOnWriteArrayList<SyncFound>()
    @Volatile var discoveriesOpen = 0

    val announced: List<SyncFound> get() = synchronized(ads) { ads.values.toList() }
    val browsing: Int get() = browsers.size

    fun announce(name: String, port: Int, attrs: Map<String, String>): Closeable {
        val f = SyncFound(name, listOf(loopback), port, attrs)
        synchronized(ads) { ads[name] = f }
        everAnnounced += f
        browsers.forEach { it.found(f) }
        return Closeable {
            val gone = synchronized(ads) { ads.remove(name) != null }
            if (gone) browsers.forEach { it.lost(name) }
        }
    }

    fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit): Closeable {
        val b = Browser(onFound, onLost)
        browsers += b
        announced.forEach(onFound)
        return Closeable { browsers.remove(b) }
    }

    fun discovery(): SyncDiscovery {
        discoveriesOpen++
        return object : SyncDiscovery {
            override fun announce(name: String, port: Int, attrs: Map<String, String>) = this@FakeSyncNetwork.announce(name, port, attrs)
            override fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit) = this@FakeSyncNetwork.browse(onFound, onLost)
            override fun close() { discoveriesOpen-- }
        }
    }

    fun finder(): ServiceFinder {
        discoveriesOpen++
        return object : ServiceFinder {
            override fun browse(type: String, onFound: (FoundService) -> Unit, onLost: (String) -> Unit): Closeable {
                require(type == SyncIds.SERVICE)
                return this@FakeSyncNetwork.browse({ f -> onFound(FoundService(type, f.name, f.hosts, f.port, f.attrs)) }, onLost)
            }
            override fun advertise(type: String, name: String, port: Int, attrs: Map<String, String>): Closeable {
                require(type == SyncIds.SERVICE)
                return announce(name, port, attrs)
            }
            override fun close() { discoveriesOpen-- }
        }
    }
}

private fun writeFrame(out: OutputStream, payload: ByteArray) = SyncWire.writeFrame(out, payload)

/** Reads one frame; null when the other side closed (or [timeoutMs] went by). */
private fun readFrameOrNull(socket: Socket, input: InputStream, max: Int = 1 shl 20, timeoutMs: Int = 3_000): ByteArray? = runCatching {
    socket.soTimeout = timeoutMs
    SyncWire.readFrame(input, max)
}.getOrNull()

/**
 * A caller driven by hand, the protocol written out from the shared crypto: to send what the real client never would
 * (frames replayed, swapped, altered, too long, cut short).
 */
internal class RawCaller(port: Int, val me: String, private val kind: String = SyncIds.KIND_PHONE, at: InetAddress = InetAddress.getLoopbackAddress()) : Closeable {
    val socket = Socket(at, port).apply { tcpNoDelay = true; soTimeout = 3_000 }
    private val input = socket.getInputStream().buffered()
    val output: OutputStream = socket.getOutputStream()
    var channel: SealedChannel? = null
        private set
    private lateinit var hello: SyncWire.Hello
    private lateinit var shared: ByteArray
    var answer: SyncWire.Hello? = null
        private set

    /** Sends the hello; the other side's answer, or null when it closed without a word. */
    fun hello(): SyncWire.Hello? {
        val mine = X25519.newPrivateKey()
        hello = SyncWire.Hello(me, kind, X25519.publicKey(mine), LinkKeys.nonce())
        writeFrame(output, hello.encode())
        val a = readFrameOrNull(socket, input)?.let(SyncWire.Hello::decode) ?: return null
        answer = a
        shared = X25519.shared(mine, a.key)!!
        return a
    }

    /** What the other side sent after this side's proof (its own proof), or null when it sent nothing. */
    var proofBack: ByteArray? = null
        private set

    /** The whole handshake with [key]; whether the other side proved it back. */
    fun handshake(key: ByteArray): Boolean {
        val a = answer ?: hello() ?: return false
        val t = SyncWire.transcript(hello, a)
        writeFrame(output, LinkKeys.proof(key, "c", t).toByteArray())
        val back = readFrameOrNull(socket, input) ?: return false
        proofBack = back
        if (!LinkKeys.same(LinkKeys.proof(key, "s", t).toByteArray(), back)) return false
        val (toAnswerer, toCaller) = LinkKeys.sessionKeys(shared, key, t)
        channel = SealedChannel(sendKey = toAnswerer, receiveKey = toCaller)
        return true
    }

    /** A request, sealed: the frame's payload (not sent). */
    fun seal(body: ByteArray, type: Byte = SyncWire.REQUEST): ByteArray = channel!!.seal(byteArrayOf(type) + body)

    fun send(payload: ByteArray) = writeFrame(output, payload)

    /** The next answer (type and body), or null when the connection ended or it didn't open. */
    fun read(): Pair<Byte, ByteArray>? {
        val sealed = readFrameOrNull(socket, input) ?: return null
        val plain = channel!!.open(sealed) ?: return null
        return plain[0] to plain.copyOfRange(1, plain.size)
    }

    /**
     * Whether the other side closed the connection (within a few seconds), having sent nothing more. Still open (the
     * wait ran out) or more bytes: false. A reset counts as closed.
     */
    fun closedOnUs(): Boolean = try {
        socket.soTimeout = 4_000
        input.read() == -1
    } catch (_: java.net.SocketTimeoutException) {
        false
    } catch (_: java.io.IOException) {
        true
    }

    override fun close() { runCatching { socket.close() } }
}

/**
 * An answering side driven by hand: takes one connection, does the handshake as [me] with [key] (or as an impostor),
 * then runs [script] with the session's raw pieces.
 */
internal class RawAnswerer(
    private val me: String,
    private val key: ByteArray?,
    private val script: (Socket, DataInputStream, OutputStream, SealedChannel?) -> Unit = { _, _, _, _ -> },
) : Closeable {
    private val server = ServerSocket(0, 5, InetAddress.getLoopbackAddress())
    val port: Int get() = server.localPort
    @Volatile var failure: Throwable? = null
    private val thread = Thread {
        try {
            server.accept().use { s ->
                s.soTimeout = 5_000
                val input = DataInputStream(s.getInputStream().buffered())
                val out = s.getOutputStream()
                val hello = SyncWire.Hello.decode(SyncWire.readFrame(input, SyncWire.HANDSHAKE_MAX))!!
                val mine = X25519.newPrivateKey()
                val answer = SyncWire.Hello(me, SyncIds.KIND_COMPUTER, X25519.publicKey(mine), LinkKeys.nonce())
                writeFrame(out, answer.encode())
                val shared = X25519.shared(mine, hello.key)!!
                val t = SyncWire.transcript(hello, answer)
                SyncWire.readFrame(input, SyncWire.HANDSHAKE_MAX)
                // An impostor without the key proves with one of its own.
                val k = key ?: LinkKeys.nonce() + LinkKeys.nonce()
                writeFrame(out, LinkKeys.proof(k, "s", t).toByteArray())
                val (toAnswerer, toCaller) = LinkKeys.sessionKeys(shared, k, t)
                script(s, input, out, SealedChannel(sendKey = toCaller, receiveKey = toAnswerer))
            }
        } catch (t: Throwable) {
            failure = t
        }
    }.apply { isDaemon = true; start() }

    override fun close() {
        runCatching { server.close() }
        thread.join(5_000)
    }

    companion object {
        /** Reads one sealed request off [input] (null if it doesn't open). */
        fun request(input: DataInputStream, ch: SealedChannel): ByteArray? =
            ch.open(SyncWire.readFrame(input, 1 shl 20))?.let { it.copyOfRange(1, it.size) }

        fun answer(out: OutputStream, ch: SealedChannel, body: ByteArray) = writeFrame(out, ch.seal(byteArrayOf(SyncWire.ANSWER) + body))
    }
}
