package desktop.services

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** One open connection to the Discord app's local pipe: bytes out, bytes in (blocking). */
interface IpcPipe : Closeable {
    fun write(bytes: ByteArray)
    /** Reads exactly [n] bytes; throws when the pipe ends first. */
    fun readFully(n: Int): ByteArray
}

/** Opens the Discord app's pipe, or null when no Discord app is running on this computer. */
fun interface IpcPipeOpener {
    fun open(): IpcPipe?
}

/**
 * The Discord app's pipes on Windows: `\\.\pipe\discord-ipc-0` to `-9` (one per running Discord: stable, PTB, Canary),
 * the first that opens. Plain file I/O on the pipe; nothing native of our own.
 */
object WindowsDiscordPipes : IpcPipeOpener {
    override fun open(): IpcPipe? {
        for (n in 0..9) {
            val f = runCatching { RandomAccessFile(File("\\\\.\\pipe\\discord-ipc-$n"), "rw") }.getOrNull() ?: continue
            return object : IpcPipe {
                override fun write(bytes: ByteArray) = f.write(bytes)
                override fun readFully(n: Int): ByteArray = ByteArray(n).also { f.readFully(it) }
                override fun close() = f.close()
            }
        }
        return null
    }
}

/**
 * Discord's local RPC as the Discord app speaks it on its pipe: frames of a little-endian op code and length, then
 * JSON. A handshake with Prism's Discord application id ([clientId]), then `SET_ACTIVITY` for this process. No Discord
 * sign-in and no token: the Discord app on this computer shows the status for whoever is signed in to it.
 * Each call writes one frame and reads Discord's answer, one at a time (the caller keeps them on one thread).
 */
class DiscordIpc(private val opener: IpcPipeOpener, private val clientId: String, private val pid: Long = ProcessHandle.current().pid()) {
    private var pipe: IpcPipe? = null
    private var nonce = 0L

    val connected: Boolean get() = pipe != null

    /**
     * Connects and says hello; returns the Discord user's name (global or user name, may be empty). Null when no
     * Discord app is running. Throws when Discord turned the connection down.
     */
    fun connect(): String? {
        close()
        val p = opener.open() ?: return null
        pipe = p
        try {
            send(OP_HANDSHAKE, buildJsonObject { put("v", 1); put("client_id", clientId) })
            val ready = receive()
            if (ready["evt"]?.jsonPrimitive?.contentOrNull != "READY") throw IOException("Discord answered ${ready["evt"] ?: ready["code"]}")
            val user = ready["data"]?.jsonObject?.get("user")?.jsonObject
            return user?.get("global_name")?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: user?.get("username")?.jsonPrimitive?.contentOrNull.orEmpty()
        } catch (e: Exception) {
            close()
            throw e
        }
    }

    /** Shows [activity] (null clears the status). Throws when the pipe has gone (Discord closed). */
    fun setActivity(activity: JsonObject?) {
        val msg = buildJsonObject {
            put("cmd", "SET_ACTIVITY")
            put("args", buildJsonObject {
                put("pid", pid)
                if (activity != null) put("activity", activity)
            })
            put("nonce", (++nonce).toString())
        }
        try {
            send(OP_FRAME, msg)
            val answer = receive()
            if (answer["evt"]?.jsonPrimitive?.contentOrNull == "ERROR") {
                val m = answer["data"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                throw IOException("Discord turned the status down: ${m?.take(120)}")
            }
        } catch (e: IOException) {
            // A refusal of this one status keeps the connection; a broken pipe doesn't.
            if (e is EOFException || pipe == null) close()
            throw e
        }
    }

    fun close() {
        runCatching { pipe?.close() }
        pipe = null
    }

    private fun send(op: Int, json: JsonObject) {
        val p = pipe ?: throw IOException("not connected")
        val body = json.toString().encodeToByteArray()
        val head = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(op).putInt(body.size).array()
        try { p.write(head + body) } catch (e: IOException) { close(); throw e }
    }

    /** The next answer (a PING is answered and skipped; a CLOSE throws). */
    private fun receive(): JsonObject {
        while (true) {
            val p = pipe ?: throw IOException("not connected")
            val (op, body) = try {
                val head = ByteBuffer.wrap(p.readFully(8)).order(ByteOrder.LITTLE_ENDIAN)
                val op = head.getInt()
                val len = head.getInt()
                if (len < 0 || len > MAX_FRAME) throw IOException("frame of $len bytes")
                op to p.readFully(len)
            } catch (e: IOException) { close(); throw if (e is EOFException) e else EOFException(e.message) }
            val json = runCatching { JSON.parseToJsonElement(body.decodeToString()).jsonObject }.getOrElse { JsonObject(emptyMap()) }
            when (op) {
                OP_PING -> send(OP_PONG, json)
                OP_CLOSE -> { close(); throw IOException("Discord closed the connection: ${json["code"]}") }
                else -> return json
            }
        }
    }

    companion object {
        const val OP_HANDSHAKE = 0
        const val OP_FRAME = 1
        const val OP_CLOSE = 2
        const val OP_PING = 3
        const val OP_PONG = 4
        private const val MAX_FRAME = 1 shl 20
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
