package desktop.os

import com.sun.jna.platform.win32.Kernel32

/**
 * Keeps the display from sleeping while the full player shows (Settings → Player → Keep the screen awake), the way a
 * video player does: Windows' SetThreadExecutionState, asked for while it's needed and let go after. Nothing on the
 * computer changes: the request ends when Prism lets go of it, and by itself when Prism's thread or Prism ends.
 * Call [hold] and [release] from the same thread (the UI thread).
 */
object ScreenAwake {
    private const val ES_CONTINUOUS = 0x80000000.toInt()
    private const val ES_DISPLAY_REQUIRED = 0x00000002

    /** What reaches Windows; tests put a recorder here. */
    @Volatile var call: (Int) -> Unit = { flags ->
        if (System.getProperty("os.name").orEmpty().startsWith("Windows")) runCatching { Kernel32.INSTANCE.SetThreadExecutionState(flags) }
    }

    @Volatile var held = false
        private set

    fun hold() {
        if (held) return
        held = true
        call(ES_CONTINUOUS or ES_DISPLAY_REQUIRED)
    }

    fun release() {
        if (!held) return
        held = false
        call(ES_CONTINUOUS)
    }

    /** The flags asked for while held, and to let go (for tests). */
    val HOLD_FLAGS = ES_CONTINUOUS or ES_DISPLAY_REQUIRED
    val RELEASE_FLAGS = ES_CONTINUOUS
}
