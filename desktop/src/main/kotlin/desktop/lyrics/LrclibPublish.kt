package desktop.lyrics

import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.lyrics.Lrc
import com.prism.music.data.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.security.MessageDigest
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// Desktop stand-in for the phone's data/lyrics/LrclibPublish.kt (1.8.9, S2), which isn't shared yet: data/lyrics moves to
// :core this week (13-14 Dec), and the desktop doesn't add copyShared entries there meanwhile. The same payload, the same
// proof-of-work and the same two requests, line for line; only its home (desktop.lyrics, so it never clashes with the
// phone's class once :core carries it) and the user agent (the desktop's version) differ. Once :core has the phone's
// file, this one goes and the desktop calls that one.

/**
 * Exactly what Prism sends to LRCLIB when the listener confirms "Share to LRCLIB". Nothing else is included: no
 * account, no device identifier, no song ID.
 */
data class LrclibPayload(
    val trackName: String,
    val artistName: String,
    val albumName: String,
    val duration: Int,
    val plainLyrics: String,
    val syncedLyrics: String,
) {
    /** Whether all required fields for LRCLIB's `/api/publish` endpoint are present. */
    val canPublish: Boolean
        get() = trackName.isNotBlank() && artistName.isNotBlank() && duration > 0 && syncedLyrics.isNotBlank()

    /** The exact 6-field JSON object `POST /api/publish` expects. */
    fun toJson(): JsonObject = buildJsonObject {
        put("trackName", JsonPrimitive(trackName))
        put("artistName", JsonPrimitive(artistName))
        put("albumName", JsonPrimitive(albumName))
        put("duration", JsonPrimitive(duration))
        put("plainLyrics", JsonPrimitive(plainLyrics))
        put("syncedLyrics", JsonPrimitive(syncedLyrics))
    }

    companion object {
        /** [song]'s payload for its synced [syncedLrc]; the plain lyrics are the same lines without their times. */
        fun from(song: Song, syncedLrc: String, durationSecOverride: Int? = null): LrclibPayload {
            // The phone shows the version the listener picked (SongVersions); the desktop has no versions yet: the song as it is.
            val shown = song
            val synced = syncedLrc.trim()
            val plain = Lrc.parse(synced)
                .filter { !it.isGap && it.text.isNotBlank() }
                .joinToString("\n") { it.text.trim() }
            val dur = (durationSecOverride?.takeIf { it > 0 } ?: song.durationSec).coerceAtLeast(0)
            return LrclibPayload(
                trackName = shown.title.trim(),
                artistName = shown.primaryArtist.trim(),
                albumName = shown.album?.title?.trim().orEmpty(),
                duration = dur,
                plainLyrics = plain,
                syncedLyrics = synced,
            )
        }
    }
}

/**
 * LRCLIB's proof-of-work (https://lrclib.net/docs): the smallest non-negative `nonce` such that `SHA-256(prefix + nonce)`
 * is at most the 32-byte big-endian `target`.
 */
object LrclibPow {
    private const val CANCEL_CHECK_MASK = 0x7FFL
    private const val PROGRESS_STEP = 25_000L

    fun hexToBytes(hex: String): ByteArray? {
        val clean = hex.trim()
        if (clean.length != 64) return null
        val out = ByteArray(32)
        for (i in 0 until 32) {
            val hi = Character.digit(clean[i * 2], 16)
            val lo = Character.digit(clean[i * 2 + 1], 16)
            if (hi < 0 || lo < 0) return null
            out[i] = ((hi shl 4) or lo).toByte()
        }
        return out
    }

    /** True when [hash] <= [target], compared as unsigned big-endian bytes. */
    fun verifyNonce(hash: ByteArray, target: ByteArray): Boolean {
        if (hash.size != target.size) return false
        for (i in hash.indices) {
            val h = hash[i].toInt() and 0xFF
            val t = target[i].toInt() and 0xFF
            if (h > t) return false
            if (h < t) return true
        }
        return true
    }

    /** SHA-256 of [prefix] followed by [nonce], as LRCLIB checks it. */
    fun hash(prefix: String, nonce: String): ByteArray =
        MessageDigest.getInstance("SHA-256").digest((prefix + nonce).toByteArray(Charsets.UTF_8))

