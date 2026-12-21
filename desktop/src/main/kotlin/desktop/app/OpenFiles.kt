package desktop.app

import com.prism.music.R
import com.prism.music.tr
import java.nio.file.Path

/** Where [openFiles]' notices go (the window's status toast, wired by the shell); same name as desktop/finish-m9's stub. */
@Volatile
internal var openFilesNoticeSink: ((String) -> Unit)? = null

/** The run's offline and local files part, set once in Main (desktop/offline, B25). */
@Volatile
internal var openFilesTarget: desktop.offline.Offline? = null

/**
 * Opens local audio files passed on the command line, dropped onto the window, or handed off from a second Prism
 * (B49): desktop/offline's real one (B25), replacing desktop/finish-m9's stub. Folders open to the songs in them; what
 * Prism can play plays from the first; when none of it can, a notice says so.
 */
fun openFiles(paths: List<Path>) {
    if (paths.isEmpty()) return
    val target = openFilesTarget ?: return
    target.openFiles(paths) {
        val words = tr(R.string.d_offline_nothing_to_play)
        openFilesNoticeSink?.invoke(words) ?: target.notice(words)
    }
}
