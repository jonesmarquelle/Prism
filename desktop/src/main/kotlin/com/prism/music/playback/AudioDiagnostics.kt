package com.prism.music.playback

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Playback diagnostics on the desktop (Settings → Backup & about → Playback diagnostics, off by default; milestone 4,
 * B47): the phone's log of what the audio and the app did, kept on this computer in `<data>\diagnostics\audio.log`
 * ([init]). Same rules as the phone's: written on its own thread (dropped when it falls behind, so it can't slow the
 * sound it watches), kept to the last ~1.5 MB, nothing sent anywhere unless the listener copies it.
 *
 * Unlike the phone's, every line passes [scrub] first: whatever a caller hands in, no cookie, token, key, e-mail
 * address or stream link (googlevideo links carry the computer's address) reaches the file.
 */
object AudioDiagnostics {
    /** On while the setting is: the shared effects time their work only then ([processed]). */
    @Volatile var enabled: Boolean = false

    @Volatile private var file: File? = null
    private val fileLock = Any()
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US)
    private val writer = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4_000),
        { r -> Thread(r, "prism-diagnostics").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardPolicy(),
    )

    /** Where the log is kept: [dir]`\audio.log` (made when the first line is written). */
    fun init(dir: File) {
        file = File(dir, LOG_NAME)
    }

    /** The log file (null before [init]). */
    val logFile: File? get() = file

    /** Turned on or off from the setting; [header] describes this computer and the audio settings at the start. */
    fun setEnabled(on: Boolean, header: () -> String) {
        if (on == enabled) return
        if (on) {
            enabled = true
            log("start", header())
        } else {
            log("stop", "diagnostics switched off")
            enabled = false
        }
    }

    /** One line in the log ([kind] is a short tag: "start", "track", "device", "selftest", "imports"…). */
    fun log(kind: String, message: String) {
        if (System.getenv("PRISM_DIAG") != null) System.err.println("[$kind] ${scrub(message)}")
        if (!enabled) return
        val line = "${synchronized(stamp) { stamp.format(Date()) }} [$kind] ${scrub(message)}\n"
        writer.execute { append(line) }
    }

    private fun append(line: String) {
        val f = file ?: return
        synchronized(fileLock) {
            runCatching {
                f.parentFile?.mkdirs()
                // Kept to the last ~1.5 MB: the older half goes once it's full.
                if (f.length() > MAX_BYTES) {
                    val keep = f.readText().takeLast((MAX_BYTES / 2).toInt())
                    f.writeText("… (older lines dropped)\n" + keep.substringAfter('\n'))
                }
                f.appendText(line)
            }
        }
    }

    /** An effect's time for [frames] frames at [rate]: a buffer that took over half the time it plays for is logged. */
    fun processed(name: String, startNs: Long, frames: Int, rate: Int) {
        if (!enabled || frames <= 0 || rate <= 0) return
        val took = System.nanoTime() - startNs
        val plays = frames * 1_000_000_000L / rate
        if (took > plays / 2) log("slow", "$name took %.1f ms on a %.1f ms buffer".format(Locale.US, took / 1e6, plays / 1e6))
    }

    /** Waits (up to two seconds) until the lines already handed in are written. */
    fun flush() {
        runCatching { writer.submit {}.get(2, TimeUnit.SECONDS) }
    }

    /** The log as it is now ("" when there is none). */
    fun text(): String {
        flush()
        return synchronized(fileLock) {
            runCatching { file?.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        }
    }

    /** Clears the log (it starts again with a fresh header if diagnostics are on). */
    fun clear(header: () -> String) {
        writer.queue.clear()
        flush()
        synchronized(fileLock) { runCatching { file?.delete() } }
        if (enabled) log("start", header())
    }

    // ------------------------------------------------------------------ Nothing personal in the log

    private val secrets = listOf(
        // Cookies and sign-in headers, whole: "Cookie: SID=…; HSID=…", "SAPISID=…", "Authorization: SAPISIDHASH …".
        Regex("""(?i)\b(cookie|set-cookie|authorization|x-goog-authuser|x-goog-visitor-id)\s*[:=]\s*[^\n]*"""),
        // Standalone Bearer tokens.
        Regex("""(?i)\bBearer\s+[^\s"']+"""),
        // name=value and JSON "name": "value" pairs whose names say what they are (tokens, keys, secrets, sessions, signatures, passwords).
        Regex("""(?i)\b([\w.-]*(token|secret|password|passwd|session|apikey|api_key|sapisid|__secure-[\w-]+|\bsid|hsid|ssid|apisid|sig|signature|key))("?\s*[:=]\s*)("[^"]*"|[^\s&;,"']+)"""),
        // Stream and page links: the address and path stay, the query (which carries ids, IPs and signatures) goes.
        Regex("""(https?://[^\s?#"']+)\?[^\s"']*"""),
        // OS user home paths (Windows C:\Users\<name>, Unix /Users/<name> or /home/<name>).
        Regex("""(?i)([A-Z]:[\\/]+Users[\\/]+)[^\\/\s"']+"""),
        Regex("""(/(?:Users|home)/)[^/\s"']+"""),
        // E-mail addresses.
        Regex("""[\w.+-]+@[\w-]+(\.[\w-]+)+"""),
    )

    /**
     * [message] without anything personal: sign-in headers and cookies, Bearer tokens, name=value and JSON pairs of
     * tokens, keys, sessions and signatures, the queries of links (kept: where they go), user folder names and e-mail
     * addresses.
     */
    fun scrub(message: String): String {
        var s = message
        s = secrets[0].replace(s) { m -> "${m.groupValues[1]}: [hidden]" }
        s = secrets[1].replace(s, "Bearer [hidden]")
        s = secrets[2].replace(s) { m -> "${m.groupValues[1]}${m.groupValues[3]}[hidden]" }
        s = secrets[3].replace(s) { m -> "${m.groupValues[1]}?[…]" }
        s = secrets[4].replace(s) { m -> "${m.groupValues[1]}[user]" }
        s = secrets[5].replace(s) { m -> "${m.groupValues[1]}[user]" }
        s = secrets[6].replace(s, "[e-mail]")
        return s
    }

    const val LOG_NAME = "audio.log"
    private const val MAX_BYTES = 1_500_000L
}
