package desktop.web

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Something the browser told without being asked (a request held back, a page loaded). */
data class CdpEvent(val method: String, val params: JsonObject, val session: String? = null)

/** The browser refused a command. [message] is the browser's own words, never a page's content. */
class CdpException(val code: Int, message: String) : IOException(message)

/**
 * One connection to a browser over the Chrome DevTools Protocol (the protocol Edge and Chrome speak to their own
 * developer tools): commands with their answers, and the browser's events, in order. [session] names a page the
 * connection is attached to (flat mode); null speaks to the browser itself.
 */
interface Cdp : AutoCloseable {
    suspend fun call(method: String, params: JsonObject = EMPTY, session: String? = null): JsonObject

    /** The events, in the order they came; closed when the connection ends (the browser closed). */
    val events: ReceiveChannel<CdpEvent>

    companion object {
        val EMPTY = JsonObject(emptyMap())
    }
}

/** Builds a [JsonObject] from pairs: strings, numbers, booleans, lists, maps and JSON values as they are. */
fun obj(vararg pairs: Pair<String, Any?>): JsonObject = JsonObject(pairs.filter { it.second != null }.associate { (k, v) -> k to json(v) })

private fun json(v: Any?): JsonElement = when (v) {
    null -> kotlinx.serialization.json.JsonNull
    is JsonElement -> v
    is String -> JsonPrimitive(v)
    is Number -> JsonPrimitive(v)
    is Boolean -> JsonPrimitive(v)
    is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to json(x) })
    is Iterable<*> -> kotlinx.serialization.json.JsonArray(v.map(::json))
    else -> JsonPrimitive(v.toString())
}

/**
 * [Cdp] over the browser's WebSocket on 127.0.0.1 (OkHttp's). Commands wait [timeoutMs] at most for their answer.
 * Nothing that passes through is logged.
 */
class WebSocketCdp private constructor(private val timeoutMs: Long) : Cdp {
    private val ids = AtomicInteger(1)
    private val waiting = ConcurrentHashMap<Int, CompletableDeferred<JsonObject>>()
    private val _events = Channel<CdpEvent>(Channel.UNLIMITED)
    override val events: ReceiveChannel<CdpEvent> = _events
    @Volatile private var socket: WebSocket? = null
    @Volatile private var ended: Throwable? = null

    private val listener = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) = take(text)
        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(1000, null); end(IOException("closed")) }
        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = end(IOException("closed"))
        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = end(t)
    }

    /** One message from the browser: an answer to a command, or an event. */
    internal fun take(text: String) {
        val o = runCatching { JSON.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: return
        val id = (o["id"] as? JsonPrimitive)?.intOrNull
        if (id != null) {
            val d = waiting.remove(id) ?: return
            val err = o["error"] as? JsonObject
            if (err != null) {
                d.completeExceptionally(CdpException((err["code"] as? JsonPrimitive)?.intOrNull ?: 0, (err["message"] as? JsonPrimitive)?.content.orEmpty().take(200)))
            } else d.complete(o["result"] as? JsonObject ?: Cdp.EMPTY)
            return
        }
        val method = (o["method"] as? JsonPrimitive)?.content ?: return
        _events.trySend(CdpEvent(method, o["params"] as? JsonObject ?: Cdp.EMPTY, (o["sessionId"] as? JsonPrimitive)?.content))
    }

    private fun end(why: Throwable) {
        if (ended == null) ended = why
        waiting.values.forEach { it.completeExceptionally(IOException("the browser closed")) }
        waiting.clear()
        _events.close()
    }

    override suspend fun call(method: String, params: JsonObject, session: String?): JsonObject {
        ended?.let { throw IOException("the browser closed") }
        val id = ids.getAndIncrement()
        val d = CompletableDeferred<JsonObject>()
        waiting[id] = d
        val msg = obj("id" to id, "method" to method, "params" to params, "sessionId" to session).toString()
        if (socket?.send(msg) != true) { waiting.remove(id); throw IOException("the browser closed") }
        // Out of time is the browser not answering (an IOException), never a cancellation of the caller.
        return try { withTimeoutOrNull(timeoutMs) { d.await() } ?: throw IOException("$method: no answer in $timeoutMs ms") } finally { waiting.remove(id) }
    }

    override fun close() {
        socket?.close(1000, null)
        end(IOException("closed"))
    }

    companion object {
        private val JSON = Json { ignoreUnknownKeys = true }

        /** A client of its own: no read time limit (a WebSocket waits as long as the browser is open), local only. */
        private val client by lazy { OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).connectTimeout(5, TimeUnit.SECONDS).build() }

        /** Connects to [url] (`ws://127.0.0.1:<port>/devtools/browser/<id>`); only a loopback address is accepted. */
        fun connect(url: String, timeoutMs: Long = 15_000): WebSocketCdp {
            val host = runCatching { java.net.URI(url).host }.getOrNull()
            require(host == "127.0.0.1" || host == "localhost") { "not a local browser" }
            return WebSocketCdp(timeoutMs).also { c -> c.socket = client.newWebSocket(Request.Builder().url(url.replaceFirst("ws://", "http://")).build(), c.listener) }
        }

        /** For tests: a connection fed by hand ([take]) whose commands go to [send]. */
        internal fun forTest(timeoutMs: Long = 2_000, send: (String) -> Boolean): WebSocketCdp = WebSocketCdp(timeoutMs).also { c ->
            c.socket = object : WebSocket {
                override fun request() = Request.Builder().url("http://127.0.0.1/").build()
                override fun queueSize() = 0L
                override fun send(text: String) = send(text)
                override fun send(bytes: okio.ByteString) = false
                override fun close(code: Int, reason: String?) = true
                override fun cancel() {}
            }
        }
    }
}
