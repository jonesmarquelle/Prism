package desktop.os

import com.sun.jna.Native
import com.sun.jna.Pointer
import desktop.player.PlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.swing.JFrame
import javax.swing.SwingUtilities

/**
 * Prism in Windows' media flyout, on the lock screen, and on the keyboard's and headsets' media keys (Windows sends
 * those to the current media session, so they work whether or not Prism's window has focus).
 *
 * Its own hidden window carries the session, so it lives on when the main window closes to the tray. All WinRT calls run
 * on one daemon thread in the multithreaded apartment; Windows calls the button handler on its own threads, and that
 * goes straight into [PlayerController], whose calls never block. On other systems, or if anything fails, it does
 * nothing (and says why once on stderr).
 */
class WindowsMedia private constructor(private val player: PlayerController) : AutoCloseable {
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-media-session").apply { isDaemon = true } }
    private val scope = CoroutineScope(SupervisorJob() + thread.asCoroutineDispatcher())
    @Volatile private var closed = false
    // Made and let go on the media thread ([frame] is made on the UI thread while the media thread waits for it).
    @Volatile private var frame: JFrame? = null
    private var smtc: Smtc? = null
    private var roInitialized = false

    private fun begin() = scope.launch {
        val hr = WinRt.roInitialize()
        if (hr < 0 && hr != WinRt.RPC_E_CHANGED_MODE) throw ComException("RoInitialize", hr)
        roInitialized = hr == WinRt.S_OK || hr == WinRt.S_FALSE
        val hwnd = sessionWindow() ?: return@launch // closed meanwhile
        val smtc = Smtc.forWindow(hwnd).also { this@WindowsMedia.smtc = it }
        smtc.onButton { player.onMediaButton(it) }
        smtc.onSeek { player.seekTo(it) }
        val sync = MediaSessionSync(smtc)
        player.state.collect { state ->
            try {
                sync.update(state, System.currentTimeMillis())
            } catch (t: Throwable) {
                logOnce("update", t)
            }
        }
    }.invokeOnCompletion { t -> if (t != null && t !is kotlinx.coroutines.CancellationException) logOnce("start", t) }

    /** A never-shown frame: displayable (so it has an HWND) but not visible; null once closed. */
    private fun sessionWindow(): Pointer? {
        var hwnd: Pointer? = null
        SwingUtilities.invokeAndWait {
            if (closed) return@invokeAndWait
            val f = JFrame("Prism").apply {
                isUndecorated = true
                type = java.awt.Window.Type.UTILITY
                addNotify()
            }
            frame = f
            hwnd = Native.getComponentPointer(f)
        }
        return hwnd ?: if (closed) null else error("no window handle")
    }

    /**
     * Ends the session (at the app's exit, on the UI thread). The handlers come off, the interfaces are let go and the
     * window goes, in that order, on the media thread; this waits for that at most a second (the media thread may be
     * waiting for the UI thread to make the window, and then finds it closed).
     */
    override fun close() {
        if (closed) return
        closed = true
        scope.cancel()
        val done = runCatching { thread.submit { cleanUp() } }.getOrNull()
        thread.shutdown()
        runCatching { done?.get(1, TimeUnit.SECONDS) }
    }

    /** On the media thread, after everything else there. */
    private fun cleanUp() {
        smtc?.let { s -> smtc = null; runCatching { s.close() }.onFailure { logOnce("close", it) } }
        if (roInitialized) { roInitialized = false; runCatching { WinRt.roUninitialize() } }
        frame?.let { f -> frame = null; SwingUtilities.invokeLater { f.dispose() } }
    }

    companion object {
        private val logged = ConcurrentHashMap.newKeySet<String>()

        val isWindows: Boolean = System.getProperty("os.name").orEmpty().startsWith("Windows")

        /** Starts the session for [player]; null (and nothing done) off Windows or with `-Dprism.mediaSession=off`. */
        fun start(player: PlayerController): WindowsMedia? {
            if (!isWindows || System.getProperty("prism.mediaSession") == "off") return null
            return try {
                WindowsMedia(player).also { it.begin() }
            } catch (t: Throwable) {
                logOnce("start", t)
                null
            }
        }

        internal fun logOnce(what: String, t: Throwable) {
            if (logged.add(what)) System.err.println("Prism media session: $what: $t")
        }
    }
}
