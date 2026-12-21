package desktop.player

import java.io.Closeable
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile

/**
 * Random access to a song's bytes, for the demuxers. [read] blocks until at least one byte at [pos] is in hand (a
 * network source waits for its read-ahead), and returns -1 at the end.
 */
interface ByteSource : Closeable {
    /** The whole length in bytes. */
    val length: Long
    fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int
    /** A hint that reading carries on from [pos] (after a seek): a network source starts fetching there at once. */
    fun willRead(pos: Long) {}

    fun readFully(pos: Long, n: Int): ByteArray {
        val out = ByteArray(n)
        var got = 0
        while (got < n) {
            val r = read(pos + got, out, got, n - got)
            if (r <= 0) throw EOFException("end of the stream at ${pos + got} of $length")
            got += r
        }
        return out
    }
}

/** A file on this computer (tests, and later downloads). */
class FileSource(file: File) : ByteSource {
    private val raf = RandomAccessFile(file, "r")
    override val length: Long = raf.length()

    @Synchronized
    override fun read(pos: Long, dst: ByteArray, off: Int, len: Int): Int {
        if (pos >= length) return -1
        raf.seek(pos)
        return raf.read(dst, off, minOf(len.toLong(), length - pos).toInt())
    }

    override fun close() = raf.close()
}

/** A sequential reader over a [ByteSource], with a small buffer so byte-by-byte parsing stays cheap. */
class Cursor(val src: ByteSource, pos: Long = 0) {
    private val buf = ByteArray(4096)
    private var bufStart = 0L
    private var bufLen = 0

    var pos: Long = pos

    private fun fill() {
        val n = src.read(pos, buf, 0, buf.size)
        if (n <= 0) throw EOFException("end of the stream at $pos")
        bufStart = pos; bufLen = n
    }

    fun u8(): Int {
        if (pos < bufStart || pos >= bufStart + bufLen) fill()
        val b = buf[(pos - bufStart).toInt()].toInt() and 0xFF
        pos++
        return b
    }

    fun bytes(n: Int): ByteArray {
        val out = ByteArray(n)
        var got = 0
        while (got < n) {
            if (pos < bufStart || pos >= bufStart + bufLen) {
                // Big reads go straight to the source.
                if (n - got >= buf.size) {
                    val r = src.read(pos, out, got, n - got)
                    if (r <= 0) throw EOFException("end of the stream at $pos")
                    got += r; pos += r; continue
                }
                fill()
            }
            val i = (pos - bufStart).toInt()
            val k = minOf(n - got, bufLen - i)
            System.arraycopy(buf, i, out, got, k)
            got += k; pos += k
        }
        return out
    }

    fun u16() = (u8() shl 8) or u8()
    fun u32(): Long = (u16().toLong() shl 16) or u16().toLong()
    fun u64(): Long = (u32() shl 32) or u32()
    fun skip(n: Long) { pos += n }
}
