package desktop.signin.connect

import com.prism.music.connect.HLink
import com.prism.music.connect.HMsg
import com.prism.music.connect.HWire
import com.prism.music.connect.SealedChannel
import com.prism.music.playback.together.LineReader
import java.io.Closeable
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The computer's end of one Prism Connect connection: the same lines as the phone's [HLink] (plain JSON during the
 * handshake, then "e:" and a sealed message in Base64), with the limits a computer that only takes a sign-in needs:
 * - a sealed line is at most [sealedMax] (a sign-in is a few kilobytes; HLink allows 4 MB for whole queues);
 * - [readLine] gives the hello as it came (HLink would drop fields it doesn't know, the phone's kind among them);
 * - blank lines are skipped but never buy time: [deadline] is the only clock that ends a connection, and nothing the
 *   other side sends moves it. At most [MAX_BLANK] of them, then the connection ends.
 */
internal class DesktopLink(private val socket: Socket, private val sealedMax: Int) : Closeable {
    private val reader = LineReader(socket.getInputStream().buffered(), HLink.PLAIN_MAX_LINE).apply { endOnTooLong = true }
    private val writer = socket.getOutputStream().bufferedWriter(Charsets.UTF_8)
    private var blanks = 0

    @Volatile var channel: SealedChannel? = null
        set(value) {
            field = value
            reader.max = if (value != null) sealedMax else HLink.PLAIN_MAX_LINE
        }

    val remote: String get() = socket.inetAddress?.hostAddress ?: "?"
    /** The address the phone connected from. */
    val remoteAddress: java.net.InetAddress? get() = socket.inetAddress

    @Volatile var closed = false
        private set

    fun timeout(ms: Int) { runCatching { socket.soTimeout = ms } }

    @Volatile private var closer: ScheduledFuture<*>? = null

    /** Closes the connection [ms] from now whatever it's doing; replaces the last deadline (always one: [ms] > 0). */
    fun deadline(ms: Long) {
        closer?.cancel(false)
        closer = DEADLINES.schedule({ close() }, ms.coerceAtLeast(1), TimeUnit.MILLISECONDS)
    }

    fun send(m: HMsg): Boolean = sendLine(HWire.encode(m), seal = true)

    /** A line as it is (the challenge, which carries this computer's kind). */
    fun sendRaw(line: String): Boolean = sendLine(line, seal = false)

    private fun sendLine(text: String, seal: Boolean): Boolean = synchronized(writer) {
        val ch = if (seal) channel else null
        val line = ch?.let { "e:" + java.util.Base64.getEncoder().encodeToString(it.seal(text.toByteArray())) } ?: text
        runCatching { writer.write(line); writer.write("\n"); writer.flush() }.isSuccess
    }

    /** The next line that isn't blank, as it came; null once the connection's gone or a line was too long. */
    fun readLine(): String? {
        while (true) {
            val line = runCatching { reader.readLine() }.getOrNull() ?: return null
            if (line.isNotBlank()) return line
            if (++blanks > MAX_BLANK) { close(); return null }
        }
    }

    /** The next message; null once the connection's gone (or a sealed line failed, or wasn't sealed). */
    fun read(): HMsg? {
        val line = readLine() ?: return null
        val ch = channel ?: return HWire.decode(line)
        if (!line.startsWith("e:")) return null
        val plain = runCatching { java.util.Base64.getDecoder().decode(line.substring(2)) }.getOrNull()?.let(ch::open) ?: return null
        return HWire.decode(plain.decodeToString())
    }

    override fun close() {
        closed = true
        closer?.cancel(false)
        runCatching { socket.close() }
    }

    companion object {
        /** A phone never sends blank lines; a few are forgiven. */
        const val MAX_BLANK = 16
        private val DEADLINES = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "prism-connect-deadlines").apply { isDaemon = true }
        }
    }
}
