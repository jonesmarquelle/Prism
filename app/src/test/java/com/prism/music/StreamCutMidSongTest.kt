package com.prism.music

import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.prism.music.data.stream.YouTubeStreamInterceptor
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * Release check C49 (1.8.8.5): a connection that is cut, or a read that times out, partway through a song. The read
 * ends in an IOException without an HTTP code (so PlaybackService's NetworkRetry counts it as the connection failing,
 * see NetworkRetryTest), it never hangs, and a reopen at the place it stopped reads the rest of the song.
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class StreamCutMidSongTest {
    private val chunk = 1024L
    private val clen = 4 * chunk
    private val url = "https://rr1---sn-test.googlevideo.com/videoplayback?id=o-test&itag=251&clen=$clen&c=WEB_REMIX"

    /** A body that gives [keep] bytes, then fails with [failure] (a cut connection or a read timeout). */
    private fun brokenBody(size: Int, keep: Int, failure: () -> IOException): ResponseBody {
        val full = Buffer().write(ByteArray(size) { 7 })
        val src = object : ForwardingSource(full) {
            var given = 0L
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (given >= keep) throw failure()
                val n = super.read(sink, minOf(byteCount, keep - given))
                if (n > 0) given += n
                return n
            }
        }.buffer()
        return object : ResponseBody() {
            override fun contentType(): MediaType? = null
            override fun contentLength() = size.toLong()
            override fun source(): BufferedSource = src
        }
    }

    /** googlevideo: chunks from [breakFrom] on (when not null) fail halfway with [failure]. */
    private fun googlevideo(breakFrom: Long?, failure: () -> IOException) = Interceptor { chain ->
        val req = chain.request()
        val range = req.url.queryParameter("range") ?: "0-"
        val from = range.substringBefore('-').toLong()
        val to = range.substringAfter('-').toLongOrNull() ?: (clen - 1)
        val size = (to - from + 1).toInt()
        val body = if (breakFrom != null && from >= breakFrom) brokenBody(size, size / 2, failure)
        else ByteArray(size) { 7 }.toResponseBody(null)
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK").body(body).build()
    }

    private fun source(breakFrom: Long?, failure: () -> IOException = { IOException("unexpected end of stream") }): OkHttpDataSource {
        val server = googlevideo(breakFrom, failure)
        val chunkClient = OkHttpClient.Builder().addInterceptor(server).build()
        val http = OkHttpClient.Builder().addInterceptor(YouTubeStreamInterceptor(chunkClient, chunk)).addInterceptor(server).build()
        return OkHttpDataSource.Factory(http).createDataSource()
    }

    private fun httpCode(e: Throwable): Int? = generateSequence(e) { it.cause }
        .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode

    /** Reads from [from] to the end or the first failure: the bytes read and the failure (null at the end). */
    private fun read(s: OkHttpDataSource, from: Long): Pair<Long, IOException?> {
        s.open(DataSpec.Builder().setUri(Uri.parse(url)).setPosition(from).build())
        val buf = ByteArray(512)
        var got = 0L
        try {
            while (true) {
                val n = s.read(buf, 0, buf.size)
                if (n == androidx.media3.common.C.RESULT_END_OF_INPUT) return got to null
                got += n
            }
        } catch (e: IOException) {
            return got to e
        } finally {
            s.close()
        }
    }

    private fun cutThenResume(failure: () -> IOException) {
        val (got, e) = read(source(breakFrom = 2 * chunk, failure), 0)
        if (e == null) fail("the cut chunk was read as if it came whole")
        assertNull("a cut connection has no HTTP code, so the player counts it as the network failing: $e", httpCode(e!!))
        assertEquals("everything before the cut is delivered", 2 * chunk + chunk / 2, got)
        val (rest, e2) = read(source(breakFrom = null), got)
        assertNull("the reopen at the place reads on: $e2", e2)
        assertEquals("the reopen reads the rest of the song", clen - got, rest)
    }

    @Test(timeout = 20_000) fun aConnectionCutPartwayFailsAsTheNetworkAndAReopenAtThePlaceReadsOn() =
        cutThenResume { IOException("unexpected end of stream") }

    @Test(timeout = 20_000) fun aReadThatTimesOutPartwayFailsAsTheNetworkAndAReopenAtThePlaceReadsOn() =
        cutThenResume { SocketTimeoutException("timeout") }
}
