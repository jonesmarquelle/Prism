package desktop.offline

import com.prism.music.data.model.Song
import com.prism.music.data.stream.StreamResolver
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean

/** A song's audio file out there: its link, length (-1 when not known), type and which of YouTube's formats it is. */
data class RemoteAudio(val url: String, val length: Long, val mime: String, val itag: Int, val bitrate: Int)

/** Hands out a song's audio link, and a fresh one after one was turned away. */
fun interface SongSource {
    /** [song]'s link; [refusedCode] > 0: the last link got that answer (403, 5xx), so it is forgotten first. */
    fun link(song: Song, refusedCode: Int): RemoteAudio
}

/** Prism's own way (the player's): [StreamResolver] picks the stream; a refusal forgets the link and looks again. */
class ResolverSongSource(private val resolver: () -> StreamResolver?) : SongSource {
    override fun link(song: Song, refusedCode: Int): RemoteAudio {
        val r = resolver() ?: throw IOException("no stream resolver")
        if (refusedCode > 0) r.invalidate(song.id, refused = refusedCode == 403, unavailable = refusedCode in 500..599)
        val s = r.resolve(song.id)
        return RemoteAudio(s.audioUrl, s.contentLength, s.mimeType, s.itag, s.bitrate)
    }
}

/** A server answer that ended a download (after the fresh links and retries). */
class FetchRefusedException(val code: Int) : IOException("HTTP $code")

/** The download was stopped (deleted, or Prism quitting). */
class FetchStoppedException : InterruptedIOException("stopped")

/**
 * Fetches a song's file to disk, crash-safe: the bytes go to `<file>.part` (appended in bounded ranges, as googlevideo
 * wants them), and only a part that is whole is flushed to the disk and renamed to the finished name in one move. A
 * part left by a crash or a quit goes on from its last byte when the link is to the same file (same itag), else starts
 * over. A 403 or repeated 5xx gets a fresh link ([SongSource]); dropped connections are tried again after short pauses.
 */
