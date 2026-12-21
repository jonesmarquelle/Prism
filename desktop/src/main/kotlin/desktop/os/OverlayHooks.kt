package desktop.os

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.BaseTSD.SIZE_T
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinNT
import com.sun.jna.platform.win32.WinReg

/**
 * Keeps RivaTuner Statistics Server (RTSS, the frame counter that comes with MSI Afterburner) out of Prism's own process.
 * RTSS puts RTSSHooks64.dll into every program with a window, through a global window hook, and adds its work to each
 * Direct3D 12 frame shown. On a Radeon RX 6400 that kept about 88 KB of memory per frame for good: 300 MB a minute while
 * anything on screen moves (16 Dec 2026, RTSS 7.3.5; a bare Compose window did the same, and none of it without RTSS).
 *
 * Windows lets a process refuse such DLLs for itself (the extension point policy; Chrome's browser process does the
 * same). It also keeps out other add-ons that come in that way (old input methods and network add-ons, some screen
 * readers), so Prism asks for it only on a computer that has RTSS. It has to be asked for before Prism's first window,
 * lasts until Prism closes, and reaches neither other programs nor the ones Prism starts. RTSS's settings aren't touched:
 * only its counter and frame limit don't show in Prism.
 */
object OverlayHooks {
    /** ProcessExtensionPointDisablePolicy, and its DisableExtensionPoints flag. */
    private const val EXTENSION_POINTS = 6
    private const val DISABLE = 1
    private const val RTSS_KEY = "SOFTWARE\\WOW6432Node\\Unwinder\\RTSS"
    private const val RTSS_MEMORY = "RTSSSharedMemoryV2"

    private interface Policies : Library {
        fun SetProcessMitigationPolicy(policy: Int, buffer: Pointer, length: SIZE_T): Boolean
        fun GetProcessMitigationPolicy(process: WinNT.HANDLE, policy: Int, buffer: Pointer, length: SIZE_T): Boolean
    }

    private val policies: Policies by lazy { Native.load("kernel32", Policies::class.java) }
    private val isWindows get() = System.getProperty("os.name").orEmpty().startsWith("Windows")

    /**
     * Call first thing in main. True when Prism now refuses hook DLLs. `-Dprism.overlayHooks=allow` leaves them in (checks).
     * Never throws: without it (an older Windows) Prism starts as before.
     */
    fun keepOut(rtssHere: () -> Boolean = ::rtssHere, refuse: () -> Boolean = ::refuse): Boolean {
        if (!isWindows || System.getProperty("prism.overlayHooks") == "allow") return false
        return runCatching { rtssHere() && refuse() }.getOrDefault(false)
    }

    /** Installed (it may be started after Prism), or running without having been installed. */
    private fun rtssHere(): Boolean = installed() || running()

    private fun installed(): Boolean =
        runCatching { Advapi32Util.registryKeyExists(WinReg.HKEY_LOCAL_MACHINE, RTSS_KEY) }.getOrDefault(false)

    /** RTSS shares its readings under a fixed name while it runs. */
    private fun running(): Boolean = runCatching {
        val shared = Kernel32.INSTANCE.OpenFileMapping(WinBase.FILE_MAP_READ, false, RTSS_MEMORY) ?: return false
        Kernel32.INSTANCE.CloseHandle(shared)
        true
    }.getOrDefault(false)

    internal fun refuse(): Boolean = policies.SetProcessMitigationPolicy(EXTENSION_POINTS, flags(DISABLE), SIZE_T(4))

    /** Whether this process refuses hook DLLs now, asked of Windows. */
    internal fun refused(): Boolean {
        val now = flags(0)
        return policies.GetProcessMitigationPolicy(Kernel32.INSTANCE.GetCurrentProcess(), EXTENSION_POINTS, now, SIZE_T(4)) &&
            now.getInt(0) and DISABLE != 0
    }

    private fun flags(value: Int) = Memory(4).apply { setInt(0, value) }
}
