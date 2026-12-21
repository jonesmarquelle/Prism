package com.prism.music.sync.link

import com.prism.music.connect.LinkKeys
import com.prism.music.connect.SealedChannel
import com.prism.music.connect.X25519
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/*
 * Home-network sync's link (plan-sync.md, Part 2): how two devices already paired through Prism Connect talk to each
 * other for sync. Plain Kotlin on the JVM, shared as it is by the phone and the desktop (desktop/build.gradle.kts copies
 * this package). No new crypto: the handshake is Prism Connect's own ([X25519], [LinkKeys], [SealedChannel]):
 * - both sides say hello with a fresh X25519 key and a fresh number;
 * - the caller proves it holds the pairing's key for this connection, then the answering side proves it back;
 * - from then on every message is AES-GCM under per-direction keys with a counter, so a message played again, dropped,
 *   swapped or altered doesn't open, and the connection ends.
 * There is no pairing here: a device that isn't paired (as a phone and a computer) is closed on without a word.
 *
 * On the wire every message is a frame: four bytes of length (big-endian), then that many bytes. A frame longer than
 * its limit ends the connection before anything is read into memory: 512 bytes before the handshake is done, the
 * message limit ([SyncLimits.maxMessage]) plus the seal's 17 bytes after.
 */

/** Why an exchange didn't happen. Messages are for logs: they never carry what was sent. */
class SyncException(val reason: Reason, message: String) : IOException(message) {
    enum class Reason {
        /** Nothing answered on any of its addresses. */
        UNREACHABLE,
        /** It answered but didn't prove the pairing (not paired there, another device, or a wrong key), or closed on us. */
        REFUSED,
        /** The connection broke, or a message didn't open (replayed, reordered, altered) or was too long. */
        BROKEN,
        /** Out of time. */
        TIMEOUT,
        /** The other side's sync couldn't answer the request ([SyncException.message] is its short code). */
        REMOTE,
        /** The message is over [SyncLimits.maxMessage]: nothing was sent. */
        TOO_BIG,
    }
}

/** The link's limits and times. Tests make them shorter. */
data class SyncLimits(
    /**
     * The most a request or an answer may be, in bytes: a hard limit. The sync engine's pages are about 2 MB, but one
     * value it keeps can be 8 MB, so a page holding one must fit with room to spare.
     */
    val maxMessage: Int = 12 * 1024 * 1024,
    /** The whole handshake, from the hello to the last proof. */
    val handshakeMs: Long = 5_000,
    /** A caller's hello has to arrive this soon after it connects (a silent connection is closed, not kept). */
    val helloMs: Int = 2_000,
    /** One message, from its length to its last byte (a sender that trickles it is cut off). */
    val messageMs: Long = 60_000,
    /** All messages being received at once, across every connection, together. */
    val inFlightBytes: Int = 24 * 1024 * 1024,
    /** One exchange, from sending the request to the whole answer. */
    val exchangeMs: Long = 60_000,
    /** An answering side closes a session that asks nothing for this long. */
    val idleMs: Long = 30_000,
    /** How long the answering side's sync gets to answer one request. */
    val handlerMs: Long = 45_000,
    /** Connecting to one address. */
    val connectMs: Int = 4_000,
)

internal object SyncWire {
    private val MAGIC = byteArrayOf('P'.code.toByte(), 'S'.code.toByte(), 'Y'.code.toByte(), 'N'.code.toByte())
    const val VERSION = 1
    /** The handshake's frames (a hello is about 100 bytes, a proof 64). */
    const val HANDSHAKE_MAX = 512
    const val MAX_ID = 64
    const val MAX_KIND = 16
    /** AES-GCM's tag and the message's type byte. */
    const val SEAL_OVERHEAD = 17

    const val REQUEST: Byte = 1
    const val ANSWER: Byte = 2
    const val ERROR: Byte = 3

    fun writeFrame(out: OutputStream, payload: ByteArray) {
        val n = payload.size
        out.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
        out.write(payload)
        out.flush()
    }

    /** The next frame, at most [max] bytes; a longer one ends the connection before it is read. */
    fun readFrame(input: InputStream, max: Int): ByteArray = readBody(input, readLength(input, max))

