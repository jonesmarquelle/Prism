package com.prism.music

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource as Cds
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.prism.music.playback.RssCacheRecovery
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * I299 (#817): a podcast host that serves another file (another length) for the same link each time leaves the song
 * cache holding spans of the old one. The cache then refuses a read past the old length ("position out of range"), on
 * every play, until it is cleared. [RssCacheRecovery] evicts the episode's spans and lets it play on once.
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RssCacheRecoveryTest {
    private val id = "rss:0640267163f0:7abf9c7048297c65"
    private val link = "https://example.com/episode.mp3"
    private lateinit var cache: SimpleCache

    /** The file the host serves now: its bytes are all [fill], [length] long. Honors Range requests. */
    private var fill: Byte = 'A'.code.toByte()
    private var length = 4096

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        cache = SimpleCache(File(app.cacheDir, "rss-cache-${System.nanoTime()}"), NoOpCacheEvictor(), StandaloneDatabaseProvider(app))
    }

    @After fun tearDown() = cache.release()

    private val host = Interceptor { chain ->
        val req = chain.request()
        val from = req.header("Range")?.removePrefix("bytes=")?.substringBefore('-')?.toLongOrNull() ?: 0L
        if (from >= length) {
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(416).message("Range Not Satisfiable")
                .body(ByteArray(0).toResponseBody(null)).build()
        } else {
            val n = (length - from).toInt()
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(206).message("Partial Content")
                .header("Content-Range", "bytes $from-${length - 1}/$length")
                .body(ByteArray(n) { fill }.toResponseBody(null)).build()
        }
    }

    /** The player's data source for a feed episode: the song cache (key = the id) over the host. */
    private fun source() = Cds.Factory().setCache(cache)
        .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(OkHttpClient.Builder().addInterceptor(host).build()))
        .setFlags(Cds.FLAG_IGNORE_CACHE_ON_ERROR).createDataSource()

    private fun spec(from: Long) = DataSpec.Builder().setUri(Uri.parse(link)).setKey(id).setPosition(from).build()

    /** Opens at [from] and reads to the end: the bytes read, or the failure. */
    private fun read(from: Long): Result<ByteArray> = runCatching {
        val s = source()
        s.open(spec(from))
        try {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(1024)
            while (true) {
                val n = s.read(buf, 0, buf.size)
                if (n == C.RESULT_END_OF_INPUT) break
                out.write(buf, 0, n)
            }
            out.toByteArray()
        } finally {
            s.close()
        }
    }

    private fun hostChangesItsFile() { fill = 'B'.code.toByte(); length = 8192 }

    @Test fun theStaleCacheRefusesAReadPastTheOldLengthEveryTimeUntilItGoes() {
        assertEquals(4096, read(0).getOrThrow().size) // played through once: cached with its length
        hostChangesItsFile()
        // The bug: the next play (or a seek) past the old file's end fails, and so does the one after it.
        repeat(2) {
            val e = read(6000).exceptionOrNull()
            assertNotNull("a read past the cached copy's length fails", e)
            assertTrue("it's the position error: $e", DataSourceException.isCausedByPositionOutOfRange(e as java.io.IOException))
            assertTrue(RssCacheRecovery.isStale(e, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE))
        }
    }

    @Test fun evictingTheEpisodesSpansLetsItPlayOnFromWhereItStopped() {
        read(0).getOrThrow()
        hostChangesItsFile()
        val e = read(6000).exceptionOrNull()!!
        val retries = mutableMapOf<String, Int>()
        val evicted = mutableListOf<String>()
        assertTrue("the first stale failure is retried", RssCacheRecovery.onError(id, e, PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, retries) { evicted += it; cache.removeResource(it) })
        assertEquals(listOf(id), evicted)
        val rest = read(6000).getOrThrow()
        assertEquals("the retry reads the new file from the position", 8192 - 6000, rest.size)
        assertTrue(rest.all { it == 'B'.code.toByte() })
        assertEquals("a later play from the start reads the new file whole", 8192, read(0).getOrThrow().size)
    }

    @Test fun aSecondFailureInARowIsTheNormalErrorAndDoesNotLoop() {
        val retries = mutableMapOf<String, Int>()
        var evictions = 0
        val e = DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        assertTrue(RssCacheRecovery.onError(id, e, e.reason, retries) { evictions++ })
        assertFalse("the second one in a row is reported", RssCacheRecovery.onError(id, e, e.reason, retries) { evictions++ })
        assertFalse(RssCacheRecovery.onError(id, e, e.reason, retries) { evictions++ })
        assertEquals("the spans still go each time, so the next play is fresh", 3, evictions)
        retries.clear() // a song change
        assertTrue("a new play of it gets its one retry again", RssCacheRecovery.onError(id, e, e.reason, retries) { evictions++ })
    }

    @Test fun aRangeNotSatisfiableAnswerCountsToo() {
        val e = androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException(416, "Range Not Satisfiable", null, emptyMap(), DataSpec.Builder().setUri(Uri.parse(link)).build(), ByteArray(0))
        assertTrue(RssCacheRecovery.isStale(RuntimeException(e), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS))
    }

    @Test fun otherFailuresAndOtherSongsAreLeftAlone() {
        val retries = mutableMapOf<String, Int>()
        var evictions = 0
        val stale = DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        // A YouTube song's cache has its own handling: not touched here.
        assertFalse(RssCacheRecovery.onError("dQw4w9WgXcQ", stale, stale.reason, retries) { evictions++ })
        // A dropped connection on an episode is the network retry's.
        val net = java.net.SocketException("reset")
        assertFalse(RssCacheRecovery.onError(id, net, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED, retries) { evictions++ })
        assertEquals(0, evictions)
        assertTrue(retries.isEmpty())
    }
}
