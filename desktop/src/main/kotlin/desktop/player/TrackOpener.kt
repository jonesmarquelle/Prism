package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.data.stream.ResolvedStream
import com.prism.music.data.stream.StreamResolver
import okhttp3.OkHttpClient

/** Opens songs for the player. Blocking (network); the player calls it on its loader threads. */
interface TrackOpener {
    /** [song] opened and positioned at [startMs], as a [Track] called [key]. */
    fun open(song: Song, startMs: Long, key: Long): Track

    /**
     * [song]'s stream failed: forget its link so the next [open] looks it up afresh. [refused]: turned away (403);
     * [unavailable]: its server kept answering 5xx.
     */
    fun forget(song: Song, refused: Boolean, unavailable: Boolean) {}
}

/**
 * Prism's own way: [StreamResolver] picks the stream (visionOS client, NewPipe, the account), and its bytes come
 * through [streamHttp] (Prism's YouTubeStreamInterceptor) into an [HttpSource] read ahead on its own thread. A 403
 * mid-song is the resolver's `invalidate(id, refused = true)` and a fresh lookup, and reading carries on from the same
 * byte.
 */
class StreamTrackOpener(
    private val resolver: StreamResolver,
    private val streamHttp: OkHttpClient,
) : TrackOpener {
    override fun open(song: Song, startMs: Long, key: Long): Track {
        val s = resolver.resolve(song.id)
        val links = ResolverLinks(resolver, song.id, s)
        val src = HttpSource(streamHttp, links, name = song.id)
        try {
            val dec = Decoders.open(src, s.mimeType)
            if (startMs > 0) dec.seek(startMs * dec.sampleRate / 1000)
            return Track(key, dec, formatOf(links.now, dec)) { src.close() }
        } catch (e: Exception) {
            src.close()
            throw e
        }
    }

    override fun forget(song: Song, refused: Boolean, unavailable: Boolean) {
        resolver.invalidate(song.id, refused = refused, unavailable = unavailable)
    }

    companion object {
        /** "itag 251 opus 160 kbps 48 kHz", as Stats for nerds shows it. */
        fun formatOf(s: ResolvedStream, dec: Decoder): String =
            "itag ${s.itag} ${dec.codec} ${s.bitrate} kbps ${dec.sampleRate / 1000.0}".removeSuffix(".0") + " kHz" +
                (if (dec.channels == 1) " mono" else "")
    }
}

/** A song's link from the resolver; a refusal forgets it there and looks the song up again. */
class ResolverLinks(private val resolver: StreamResolver, private val songId: String, first: ResolvedStream) : LinkSource {
    @Volatile var now: ResolvedStream = first; private set

    override fun current() = link(now)

    override fun refresh(code: Int): StreamLink {
        resolver.invalidate(songId, refused = code == 403, unavailable = code in 500..599)
        now = resolver.resolve(songId)
        // Another format is another file: the reader says so and the player opens the song again where it was.
        return link(now)
    }

    private fun link(s: ResolvedStream) = StreamLink(s.audioUrl, s.contentLength, file = "itag ${s.itag}")
}
