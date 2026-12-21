package desktop.lyrics

import com.prism.music.data.lyrics.UserLyricsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/**
 * The lyric tools' parts (B32, B33), made once in desktop.app.Main and handed to the full player through
 * desktop.ui.shared.SharedParts: the listener's own synced lyrics ([userLyrics], the phone's `user_lyrics/synced.json`,
 * backed up with History), LRCLIB's publishing ([publish]) and the covers drawn on share cards ([cover]).
 */
class LyricTools(
    val userLyrics: UserLyricsStore? = null,
    /** Sends synced lyrics to LRCLIB; null hides "Share to LRCLIB". */
    val publish: (suspend (LrclibPayload, (LrclibPublisher.Step) -> Unit) -> LrclibPublisher.Result)? = null,
    /** A cover's bytes, for a card drawn off screen (null when it can't be had: the card goes without). */
    val cover: suspend (String) -> ByteArray? = { null },
) {
    companion object {
        /** The real parts, on Prism's own connection, with the synced lyrics kept in [dataDir]. */
        fun create(http: OkHttpClient, dataDir: File): LyricTools {
            val publisher = LrclibPublisher(http)
            return LyricTools(
                userLyrics = UserLyricsStore(File(dataDir, UserLyricsStore.DIR)),
                publish = { payload, onStep -> publisher.publish(payload, onStep) },
                cover = { url -> fetch(http, url) },
            )
        }

        /** [url]'s bytes at a size a card needs (YouTube's covers come in any size asked for). */
        suspend fun fetch(http: OkHttpClient, url: String): ByteArray? = withContext(Dispatchers.IO) {
            val call = http.newCall(Request.Builder().url(com.prism.music.data.model.hiRes(url, 900) ?: url).build())
            val handle = coroutineContext[Job]?.invokeOnCompletion { if (it is CancellationException) call.cancel() }
            try {
                runCatching {
                    call.execute().use { r -> if (r.isSuccessful) r.body.bytes() else null }
                }.onFailure { if (it is CancellationException) throw it }.getOrNull()
            } finally {
                handle?.dispose()
            }
        }
    }
}
