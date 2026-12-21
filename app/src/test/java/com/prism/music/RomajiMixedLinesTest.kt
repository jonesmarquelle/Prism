package com.prism.music

import com.prism.music.data.ModelStore
import com.prism.music.data.db.RomanizedDao
import com.prism.music.data.db.RomanizedEntity
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Romanizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.net.URLDecoder

/**
 * #613 (ROAR by ulma sound junction): a Japanese song with English lines showed no romaji at all. Google now runs a
 * Japanese request's lines together (no line breaks in its answer), so every line went alone, a failed try was
 * remembered for the session, and the English inside a line came back spelled the Japanese way ("you fīru").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class RomajiMixedLinesTest {
    private val dao = object : RomanizedDao {
        override suspend fun get(key: String): RomanizedEntity? = null
        override suspend fun put(e: RomanizedEntity) {}
    }
    private val readings = mapOf(
        "傀儡が哭く" to "kugutsu ga naku", "食らい尽くす 清廉" to "kurai tsukusu seiren", "抗い続ける" to "aragai tsuzukeru",
        "強くなれるなら" to "tsuyoku narerunara", "歪だって奮う" to "hizumi datte furuu",
    )
    private val requests = ArrayList<List<String>>()
    @Volatile private var down = false

    /** Google as it answers in 2026-11: a Japanese request's romaji on one line, a "|" line kept; English respelled. */
    private val google = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        val q = URLDecoder.decode(Buffer().also { req.body!!.writeTo(it) }.readUtf8().substringAfter("q="), "UTF-8").split("\n")
        requests += q
        if (down) return@Interceptor Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(503).message("busy")
            .body("".toResponseBody("text/plain".toMediaType())).build()
        val roman = q.joinToString(" ") { item ->
            if (item == "|") "|" else readings[item.trim()] ?: item.replace("you feel", "you fīru").replace("till", "tiru")
                .replace("傀儡が哭く", "kugutsu ga naku").replace("抗い続ける", "aragai tsuzukeru")
        }
        val json = """[[[null,null,null,"${roman.replace("\"", "\\\"")}"]]]"""
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(json.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private val romanizer = Romanizer(google, dao, ModelStore(RuntimeEnvironment.getApplication(), google), CoroutineScope(Dispatchers.Default))
    private val song = listOf("傀儡が哭く you feel?", "食らい尽くす 清廉", "抗い続ける till the end of my time", "You stab the truth", "強くなれるならdo it all", "歪だって奮う")
        .mapIndexed { i, t -> LyricLine(i * 2_000L, t) }

    @Test fun theSongGoesInOneRequestAndKeepsItsEnglish() = runBlocking {
        val r = romanizer.romanize("roar", song, emptySet(), network = true)
        assertEquals("one request for the whole song: $requests", 1, requests.size)
        assertEquals("kugutsu ga naku you feel?", r[0]?.text)
        assertEquals("kurai tsukusu seiren", r[1]?.text)
        assertEquals("aragai tsuzukeru till the end of my time", r[2]?.text)
        assertNull("an English line needs nothing", r[3])
        assertEquals("tsuyoku narerunara do it all", r[4]?.text)
        assertEquals("hizumi datte furuu", r[5]?.text)
        assertTrue("no English sent to Google: $requests", requests.single().none { "you" in it || "till" in it })
    }

    @Test fun aFailedTryIsNotRemembered() = runBlocking {
        down = true
        val first = romanizer.romanize("roar-later", song, emptySet(), network = true)
        assertTrue("nothing while Google is out of reach", first.all { it == null })
        down = false
        val again = romanizer.romanize("roar-later", song, emptySet(), network = true)
        assertEquals("kurai tsukusu seiren", again[1]?.text)
    }

    @Test fun runsSplitWhereTheScriptChanges() {
        assertEquals(listOf("傀儡が哭く " to false, "you feel?" to true), Romanizer.runsOf("傀儡が哭く you feel?").map { it.text to it.latin })
        assertEquals(listOf("I'm " to true, "君の " to false, "side" to true), Romanizer.runsOf("I'm 君の side").map { it.text to it.latin })
        assertEquals(1, Romanizer.runsOf("食らい尽くす 清廉").size)
    }
}
