package com.prism.music.sync

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/**
 * Where a [SyncStore] keeps its data: one snapshot and one append-only log after it. The phone and the desktop each give
 * it a folder ([FileSyncStorage]); tests use [MemorySyncStorage].
 *
 * What the store relies on:
 * - [writeSnapshot] replaces the snapshot whole or not at all (a temporary file, then a rename).
 * - [appendLog] adds bytes at the end and returns only once they are on disk (synced). A write cut short may leave a
 *   torn tail: the store finds it by its length and checksum and drops it, never misreads it.
 * - [clearLog] empties the log; it runs only after a snapshot that holds everything in it was written. If
 *   [writeSnapshot] throws, the log is kept as it is.
 * - If [appendLog] throws, the store writes nothing more to the log until it has written a new snapshot and cleared the
 *   log, so a frame that may be half written is never followed by another.
 */
interface SyncStorage {
    /** The last snapshot, or null when there is none yet. */
    fun readSnapshot(): ByteArray?

    /** Replaces the snapshot atomically. */
    fun writeSnapshot(bytes: ByteArray)

    /** The whole log (empty when there is none). */
    fun readLog(): ByteArray

    /** Appends to the log, durably. */
    fun appendLog(bytes: ByteArray)

    /** Empties the log. */
    fun clearLog()

    /**
     * Replaces the snapshot atomically, written by [write] as a stream (no single string of the whole store). The
     * default collects the bytes and calls [writeSnapshot]; [FileSyncStorage] streams to its file.
     */
    fun writeSnapshotStream(write: (OutputStream) -> Unit) {
        val out = ByteArrayOutputStream()
        write(out)
        writeSnapshot(out.toByteArray())
    }

    /** The snapshot as a stream, or null when there is none yet. The default wraps [readSnapshot]. */
    fun openSnapshot(): InputStream? = readSnapshot()?.inputStream()

    /** A small flag kept beside the store between starts ([name]: letters and '_'), set or not. */
    fun flag(name: String): Boolean = false

    /** Sets or clears [flag] [name]. */
    fun setFlag(name: String, on: Boolean) {}
}

/** A [SyncStorage] in memory, for tests. [cutLog] stands in for a write cut short. */
class MemorySyncStorage : SyncStorage {
    @Volatile var snapshot: ByteArray? = null
    private val log = ByteArrayOutputStream()
    private val flags = HashSet<String>()

    @Synchronized override fun flag(name: String): Boolean = name in flags
    @Synchronized override fun setFlag(name: String, on: Boolean) { if (on) flags += name else flags -= name }

    @Synchronized override fun readSnapshot(): ByteArray? = snapshot?.copyOf()
    @Synchronized override fun writeSnapshot(bytes: ByteArray) { snapshot = bytes.copyOf() }
    @Synchronized override fun readLog(): ByteArray = log.toByteArray()
    @Synchronized override fun appendLog(bytes: ByteArray) { log.write(bytes) }
    @Synchronized override fun clearLog() { log.reset() }

    /** Drops the log's last [bytes] bytes, as a power cut in the middle of a write would. */
    @Synchronized fun cutLog(bytes: Int) {
        val all = log.toByteArray()
        log.reset()
        log.write(all, 0, (all.size - bytes).coerceAtLeast(0))
    }

    /** The log's size in bytes. */
    @Synchronized fun logSize(): Int = log.size()
}

/**
 * A [SyncStorage] in [dir]: `sync.snapshot` (written through `sync.snapshot.tmp` and a rename) and `sync.log`. The
 * folder is the app's own (the phone's `files/sync`, the desktop's `<data>\sync`); it is made when missing.
 */
class FileSyncStorage(private val dir: File) : SyncStorage {
    private val snapshot = File(dir, "sync.snapshot")
    private val tmp = File(dir, "sync.snapshot.tmp")
    private val log = File(dir, "sync.log")

    @Synchronized override fun flag(name: String): Boolean = File(dir, "$name.flag").isFile
    @Synchronized override fun setFlag(name: String, on: Boolean) {
        val f = File(dir, "$name.flag")
        if (on) { dir.mkdirs(); if (!f.isFile) f.writeText("1") } else f.delete()
    }

