package desktop.os

import com.sun.jna.Callback
import com.sun.jna.Function
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.WString
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Just enough WinRT for the media flyout, called through COM vtables with JNA (no C/C++/.NET toolchain, no native
 * library of our own). Windows only; nothing here is touched on other systems.
 */
internal object WinRt {
    const val RO_INIT_MULTITHREADED = 1
    const val S_OK = 0
    const val S_FALSE = 1
    /** Already initialized on this thread in the other apartment: usable, but not ours to uninitialize. */
    const val RPC_E_CHANGED_MODE = 0x80010106.toInt()
    const val E_NOINTERFACE = 0x80004002.toInt()

    private val combase by lazy { com.sun.jna.NativeLibrary.getInstance("combase") }
    private fun fn(name: String): Function = combase.getFunction(name)

    fun roInitialize(type: Int = RO_INIT_MULTITHREADED): Int = fn("RoInitialize").invokeInt(arrayOf(type))

    /** Balances a [roInitialize] that returned [S_OK] or [S_FALSE], on the same thread, once its COM objects are let go. */
    fun roUninitialize() { fn("RoUninitialize").invokeVoid(arrayOf()) }

    /** An HSTRING for [s] (null for ""); the caller deletes it with [deleteString]. */
    fun createString(s: String): Pointer? {
        if (s.isEmpty()) return null
        val out = PointerByReference()
        check(fn("WindowsCreateString").invokeInt(arrayOf(WString(s), s.length, out)), "WindowsCreateString")
        return out.value
    }

    fun deleteString(h: Pointer?) {
        if (h != null) fn("WindowsDeleteString").invokeInt(arrayOf(h))
    }

    fun readString(h: Pointer?): String {
        if (h == null) return ""
        val len = IntByReference()
        val buf = fn("WindowsGetStringRawBuffer").invokePointer(arrayOf(h, len)) ?: return ""
        return String(buf.getCharArray(0, len.value))
    }

    inline fun <T> withString(s: String, block: (Pointer?) -> T): T {
        val h = createString(s)
        try { return block(h) } finally { deleteString(h) }
    }

    /** The activation factory of [className], asked for [iid]. */
    fun activationFactory(className: String, iid: Guid): ComPtr = withString(className) { h ->
        val out = PointerByReference()
        check(fn("RoGetActivationFactory").invokeInt(arrayOf(h, iid.memory(), out)), "RoGetActivationFactory($className)")
        ComPtr(out.value)
    }

    /** A new instance of [className] by its default constructor (as its default interface's IInspectable). */
    fun activateInstance(className: String): ComPtr = withString(className) { h ->
        val out = PointerByReference()
        check(fn("RoActivateInstance").invokeInt(arrayOf(h, out)), "RoActivateInstance($className)")
        ComPtr(out.value)
    }

    fun check(hr: Int, what: String) {
        if (hr < 0) throw ComException(what, hr)
    }
}

internal class ComException(what: String, val hr: Int) : RuntimeException("$what failed: 0x%08X".format(hr))

/** A COM interface pointer; [call] invokes the method in vtable [slot] with `this` first. */
internal class ComPtr(val ptr: Pointer) {
    private fun method(slot: Int): Function =
        Function.getFunction(ptr.getPointer(0).getPointer(slot.toLong() * Native.POINTER_SIZE))

    fun call(slot: Int, vararg args: Any?): Int = method(slot).invokeInt(arrayOf<Any?>(ptr, *args))

    /** Calls [slot] (an HRESULT method) and throws on failure. */
    fun invoke(slot: Int, what: String, vararg args: Any?) = WinRt.check(call(slot, *args), what)

    /** Calls a getter in [slot] whose only argument is an out interface pointer. */
    fun getObject(slot: Int, what: String): ComPtr {
        val out = PointerByReference()
        invoke(slot, what, out)
        return ComPtr(out.value ?: throw ComException("$what (null)", WinRt.E_NOINTERFACE))
    }

    fun getInt(slot: Int, what: String): Int {
        val out = IntByReference()
        invoke(slot, what, out)
        return out.value
    }

    fun getString(slot: Int, what: String): String {
        val out = PointerByReference()
        invoke(slot, what, out)
        return try { WinRt.readString(out.value) } finally { WinRt.deleteString(out.value) }
    }

    fun putString(slot: Int, what: String, value: String) = WinRt.withString(value) { invoke(slot, what, it) }

    fun queryInterface(iid: Guid): ComPtr {
        val out = PointerByReference()
        WinRt.check(call(0, iid.memory(), out), "QueryInterface($iid)")
        return ComPtr(out.value)
    }

    fun release() { call(2) }

    companion object {
        /** IInspectable's own three methods follow IUnknown's three: an interface's first method is slot 6. */
        const val FIRST = 6
    }
}

/** A COM GUID: parsing, its 16 little-endian-field bytes, and WinRT's parameterized-interface ids. */
internal data class Guid(val uuid: UUID) {
    constructor(s: String) : this(UUID.fromString(s.trim('{', '}')))

    /** The GUID struct's layout: Data1..3 little-endian, Data4 as is. */
    fun bytes(): ByteArray {
        val msb = uuid.mostSignificantBits
        val lsb = uuid.leastSignificantBits
        val b = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt((msb ushr 32).toInt())
        b.putShort((msb ushr 16).toShort())
        b.putShort(msb.toShort())
        b.order(ByteOrder.BIG_ENDIAN).putLong(lsb)
        return b.array()
    }

