package desktop.app

/**
 * Starting Prism again after it quits (a restore is put in place at the next start). Asked for with [ask]; [runIfAsked]
 * runs at the very end of main, after the shutdown let the single-copy lock go, so the new Prism becomes the one copy.
 * Only from the installed app (jpackage names its own Prism.exe in `jpackage.app-path`); run any other way, Prism just
 * quits and is started again by hand.
 */
object Relaunch {
    @Volatile private var asked = false

    fun ask() { asked = true }

    /** Whether Prism can start itself again here. */
    val canRelaunch: Boolean get() = appPath() != null

    internal fun appPath(): String? = System.getProperty("jpackage.app-path")?.takeIf { it.isNotBlank() && java.io.File(it).isFile }

    fun runIfAsked() {
        if (!asked) return
        val exe = appPath() ?: return
        runCatching { ProcessBuilder(exe).start() }.onFailure { System.err.println("couldn't start Prism again: $it") }
    }
}