    /** A frame's length, at most [max]; a longer one is refused before a byte of it is read. */
    fun readLength(input: InputStream, max: Int): Int {
        val head = readExactly(input, 4)
        val n = ((head[0].toInt() and 0xff) shl 24) or ((head[1].toInt() and 0xff) shl 16) or
            ((head[2].toInt() and 0xff) shl 8) or (head[3].toInt() and 0xff)
        if (n < 0 || n > max) throw SyncException(SyncException.Reason.BROKEN, "a frame of $n bytes (limit $max)")
        return n
    }

    /**
     * A frame's [n] bytes, read in chunks: memory grows only as bytes arrive, never to a length a sender only claims.
     */
    fun readBody(input: InputStream, n: Int): ByteArray {
        if (n <= CHUNK) return readExactly(input, n)
        val out = ByteArrayOutputStream(CHUNK)
        val chunk = ByteArray(CHUNK)
        var left = n
        while (left > 0) {
            val got = input.read(chunk, 0, minOf(left, CHUNK))
            if (got < 0) throw EOFException("closed after ${n - left} of $n bytes")
            out.write(chunk, 0, got)
            left -= got
        }
        return out.toByteArray()
    }

    private const val CHUNK = 64 * 1024

    private fun readExactly(input: InputStream, n: Int): ByteArray {
        val b = ByteArray(n)
        var at = 0
        while (at < n) {
            val got = input.read(b, at, n - at)
            if (got < 0) throw EOFException("closed after $at of $n bytes")
            at += got
        }
        return b
    }

    /** A hello (caller) or its answer (the answering side): who it is, what it is, its fresh key and number. */
    class Hello(val device: String, val kind: String, val key: ByteArray, val nonce: ByteArray) {
        fun encode(): ByteArray = ByteArrayOutputStream().apply {
            write(MAGIC); write(VERSION)
            text(device); text(kind)
            write(key); write(nonce)
        }.toByteArray()

        private fun ByteArrayOutputStream.text(s: String) {
            val b = s.toByteArray(Charsets.UTF_8)
            write(b.size); write(b)
        }

        companion object {
            /** A hello as sent, or null for anything else (another version, a bad id, keys of the wrong size, extra bytes). */
            fun decode(b: ByteArray): Hello? = runCatching {
                val input = DataInputStream(ByteArrayInputStream(b))
                val magic = ByteArray(4).also(input::readFully)
                require(magic.contentEquals(MAGIC) && input.readUnsignedByte() == VERSION)
                val device = text(input, MAX_ID)
                val kind = text(input, MAX_KIND)
                val key = ByteArray(32).also(input::readFully)
                val nonce = ByteArray(16).also(input::readFully)
                require(input.available() == 0)
                require(device.isNotEmpty() && device.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' })
                require(kind.all { it in 'a'..'z' })
                Hello(device, kind, key, nonce)
            }.getOrNull()

            private fun text(input: DataInputStream, max: Int): String {
                val n = input.readUnsignedByte()
                require(n <= max)
                return String(ByteArray(n).also(input::readFully), Charsets.UTF_8)
            }
        }
    }

    /** What every key and proof of one connection is bound to: both hellos, whole. Not Prism Connect's (its starts "v2|"). */
    fun transcript(caller: Hello, answerer: Hello): String = listOf(
        "prism-sync", "v$VERSION", caller.device, answerer.device, caller.kind, answerer.kind,
        LinkKeys.hex(caller.key), LinkKeys.hex(answerer.key), LinkKeys.hex(caller.nonce), LinkKeys.hex(answerer.nonce),
    ).joinToString("|")
}

/** Closes something after a while, whatever it's doing (a read trickled a byte at a time never times out on its own). */
internal object SyncDeadlines {
    private val timer = ScheduledThreadPoolExecutor(1) { r -> Thread(r, "prism-sync-deadlines").apply { isDaemon = true } }
        .apply { removeOnCancelPolicy = true }

    fun after(ms: Long, action: () -> Unit): ScheduledFuture<*> = timer.schedule({ runCatching(action) }, ms, TimeUnit.MILLISECONDS)
}

/**
 * The bytes all connections together may be receiving at once ([SyncLimits.inFlightBytes]): a frame's length is taken
 * from it before the frame is read and given back once it has been opened. A frame that doesn't fit ends its connection
 * at once, so a few slow senders can't make a device hold their claimed lengths in memory.
 */
class SyncBudget(private val total: Int) {
    private var used = 0L

