package desktop.offline

import com.prism.music.data.model.Song
import desktop.player.Decoders
import desktop.player.FileSource
import desktop.player.Track
import desktop.player.TrackOpener
import java.io.File

/** A file a song plays from on this computer: a download, the song cache, or one of the listener's own files. */
data class PlayFile(val file: File, val mime: String?, val label: String)

/**
 * The player's opener with files first (B22, B25): a song with a file here plays from it (no network), everything else
 * goes to [inner] (the stream). [fileFor] says which file, if any ([OfflineFiles]). A file that won't open (deleted
 * behind Prism's back, broken) falls back to the stream, as a download whose file is gone does on the phone; a song
 * from the listener's folders ([Song.isLocal]) has no stream, so its error is the player's to show.
 */
class OfflineTrackOpener(
    private val inner: TrackOpener,
    private val fileFor: (Song) -> PlayFile?,
    /**
     * No network (B24): a song with no file here that fails to stream says so in words (the phone's "You're offline,
     * and this song isn't downloaded"). The stream is still tried first, so a wrong guess about the network never stops
     * a song that would play.
     */
    private val offline: () -> Boolean = { false },
    /** A stream that failed (the network check looks again when it was for want of a network). */
    private val failed: (Throwable) -> Unit = {},
) : TrackOpener {
    override fun open(song: Song, startMs: Long, key: Long): Track {
        val f = runCatching { fileFor(song) }.getOrNull()
        if (f == null) {
            return try {
                inner.open(song, startMs, key)
            } catch (e: Exception) {
                runCatching { failed(e) }
                if (!song.isLocal && offline()) throw java.io.IOException(com.prism.music.tr(com.prism.music.R.string.you_re_offline_and_this_song), e)
                throw e
            }
        }
        return try {
            openFile(f, startMs, key)
        } catch (e: Exception) {
            if (song.isLocal) throw e
            System.err.println("offline: ${song.id}'s file didn't open (${e.message}); streaming it")
            try {
                inner.open(song, startMs, key)
            } catch (e2: Exception) {
                runCatching { failed(e2) }
                throw e2
            }
        }
    }

    override fun forget(song: Song, refused: Boolean, unavailable: Boolean) = inner.forget(song, refused, unavailable)

    companion object {
        /** How a file's decoder is made (a test puts one that fails in its place). */
        internal var decoderFor: (desktop.player.ByteSource, String?) -> desktop.player.Decoder = { s, m -> Decoders.open(s, m) }

        fun openFile(f: PlayFile, startMs: Long, key: Long): Track {
            val src = FileSource(f.file)
            try {
                val dec = decoderFor(src, f.mime)
                if (startMs > 0) dec.seek(startMs * dec.sampleRate / 1000)
                return Track(key, dec, "${f.label} · ${Decoders.describe(dec)}") { src.close() }
            } catch (e: Throwable) {
                // Errors too (a damaged file that ran out of memory): the file is never left open, so it can be
                // deleted, moved or downloaded again.
                src.close()
                throw e
            }
        }
    }
}
