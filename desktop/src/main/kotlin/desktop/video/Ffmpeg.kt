package desktop.video

import desktop.player.ByteSource
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avformat.AVIOContext
import org.bytedeco.ffmpeg.avformat.AVIOInterruptCB
import org.bytedeco.ffmpeg.avformat.Read_packet_Pointer_BytePointer_int
import org.bytedeco.ffmpeg.avformat.Seek_Pointer_long_int
import org.bytedeco.ffmpeg.avformat.Write_packet_Pointer_BytePointer_int
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FORCE
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_SIZE
import org.bytedeco.ffmpeg.global.avformat.avio_alloc_context
import org.bytedeco.ffmpeg.global.avformat.avio_context_free
import org.bytedeco.ffmpeg.global.avutil
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF
import org.bytedeco.ffmpeg.global.avutil.AV_PIX_FMT_NONE
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.LongPointer
import org.bytedeco.javacpp.Pointer
import java.io.File

/**
 * FFmpeg on the desktop (F2: music videos, Canvas and live stations), through bytedeco's JavaCPP presets (Apache-2.0).
 * The build is FFmpeg's LGPL one (`--enable-version3`, no `--enable-gpl`, no `--enable-nonfree`: LGPL-3.0-or-later, so
 * fine beside Prism's GPL-3.0-or-later); only the Windows x64 natives ship. [FfmpegLicenseTest] holds that.
 *
 * Its libraries are unpacked once into the data folder (`natives`), not the user's home, the first time a picture or a
 * live station needs them; until then Prism never loads them (a song plays on the pure-Java decoders as before).
 */
object Ffmpeg {
    private val loaded: Result<Unit> by lazy {
        runCatching {
            if (System.getProperty(CACHE_PROPERTY).isNullOrBlank()) {
                System.setProperty(CACHE_PROPERTY, File(desktop.data.DesktopPaths.dataDir, "natives").absolutePath)
            }
            // Loading the classes loads their libraries (JavaCPP); FFmpeg's own log stays quiet (errors come back as codes).
            avutil.av_log_set_level(avutil.AV_LOG_QUIET)
            org.bytedeco.ffmpeg.global.avcodec.avcodec_version()
            org.bytedeco.ffmpeg.global.avformat.avformat_version()
            org.bytedeco.ffmpeg.global.swscale.swscale_version()
            org.bytedeco.ffmpeg.global.swresample.swresample_version()
            // Network inputs (HLS: Apple's animated covers, live stations) through FFmpeg's own http(s).
            org.bytedeco.ffmpeg.global.avformat.avformat_network_init()
            Unit
        }
    }

    private const val CACHE_PROPERTY = "org.bytedeco.javacpp.cachedir"

    /** Loads FFmpeg (once); false when its libraries can't load on this computer (then pictures stay still). */
    fun ready(): Boolean = loaded.isSuccess

    /** Loads FFmpeg or throws why it couldn't. */
    fun require() { loaded.getOrThrow() }

    /** "LGPL version 3 or later", as libavutil says of itself. */
    fun license(): String { require(); return avutil.avutil_license().string }

    /** The build's configure line. */
    fun configuration(): String { require(); return avutil.avutil_configuration().string }

    /** FFmpeg's words for an error code (for diagnostics, never shown to the listener). */
    fun error(code: Int): String {
        val buf = BytePointer(256L)
        return try {
            avutil.av_strerror(code, buf, 256)
            val bytes = ByteArray(256).also { buf.position(0).get(it) }
            val end = bytes.indexOf(0).let { if (it < 0) bytes.size else it }
            "${String(bytes, 0, end, Charsets.UTF_8)} ($code)"
        } finally { buf.close() }
    }
}

/**
 * What FFmpeg may open (the review of 14 Dec): only http(s) links, with FFmpeg kept to its web protocols for everything
 * they lead to (an HLS playlist's segments), and Prism's own files by plain path. Never a `file:`, `concat:`, `subfile:`
 * or any other of FFmpeg's protocols, which a crafted playlist or link could use to read files on this computer.
 */
object FfmpegInputs {
    private const val WEB = "https,http,tls,tcp,crypto"
    private val drivePath = Regex("""^[A-Za-z]:[\\/].*""")

    /** True for a web link, false for a plain file path; throws for anything else. */
    fun check(url: String): Boolean {
        val lower = url.trimStart().lowercase()
        if (lower.startsWith("https://") || lower.startsWith("http://")) return true
        val plainPath = drivePath.matches(url) || (!url.contains(':') && !url.startsWith("\\\\") && !url.startsWith("//"))
        if (!plainPath) throw java.io.IOException("not a link Prism opens: ${url.substringBefore(':')}:")
        return false
    }

    /** Keeps FFmpeg to the web's protocols for a link ([remote]), or to plain files for a path. */
    fun limit(opts: org.bytedeco.ffmpeg.avutil.AVDictionary, remote: Boolean) {
        avutil.av_dict_set(opts, "protocol_whitelist", if (remote) WEB else "file", 0)
    }
}

/**
 * FFmpeg's callbacks into Prism, one of each kind for the whole app. JavaCPP has only a few native slots for each kind
 * of callback: one made per stream ran out after about ten streams, and FFmpeg then called address 0 (a crash, seen in
 * B29's tests). So each callback here is made once, and finds the stream it is for through FFmpeg's `opaque` pointer: a
 * small native number ([handle]) standing for its owner.
 */
internal object FfmpegCallbacks {
    /** What a stream answers FFmpeg's "stop waiting?" with. */
    fun interface Interruptible { fun interrupted(): Boolean }
    /** What a video stream answers FFmpeg's "which picture format?" with (Windows' decoder's, else FFmpeg's own). */
    fun interface FormatPicker { fun hardwareFormat(): Int }