    @Synchronized fun take(n: Int): Boolean {
        if (used + n > total) return false
        used += n
        return true
    }

    @Synchronized fun give(n: Int) { used = (used - n).coerceAtLeast(0) }

    val inUse: Long @Synchronized get() = used
}

/**
 * One connection after its handshake: sealed frames both ways ([send], [receive]). Anything that goes wrong ends it:
 * a frame that doesn't open, one too long, one over the [budget], one not whole within [SyncLimits.messageMs], a closed
 * or silent connection.
 */
class SyncSession internal constructor(
    private val socket: Socket,
    private val input: InputStream,
    private val output: OutputStream,
    private val channel: SealedChannel,
    private val limits: SyncLimits,
    private val budget: SyncBudget,
    /** A key both ends of this session hold (the caller-to-answerer key), for checks made inside it (the account check). */
    internal val key: ByteArray,
) : Closeable {
    @Volatile var closed = false
        private set

    internal fun send(type: Byte, body: ByteArray) {
        if (body.size > limits.maxMessage) throw SyncException(SyncException.Reason.TOO_BIG, "${body.size} bytes (limit ${limits.maxMessage})")
        val plain = ByteArray(body.size + 1)
        plain[0] = type
        body.copyInto(plain, 1)
        io { SyncWire.writeFrame(output, channel.seal(plain)) }
    }

    /**
     * The next message's type and body; throws when there is none to be had. [waitMs]: how long its first bytes may
     * take; once its length has come, the whole of it has [SyncLimits.messageMs].
     */
    internal fun receive(waitMs: Long): Pair<Byte, ByteArray> {
        runCatching { socket.soTimeout = waitMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt() }
        val n = io { SyncWire.readLength(input, limits.maxMessage + SyncWire.SEAL_OVERHEAD) }
        if (!budget.take(n)) { close(); throw SyncException(SyncException.Reason.BROKEN, "too much being received at once") }
        val sealed = try {
            val whole = SyncDeadlines.after(limits.messageMs) { close() }
            try {
                runCatching { socket.soTimeout = limits.messageMs.coerceIn(1, Int.MAX_VALUE.toLong()).toInt() }
                io { SyncWire.readBody(input, n) }
            } finally {
                whole.cancel(false)
            }
        } finally {
            budget.give(n)
        }
        val plain = channel.open(sealed) ?: run {
            close()
            throw SyncException(SyncException.Reason.BROKEN, "a message didn't open (replayed, out of order or altered)")
        }
        if (plain.isEmpty()) { close(); throw SyncException(SyncException.Reason.BROKEN, "an empty message") }
        return plain[0] to plain.copyOfRange(1, plain.size)
    }

    private inline fun <T> io(block: () -> T): T = try {
        block()
    } catch (e: SyncException) {
        close(); throw e
    } catch (e: SocketTimeoutException) {
        close(); throw SyncException(SyncException.Reason.TIMEOUT, "no answer in time")
    } catch (e: IOException) {
        close(); throw SyncException(SyncException.Reason.BROKEN, "the connection broke: ${e.javaClass.simpleName}")
    }

    override fun close() {
        closed = true
        runCatching { socket.close() }
    }
}

/** The two sides of the handshake. */
internal object SyncHandshake {
    /**
     * The calling side, on a fresh [socket] to the device [expect] whose pairing key is [key]: an open session, or a
     * [SyncException] (the socket is closed then).
     */
    fun call(socket: Socket, me: String, kind: String, expect: String, key: ByteArray, limits: SyncLimits, budget: SyncBudget): SyncSession {
        val deadline = SyncDeadlines.after(limits.handshakeMs) { socket.close() }
        try {
            socket.soTimeout = limits.handshakeMs.toInt()
            socket.tcpNoDelay = true
            val input = socket.getInputStream().buffered()
            val output = socket.getOutputStream().buffered()
            val mine = X25519.newPrivateKey()
            val hello = SyncWire.Hello(me, kind, X25519.publicKey(mine), LinkKeys.nonce())
            SyncWire.writeFrame(output, hello.encode())
            // Nothing back: not paired there (an unpaired device is closed on without a word), or not a Prism.
            val answer = SyncWire.Hello.decode(SyncWire.readFrame(input, SyncWire.HANDSHAKE_MAX))
                ?: throw SyncException(SyncException.Reason.REFUSED, "not a Prism sync answer")
            if (answer.device != expect) throw SyncException(SyncException.Reason.REFUSED, "another device answered")
            if (answer.kind != SyncIds.partnerOf(kind)) throw SyncException(SyncException.Reason.REFUSED, "not a sync partner")
            val shared = X25519.shared(mine, answer.key) ?: throw SyncException(SyncException.Reason.REFUSED, "a bad key")
            val t = SyncWire.transcript(hello, answer)
            SyncWire.writeFrame(output, LinkKeys.proof(key, "c", t).toByteArray())
            val back = SyncWire.readFrame(input, SyncWire.HANDSHAKE_MAX)
            if (!LinkKeys.same(LinkKeys.proof(key, "s", t).toByteArray(), back)) {
                throw SyncException(SyncException.Reason.REFUSED, "it didn't prove the pairing")
            }
            val (toAnswerer, toCaller) = LinkKeys.sessionKeys(shared, key, t)
            deadline.cancel(false)
            return SyncSession(socket, input, output, SealedChannel(sendKey = toAnswerer, receiveKey = toCaller), limits, budget, toAnswerer)
        } catch (e: Exception) {
            runCatching { socket.close() }
            throw when (e) {
                is SyncException -> e
                // Closed on before the handshake was done (a stranger, or a pairing forgotten there).
                is EOFException -> SyncException(SyncException.Reason.REFUSED, "it closed the connection")
                is SocketTimeoutException -> SyncException(SyncException.Reason.TIMEOUT, "no answer in time")
                else -> SyncException(SyncException.Reason.BROKEN, "the handshake broke: ${e.javaClass.simpleName}")
            }
        } finally {
            deadline.cancel(false)
        }
    }

