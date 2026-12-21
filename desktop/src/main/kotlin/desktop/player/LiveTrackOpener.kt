package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.data.stream.LiveStreamException

/**
 * Live stations (B43): a 24/7 radio or a YouTube Music live stream has no file to read, only an HLS playlist that
 * grows. Songs marked live, and any song whose lookup turns out to be live ([LiveStreamException], as the phone finds
 * out at play time), open their playlist ([manifest]: the resolver's `liveManifest`) through [FfmpegAudioDecoder];
 * everything else goes to [inner] as before. Nothing about the player itself changes: a live track is a decoder
 * without a length.
 */
class LiveTrackOpener(
    private val inner: TrackOpener,
    private val manifest: (String) -> String,
    /** The sound rendition of a master playlist ([LiveHls.soundUrl]); as given by default (tests). */
    private val pickSound: (String) -> String = { it },
    private val open: (url: String, name: String) -> Decoder = { url, name -> FfmpegAudioDecoder(url, name) },
) : TrackOpener {
    override fun open(song: Song, startMs: Long, key: Long): Track {
        if (!song.isLive) {
            try {
                return inner.open(song, startMs, key)
            } catch (e: LiveStreamException) {
                // On air after all: on to its playlist below.
            }
        }
        val dec = open(pickSound(manifest(song.id)), "live ${song.id}")
        return Track(key, dec, formatOf(dec))
    }

    override fun forget(song: Song, refused: Boolean, unavailable: Boolean) = inner.forget(song, refused, unavailable)

    companion object {
        /** "live aac 128 kbps 48 kHz", as Stats for nerds shows it. */
        fun formatOf(dec: Decoder): String =
            "live ${dec.codec}" + ((dec as? FfmpegAudioDecoder)?.kbps?.takeIf { it > 0 }?.let { " $it kbps" } ?: "") +
                " ${dec.sampleRate / 1000.0}".removeSuffix(".0") + " kHz" + (if (dec.channels == 1) " mono" else "")
    }
}
