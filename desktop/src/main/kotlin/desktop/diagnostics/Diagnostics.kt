package desktop.diagnostics

import com.prism.music.data.SelfTestChecks
import com.prism.music.data.SelfTestText
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.AudioDiagnostics
import java.io.File

/**
 * What Settings → Backup & about → Diagnostics does on the desktop (milestone 4, B47): the self-test, the diagnostics
 * log ([AudioDiagnostics], in [folder]), the crash log ([crashes]), and the one text that "Copy diagnostics" puts on the
 * clipboard ([report]). Nothing leaves the computer unless the listener pastes it somewhere.
 */
class DiagnosticsActions(
    val crashes: CrashLog,
    /** The data folder's `diagnostics` folder: the log, and where Open folder goes. */
    val folder: File,
    /** This computer, Prism and the audio settings now ([about]). */
    val header: () -> String,
    /** The self-test's probe (null: the self-test isn't offered). */
    val probe: (() -> SelfTestChecks.Probe)? = null,
    /** Opens a folder in Explorer; false when it couldn't. */
    val openFolder: (File) -> Boolean = ::openInExplorer,
) {
    /** Everything in one text: [header], the log, the saved crashes and the last self-test copied, each under a heading. */
    fun report(): String = buildString {
        append("Prism Desktop diagnostics\n").append(header()).append("\n\n")
        append("===== Log =====\n").append(AudioDiagnostics.text().ifBlank { "(empty)\n" })
        val crashes = crashes.text()
        if (crashes.isNotBlank()) append("\n===== Crashes =====\n").append(crashes).append('\n')
        SelfTestText.last?.let { append("\n===== Is playback working? =====\n").append(it).append('\n') }
    }

    /** Starts the log again (with a fresh header while diagnostics are on). */
    fun clearLog() = AudioDiagnostics.clear(header)

    /** Opens [folder] (made first, so there is always one to open). */
    fun open(): Boolean = folder.apply { mkdirs() }.let(openFolder)

    companion object {
        /**
         * This computer, Prism and every setting that touches the sound, as they are now: no account name, e-mail,
         * cookie or token (only whether there is a sign-in).
         */
        fun about(s: AppSettings, version: String, output: String?): String = buildString {
            append("Computer: ${System.getProperty("os.name")} ${System.getProperty("os.version")} (${System.getProperty("os.arch")}), ")
            append("Java ${System.getProperty("java.version")}, ${Runtime.getRuntime().availableProcessors()} cores, ")
            append("${Runtime.getRuntime().maxMemory() / (1024 * 1024)} MB for Prism\n")
            append("Prism Desktop: $version\n")
            append("Account: signed in ${if (s.isLoggedIn) "yes" else "no"}\n")
            append("Settings: Premium quality ${s.premiumStream}, quality ${s.audioQuality}, lossless ${s.lossless}, normalize ${s.normalize}, ")
            append("skip silence ${s.skipSilence}, crossfade ${s.mix.on} (${s.mix.seconds} s), spatial ${s.spatial} (${(s.spatialAmount * 100).toInt()}%), ")
            append("EQ ${s.eq.enabled}\n")
            append("Output: ${output ?: "?"}")
        }

        fun openInExplorer(dir: File): Boolean = runCatching { java.awt.Desktop.getDesktop().open(dir); true }.getOrDefault(false)
    }
}
