package desktop.app

import java.util.concurrent.TimeUnit

/**
 * B49: `prism://` links, and Prism in Windows' "Open with" list for music files, registered by the installed app itself
 * under the current user (HKCU\Software\Classes, no admin). It never takes over a file type: Prism is only added to
 * each type's OpenWithProgids, so the app the listener picked stays their default. Runs only from the installed
 * Prism.exe ([Relaunch.appPath]), never from tests or a development run, and writes only when something differs.
 */
object WindowsRegistration {
    const val PROG_ID = "Prism.AudioFile"
    private const val CLASSES = "HKCU\\Software\\Classes"

    /** One `reg add` call: the key, the value's name (null for the default value) and its data. */
    data class RegValue(val key: String, val name: String?, val data: String)

    /** Everything Prism registers for [exe], the installed Prism.exe. */
    fun values(exe: String): List<RegValue> {
        val open = "\"$exe\" \"%1\""
        val protocol = listOf(
            RegValue("$CLASSES\\prism", null, "URL:Prism"),
            RegValue("$CLASSES\\prism", "URL Protocol", ""),
            RegValue("$CLASSES\\prism\\DefaultIcon", null, "\"$exe\",0"),
            RegValue("$CLASSES\\prism\\shell\\open\\command", null, open),
        )
        val progId = listOf(
            RegValue("$CLASSES\\$PROG_ID", null, "Prism"),
            RegValue("$CLASSES\\$PROG_ID\\DefaultIcon", null, "\"$exe\",0"),
            RegValue("$CLASSES\\$PROG_ID\\shell\\open\\command", null, open),
        )
        // Only "Open with": an empty value named after the ProgID under each type's OpenWithProgids.
        val openWith = SUPPORTED_AUDIO_EXTENSIONS.sorted().map { RegValue("$CLASSES\\.$it\\OpenWithProgids", PROG_ID, "") }
        return protocol + progId + openWith
    }

    /** The `reg.exe` arguments that write [v]. */
    fun addArgs(v: RegValue): List<String> =
        listOf("reg", "add", v.key) + (if (v.name == null) listOf("/ve") else listOf("/v", v.name)) +
            listOf("/t", "REG_SZ", "/d", v.data, "/f")

    /** Registers in the background when run as the installed app and the open command doesn't already name this exe. */
    fun registerIfInstalled(run: (List<String>) -> String? = ::runReg) {
        val exe = Relaunch.appPath() ?: return
        // A copy tried beside the installed one (with a data folder of its own) leaves the installed one's links alone.
        if (!System.getProperty("prism.data").isNullOrBlank()) return
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return
        Thread({
            runCatching {
                val now = run(listOf("reg", "query", "$CLASSES\\prism\\shell\\open\\command", "/ve")).orEmpty()
                val openWithNow = run(listOf("reg", "query", "$CLASSES\\.mp3\\OpenWithProgids", "/v", PROG_ID))
                if (needsWrite(now, openWithNow, exe)) values(exe).forEach { run(addArgs(it)) }
            }
        }, "prism-registration").apply { isDaemon = true }.start()
    }

    /** Whether the registry (as `reg query` printed it) needs writing for [exe]. */
    internal fun needsWrite(protocolQuery: String, openWithQuery: String?, exe: String): Boolean =
        !protocolQuery.contains("\"$exe\"", ignoreCase = true) || openWithQuery == null

    /**
     * Runs [args]. A quote inside one is written as \" : Java passes it on as it is, where it would end the argument and
     * reg.exe would refuse the call (W3, 1.9.0 check: `prism://` links and "Open with" were never registered).
     */
    internal fun runReg(args: List<String>): String? = runCatching {
        val p = ProcessBuilder(args.map { it.replace("\"", "\\\"") }).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        if (!p.waitFor(10, TimeUnit.SECONDS)) { p.destroyForcibly(); null } else if (p.exitValue() == 0) out else null
    }.getOrNull()
}
