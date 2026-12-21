package android.os

/** Desktop stand-in (desktop/offline): a file's descriptor, for the shared EmbeddedLyrics.kt to compile. */
class ParcelFileDescriptor(private val stream: java.io.FileInputStream) : java.io.Closeable {
    val fileDescriptor: java.io.FileDescriptor get() = stream.fd
    override fun close() = stream.close()
}
