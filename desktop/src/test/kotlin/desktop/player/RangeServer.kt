package desktop.player

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.Collections
import java.util.concurrent.Executors

/**
 * A local HTTP server for the tests that honors bounded Range requests like googlevideo (an open-ended or over-10 MB
 * range is refused), and can turn requests away: [answer] picks a status for a request (path, its "v" link version,
 * the range's first byte), or null to serve it. [cutAfter] ends a response early once (a dropped connection).
 */
class RangeServer(private val files: Map<String, File>) : AutoCloseable {
    class Req(val path: String, val version: String?, val start: Long, val end: Long, val code: Int)

    val requests: MutableList<Req> = Collections.synchronizedList(ArrayList())
    @Volatile var answer: (path: String, version: String?, start: Long) -> Int? = { _, _, _ -> null }
    @Volatile var cutAfter: Long = -1

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool { r -> Thread(r, "range-server").apply { isDaemon = true } }
        createContext("/") { ex -> ex.use { runCatching { handle(it) } } }
        start()
    }

    fun url(name: String, version: Int = 1) = "http://127.0.0.1:${server.address.port}/$name?v=$version"

    private fun handle(ex: HttpExchange) {
        val path = ex.requestURI.path.removePrefix("/")
        val version = ex.requestURI.query?.split('&')?.firstOrNull { it.startsWith("v=") }?.substringAfter('=')
        val f = files[path] ?: run { ex.sendResponseHeaders(404, -1); return }
        val len = f.length()
        val m = Regex("""bytes=(\d+)-(\d+)""").matchEntire(ex.requestHeaders.getFirst("Range") ?: "")
        if (m == null) { requests += Req(path, version, -1, -1, 403); ex.sendResponseHeaders(403, -1); return }
        val start = m.groupValues[1].toLong()
        val end = minOf(m.groupValues[2].toLong(), len - 1)
        if (end - start + 1 > 10L shl 20) { requests += Req(path, version, start, end, 403); ex.sendResponseHeaders(403, -1); return }
        answer(path, version, start)?.let { code -> requests += Req(path, version, start, end, code); ex.sendResponseHeaders(code, -1); return }
        if (start >= len) { ex.responseHeaders.add("Content-Range", "bytes */$len"); ex.sendResponseHeaders(416, -1); return }
        requests += Req(path, version, start, end, 206)
        val n = end - start + 1
        ex.responseHeaders.add("Content-Range", "bytes $start-$end/$len")
        ex.sendResponseHeaders(206, n)
        val cut = cutAfter.also { if (it >= 0) cutAfter = -1 }
        RandomAccessFile(f, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(16 * 1024)
            var left = if (cut >= 0) minOf(n, cut) else n
            try {
                while (left > 0) {
                    val r = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (r < 0) break
                    ex.responseBody.write(buf, 0, r); left -= r
                }
                if (cut >= 0) throw IOException("cut")
            } catch (_: IOException) { ex.close() }
        }
    }

    override fun close() = server.stop(0)
}
