package android.system

/*
 * Desktop stand-in (desktop/offline, B27): only so the shared EmbeddedLyrics.kt compiles. Its EmbeddedLyricsFiles (the
 * phone's content-URI reader) isn't used on the desktop, which reads a file's lyrics through EmbeddedLyrics.read on the
 * file itself (desktop.offline.LocalLyrics).
 */
object Os {
    fun fstat(fd: java.io.FileDescriptor): StructStat = throw UnsupportedOperationException("no fstat on the desktop")
}

class StructStat(@JvmField val st_size: Long, @JvmField val st_mtime: Long)
