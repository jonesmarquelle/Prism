package desktop.player

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A link to a song's bytes as the resolver handed it out; [length] -1 when not known yet. [file] names the file behind
 * it (its format), so a fresh link to another file is told apart from a fresh link to the same one.
 */
data class StreamLink(val url: String, val length: Long = -1, val file: String? = null)

/** The link of one song, and a fresh one after the old one was turned away. */
interface LinkSource {
    fun current(): StreamLink

    /**
     * The link was refused with HTTP [code] (403), or its server kept failing (5xx): forget it and look the song up
     * again (Prism's StreamResolver.invalidate + resolve). Throws when no new link can be had.
     */
    fun refresh(code: Int): StreamLink
}

/** The server turned the song's bytes away (HTTP [code]) even after a fresh link. */
class StreamRefusedException(val code: Int, message: String) : IOException(message)

/** The fresh link after a refusal is another file (another format): the song has to be opened again at its position. */
class LinkChangedException(message: String) : IOException(message)

/**
 * A song's bytes over HTTP, fetched ahead on a thread of its own in bounded byte ranges through [client] (on the
 * desktop always StreamHttp.streamHttp, so googlevideo links go through Prism's YouTubeStreamInterceptor).
 *
 * Bytes are kept in 64 KB pages. After a seek (a read of a page that isn't here and isn't next in line) the first range
 * is small ([firstPages], 128 KB: one round trip covers the cue point's cluster start and a few seconds after it) so
 * sound starts fast, then ranges grow to [maxPages]. A 403, or a 5xx after the
 * interceptor's own quick retries, asks [links] for a fresh link and carries on from the same byte when it's the same
 * file; network errors are tried again after [retryPausesMs]. Only when all that fails does a read waiting for the
 * missing bytes throw; everything already fetched stays readable.
 */