    @Synchronized override fun readSnapshot(): ByteArray? = if (snapshot.isFile) snapshot.readBytes() else null

    @Synchronized override fun openSnapshot(): InputStream? = if (snapshot.isFile) snapshot.inputStream().buffered() else null

    @Synchronized override fun writeSnapshotStream(write: (OutputStream) -> Unit) {
        dir.mkdirs()
        FileOutputStream(tmp).use { f ->
            val buffered = f.buffered(256 * 1024)
            write(buffered)
            buffered.flush()
            f.fd.sync()
        }
        Files.move(tmp.toPath(), snapshot.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        syncDir()
    }

    @Synchronized override fun writeSnapshot(bytes: ByteArray) {
        dir.mkdirs()
        FileOutputStream(tmp).use { it.write(bytes); it.fd.sync() }
        Files.move(tmp.toPath(), snapshot.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        syncDir()
    }

    /**
     * Makes the rename itself durable before the log may be cleared: the folder is synced where the system allows it
     * (Linux and Android). Windows can't open a folder for that; its rename (MoveFileEx) is written through already.
     */
    private fun syncDir() {
        runCatching { java.nio.channels.FileChannel.open(dir.toPath(), java.nio.file.StandardOpenOption.READ).use { it.force(true) } }
    }

    @Synchronized override fun readLog(): ByteArray = if (log.isFile) log.readBytes() else ByteArray(0)

    @Synchronized override fun appendLog(bytes: ByteArray) {
        dir.mkdirs()
        FileOutputStream(log, true).use { it.write(bytes); it.fd.sync() }
    }

    @Synchronized override fun clearLog() {
        if (log.isFile) FileOutputStream(log, false).use { it.fd.sync() }
    }
}

/**
 * The log's frames: `[length: 4 bytes][CRC-32 of the payload: 4 bytes][payload]`, big-endian. [read] returns every whole
 * frame and where the good part ends; a frame cut short or with a wrong checksum ends the read (it and anything after it
 * are dropped).
 */
object Frames {
    private const val HEADER = 8
    /** No frame is bigger than this (a sanity bound: a length past it is a torn or garbled header). */
    const val MAX_FRAME = 64 * 1024 * 1024

    fun encode(payload: ByteArray): ByteArray {
        require(payload.size <= MAX_FRAME) { "frame too big: ${payload.size}" }
        val crc = CRC32().apply { update(payload) }.value
        return ByteBuffer.allocate(HEADER + payload.size).putInt(payload.size).putInt(crc.toInt()).put(payload).array()
    }

    /** The whole frames' payloads, and the length of the good part ([Read.goodBytes] < size when a tail was dropped). */
    fun read(bytes: ByteArray): Read {
        val out = ArrayList<ByteArray>()
        var pos = 0
        while (pos < bytes.size) {
            if (bytes.size - pos < HEADER) break
            val buf = ByteBuffer.wrap(bytes, pos, HEADER)
            val len = buf.int
            val crc = buf.int
            if (len < 0 || len > MAX_FRAME || bytes.size - pos - HEADER < len) break
            val payload = bytes.copyOfRange(pos + HEADER, pos + HEADER + len)
            if (CRC32().apply { update(payload) }.value.toInt() != crc) break
            out += payload
            pos += HEADER + len
        }
        return Read(out, pos, bytes.size)
    }

    class Read(val payloads: List<ByteArray>, val goodBytes: Int, val totalBytes: Int) {
        val torn: Boolean get() = goodBytes < totalBytes
    }
}

/** The store's data can't be read (a snapshot from a newer Prism, or another device's). Nothing was changed. */
class SyncStoreException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A local write that would take the sync store past [SyncLimits.maxStoreBytes]: nothing was written. [SyncEngine.scan]
 * holds such rows back ([SyncEngine.quarantinedItems]) until there's room.
 */
class SyncStoreFullException(message: String) : IllegalStateException(message)
