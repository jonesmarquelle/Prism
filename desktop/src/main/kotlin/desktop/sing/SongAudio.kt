package desktop.sing

import com.prism.music.data.model.Song
import com.prism.music.data.stream.StreamResolver
import desktop.player.Decoder
import desktop.player.Decoders
import desktop.player.FileSource
import desktop.player.HttpSource
import desktop.player.ResolverLinks
import okhttp3.OkHttpClient
import java.io.Closeable
import java.io.File
import java.io.IOException

/**
 * A song's whole sound for Sing to separate, as the player plays it: fetched once ([fetch]), then decoded from its start
 * as often as Sing needs ([Fetched.decoder]: the quick way's pass, then the song's own).
 */
fun interface SongAudio {
    /** [song] fetched whole; [stopped] is asked as it goes (Sing let go of it). Blocking (network). */
    fun fetch(song: Song, stopped: () -> Boolean): Fetched

    /** A fetched song: each [decoder] starts at the song's first sample. [close] lets go of it (and its file). */
    interface Fetched : Closeable {
        fun decoder(): Decoder
    }
}

/** Sing was switched off (or let go of the song) while it was being fetched or worked on. */
class SingStopped(message: String) : IOException(message)

/**
 * The player's own way to a song's sound: the [StreamResolver]'s pick (the same stream the player plays, so the
 * vocals line up with it), its bytes through Prism's interceptor ([streamHttp]) into a file in [cacheDir], decoded by
 * the player's own decoders. The file goes once the song is separated.
 */
class StreamSongAudio(
    /** The player's resolver (made with the player), or null before it is. */
    private val resolver: () -> StreamResolver?,
    private val streamHttp: OkHttpClient,
    private val cacheDir: File,
) : SongAudio {
    init {
        // A song in hand when Prism last stopped: nothing half-fetched is read again.
        cacheDir.listFiles { f -> f.name.endsWith(".part") }?.forEach { it.delete() }
    }

    override fun fetch(song: Song, stopped: () -> Boolean): SongAudio.Fetched {
        cacheDir.mkdirs()
        val resolver = resolver() ?: throw IOException(com.prism.music.tr(com.prism.music.R.string.couldn_t_get_this_song_ready))
        val s = resolver.resolve(song.id)
        val file = File(cacheDir, song.id.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".part")
        HttpSource(streamHttp, ResolverLinks(resolver, song.id, s), name = "sing ${song.id}").use { src ->
            file.outputStream().buffered(1 shl 16).use { out ->
                val buf = ByteArray(1 shl 16)
                var pos = 0L
                while (true) {
                    if (stopped()) { file.delete(); throw SingStopped("stopped") }
                    val n = src.read(pos, buf, 0, buf.size)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    pos += n
                }
            }
        }
        val mime = s.mimeType
        return object : SongAudio.Fetched {
            override fun decoder(): Decoder {
                val src = FileSource(file)
                return try { Decoders.open(src, mime) } catch (e: Exception) { src.close(); throw e }
            }
            override fun close() { file.delete() }
        }
    }
}
