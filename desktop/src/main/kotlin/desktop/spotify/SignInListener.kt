package desktop.spotify

import com.prism.music.data.spotify.LoopbackReceiver
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException

/**
 * Where Spotify's authorize page sends the browser back on this computer: the phone's loopback redirect (RFC 8252,
 * `http://127.0.0.1:43827/callback`, the address the listener registers once for both), open only while a sign-in waits
 * and only on 127.0.0.1, so nothing outside this computer can reach it. The phone's [LoopbackReceiver] sends the browser
 * on to `prism://spotify`, which a computer doesn't open; here the answer is a small page saying Spotify answered and the
 * browser tab can be closed.
 */
class SignInListener(
    private val message: String,
    port: Int = 0,
) : Closeable {
    private val server = ServerSocket().apply {
        reuseAddress = true // a sign-in started again soon after the last one gets the same port back
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 4)
    }
    val port: Int get() = server.localPort

    /**
     * Waits up to [timeoutMs] for the browser's request to /callback and returns its query string (null on time out or
     * when closed). Other requests (a favicon) get a 404 and the wait goes on.
     */
    fun await(timeoutMs: Long): String? {
        val end = System.currentTimeMillis() + timeoutMs
        while (!server.isClosed) {
            val left = end - System.currentTimeMillis()
            if (left <= 0) return null
            server.soTimeout = left.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            val socket = try { server.accept() } catch (_: SocketTimeoutException) { return null } catch (_: Exception) { return null }
            val query = runCatching { serve(socket) }.getOrNull()
            if (query != null) return query
        }
        return null
    }

    private fun serve(socket: Socket): String? = socket.use { s ->
        s.soTimeout = 5_000
        val line = s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine() ?: return null
        val target = LoopbackReceiver.requestTarget(line)
        val out = s.getOutputStream()
        if (target == null || !target.path.endsWith("/callback")) {
            out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            out.flush()
            return null
        }
        val bytes = page(message).toByteArray(Charsets.UTF_8)
        out.write(
            ("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\n" +
                "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(),
        )
        out.write(bytes)
        out.flush()
        target.query
    }

    override fun close() { runCatching { server.close() } }

    companion object {
        /** The page the browser shows once Spotify answered: [message] alone (no link: the tab is simply closed). */
        fun page(message: String): String = """<!doctype html><meta name="viewport" content="width=device-width"><title>Prism</title>
            |<body style="font-family:sans-serif;background:#111;color:#eee;text-align:center;padding:48px 16px">
            |<p>${html(message)}</p></body>""".trimMargin()

        private fun html(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }
}
