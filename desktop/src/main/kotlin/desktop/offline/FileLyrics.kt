package desktop.offline

import com.prism.music.data.local.EmbeddedLyrics
import com.prism.music.data.local.LyricsTags
import com.prism.music.data.lyrics.Lyrics
import desktop.player.Decoders
import desktop.player.FileSource
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.Collections

/**
 * Lyrics in your own files (B27): read out of their tags with the phone's EmbeddedLyrics (FLAC and Ogg comments, MP3's
 * ID3 frames, MP4's ©lyr), and written in with the phone's LyricsTags (FLAC, MP3, M4A).
 *
 * A write never risks the song: the new file is made beside the old one under a name of its own, synced to the disk,
 * and checked to hold the same audio as the old one, byte for byte (the audio's whole length and hash: FLAC's frames,
 * MP3's frames after the tag, MP4's mdat) and as it plays: FLAC and MP3 every sample decoded and hashed; MP4 every
 * audio frame as its index finds it (offset tables moved with the box), with its times and setup. (AAC's decoder
 * isn't sample-exact twice over: its noise substitution is random.) Only then, if the old
 * file hasn't changed meanwhile, does it take the old one's place in one move. Anything else leaves the song as it was.
 */
object FileLyrics {
    private class Read(val stamp: String, val text: String?)
    private val known: MutableMap<String, Read> = Collections.synchronizedMap(object : LinkedHashMap<String, Read>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Read>?) = size > 32
    })

    /** The lyrics stored in [file], or null; read again only when the file changes. */
    fun read(file: File): String? {
        if (!file.isFile) return null
        val stamp = "${file.length()}:${file.lastModified()}"
        known[file.path]?.takeIf { it.stamp == stamp }?.let { return it.text }
        val text = runCatching { RandomAccessFile(file, "r").use { EmbeddedLyrics.read(it.channel) } }.getOrNull()
        known[file.path] = Read(stamp, text)
        return text
    }

    /** Whether lyrics can be written into [file] (FLAC, MP3 or M4A). */
    fun canWrite(file: File, mime: String = ""): Boolean = LyricsTags.kindOf(mime, file.name) != null

    /**
     * Writes [lyrics] into [file] (LRC when they're timed; [words]: each word's time too). False, with the file
     * unchanged, when it can't be done safely (the file is open elsewhere, changed meanwhile, or the check fails).
     */
    fun write(file: File, lyrics: Lyrics, words: Boolean = false): Boolean = writeText(file, LyricsTags.text(lyrics, words))

    /** [beforeReplace]: called just before the old file is checked one last time (tests change the file there). */
    fun writeText(file: File, text: String, beforeReplace: () -> Unit = {}): Boolean {
        val kind = LyricsTags.kindOf("", file.name) ?: return false
        if (!file.isFile || text.isBlank()) return false
        val size = file.length()
        val time = file.lastModified()
        var out: File? = null
        return try {
            val before = audioOf(file, kind) ?: return false
            out = File.createTempFile(".${file.name}.", ".prism-lyrics.tmp", file.absoluteFile.parentFile)
            if (!LyricsTags.write(file, out, kind, text)) return false
            FileChannel.open(out.toPath(), StandardOpenOption.WRITE).use { it.force(true) }
            if (audioOf(out, kind) != before) return false
            beforeReplace()
            // Changed while this ran (a tag editor, a sync): theirs stays.
            if (file.length() != size || file.lastModified() != time) return false
            Files.move(out.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            known.remove(file.path)
            true
        } catch (e: Exception) {
            System.err.println("lyrics not saved into ${file.name}: $e")
            false
        } finally {
            out?.delete()
        }
    }

    /** A file's audio, for comparing: the stored audio's length and hash, and the decoded sound's length and hash. */
    internal data class Audio(val bytes: Long, val bytesHash: String, val frames: Long, val soundHash: String)

    internal fun audioOf(f: File, kind: LyricsTags.Kind): Audio? = runCatching {
        val (bytes, bytesHash) = payload(f, kind) ?: return null
        val (frames, soundHash) = if (kind == LyricsTags.Kind.M4A) samples(f) else sound(f)
        Audio(bytes, bytesHash, frames, soundHash)
    }.getOrNull()

    /** The stored audio: FLAC from its first frame, MP3 after its ID3v2 tag, MP4 its mdat boxes' contents. */
    private fun payload(f: File, kind: LyricsTags.Kind): Pair<Long, String>? = RandomAccessFile(f, "r").use { r ->
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        fun hash(from: Long, until: Long) {
            if (from < 0 || until > r.length() || from > until) throw IllegalStateException("bad span")
            val buf = ByteArray(64 * 1024)
            r.seek(from)
            var left = until - from
            while (left > 0) {
                val n = r.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) throw IllegalStateException("short file")
                md.update(buf, 0, n); left -= n; total += n
            }
        }
        when (kind) {
            LyricsTags.Kind.MP3 -> hash(id3End(r), r.length())
            LyricsTags.Kind.FLAC -> {
                var p = id3End(r)
                r.seek(p)
                val magic = ByteArray(4).also { r.readFully(it) }
                if (String(magic, Charsets.US_ASCII) != "fLaC") return null
                p += 4
                var blocks = 0
                while (true) {
                    r.seek(p)
                    val h = r.readUnsignedByte()
                    val len = (r.readUnsignedByte() shl 16) or (r.readUnsignedByte() shl 8) or r.readUnsignedByte()
                    p += 4L + len
                    if (p > r.length() || ++blocks > 10_000) return null
                    if (h and 0x80 != 0) break
                }
                hash(p, r.length())
            }
            LyricsTags.Kind.M4A -> {
                var p = 0L
                var found = false
                while (p + 8 <= r.length()) {
                    r.seek(p)
                    var size = r.readInt().toLong() and 0xFFFFFFFFL
                    val type = ByteArray(4).also { r.readFully(it) }.toString(Charsets.ISO_8859_1)
                    var header = 8L
                    if (size == 1L) { size = r.readLong(); header = 16 }
                    if (size == 0L) size = r.length() - p
                    if (size < header || p + size > r.length()) return null
                    if (type == "mdat") { hash(p + header, p + size); found = true }
                    p += size
                }
                if (!found) return null
            }
        }
        total to md.digest().joinToString("") { "%02x".format(it) }
    }

    /** The ID3v2 tag's end (0 when there's none), its footer included. */
    private fun id3End(r: RandomAccessFile): Long {
        if (r.length() < 10) return 0
        val h = ByteArray(10)
        r.seek(0); r.readFully(h)
        if (h[0] != 'I'.code.toByte() || h[1] != 'D'.code.toByte() || h[2] != '3'.code.toByte()) return 0
        val size = ((h[6].toInt() and 0x7F) shl 21) or ((h[7].toInt() and 0x7F) shl 14) or ((h[8].toInt() and 0x7F) shl 7) or (h[9].toInt() and 0x7F)
        return 10L + size + if (h[5].toInt() and 0x10 != 0) 10 else 0
    }

    /** MP4: every audio frame the track's index points to, with its time and length, and the decoder setup. */
    private fun samples(f: File): Pair<Long, String> = FileSource(f).use { src ->
        val m = desktop.player.Mp4Demuxer(src)
        val md = MessageDigest.getInstance("SHA-256")
        md.update(m.asc)
        md.update("${m.codec}|${m.timescale}|${m.editMediaTime}|${m.editDurationTicks}|${m.sampleRate}|${m.channelCount}".toByteArray())
        m.start()
        var n = 0L
        while (true) {
            val (s, bytes) = m.nextSample() ?: break
            md.update("${s.dts}|${s.duration}|${s.size}".toByteArray())
            md.update(bytes)
            n++
        }
        n to md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Every sample, decoded and hashed: the same sound, whatever moved around it. */
    private fun sound(f: File): Pair<Long, String> = FileSource(f).use { src ->
        val d = Decoders.open(src, null)
        val md = MessageDigest.getInstance("SHA-256")
        val bb = java.nio.ByteBuffer.allocate(4)
        var frames = 0L
        while (true) {
            val c = d.read() ?: break
            for (i in 0 until c.frames * 2) { bb.clear(); bb.putFloat(c.data[i]); md.update(bb.array()) }
            frames += c.frames
        }
        frames to md.digest().joinToString("") { "%02x".format(it) }
    }
}
