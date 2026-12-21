package desktop.app

import java.io.BufferedReader
import java.io.Closeable
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.file.StandardOpenOption

/**
 * Ensures only one copy of Prism Desktop runs at a time.
 * The first instance holds a file lock in [dataDir] and listens on a loopback TCP port;
 * a second start detects the lock, sends "SHOW" to the first instance, and exits.
 */
object SingleInstance {
    private const val LOCK_FILE = "instance.lock"
    private const val PORT_FILE = "instance.port"
    private const val CMD_SHOW = "SHOW"
    private const val CMD_ARG_PREFIX = "ARG:"
    /** At most this many lines (and this long) are read from a second launch: a bound on what another local process can send. */
    internal const val MAX_LINES = 33
    internal const val MAX_LINE = 16_384

    sealed interface AcquireResult {
        class Primary(private val handle: PrimaryHandle) : AcquireResult, Closeable by handle {
            val port: Int get() = handle.port
        }

        data class Secondary(val notifiedPrimary: Boolean) : AcquireResult
    }

    class PrimaryHandle internal constructor(
        private val lock: FileLock,
        private val channel: FileChannel,
        private val server: ServerSocket,
        private val portFile: File,
        private val listenerThread: Thread,
    ) : Closeable {
        val port: Int get() = server.localPort

        override fun close() {
            runCatching { server.close() }
            runCatching { listenerThread.interrupt() }
            runCatching { portFile.delete() }
            runCatching { lock.release() }
            runCatching { channel.close() }
        }
    }

    /** One data folder for the whole app ([desktop.data.DesktopPaths]: %LOCALAPPDATA%\Prism, or `-Dprism.data`). */
    fun defaultDataDir(): File = desktop.data.DesktopPaths.dataDir

    fun acquire(
        dataDir: File = defaultDataDir(),
        onActivate: () -> Unit,
    ): AcquireResult = acquire(dataDir, args = emptyList(), onActivate = onActivate, onArgs = {})

    fun acquire(
        dataDir: File = defaultDataDir(),
        args: List<String>,
        onActivate: () -> Unit,
        onArgs: (List<String>) -> Unit,
    ): AcquireResult {
        dataDir.mkdirs()
        val lockFile = File(dataDir, LOCK_FILE)
        val portFile = File(dataDir, PORT_FILE)

        val channel = FileChannel.open(
            lockFile.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
        )
        val lock = runCatching { channel.tryLock() }.getOrNull()
        if (lock == null) {
            runCatching { channel.close() }
            val notified = notifyPrimary(portFile, args)
            return AcquireResult.Secondary(notifiedPrimary = notified)
        }

        val server = ServerSocket(0, 4, InetAddress.getLoopbackAddress())
        portFile.writeText(server.localPort.toString())

        val thread = Thread({
            while (!server.isClosed) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                client.use { sock ->
                    sock.soTimeout = 1000
                    val lines = runCatching {
                        BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.UTF_8)).lineSequence().take(MAX_LINES).filter { it.length <= MAX_LINE }.toList()
                    }.getOrDefault(emptyList())
                    if (lines.firstOrNull() == CMD_SHOW) {
                        val received = lines.drop(1)
                            .filter { it.startsWith(CMD_ARG_PREFIX) }
                            .mapNotNull { line ->
                                runCatching {
                                    String(java.util.Base64.getDecoder().decode(line.removePrefix(CMD_ARG_PREFIX)), Charsets.UTF_8)
                                }.getOrNull()
                            }
                        runCatching { onActivate() }
                        if (received.isNotEmpty()) {
                            runCatching { onArgs(received) }
                        }
                    }
                }
            }
        }, "prism-single-instance").apply {
            isDaemon = true
            start()
        }

        return AcquireResult.Primary(PrimaryHandle(lock, channel, server, portFile, thread))
    }

    private fun notifyPrimary(portFile: File, args: List<String> = emptyList()): Boolean {
        val port = runCatching { portFile.readText().trim().toInt() }.getOrNull() ?: return false
        if (port !in 1..65535) return false
        return runCatching {
            Socket(InetAddress.getLoopbackAddress(), port).use { sock ->
                sock.soTimeout = 1500
                OutputStreamWriter(sock.getOutputStream(), Charsets.UTF_8).use { writer ->
                    writer.write("$CMD_SHOW\n")
                    for (arg in args) {
                        val encoded = java.util.Base64.getEncoder().encodeToString(arg.toByteArray(Charsets.UTF_8))
                        writer.write("$CMD_ARG_PREFIX$encoded\n")
                    }
                    writer.flush()
                }
            }
            true
        }.getOrDefault(false)
    }
}
