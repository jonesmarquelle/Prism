package desktop.video

import android.content.FilePrefs
import com.prism.music.data.stream.StreamResolver
import com.prism.music.playback.VideoSync
import desktop.player.FfmpegAudioDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * How far a song's music video runs ahead of or behind the song (B28): the phone's VideoSync on the desktop. The
 * opening minutes of both are fetched (their smallest sound streams), decoded through FFmpeg, and the phone's own
 * matching ([VideoSync.bandFeatures], [VideoSync.align], [VideoSync.fits]) finds the shift. The picture then follows
 * the song's clock plus that shift, so an intro or an edit in the video doesn't put it out of step with the song (and its
 * lyrics). A song that is itself the video is 0; a pair that doesn't line up is null (the video plays at the song's own
 * time) and is not measured again for a week.
 */
class DesktopVideoSync(
    private val http: OkHttpClient,
    private val resolver: () -> StreamResolver?,
    file: File,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val prefs = FilePrefs(file)
    private val inFlight = ConcurrentHashMap<String, Deferred<Long?>>()
    private val dir = file.parentFile
    /** Two low-priority threads for the fetching and matching: playback and the window come first. */
    private val analysis = Executors.newFixedThreadPool(2) { r ->
        Thread(r, "PrismVideoSync").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }.asCoroutineDispatcher()

    private fun key(songId: String, videoId: String) = "$songId|$videoId"

    /** Video time minus song time, in ms, if already known. */
    fun cached(songId: String, videoId: String): Long? =
        if (songId == videoId) 0L else prefs.getLong(key(songId, videoId), Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }

    /** Measures (or recalls) the lag; null when the two don't line up. One measure per pair at a time. */
    suspend fun lagMs(songId: String, videoId: String): Long? {
        cached(songId, videoId)?.let { return it }
        val k = key(songId, videoId)
        if (now() - prefs.getLong("x:$k", 0L) < UNMATCHED_RETRY_MS) return null
        return inFlight.computeIfAbsent(k) {
            scope.async(analysis) {
                try {
                    val lag = measure(songId, videoId)
                    if (lag == null) prefs.edit().putLong("x:$k", now()).apply() else prefs.edit().putLong(k, lag).apply()
                    lag
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Network trouble: asked again next time.
                    last = "sync $k failed: $e"
                    null
                } finally { inFlight.remove(k) }
            }
        }.await()
    }

    /** The last measure's words (diagnostics, the live test). */
    @Volatile var last: String? = null; private set

    private suspend fun measure(songId: String, videoId: String): Long? = coroutineScope {
        // No resolver yet (the network still starting): not a mismatch, so asked again next time.
        val r = resolver() ?: throw java.io.IOException("no resolver yet")
        val song = r.analysisAudio(songId)
        val video = r.analysisAudio(videoId, video = true)
        val seconds = VideoSync.videoSeconds(song.durationSec, video.durationSec)
        val s = async(analysis) { fingerprint(song, VideoSync.SONG_SECONDS, "song") }
        val v = async(analysis) { fingerprint(video, seconds, "video") }
        val sf = s.await() ?: return@coroutineScope null
        val vf = v.await() ?: return@coroutineScope null
        val lag = VideoSync.align(sf.first, vf.first, sf.second)
        val kept = lag?.takeIf { VideoSync.fits(it, song.durationSec, video.durationSec) }
        last = "sync $songId -> $videoId: ${lag ?: "no match"}${if (lag != null && kept == null) " (doesn't fit their lengths)" else ""}"
        kept
    }

    /** The opening [seconds] of [a] as the phone's fingerprint, and its frame length in ms. */
    internal fun fingerprint(a: StreamResolver.AnalysisStream, seconds: Int, name: String): Pair<Array<FloatArray>, Double>? {
        val want = if (a.durationSec > 0) (a.contentLength * (seconds + 5) / a.durationSec * 1.15).toLong() + 96_000 else 2_500_000
        val end = if (a.contentLength > 0) minOf(a.contentLength, want) - 1 else want
        val file = File.createTempFile("sync_$name", ".part", dir)
        try {
            http.newCall(Request.Builder().url(a.url).header("Range", "bytes=0-$end").build()).execute().use { r ->
                if (!r.isSuccessful) return null
                // No more than was asked for, whatever the server sends (one that ignores the range sends it all).
                file.outputStream().use { out ->
                    val src = r.body.source()
                    val buf = okio.Buffer()
                    var left = end + 1
                    while (left > 0) {
                        val got = src.read(buf, minOf(left, 64L * 1024))
                        if (got < 0) break
                        buf.writeTo(out); left -= got
                    }
                }
            }
            return fingerprintOf(file, seconds)
        } finally { file.delete() }
    }

    companion object {
        private const val UNMATCHED_RETRY_MS = 7 * 86_400_000L

        /** The phone's analysis rate: about 11 kHz, mono. */
        private const val ANALYSIS_RATE = 11_025

        /** A sound file's opening [seconds] as the phone's fingerprint (FFmpeg decodes), and its frame length in ms. */
        fun fingerprintOf(file: File, seconds: Int): Pair<Array<FloatArray>, Double>? {
            // Both resampled to one rate: a song at 44.1 kHz and its video at 48 kHz give frames of one length (the phone's
            // frames differ by 0.2%, enough to put the lag ~80 ms off).
            FfmpegAudioDecoder(file.absolutePath, name = file.name, outRate = ANALYSIS_RATE).use { d ->
                val factor = maxOf(1, d.sampleRate / ANALYSIS_RATE)
                val sr = d.sampleRate / factor
                val out = FloatArray(seconds * sr + 1)
                var count = 0
                var acc = 0f; var n = 0
                while (count < out.size) {
                    val c = runCatching { d.read() }.getOrNull() ?: break
                    for (i in 0 until c.frames) {
                        acc += (c.data[2 * i] + c.data[2 * i + 1]) * 0.5f; n++
                        if (n == factor) { if (count < out.size) out[count++] = acc / factor; acc = 0f; n = 0 }
                    }
                }
                // Less than half a minute can't be matched (the phone's rule).
                if (count < sr * 30) return null
                val frameMs = (sr / 100) * 1000.0 / sr
                return VideoSync.bandFeatures(out, sr, count) to frameMs
            }
        }
    }
}
