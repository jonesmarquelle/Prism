package desktop.video

import desktop.player.ByteSource
import desktop.player.LinkSource
import desktop.player.StreamLink
import desktop.player.StreamRefusedException
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.Executors

/**
 * A music video's picture stream for FFmpeg (B28): googlevideo asked for bounded ranges ([CHUNK] at a time, as the
 * player's HttpSource asks for a song), a few fetched ahead of the reader, and only the last [keep] kept: a 1080p video
 * is ~100 MB, and the player's own reader keeps a whole song. A refused link (403, 5xx) is renewed through [links] and
 * the read carries on from the same byte.
 */
class VideoHttpSource(
    private val client: OkHttpClient,
    private val links: LinkSource,
    private val chunk: Int = CHUNK,
    private val ahead: Int = 3,
    private val keep: Int = 8,
    private val maxRefreshes: Int = 3,
) : ByteSource {
    private val lock = Object()
    private val chunks = LinkedHashMap<Long, ByteArray>(16, 0.75f, true)
    private val fetching = HashSet<Long>()
    private var link: StreamLink = links.current()
    private var len = link.length
    private var failure: IOException? = null
    private var refreshes = 0
    @Volatile private var closed = false
    private val calls = java.util.Collections.synchronizedSet(HashSet<Call>())
    private val pool = Executors.newFixedThreadPool(2) { r -> Thread(r, "PrismVideoNet").apply { isDaemon = true } }

    /** Bytes fetched (the cost measures, tests). */
    @Volatile var fetched = 0L; private set

    override val length: Long
        get() {
            synchronized(lock) { if (len >= 0) return len }
            get(0)
            synchronized(lock) { return len }
        }

    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        val total = length
        if (pos >= total) return -1
        val index = pos / chunk
        val data = get(index)
        val at = (pos - index * chunk).toInt()
        val n = minOf(len, data.size - at)
        if (n <= 0) return -1
        System.arraycopy(data, at, dst, off, n)
        for (i in 1..ahead) prefetch(index + i)
        return n
    }

    override fun willRead(pos: Long) { prefetch(pos / chunk) }

    private fun get(index: Long): ByteArray {
        synchronized(lock) {
            while (true) {
                if (closed) throw IOException("closed")
                chunks[index]?.let { return it }
                failure?.let { throw it }
                if (index !in fetching) { fetching += index; pool.execute { fetch(index) } }
                lock.wait(100)
            }
        }
    }

    private fun prefetch(index: Long) {
        synchronized(lock) {
            if (closed || index < 0 || (len >= 0 && index * chunk >= len) || index in chunks || index in fetching) return
            fetching += index
        }
        runCatching { pool.execute { fetch(index) } }
    }

    private fun fetch(index: Long) {
        var tries = 0
        while (!closed) {
            val from = index * chunk
            val (url, known) = synchronized(lock) { link.url to len }
            val to = (if (known >= 0) minOf(known, from + chunk) else from + chunk) - 1
            try {
                val c = client.newCall(Request.Builder().url(url).header("Range", "bytes=$from-$to").build())
                calls += c
                val bytes = try {
                    c.execute().use { r ->
                        if (r.code == 403 || r.code in 500..599) throw Refused(r.code)
                        if (!r.isSuccessful) throw StreamRefusedException(r.code, "HTTP ${r.code} for bytes $from-$to")
                        val total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                            ?: if (r.code == 200) r.body.contentLength().takeIf { it >= 0 } else null
                        synchronized(lock) { if (len < 0 && total != null) len = total }
                        val body = r.body.source()
                        // A whole-file answer (the server ignored the range): the bytes before this chunk stream past
                        // unkept, and only the chunk is read. Never more than one chunk is held, whatever is sent.
                        if (r.code == 200 && from > 0) body.skip(from)
                        readAtMost(body, to - from + 1)
                    }
                } finally { calls -= c }
                fetched += bytes.size
                synchronized(lock) {
                    chunks[index] = bytes
                    fetching -= index
                    while (chunks.size > keep) chunks.remove(chunks.keys.first())
                    lock.notifyAll()
                }
                return
            } catch (e: Refused) {
                val again = synchronized(lock) { refreshes++ < maxRefreshes }
                if (!again) { fail(StreamRefusedException(e.code, "HTTP ${e.code}, still after $maxRefreshes new links"), index); return }
                try {
                    val fresh = links.refresh(e.code)
                    synchronized(lock) { link = fresh }
                } catch (x: Exception) { fail(x as? IOException ?: IOException(x), index); return }
            } catch (e: IOException) {
                if (closed) return
                if (++tries >= 3) { fail(e, index); return }
                Thread.sleep(500L * tries)
            }
        }
    }

    private fun fail(e: IOException, index: Long) = synchronized(lock) {
        failure = e
        fetching -= index
        lock.notifyAll()
    }

    override fun close() {
        closed = true
        synchronized(lock) { chunks.clear(); lock.notifyAll() }
        synchronized(calls) { calls.forEach { runCatching { it.cancel() } } }
        pool.shutdownNow()
    }

    private class Refused(val code: Int) : Exception()

    /** Up to [n] bytes from [source] (fewer at its end). */
    private fun readAtMost(source: okio.BufferedSource, n: Long): ByteArray {
        val buf = okio.Buffer()
        var left = n
        while (left > 0) {
            val got = source.read(buf, left)
            if (got < 0) break
            left -= got
        }
        return buf.readByteArray()
    }

    companion object {
        /** One range asked for: 1 MB, as the player's reader asks for its largest. */
        const val CHUNK = 1 shl 20
    }
}