    fun memory(): Memory = Memory(16).apply { write(0, bytes(), 0, 16) }

    override fun toString() = "{$uuid}"

    companion object {
        fun fromBytes(b: ByteArray): Guid {
            val buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
            val d1 = buf.int.toLong() and 0xFFFFFFFFL
            val d2 = buf.short.toLong() and 0xFFFF
            val d3 = buf.short.toLong() and 0xFFFF
            val lsb = buf.order(ByteOrder.BIG_ENDIAN).long
            return Guid(UUID((d1 shl 32) or (d2 shl 16) or d3, lsb))
        }

        fun read(p: Pointer): Guid = fromBytes(p.getByteArray(0, 16))

        /** WinRT's IID for a generic instance: a name-based (SHA-1, version 5) UUID of its type signature. */
        fun parameterized(signature: String): Guid {
            val ns = Guid("11f47ad5-7b73-42c0-abae-878b1e16adee")
            val nsBytes = ByteBuffer.allocate(16).putLong(ns.uuid.mostSignificantBits).putLong(ns.uuid.leastSignificantBits).array()
            val sha = MessageDigest.getInstance("SHA-1").digest(nsBytes + signature.toByteArray(Charsets.UTF_8))
            val h = sha.copyOf(16)
            h[6] = ((h[6].toInt() and 0x0F) or 0x50).toByte()
            h[8] = ((h[8].toInt() and 0x3F) or 0x80).toByte()
            val buf = ByteBuffer.wrap(h)
            return Guid(UUID(buf.long, buf.long))
        }
    }
}

/**
 * A COM object of our own that WinRT can call: a TypedEventHandler (IUnknown + Invoke). Its JNA callbacks and vtable
 * are freed by the garbage collector once it's unreachable, so every handler stays in a process-wide set until its
 * count reaches 0: Windows has let it go (after the remove_ call) and so have we ([dispose]). One whose removal
 * failed simply stays (a few hundred bytes), so Windows can never call into freed memory.
 */
internal class ComEventHandler(
    private val iid: Guid,
    private val onInvoke: (sender: Pointer?, args: Pointer?) -> Unit,
) {
    @Suppress("unused") interface QI : Callback { fun invoke(self: Pointer, riid: Pointer, ppv: Pointer): Int }
    @Suppress("unused") interface Ref : Callback { fun invoke(self: Pointer): Int }
    @Suppress("unused") interface Inv : Callback { fun invoke(self: Pointer, sender: Pointer?, args: Pointer?): Int }

    /** Ours (until [dispose]) plus Windows'. Agile: AddRef and Release come from several threads at once. */
    private val refs = AtomicInteger(1)

    init { alive.add(this) }

    private val qi = object : QI {
        override fun invoke(self: Pointer, riid: Pointer, ppv: Pointer): Int {
            val asked = Guid.read(riid)
            return if (asked == iid || asked == IID_IUNKNOWN || asked == IID_IAGILE) {
                refs.incrementAndGet()
                ppv.setPointer(0, self)
                WinRt.S_OK
            } else {
                ppv.setPointer(0, Pointer.NULL)
                WinRt.E_NOINTERFACE
            }
        }
    }
    private val addRef = object : Ref { override fun invoke(self: Pointer): Int = refs.incrementAndGet() }
    private val release = object : Ref { override fun invoke(self: Pointer): Int = drop() }
    private val inv = object : Inv {
        override fun invoke(self: Pointer, sender: Pointer?, args: Pointer?): Int {
            runCatching { onInvoke(sender, args) }.onFailure { WindowsMedia.logOnce("handler", it) }
            return WinRt.S_OK
        }
    }

    private val vtable = Memory(4L * Native.POINTER_SIZE).apply {
        setPointer(0L, com.sun.jna.CallbackReference.getFunctionPointer(qi))
        setPointer(1L * Native.POINTER_SIZE, com.sun.jna.CallbackReference.getFunctionPointer(addRef))
        setPointer(2L * Native.POINTER_SIZE, com.sun.jna.CallbackReference.getFunctionPointer(release))
        setPointer(3L * Native.POINTER_SIZE, com.sun.jna.CallbackReference.getFunctionPointer(inv))
    }

    /** The object itself: its first field points at the vtable. */
    val pointer: Memory = Memory(Native.POINTER_SIZE.toLong()).apply { setPointer(0, vtable) }

    /** Lets go of our own reference (once the event source no longer has it, or never got it). */
    fun dispose() { if (!disposed) { disposed = true; drop() } }
    @Volatile private var disposed = false

    private fun drop(): Int {
        val n = refs.decrementAndGet()
        if (n <= 0) alive.remove(this)
        return n.coerceAtLeast(0)
    }

    companion object {
        private val alive = ConcurrentHashMap.newKeySet<ComEventHandler>()
        /** Handlers that something (Windows or we) still holds (tests). */
        val liveCount: Int get() = alive.size

        val IID_IUNKNOWN = Guid("00000000-0000-0000-c000-000000000046")
        /** IAgileObject: callable from any apartment, so WinRT never marshals calls to it. */
        val IID_IAGILE = Guid("94ea2b94-e9cc-49e0-c0ff-ee64ca8f5b90")
    }
}