    /** Solves a challenge off the UI thread, stopping promptly when cancelled, with the tries so far now and then. */
    suspend fun solve(prefix: String, targetHex: String, onProgress: (attempts: Long) -> Unit = {}): String =
        withContext(Dispatchers.Default) {
            val target = hexToBytes(targetHex) ?: throw IllegalArgumentException("Invalid target hex")
            val prefixBytes = prefix.toByteArray(Charsets.UTF_8)
            val md = MessageDigest.getInstance("SHA-256")
            var nonce = 0L
            var nextProgress = PROGRESS_STEP
            while (true) {
                if ((nonce and CANCEL_CHECK_MASK) == 0L) ensureActive()
                md.reset()
                md.update(prefixBytes)
                md.update(nonce.toString().toByteArray(Charsets.US_ASCII))
                if (verifyNonce(md.digest(), target)) return@withContext nonce.toString()
                nonce++
                if (nonce >= nextProgress) {
                    onProgress(nonce)
                    nextProgress += PROGRESS_STEP
                }
            }
            @Suppress("UNREACHABLE_CODE")
            ""
        }
}

/**
 * Publishes the listener's synced lyrics to LRCLIB, on Prism's own connection:
 * 1. `POST /api/request-challenge` → `{ prefix, target }`
 * 2. the proof-of-work, solved on this computer
 * 3. `POST /api/publish` with `X-Publish-Token: <prefix>:<nonce>` and the 6-field JSON body.
 */
class LrclibPublisher(
    private val http: OkHttpClient,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val userAgent: String = DEFAULT_USER_AGENT,
) {
    sealed interface Step {
        data object RequestingChallenge : Step
        data class Solving(val attempts: Long) : Step
        data object Publishing : Step
    }

    sealed interface Result {
        data object Published : Result
        data class Failed(val reason: String? = null) : Result
    }

    suspend fun publish(payload: LrclibPayload, onStep: (Step) -> Unit = {}): Result {
        if (!payload.canPublish) return Result.Failed("Missing track information")
        return try {
            onStep(Step.RequestingChallenge)
            val (prefix, target) = requestChallenge()
            onStep(Step.Solving(0L))
            val nonce = LrclibPow.solve(prefix, target) { onStep(Step.Solving(it)) }
            onStep(Step.Publishing)
            submitPublish(payload, "$prefix:$nonce")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.Failed(e.message)
        }
    }

    private suspend fun requestChallenge(): Pair<String, String> = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/request-challenge")
            .header("User-Agent", userAgent)
            .post(ByteArray(0).toRequestBody(null))
            .build()
        val (code, body) = executeCancellable(req)
        if (code !in 200..299) throw IOException(extractErrorMessage(body) ?: "HTTP $code")
        val obj = InnerTube.json.parseToJsonElement(body) as? JsonObject ?: throw IOException("Invalid challenge response")
        val prefix = (obj["prefix"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: throw IOException("Missing challenge prefix")
        val target = (obj["target"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() } ?: throw IOException("Missing challenge target")
        prefix to target
    }

    private suspend fun submitPublish(payload: LrclibPayload, token: String): Result = withContext(Dispatchers.IO) {
        val req = Request.Builder()
            .url("${baseUrl.trimEnd('/')}/api/publish")
            .header("User-Agent", userAgent)
            .header("X-Publish-Token", token)
            .post(payload.toJson().toString().toRequestBody(JSON_MEDIA))
            .build()
        val (code, body) = executeCancellable(req)
        if (code in 200..299) Result.Published else Result.Failed(extractErrorMessage(body) ?: "HTTP $code")
    }

    private suspend fun executeCancellable(request: Request): Pair<Int, String> = suspendCancellableCoroutine { cont ->
        val call = http.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use { r ->
                    val text = runCatching { r.body.string() }.getOrDefault("")
                    if (cont.isActive) cont.resume(r.code to text)
                }
            }
        })
    }

    private fun extractErrorMessage(body: String): String? {
        val obj = runCatching { InnerTube.json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
        return (obj["message"] as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() }
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://lrclib.net"
        val DEFAULT_USER_AGENT: String = "Prism-Desktop/${desktop.app.BuildInfo.VERSION} (https://github.com/Yigder/Prism)"
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    }
}
