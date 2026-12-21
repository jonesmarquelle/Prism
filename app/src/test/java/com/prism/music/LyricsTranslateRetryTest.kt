package com.prism.music

import com.prism.music.data.lyrics.LyricsTranslator
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

/**
 * #632 (I45a): asking again skips a failed or refused cached translation and fetches anew.
 */
class LyricsTranslateRetryTest {
    @get:Rule val tmp = TemporaryFolder()

    private class FakeGoogle(
        var gtxCode: Int = 200,
        var dictCode: Int = 200,
        var dictBroken: Boolean = false,
        var prefix: String = "es:",
    ) : Interceptor {
        var requests = 0
        override fun intercept(chain: Interceptor.Chain): Response {
            requests++
            val req = chain.request()
            val url = req.url.toString()
            val form = req.body as FormBody
            val qs = (0 until form.size).filter { form.name(it) == "q" }.map { form.value(it) }
            val (code, body) = when {
                "translate_a/single" in url -> gtxCode to
                    """[[["${qs.single().split("\n").joinToString("\\n") { "$prefix$it" }}","x",null]],null,"en"]"""
                "translate_a/t" in url -> {
                    val out = if (dictBroken) "[]" else qs.joinToString(",", "[", "]") { """["$prefix$it","en"]""" }
                    dictCode to out
                }
                else -> 404 to ""
            }
            return Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .body((if (code == 200) body else "refused").toResponseBody("application/json".toMediaType())).build()
        }
    }

    private val lines = listOf("hello world", "good night")

    @Test
    fun failedEmptyTranslationIsNotStuckInMemoryCache() = runBlocking {
        // gtx refuses, dict returns mismatched empty array -> all lines come back null (a failed translation).
        val google = FakeGoogle(gtxCode = 429, dictCode = 200, dictBroken = true)
        val translator = LyricsTranslator(OkHttpClient.Builder().addInterceptor(google).build(), tmp.newFolder("t"))
        val first = translator.translate(lines, "es")
        assertTrue("first attempt failed to translate lines", first.translations.all { it == null })

        // Now dict works again; asking again must NOT return the cached all-null failure.
        google.dictBroken = false
        val second = translator.translate(lines, "es")
        assertEquals(listOf("es:hello world", "es:good night"), second.translations)
    }

    @Test
    fun forceRetryAfterRefusalWakesRestingEndpointsAndFetchesAnew() = runBlocking {
        val google = FakeGoogle(gtxCode = 429, dictCode = 429)
        val translator = LyricsTranslator(OkHttpClient.Builder().addInterceptor(google).build(), tmp.newFolder("t2"))
        try {
            translator.translate(lines, "es")
            fail("expected Unavailable when both endpoints refuse")
        } catch (_: LyricsTranslator.Unavailable) {
            // expected
        }
        assertTrue("endpoints should be resting after refusal", translator.hasResting())

        // Endpoints recover; automatic translate still respects rest, while force=true asks anew.
        google.gtxCode = 200
        google.dictCode = 200
        val before = google.requests
        try {
            translator.translate(lines, "es")
            fail("automatic call should still respect rest")
        } catch (_: LyricsTranslator.Unavailable) {
            assertEquals("no network call during automatic rest", before, google.requests)
        }

        val retried = translator.translate(lines, "es", force = true)
        assertEquals(listOf("es:hello world", "es:good night"), retried.translations)
        assertTrue("force retry must hit network", google.requests > before)
    }

    @Test
    fun forceRetrySkipsCachedFailedDiskFileAndFetchesAnew() = runBlocking {
        val dir = tmp.newFolder("t3")
        val key = MessageDigest.getInstance("SHA-1")
            .digest(("es\n" + lines.joinToString("\n")).toByteArray())
            .joinToString("") { "%02x".format(it) }
        // Simulate a stale/failed cached file on disk (all nulls).
        File(dir, "$key.json").writeText("""{"from":"en","to":"es","translations":[null,null]}""")

        val google = FakeGoogle(gtxCode = 200, prefix = "fresh:")
        val translator = LyricsTranslator(OkHttpClient.Builder().addInterceptor(google).build(), dir)
        val result = translator.translate(lines, "es", force = true)
        assertEquals(listOf("fresh:hello world", "fresh:good night"), result.translations)
        assertEquals(1, google.requests)
    }
}