class FileFetcher(
    private val http: OkHttpClient,
    private val source: SongSource,
    private val rangeBytes: Long = 1L shl 20,
    private val retryPausesMs: List<Long> = listOf(1000, 2000, 4000),
    private val maxRefreshes: Int = 3,
    private val refreshPauseMs: Long = 500,
) {
    private fun pause(ms: Long) {
        if (ms <= 0) return
        try { Thread.sleep(ms) } catch (_: InterruptedException) { throw FetchStoppedException() }
    }

    /** Progress: bytes on disk so far and the whole length (-1 when not known). */
    fun interface Progress { fun at(bytes: Long, length: Long) }

    /** What came down: the finished file and what it is. */
    data class Done(val file: File, val audio: RemoteAudio, val bytes: Long)

    /** Where [target]'s bytes wait while they come down: a name only Prism uses, so no other program's part is touched. */
    fun partOf(target: File) = File(target.path + PART_SUFFIX)

    /**
     * Fetches [song] to the file [targetFor] names for its link (the extension follows the format), the part beside it.
     * [resumeItag]: the itag a part already on disk came from (0: none, so any part there is started over). Blocks;
     * [stop] ends it between reads (the part stays for later). [started] hears each link used and its file.
     */
    fun fetch(
        song: Song, targetFor: (RemoteAudio) -> File, resumeItag: Int, stop: AtomicBoolean, progress: Progress,
        started: (RemoteAudio, File) -> Unit = { _, _ -> },
    ): Done {
        var audio = source.link(song, 0)
        var itag = resumeItag
        repeat(3) {
            try {
                return fetchFile(song, audio, targetFor(audio), itag, stop, progress, started)
            } catch (e: FormatChanged) {
                // Another format is another file: the old part goes, and the new file starts over.
                partOf(targetFor(audio)).delete()
                audio = e.fresh
                itag = 0
            }
        }
        throw IOException("the stream kept changing format")
    }

    private class FormatChanged(val fresh: RemoteAudio) : IOException("another format")

    private fun fetchFile(
        song: Song, first: RemoteAudio, target: File, resumeItag: Int, stop: AtomicBoolean, progress: Progress,
        started: (RemoteAudio, File) -> Unit,
    ): Done {
        target.parentFile?.mkdirs()
        val part = partOf(target)
        var audio = first
        started(audio, target)
        if (part.isFile && (resumeItag == 0 || resumeItag != audio.itag)) part.delete()
        var length = audio.length
        var pos = if (part.isFile) part.length() else 0L
        if (length in 1 until pos) { part.delete(); pos = 0 }
        var refreshes = 0
        var failures = 0
        try { FileOutputStream(part, true).use { out ->
            while (length < 0 || pos < length) {
                if (stop.get()) throw FetchStoppedException()
                val end = pos + rangeBytes - 1
                val req = Request.Builder().url(audio.url).header("Range", "bytes=$pos-${if (length > 0) minOf(end, length - 1) else end}").build()
                val call: Call = http.newCall(req)
                try {
                    call.execute().use { resp ->
                        val code = resp.code
                        when {
                            code == 206 || (code == 200 && pos == 0L) -> {
                                if (length < 0) length = totalOf(resp.header("Content-Range")) ?: resp.body.contentLength().takeIf { code == 200 } ?: -1
                                if (code == 200) { out.channel.truncate(0); pos = 0 }
                                val body = resp.body.byteStream()
                                val buf = ByteArray(64 * 1024)
                                var got = 0L
                                while (true) {
                                    if (stop.get()) { call.cancel(); throw FetchStoppedException() }
                                    val n = body.read(buf)
                                    if (n < 0) break
                                    out.write(buf, 0, n)
                                    pos += n; got += n
                                    progress.at(pos, length)
                                }
                                out.flush()
                                failures = 0
                                // A server that sent nothing for a range the length says is there: the link is spent.
                                if (got == 0L && (length < 0 || pos < length)) throw IOException("an empty answer at $pos")
                                if (length < 0 && code == 200) length = pos
                            }
                            code == 416 && length > 0 && pos >= length -> Unit
                            code == 416 && length < 0 -> length = pos
                            code == 403 || code in 500..599 || code == 404 || code == 410 -> {
                                if (code == 404 || code == 410 || refreshes >= maxRefreshes) throw FetchRefusedException(code)
                                refreshes++
                                // A moment between fresh links, longer each time, so a refusing server isn't hammered.
                                pause(refreshPauseMs * refreshes)
                                val fresh = source.link(song, code)
                                if (fresh.itag != audio.itag) throw FormatChanged(fresh)
                                audio = fresh
                                started(audio, target)
                            }
                            else -> throw FetchRefusedException(code)
                        }
                    }
                } catch (e: FetchRefusedException) { throw e } catch (e: FetchStoppedException) { throw e } catch (e: FormatChanged) { throw e } catch (e: IOException) {
                    if (stop.get()) throw FetchStoppedException()
                    if (isOutOfSpace(e)) throw e
                    if (failures >= retryPausesMs.size) throw e
                    pause(retryPausesMs[failures])
                    failures++
                    // What reached the disk stays; the next range starts after it.
                    out.flush()
                    pos = part.length()
                }
            }
            out.flush()
            out.fd.sync()
        } } catch (e: IOException) {
            // A full disk: what came down so far goes, or the part would keep the disk full.
            if (isOutOfSpace(e)) part.delete()
            throw e
        }
        if (length >= 0 && part.length() != length) throw IOException("the file is ${part.length()} bytes, not $length")
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        return Done(target, audio, target.length())
    }

    companion object {
        /** The part file's ending: Prism's own, so cleaning up never takes another program's `.part`. */
        const val PART_SUFFIX = ".prism.part"

        /** "bytes 0-1023/52341" -> 52341. */
        fun totalOf(contentRange: String?): Long? = contentRange?.substringAfterLast('/')?.trim()?.toLongOrNull()

        fun isOutOfSpace(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(8)
            .any { t -> t.message?.lowercase()?.let { "not enough space" in it || "no space left" in it || "enospc" in it || "disk full" in it } == true }

        /** The file name for a song's download: its id, made safe for Windows, and the container's own extension. */
        fun fileName(id: String, mime: String?): String {
            val safe = id.replace(Regex("[^A-Za-z0-9_.-]"), "_").take(80).ifBlank { "song" }
            return "$safe.${extensionOf(mime)}"
        }

        fun extensionOf(mime: String?): String = when {
            mime == null -> "bin"
            mime.contains("webm", true) -> "webm"
            mime.contains("mp4", true) -> "m4a"
            mime.contains("mpeg", true) -> "mp3"
            else -> "bin"
        }

        /** The mime type a finished file's extension stands for (for the decoders' door). */
        fun mimeOfExtension(ext: String): String? = when (ext.lowercase()) {
            "webm" -> "audio/webm"
            "m4a" -> "audio/mp4"
            "mp3" -> "audio/mpeg"
            else -> null
        }

        /** Flushes a finished file's bytes to the disk (FileChannel.force), so a rename after it never points at holes. */
        internal fun syncFile(f: File) = FileChannel.open(f.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
    }
}
