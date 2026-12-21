package desktop.podcasts

import com.prism.music.data.model.Song
import com.prism.music.data.podcast.RssException
import com.prism.music.data.podcast.RssProblem
import desktop.player.Decoders
import desktop.player.HttpSource
import desktop.player.LinkSource
import desktop.player.StreamLink
import desktop.player.Track
import desktop.player.TrackOpener
import okhttp3.OkHttpClient

/**
 * Episodes of shows added by their feed ([Song.isRss]) open from the feed's own audio link, through [client] (the
 * phone's RssGuard.audioClient: its own client, secure links only, nothing on this computer's network), and never go
 * near YouTube's resolver; everything else goes to [songs]. The phone's RssOrSongSource, for the desktop's player.
 */
class RssTrackOpener(
    private val songs: TrackOpener,
    /** The episode's audio link: only ever one from a feed the listener added (RssPodcasts.audioUrl); null when gone. */
    private val audioUrl: (String) -> String?,
    private val client: OkHttpClient,
) : TrackOpener {
    override fun open(song: Song, startMs: Long, key: Long): Track {
        if (!song.isRss) return songs.open(song, startMs, key)
        val url = audioUrl(song.id) ?: throw RssException(RssProblem.EPISODE_GONE)
        val src = HttpSource(client, FixedLink(url), name = "rss")
        var dec: desktop.player.Decoder? = null
        try {
            dec = Decoders.open(src)
            if (startMs > 0) dec.seek(startMs * dec.sampleRate / 1000)
            val format = "${dec.codec} ${dec.sampleRate / 1000.0}".removeSuffix(".0") + " kHz" + (if (dec.channels == 1) " mono" else "")
            return Track(key, dec, format) { src.close() }
        } catch (e: Exception) {
            if (dec != null) runCatching { dec.close() } else runCatching { src.close() }
            throw e
        }
    }

    override fun forget(song: Song, refused: Boolean, unavailable: Boolean) {
        if (!song.isRss) songs.forget(song, refused, unavailable)
    }

    /** A feed's link doesn't change under an episode: a refusal is the end of it. */
    private class FixedLink(private val url: String) : LinkSource {
        override fun current() = StreamLink(url)
        override fun refresh(code: Int): StreamLink = throw RssException(if (code == 403 || code == 404 || code == 410) RssProblem.EPISODE_GONE else RssProblem.SERVER_ERROR, code)
    }
}
