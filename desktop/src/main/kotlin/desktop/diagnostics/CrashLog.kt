package desktop.diagnostics

import com.prism.music.playback.AudioDiagnostics
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * If Prism Desktop meets an error nothing catches, what went wrong is written to `<data>\crashes` (the phone's CrashLog,
 * milestone 4 B47), kept for the last [KEEP], so it can be read later: Settings → Backup & about → Diagnostics shows
 * the last one, and Copy diagnostics includes them. Nothing is sent anywhere; the listener decides whether to share it.
 *
 * Each crash names Prism's version, Windows and Java, the time and the thread, then the error's stack (its messages
 * passed through [AudioDiagnostics.scrub], so no cookie, token or link query is kept).
 */
class CrashLog(val dir: File, private val version: String, private val now: () -> Long = System::currentTimeMillis) {

    /** Put in front of whatever handler was there (which still runs after): every thread's uncaught error is written. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    /** Writes [error], met on [thread], as the newest crash; only the last [KEEP] stay. */
    @Synchronized
    fun write(thread: Thread, error: Throwable): File {
        dir.mkdirs()
        val at = now()
        val stack = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
        val text = buildString {
            append("Prism Desktop $version\n")
            append("Computer: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")}), ")
            append("Java ${System.getProperty("java.version")} (${System.getProperty("java.vendor")})\n")
            append("When: ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(at))}\n")
            append("Thread: ${thread.name}\n\n")
            append(AudioDiagnostics.scrub(stack).take(MAX_CHARS))
        }
        // A second crash in the same millisecond gets the next free name.
        var stampAt = at
        while (File(dir, "crash-$stampAt.txt").exists()) stampAt++
        val f = File(dir, "crash-$stampAt.txt")
        f.writeText(text)
        all().drop(KEEP).forEach { it.delete() }
        runCatching { AudioDiagnostics.log("crash", "${error.javaClass.name} on ${thread.name}") }
        return f
    }

    /** The saved crashes, newest first. */
    fun all(): List<File> =
        dir.listFiles()?.filter { it.isFile && it.name.startsWith("crash-") && it.name.endsWith(".txt") }
            ?.sortedByDescending { at(it) ?: 0L }.orEmpty()

    /** When the newest one happened (ms), or null when there is none. */
    fun lastAt(): Long? = all().firstOrNull()?.let(::at)

    /** Every saved crash, newest first, for Copy diagnostics ("" when there is none). */
    fun text(): String = all().joinToString("\n\n") { f -> "--- ${f.name} ---\n" + runCatching { f.readText() }.getOrDefault("") }

    @Synchronized
    fun clear() { all().forEach { it.delete() } }

    private fun at(f: File): Long? = f.name.removePrefix("crash-").removeSuffix(".txt").toLongOrNull()

    companion object {
        const val KEEP = 3
        const val MAX_CHARS = 48_000
    }
}
