package com.prism.music

import android.content.Context
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.stream.StreamResolver
import com.prism.music.data.stream.WayMemory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.jsonObject
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.concurrent.atomic.AtomicInteger

/**
 * #558's tests: a YouTube on the PC where each player client (named as [InnerTube.PlayerClient] names it, the visionOS
 * app as VISIONOS) answers as [status] says (OK when it says nothing), with a plain link of its own: its `c=` names the
 * client, its `ei=` counts the answers. Each answer has a sound (itag 251) and a picture (itag 137, 1080p). NewPipe gets
 * nothing here (its own requests are answered 404). [asked] lists each player request as "CLIENT id".
 */
internal class StreamFakeYouTube(private val context: Context, account: Boolean, val status: MutableMap<String, String> = mutableMapOf()) {
    val asked: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf<String>())
    private val answer = AtomicInteger()

    /** How long each answer's links last, in seconds (YouTube's `expiresInSeconds`; 600 or less: run out at once). */
    @Volatile var expiresIn = 21600

    /** Called on the asking thread before each player request is answered (a test may hold it there). */
    @Volatile var onAsk: ((client: String, id: String) -> Unit)? = null

    /** An answer for one request, ahead of [status] (null: [status]'s), e.g. by the asking thread. */
    @Volatile var answerAs: ((client: String, id: String) -> String?)? = null

    /** How many playable answers were given so far. */
    fun answers(): Int = answer.get()

    val http: OkHttpClient = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        val path = req.url.encodedPath
        val text = when {
            path.endsWith("/player") -> {
                val buf = okio.Buffer().also { req.body?.writeTo(it) }
                val body = InnerTube.json.parseToJsonElement(buf.readUtf8()).jsonObject
                val client = body["context"]!!.jsonObject["client"]!!.jsonObject
                val name = nameOf(client)
                val id = body["videoId"].toString().trim('"')
                asked += "$name $id"
                onAsk?.invoke(name, id)
                when (answerAs?.invoke(name, id) ?: status[name] ?: "OK") {
                    "OK" -> playable(id, name, answer.incrementAndGet())
                    BOT -> """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm you’re not a bot"}}"""
                    UNAVAILABLE -> """{"playabilityStatus":{"status":"ERROR","reason":"This video is unavailable"}}"""
                    SIGN_IN -> """{"playabilityStatus":{"status":"LOGIN_REQUIRED","reason":"Sign in to confirm your age"}}"""
                    else -> """{"playabilityStatus":{"status":"UNPLAYABLE","reason":"The page needs to be reloaded."}}"""
                }
            }
            path.contains("visitor_id") -> """{"responseContext":{"visitorData":"v"}}"""
            else -> "{}"
        }
        val ok = path.endsWith("/player") || path.contains("visitor_id")
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(if (ok) 200 else 404).message("fake")
            .body(text.toResponseBody("application/json".toMediaType())).build()
    }).build()

    val settings = SettingsRepository(context, CoroutineScope(SupervisorJob() + Dispatchers.Default))
    val streams: StreamResolver

    init {
        context.getSharedPreferences(WayMemory.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        runBlocking {
            if (account) settings.saveAccount("SAPISID=abc; __Secure-3PAPISID=abc", "visitor", "user||") else settings.logout()
            settings.setPremiumStream(false)
            withTimeout(10_000) { settings.flow.first { it.isLoggedIn == account && !it.premiumStream } }
        }
        streams = StreamResolver(context, http, settings, InnerTube(http, { settings.current }))
        streams.networkNow = { "net-1" }
    }

    /** Signs out again: the settings store is shared with the JVM's other tests. */
    fun close() {
        settings.logout()
        runBlocking { withTimeout(10_000) { settings.flow.first { !it.isLoggedIn } } }
    }

    private fun nameOf(client: kotlinx.serialization.json.JsonObject): String {
        val cn = client["clientName"]!!.toString().trim('"')
        val ua = client["userAgent"]?.toString()?.trim('"')
        val samsung = "deviceMake" in client
        return InnerTube.PlayerClient.entries.firstOrNull { it.clientName == cn && it.userAgent == ua && ("deviceMake" in it.extra) == samsung }?.name ?: cn
    }

    private fun playable(id: String, client: String, n: Int): String {
        fun url(itag: Int) = "https://rr1---sn-test.googlevideo.com/videoplayback?id=o-$id&ei=answer$n&itag=$itag&expire=9999999999&clen=1000&c=$client"
        return """{"playabilityStatus":{"status":"OK"},"streamingData":{"expiresInSeconds":"$expiresIn","adaptiveFormats":[""" +
            """{"itag":251,"mimeType":"audio/webm; codecs=\"opus\"","url":"${url(251)}","averageBitrate":"130000","contentLength":"1000","approxDurationMs":"200000"},""" +
            """{"itag":137,"mimeType":"video/mp4; codecs=\"avc1.640028\"","url":"${url(137)}","bitrate":"4000000","contentLength":"1000","height":1080,"width":1920,"fps":24}""" +
            """]},"videoDetails":{"lengthSeconds":"200"}}"""
    }

    companion object {
        const val BOT = "BOT"
        const val UNPLAYABLE = "UNPLAYABLE"
        const val UNAVAILABLE = "UNAVAILABLE"
        const val SIGN_IN = "SIGN_IN"
    }
}
