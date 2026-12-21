package spike

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Tiny local HTTP server that honors Range. In strict mode it behaves like googlevideo is feared to: a GET without a
 * bounded Range, or a range over [maxRange] bytes, gets 403. Our own ranged reader never trips it; a player that does
 * plain/open-ended GETs does.
 */
class RangeServer(private val root: File, private val strict: Boolean, private val maxRange: Long = 10L shl 20) {
    val requests = AtomicInteger()
    val refused = AtomicInteger()
    val bytes = AtomicLong()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = Executors.newCachedThreadPool { r -> Thread(r, "range-server").apply { isDaemon = true } }
        createContext("/") { ex -> ex.use { handle(it) } }
    }
    val port get() = server.address.port
    fun url(name: String) = "http://127.0.0.1:$port/$name"
    fun start() = apply { server.start() }
    fun stop() = server.stop(0)

    private fun handle(ex: HttpExchange) {
        requests.incrementAndGet()
        val f = File(root, ex.requestURI.path.removePrefix("/"))
        if (!f.isFile || !f.canonicalPath.startsWith(root.canonicalPath)) { ex.sendResponseHeaders(404, -1); return }
        val len = f.length()
        ex.responseHeaders.add("Accept-Ranges", "bytes")
        ex.responseHeaders.add("Content-Type", if (f.name.endsWith(".webm")) "audio/webm" else "audio/mp4")
        val range = ex.requestHeaders.getFirst("Range")
        var start = 0L
        var end = len - 1
        var bounded = false
        if (range != null) {
            val m = Regex("""bytes=(\d*)-(\d*)""").matchEntire(range.trim())
            if (m == null) { ex.sendResponseHeaders(416, -1); return }
            val (a, b) = m.destructured
            if (a.isEmpty()) { start = maxOf(0, len - b.toLong()) } else {
                start = a.toLong()
                if (b.isNotEmpty()) { end = minOf(b.toLong(), len - 1); bounded = true }
            }
        }
        if (strict && (!bounded || end - start + 1 > maxRange)) {
            refused.incrementAndGet(); ex.sendResponseHeaders(403, -1); return
        }
        if (start >= len) {
            ex.responseHeaders.add("Content-Range", "bytes */$len"); ex.sendResponseHeaders(416, -1); return
        }
        val n = end - start + 1
        if (range != null) ex.responseHeaders.add("Content-Range", "bytes $start-$end/$len")
        if (ex.requestMethod == "HEAD") { ex.sendResponseHeaders(if (range != null) 206 else 200, -1); return }
        ex.sendResponseHeaders(if (range != null) 206 else 200, n)
        RandomAccessFile(f, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(64 * 1024)
            var left = n
            try {
                while (left > 0) {
                    val r = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (r < 0) break
                    ex.responseBody.write(buf, 0, r); left -= r; bytes.addAndGet(r.toLong())
                }
            } catch (_: java.io.IOException) { /* client hung up (e.g. FFmpeg's own http after a seek) */ }
        }
    }
}

/**
 * Random-access reader over an HTTP URL that only ever asks for bounded byte ranges (first 256 KB, then [chunk]),
 * the way YouTube wants it, with a one-chunk cache. This is what the demuxers and FFmpeg's custom AVIO read from.
 */
class RangedSource(val url: String, private val chunk: Int = 2 shl 20) : Closeable {
    private val client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL)
        .connectTimeout(Duration.ofSeconds(10)).build()
    var length = -1L; private set
    var requests = 0; private set
    var fetched = 0L; private set
    private var bufStart = -1L
    private var buf = ByteArray(0)
    private val ytParam = url.contains("googlevideo.com")

    init { load(0, 256 * 1024) }

    private fun load(start: Long, size: Int) {
        val end = (if (length > 0) minOf(start + size, length) else start + size) - 1
        // googlevideo also accepts &range=a-b; the header form is what ExoPlayer sends. Both bounded.
        val u = if (ytParam && System.getProperty("spike.rangeParam") == "true") "$url&range=$start-$end" else url
        val req = HttpRequest.newBuilder(URI(u)).timeout(Duration.ofSeconds(20))
            .header("Range", "bytes=$start-$end")
            .header("User-Agent", "Mozilla/5.0").GET().build()
        val resp = client.send(req, HttpResponse.BodyHandlers.ofByteArray())
        requests++
        if (resp.statusCode() !in listOf(200, 206)) throw java.io.IOException("HTTP ${resp.statusCode()} for range $start-$end")
        val cr = resp.headers().firstValue("Content-Range").orElse(null)
        if (cr != null) length = cr.substringAfter('/').toLong()
        else if (length < 0) length = resp.headers().firstValueAsLong("Content-Length").orElse(-1)
        buf = resp.body(); bufStart = start; fetched += buf.size
    }

    @Synchronized
    fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (pos >= length) return -1
        if (pos < bufStart || pos >= bufStart + buf.size) load(pos, chunk)
        val i = (pos - bufStart).toInt()
        val n = minOf(len, buf.size - i)
        System.arraycopy(buf, i, dst, off, n)
        return n
    }

    fun readFully(pos: Long, n: Int): ByteArray {
        val out = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = read(pos + got, out, got, n - got)
            if (r <= 0) throw java.io.EOFException("EOF at ${pos + got}")
            got += r
        }
        return out
    }

    override fun close() {}
}

/** Sequential cursor over a [RangedSource]. */
class Cursor(val src: RangedSource, var pos: Long = 0) {
    private val one = ByteArray(1)
    fun u8(): Int { if (src.read(pos, one, 0, 1) <= 0) throw java.io.EOFException(); pos++; return one[0].toInt() and 0xFF }
    fun bytes(n: Int): ByteArray { val b = src.readFully(pos, n); pos += n; return b }
    fun u16() = (u8() shl 8) or u8()
    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
    fun u64(): Long = (u32() shl 32) or u32()
    fun skip(n: Long) { pos += n }
}
