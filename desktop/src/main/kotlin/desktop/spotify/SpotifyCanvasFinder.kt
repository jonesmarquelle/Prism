package desktop.spotify

import com.prism.music.data.model.Song
import com.prism.music.data.spotify.SpotifyCanvas
import com.prism.music.data.spotify.SpotifyCanvasAnswer
import com.prism.music.data.spotify.SpotifyError
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/**
 * Finds a song's canvas (Spotify's short looping video) for whatever draws one (B31). The picture side asks this and
 * nothing else; null means "none here", and the caller shows its own (Prism Canvas, the cover).
 */
fun interface CanvasFinder {
    /** The loop's address on Spotify's file host (https, `*.scdn.co` or `*.spotifycdn.com`), or null. */
    suspend fun find(song: Song): String?
}

/**
 * "Spotify's canvas first" on the desktop (milestone 7, B31): the phone's [SpotifyCanvas] (a search of Spotify's
 * catalogue, a match Prism's matcher is sure of, then that track's canvas) through the sign-in's own reads, read only.
 * The phone's SpotifyCanvasSource rules, kept in memory only:
 * - [enabled] false (the switch is off, which it is until the listener turns it on, or not signed in with the
 *   session): nothing is asked and nothing remembered is given.
 * - Answers are remembered per song: a loop for [LOOP_MS] (its link is asked for again after that), "none" and "no sure
 *   match" for [NONE_MS].
 * - A 429 quiets every ask until its Retry-After ([quietUntil], the reader's own); any other failure gives nothing, is
 *   not remembered, and pauses the asks for [ERROR_PAUSE_MS], so a broken Spotify isn't asked about every song.
 * Nothing about the account or the session is kept or logged here.
 */
class SpotifyCanvasFinder(
    private val enabled: () -> Boolean,
    read: suspend (op: String, variables: JsonObject) -> JsonObject,
    private val quietUntil: () -> Long = { 0L },
    private val now: () -> Long = System::currentTimeMillis,
    /** Spotify ended the session (the connection's card asks to sign in again). */
    private val onRevoked: () -> Unit = {},
) : CanvasFinder {
    private val canvas = SpotifyCanvas(read)

    private class Kept(val url: String?, val at: Long)

    private val kept = object : LinkedHashMap<String, Kept>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Kept>) = size > MAX_ENTRIES
    }
    @Volatile private var pausedUntil = 0L

    override suspend fun find(song: Song): String? {
        if (!enabled() || song.title.isBlank() || song.isLocal || song.isRss) return null
        val t = now()
        synchronized(kept) { kept[song.id]?.takeIf { t - it.at in 0 until (if (it.url != null) LOOP_MS else NONE_MS) } }?.let { return it.url }
        if (t < quietUntil() || t < pausedUntil) return null
        val answer = try {
            canvas.find(song)
        } catch (e: CancellationException) {
            throw e
        } catch (e: SpotifyError.RateLimited) {
            return null
        } catch (e: SpotifyError.Revoked) {
            pausedUntil = now() + ERROR_PAUSE_MS
            onRevoked()
            return null
        } catch (e: Exception) {
            pausedUntil = now() + ERROR_PAUSE_MS
            return null
        }
        val url = (answer as? SpotifyCanvasAnswer.Loop)?.url
        synchronized(kept) { kept[song.id] = Kept(url, now()) }
        return url
    }

    /** Everything remembered goes (the switch turned off, Disconnect). */
    fun forget() {
        synchronized(kept) { kept.clear() }
        pausedUntil = 0
    }

    companion object {
        const val LOOP_MS = 24 * 3_600_000L
        const val NONE_MS = 7 * 24 * 3_600_000L
        const val ERROR_PAUSE_MS = 10 * 60_000L
        private const val MAX_ENTRIES = 2_000
    }
}