class HttpSource(
    private val client: OkHttpClient,
    private val links: LinkSource,
    private val firstPages: Int = 2,
    private val maxPages: Int = 16,
    /** How far ahead of the reader to fetch. */
    private val aheadBytes: Long = 8L shl 20,
    private val retryPausesMs: List<Long> = listOf(500, 1000, 2000),
    private val maxRefreshes: Int = 3,
    name: String = "song",
) : ByteSource {
    companion object { const val PAGE = 64 * 1024 }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private var link = links.current()
    private var len = link.length
    private var pages: Array<ByteArray?> = if (len >= 0) arrayOfNulls(pageCount(len)) else arrayOfNulls(0)
    private var wanted = 0              // page the reader is waiting for, or -1
    private var readerPage = 0          // where the reader last read
    private var failure: IOException? = null
    @Volatile private var closed = false
    @Volatile private var call: Call? = null
    private var refreshes = 0

    // Stats, for Stats for nerds and the tests.
    @Volatile var requests = 0; private set
    @Volatile var bytesFetched = 0L; private set
    @Volatile var refreshCount = 0; private set
    /** The sizes of the ranges asked for, in order (tests check a seek starts small). */
    val rangeLog: MutableList<Long> = java.util.Collections.synchronizedList(ArrayList())

    private val thread = Thread({ runFetcher() }, "prism-fetch-$name").apply { isDaemon = true; start() }

    private fun pageCount(n: Long) = ((n + PAGE - 1) / PAGE).toInt()

    override val length: Long
        get() = lock.withLock {
            while (len < 0 && failure == null && !closed) awaitChange()
            failure?.takeIf { len < 0 }?.let { throw it }
            len
        }

    private fun awaitChange() {
        try { changed.await() } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("reading was stopped")
        }
    }

    override fun willRead(pos: Long) {
        lock.withLock {
            if (len < 0) return
            val p = (pos / PAGE).toInt().coerceIn(0, maxOf(0, pages.size - 1))
            readerPage = p
            if (pages.isNotEmpty() && pages[p] == null) { wanted = p; changed.signalAll() }
        }
    }

    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        val total = length
        if (pos >= total) return -1
        val p = (pos / PAGE).toInt()
        lock.withLock {
            if (readerPage != p) { readerPage = p; changed.signalAll() }
            while (pages[p] == null) {
                failure?.let { throw it }
                if (closed) throw IOException("closed")
                if (wanted != p) { wanted = p; changed.signalAll() }
                awaitChange()
            }
            val page = pages[p]!!
            val i = (pos - p.toLong() * PAGE).toInt()
            val n = minOf(len, page.size - i)
            System.arraycopy(page, i, dst, off, n)
            return n
        }
    }

    /** Whether every byte is here (nothing more will be fetched). */
    fun complete(): Boolean = lock.withLock { len >= 0 && pages.all { it != null } }

    /** How many bytes from [pos] on are here without a gap. */
    fun bufferedFrom(pos: Long): Long = lock.withLock {
        if (len < 0) return 0
        var p = (pos / PAGE).toInt()
        var n = 0L
        while (p < pages.size && pages[p] != null) { n += pages[p]!!.size; p++ }
        maxOf(0, n - (pos % PAGE))
    }

    override fun close() {
        closed = true
        call?.cancel()
        lock.withLock { changed.signalAll() }
        thread.interrupt()
    }

    // ---------------------------------------------------------------- fetcher thread

    /** The next range to fetch: (first page, page count), or null when there's nothing to do now. */
    private fun nextRange(lastEndPage: Int): Pair<Int, Int>? {
        if (len < 0) return 0 to firstPages
        val start = when {
            wanted >= 0 && wanted < pages.size && pages[wanted] == null -> wanted
            else -> {
                val limit = minOf(pages.size, readerPage + (aheadBytes / PAGE).toInt() + 1)
                (readerPage until limit).firstOrNull { pages[it] == null } ?: return null
            }
        }
        // Contiguous with the last range: grow; else (a seek, or the first read) start small.
        val count = if (start == lastEndPage) maxPages else firstPages
        var n = 0
        while (n < count && start + n < pages.size && pages[start + n] == null) n++
        return start to n
    }

    private fun runFetcher() {
        var lastEnd = -1
        var streak = 0      // ranges in a row from contiguous positions: 1 page, then 4, then [maxPages]
        var netFailures = 0
        while (!closed) {
            val range = lock.withLock {
                var r = nextRange(lastEnd)
                while (r == null && !closed) {
                    try { changed.await() } catch (_: InterruptedException) { if (closed) return }
                    r = nextRange(lastEnd)
                }
                r
            } ?: return
            val (first, wantCount) = range
            streak = if (first == lastEnd) streak + 1 else 0
            val count = minOf(wantCount, when (streak) { 0 -> firstPages; 1 -> maxOf(firstPages, 4); else -> maxPages })
                .coerceAtLeast(1)
            try {
                val end = fetch(first, count)
                lastEnd = end
                netFailures = 0
            } catch (e: Refused) {
                if (!refresh(e.code)) return
                lastEnd = -1
            } catch (e: StreamRefusedException) {
                fail(e); return
            } catch (e: IOException) {
                if (closed) return
                if (netFailures >= retryPausesMs.size) { fail(e); return }
                try { Thread.sleep(retryPausesMs[netFailures++]) } catch (_: InterruptedException) { if (closed) return }
                lastEnd = -1
            }
        }
    }

    private class Refused(val code: Int) : Exception()

    /** Fetches pages [first]..[first]+[count]-1 (or the start, length unknown); returns the page after the last one filled. */
    private fun fetch(first: Int, count: Int): Int {
        val from = first.toLong() * PAGE
        val to = if (len >= 0) minOf(len, (first + count).toLong() * PAGE) - 1 else from + count.toLong() * PAGE - 1
        rangeLog += to - from + 1
        requests++
        val c = client.newCall(Request.Builder().url(link.url).header("Range", "bytes=$from-$to").build())
        call = c
        c.execute().use { resp ->
            if (resp.code == 403 || resp.code in 500..599) throw Refused(resp.code)
            if (resp.code == 416) throw IOException("HTTP 416 for bytes $from-$to")
            if (!resp.isSuccessful) throw StreamRefusedException(resp.code, "HTTP ${resp.code} for bytes $from-$to")
            // The length: from Content-Range ("bytes a-b/total"), else a whole-file 200's own length.
            val total = resp.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                ?: if (resp.code == 200) resp.body.contentLength().takeIf { it >= 0 } else null
            val startAt = if (resp.code == 200) 0L else from
            lock.withLock {
                if (len < 0) {
                    len = total ?: throw IOException("the server didn't say how long the stream is")
                    pages = arrayOfNulls(pageCount(len))
                    changed.signalAll()
                } else if (total != null && total != len) throw IOException("the stream's length changed ($len -> $total)")
            }
            val src = resp.body.source()
            var page = (startAt / PAGE).toInt()
            val endPage = if (resp.code == 200) pages.size else minOf(pages.size, ((to + 1 + PAGE - 1) / PAGE).toInt())
            while (page < endPage && !closed) {
                val size = (minOf(len, (page + 1).toLong() * PAGE) - page.toLong() * PAGE).toInt()
                val buf = ByteArray(size)
                var got = 0
                while (got < size) {
                    val r = src.read(buf, got, size - got)
                    if (r < 0) throw IOException("the connection ended at byte ${page.toLong() * PAGE + got}")
                    got += r
                    bytesFetched += r
                }
                lock.withLock {
                    if (pages[page] == null) pages[page] = buf
                    if (wanted == page) wanted = -1
                    changed.signalAll()
                }
                page++
                // A read now waits somewhere this range won't reach soon (a seek): drop the rest of it.
                val jump = lock.withLock { wanted >= 0 && (wanted < page || wanted >= endPage) }
                if (jump) return -1
            }
            return page
        }
    }

    /** After a refusal: a fresh link for the same file carries on; another file, or too many, fails the source. */
    private fun refresh(code: Int): Boolean {
        if (++refreshes > maxRefreshes) {
            fail(StreamRefusedException(code, "HTTP $code: the stream was refused $maxRefreshes times"))
            return false
        }
        val fresh = try { links.refresh(code) } catch (e: Exception) {
            fail(StreamRefusedException(code, "HTTP $code, and no new link: ${e.message}").apply { initCause(e) })
            return false
        }
        refreshCount++
        if (fresh.length >= 0 && len >= 0 && fresh.length != len || fresh.file != null && link.file != null && fresh.file != link.file) {
            fail(LinkChangedException("the new link is another file (${fresh.file ?: ""} ${fresh.length} bytes; was ${link.file ?: ""} $len)"))
            return false
        }
        link = fresh
        return true
    }

    private fun fail(e: IOException) = lock.withLock {
        if (failure == null) failure = e
        changed.signalAll()
    }
}