    /** Who called, once proved: the device and its pairing key's owner as kept here. */
    class Answered<P>(val session: SyncSession, val pairing: P)

    /**
     * The answering side, on an accepted [socket]: the session and the caller's pairing ([pairingOf] gives it and its key
     * for a device id; null for one that isn't a sync pairing here), or null when the caller didn't prove itself. A
     * caller that isn't paired gets nothing back at all: the connection is closed after its hello. Its hello has
     * [SyncLimits.helloMs] to arrive, and the device it names is looked up (cheap) before any key work.
     */
    fun <P> answer(socket: Socket, me: String, kind: String, pairingOf: (String) -> Pair<P, ByteArray>?, limits: SyncLimits, budget: SyncBudget): Answered<P>? {
        val deadline = SyncDeadlines.after(limits.handshakeMs) { socket.close() }
        try {
            socket.soTimeout = limits.helloMs
            socket.tcpNoDelay = true
            val input = socket.getInputStream().buffered()
            val output = socket.getOutputStream().buffered()
            val hello = SyncWire.Hello.decode(SyncWire.readFrame(input, SyncWire.HANDSHAKE_MAX)) ?: return null
            if (hello.device == me) return null
            // Only this device's partner kind (a phone for a computer, a computer for a phone) is ever answered.
            if (hello.kind != SyncIds.partnerOf(kind)) return null
            val (pairing, key) = pairingOf(hello.device) ?: return null
            socket.soTimeout = limits.handshakeMs.toInt()
            val mine = X25519.newPrivateKey()
            val answer = SyncWire.Hello(me, kind, X25519.publicKey(mine), LinkKeys.nonce())
            SyncWire.writeFrame(output, answer.encode())
            val shared = X25519.shared(mine, hello.key) ?: return null
            val t = SyncWire.transcript(hello, answer)
            val proof = SyncWire.readFrame(input, SyncWire.HANDSHAKE_MAX)
            if (!LinkKeys.same(LinkKeys.proof(key, "c", t).toByteArray(), proof)) return null
            SyncWire.writeFrame(output, LinkKeys.proof(key, "s", t).toByteArray())
            val (toAnswerer, toCaller) = LinkKeys.sessionKeys(shared, key, t)
            deadline.cancel(false)
            return Answered(SyncSession(socket, input, output, SealedChannel(sendKey = toCaller, receiveKey = toAnswerer), limits, budget, toAnswerer), pairing)
        } catch (_: Exception) {
            return null
        } finally {
            deadline.cancel(false)
        }
    }
}
