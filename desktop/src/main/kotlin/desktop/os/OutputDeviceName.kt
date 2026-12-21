package desktop.os

import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Guid
import com.sun.jna.platform.win32.Ole32
import com.sun.jna.ptr.PointerByReference

/**
 * The name of the sound device Windows plays to ("Speakers (Realtek(R) Audio)"), for the line under the player's controls
 * (Settings → Player → Output device). Read from Windows' Core Audio (IMMDeviceEnumerator → the default render device's
 * friendly name) through COM vtables with JNA, read only. Null off Windows or when it can't be read. Prism plays to the
 * system's default device (desktop.player.Output), so this is where its sound goes.
 */
object OutputDeviceName {
    private val CLSID_ENUMERATOR = Guid.GUID.fromString("{BCDE0395-E52F-467C-8E3D-C4579291692E}")
    private val IID_ENUMERATOR = Guid.GUID.fromString("{A95664D2-9614-4F35-A746-DE8DB63617E6}")
    private val PKEY_FRIENDLY_NAME = Guid.GUID.fromString("{A45C254E-DF1C-4EFD-8020-67D146A850E0}")
    private const val PID_FRIENDLY_NAME = 14
    private const val CLSCTX_ALL = 0x17
    private const val VT_LPWSTR = 31

    /** Reads the name now (a few milliseconds); call it off the UI thread. */
    fun read(): String? {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows")) return null
        return runCatching { readWindows() }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun vcall(obj: Pointer, index: Int, vararg args: Any?): Int {
        val vtable = obj.getPointer(0)
        val fn = Function.getFunction(vtable.getPointer(index.toLong() * Native.POINTER_SIZE), Function.ALT_CONVENTION)
        return fn.invokeInt(arrayOf<Any?>(obj, *args))
    }

    private fun release(obj: Pointer?) { if (obj != null) vcall(obj, 2) }

    private fun readWindows(): String? {
        val init = Ole32.INSTANCE.CoInitializeEx(null, Ole32.COINIT_MULTITHREADED).toInt()
        try {
            val enumRef = PointerByReference()
            if (Ole32.INSTANCE.CoCreateInstance(CLSID_ENUMERATOR, null, CLSCTX_ALL, IID_ENUMERATOR, enumRef).toInt() < 0) return null
            val enumerator = enumRef.value
            var device: Pointer? = null
            var store: Pointer? = null
            try {
                val devRef = PointerByReference()
                // GetDefaultAudioEndpoint(eRender, eMultimedia)
                if (vcall(enumerator, 4, 0, 1, devRef) < 0) return null
                device = devRef.value
                val storeRef = PointerByReference()
                // OpenPropertyStore(STGM_READ)
                if (vcall(device, 4, 0, storeRef) < 0) return null
                store = storeRef.value
                val key = Memory(20)
                PKEY_FRIENDLY_NAME.write()
                key.write(0, PKEY_FRIENDLY_NAME.pointer.getByteArray(0, 16), 0, 16)
                key.setInt(16, PID_FRIENDLY_NAME)
                val value = Memory(24).apply { clear() }
                // IPropertyStore::GetValue
                if (vcall(store, 5, key, value) < 0) return null
                return try {
                    if (value.getShort(0).toInt() == VT_LPWSTR) value.getPointer(8)?.getWideString(0) else null
                } finally {
                    runCatching { com.sun.jna.NativeLibrary.getInstance("ole32").getFunction("PropVariantClear").invokeInt(arrayOf(value)) }
                }
            } finally {
                release(store); release(device); release(enumerator)
            }
        } finally {
            if (init == 0 || init == 1) Ole32.INSTANCE.CoUninitialize()
        }
    }
}