    private val nextId = java.util.concurrent.atomic.AtomicLong(1)
    private val owners = java.util.concurrent.ConcurrentHashMap<Long, Any>()

    /** A handle for [owner], to give FFmpeg as `opaque`; [release] it once FFmpeg is done with it. */
    fun handle(owner: Any): LongPointer {
        val id = nextId.getAndIncrement()
        owners[id] = owner
        return LongPointer(1L).put(0L, id)
    }

    fun release(handle: LongPointer?) {
        handle ?: return
        runCatching { owners.remove(handle.get(0L)); handle.close() }
    }

    /** The owner behind an `opaque` FFmpeg passed back (null once released). */
    fun owner(opaque: Pointer?): Any? {
        if (opaque == null || opaque.isNull) return null
        return owners[LongPointer(opaque).get(0L)]
    }

    /** Number of live handles (tests: every stream gives its back). */
    fun live(): Int = owners.size

    /** "Stop waiting": a closed stream (or one no longer known) says yes. */
    val interrupt: AVIOInterruptCB.Callback_Pointer = object : AVIOInterruptCB.Callback_Pointer() {
        override fun call(opaque: Pointer?): Int = if ((owner(opaque) as? Interruptible)?.interrupted() == false) 0 else 1
    }

    /** Windows' decoder's picture format where it is offered, else the decoder's first (FFmpeg's own). */
    val getFormat: AVCodecContext.Get_format_AVCodecContext_IntPointer = object : AVCodecContext.Get_format_AVCodecContext_IntPointer() {
        override fun call(s: AVCodecContext?, fmts: IntPointer): Int {
            val want = (owner(s?.opaque()) as? FormatPicker)?.hardwareFormat() ?: AV_PIX_FMT_NONE
            var i = 0L
            var first = AV_PIX_FMT_NONE
            while (true) {
                val f = fmts.get(i)
                if (f == AV_PIX_FMT_NONE) break
                if (first == AV_PIX_FMT_NONE) first = f
                if (f == want) return f
                i++
            }
            return first
        }
    }

    val read: Read_packet_Pointer_BytePointer_int = object : Read_packet_Pointer_BytePointer_int() {
        override fun call(opaque: Pointer?, buf: BytePointer, size: Int): Int =
            (owner(opaque) as? ByteSourceIo)?.read(buf, size) ?: AVERROR_EOF
    }

    val seek: Seek_Pointer_long_int = object : Seek_Pointer_long_int() {
        override fun call(opaque: Pointer?, offset: Long, whence: Int): Long =
            (owner(opaque) as? ByteSourceIo)?.seek(offset, whence) ?: -1L
    }
}

/**
 * FFmpeg reading through Prism's own reader ([ByteSource]: [desktop.player.HttpSource] asks googlevideo only for
 * bounded ranges, renews a refused link and carries on from the same byte; FFmpeg's own http was refused there in the
 * audio spike). Kept alive by its owner as long as the format context uses it; [close] after avformat_close_input.
 */
internal class ByteSourceIo(private val src: ByteSource) : AutoCloseable {
    private var pos = 0L
    private val tmp = ByteArray(BUFFER)

    /** Its stream was closed: reads stop at once (FFmpeg hears "exit"), and the reader is closed. */
    @Volatile private var closed = false
    private val sourceClosed = java.util.concurrent.atomic.AtomicBoolean(false)

    internal fun read(buf: BytePointer, size: Int): Int = if (closed) AVERROR_EXIT else try {
        val n = src.read(pos, tmp, 0, minOf(size, tmp.size))
        if (n <= 0) AVERROR_EOF else { buf.position(0).put(tmp, 0, n); pos += n; n }
    } catch (e: Exception) {
        if (closed) AVERROR_EXIT else AVERROR_EOF.also { failure = e }
    }

    /** Stops the reader now (from any thread): a network read under way gives up. Safe to call more than once. */
    fun closeSource() {
        closed = true
        if (sourceClosed.compareAndSet(false, true)) runCatching { src.close() }
    }

    internal fun seek(offset: Long, whence: Int): Long {
        when (whence and AVSEEK_FORCE.inv()) {
            AVSEEK_SIZE -> return src.length
            0 -> pos = offset
            1 -> pos += offset
            2 -> pos = src.length + offset
            else -> return -1
        }
        src.willRead(pos)
        return pos
    }

    private val handle = FfmpegCallbacks.handle(this)

    /** The reader's last failure (the network gave up), so a stop isn't taken for the file's end. */
    @Volatile var failure: Exception? = null; private set

    val context: AVIOContext = avio_alloc_context(
        BytePointer(avutil.av_malloc(BUFFER.toLong())), BUFFER, 0, handle, FfmpegCallbacks.read, null as Write_packet_Pointer_BytePointer_int?, FfmpegCallbacks.seek,
    )

    override fun close() {
        // FFmpeg may have swapped the buffer for a bigger one: free the one it holds now.
        runCatching { avutil.av_free(context.buffer()) }
        runCatching { avio_context_free(context) }
        closeSource()
        FfmpegCallbacks.release(handle)
    }

    private companion object {
        const val BUFFER = 64 * 1024
        /** AVERROR_EXIT: the reading was stopped on purpose (FFMPEG's FFERRTAG 'E','X','I','T'). */
        val AVERROR_EXIT = -(('E'.code) or ('X'.code shl 8) or ('I'.code shl 16) or ('T'.code shl 24))
    }
}
