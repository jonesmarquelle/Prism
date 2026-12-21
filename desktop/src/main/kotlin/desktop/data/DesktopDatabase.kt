package desktop.data

import androidx.room.Room
import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.db.PrismDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/** The database is from a newer Prism than this one: it is left exactly as it is. */
class DatabaseTooNewException(val file: File, val version: Int) :
    IOException("${file.name} is from a newer Prism (database version $version; this Prism reads up to ${PrismDatabase.VERSION}). Update Prism to open it; nothing was changed.")

/** The file isn't an SQLite database (or isn't one of Prism's). */
class NotADatabaseException(val file: File, why: String) : IOException("${file.name} isn't a Prism database: $why")

/** The steps of [DesktopDatabase.replaceWith], for tests that stop it part-way (a power cut) or make one fail. */
internal enum class ReplaceStep { CLOSED, FOLDED, KEPT, STAGED, MOVED, OPENED }

/**
 * The desktop's database: the phone's schema (version 13) in one file, `prism.db` in [DesktopPaths.dataDir]. Opened
 * once at start ([open]) and closed at exit. An older file is migrated with the phone's migrations; a newer one is
 * refused before anything opens it, so it stays as it was.
 *
 * [db] can change when a phone's library replaces this one ([replaceWith]): keep this holder, not a DAO taken from
 * [db]. [lyrics] always reaches the current one. Writes that must not be lost go through [write], and one-shot queries
 * through [read]: both wait while a library is being swapped in and then use the new one. Never hold a DAO across a
 * network call.
 */
class DesktopDatabase private constructor(val file: File, @Volatile private var room: PrismDatabase) : AutoCloseable {
    val db: PrismDatabase get() = room

    /** Writes ([write]) share it; a swap ([replaceWith]) and [close] take it alone, after the writes in progress. */
    private val gate = ReentrantReadWriteLock()
    @Volatile private var closed = false

    /**
     * The database flows may be read from: the current one, or null while a library is being swapped in and after
     * [close]. Screens read through [live], so they follow a phone's library the moment it is in place.
     */
    private val current = MutableStateFlow<PrismDatabase?>(room)
    val currentDb: StateFlow<PrismDatabase?> = current.asStateFlow()

    /**
     * [query]'s flow on the current database, started again on the new one after a swap ([replaceWith]). A flow on a
     * database that was swapped out or closed ends quietly instead of failing its screen.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun <T> live(query: (PrismDatabase) -> Flow<T>): Flow<T> = current.flatMapLatest { r ->
        if (r == null) emptyFlow() else query(r).catch { e -> if (current.value === r) throw e }
    }

    /** Tests: called at each step of [replaceWith]. */
    internal var onStep: (ReplaceStep) -> Unit = {}

    /** The lyric cache (the `lyrics` table), always on the current database; a lyric kept waits out a swap ([write]). */
    val lyrics: LyricsDao = object : LyricsDao {
        override suspend fun get(songId: String, source: String) = withContext(Dispatchers.IO) { read { it.lyrics().get(songId, source) } }
        override suspend fun allFor(songId: String) = withContext(Dispatchers.IO) { read { it.lyrics().allFor(songId) } }
        override suspend fun put(e: LyricsEntity) = withContext(Dispatchers.IO) { write { it.lyrics().put(e) } }
    }

    /** Whether it holds anything of the listener's (songs, plays, imported plays, tags, transitions, Blends, recognitions). */
    suspend fun hasLibrary(): Boolean = room.desktopLibrary().libraryRows() > 0

    /**
     * Runs [block] as one transaction on the current database: all of it is written or none. Blocking. While a library
     * is being swapped in it waits, then writes to the new database (nothing is dropped). Throws once [close]d.
     */
    fun <T> write(block: suspend (PrismDatabase) -> T): T = gate.read {
        check(!closed) { "the database is closed" }
        val r = room
        runBlocking { r.useWriterConnection { t -> t.immediateTransaction { block(r) } } }
    }

    /**
     * Runs [block] (one-shot queries) on the current database. Blocking. While a library is being swapped in it waits,
     * then reads the new one, so a swap never closes the database under a query. Throws once [close]d.
     */
    fun <T> read(block: suspend (PrismDatabase) -> T): T = gate.read {
        check(!closed) { "the database is closed" }
        val r = room
        runBlocking { block(r) }
    }

    /**
     * Puts [prepared] (a database already migrated to this version and closed, with no -wal beside it) in this one's
     * place, keeping a copy of the current file in [keepIn]. With [keepIfLibrary], nothing happens (null) when this one
     * holds a library by the time the swap starts (checked inside the swap, so a play written meanwhile counts). Returns
     * the kept copy. Blocking: writes ([write]) wait meanwhile and then go to the new database.
     *
     * Safe to cut at any point: the current file is made self-contained (its log folded in) and copied to [keepIn]
     * without being moved; the new file is staged in the same folder and put in place with one atomic rename. So the
     * folder always holds either the old database, whole, or the new one, whole.
     *
     * Before anything is touched, a scratch copy of [prepared] is opened with Room: when Room can't open a file it
     * leaves it open (its connection leaks), and Windows then refuses to delete or replace that file until Prism quits,
     * so the real file is only opened once a copy has. If it still fails after the swap, the new one is closed and the
     * old one put back from the kept copy.
     */
    private val _replaced = kotlinx.coroutines.flow.MutableStateFlow(0)
    /** Counts the swaps that went through ([replaceWith]): sync starts afresh after one (a library brought in). */
    val replaced: kotlinx.coroutines.flow.StateFlow<Int> = _replaced

    /**
     * Wraps every [replaceWith] (sync, desktop.sync.DesktopSync: it pauses around the swap and starts afresh after it,
     * before anything reads the new library). Gets the swap to run; returns what it returned.
     */
    @Volatile var aroundReplace: ((swap: () -> File?) -> File?)? = null

    fun replaceWith(prepared: File, keepIn: File, keepIfLibrary: Boolean = false): File? {
        val around = aroundReplace ?: return swapIn(prepared, keepIn, keepIfLibrary)
        return around { swapIn(prepared, keepIn, keepIfLibrary) }
    }

    private fun swapIn(prepared: File, keepIn: File, keepIfLibrary: Boolean): File? = gate.write {
        check(!closed) { "the database is closed" }
        require(prepared.isFile) { "nothing to put in place: $prepared" }
        require(!sidecar(prepared, "-wal").exists()) { "the prepared database still has a write-ahead log" }
        if (keepIfLibrary && runBlocking { hasLibrary() }) return null
        checkOpens(prepared)
        val staged = File(file.path + STAGED)
        val kept = keptName(keepIn)
        var moved = false
        current.value = null
        room.close()
        try {
            onStep(ReplaceStep.CLOSED)
            // One self-contained file: what's in the log goes into it, so it can be copied, and nothing old is left beside
            // it to be read with the new file.
            if (file.exists() && file.length() > 0) foldLog(file)
            sidecar(file, "-shm").delete()
            for (s in listOf("-wal", "-journal")) if (sidecar(file, s).exists()) throw IOException("${file.name}$s is still there")
            onStep(ReplaceStep.FOLDED)
            if (!file.exists()) throw IOException("${file.name} is missing")
            copyWhole(file, kept)
            onStep(ReplaceStep.KEPT)
            copySynced(prepared, staged)
            onStep(ReplaceStep.STAGED)
            Files.move(staged.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            moved = true
            onStep(ReplaceStep.MOVED)
            val candidate = build(file)
            try {
                forceOpen(candidate)
                onStep(ReplaceStep.OPENED)
            } catch (e: Throwable) {
                // Closed before anything else: an open handle would stop Windows from replacing the file.
                runCatching { candidate.close() }
                throw e
            }
            room = candidate
            current.value = candidate
            _replaced.value = _replaced.value + 1
            return kept
        } catch (e: Throwable) {
            runCatching { staged.delete() }
            if (moved) runCatching { restore(kept) }.onFailure { e.addSuppressed(it) }
            room = build(file).also { r -> runCatching { forceOpen(r) }.onFailure { e.addSuppressed(it) } }
            current.value = room
            throw e
        }
    }

    /**
     * A consistent copy of the whole database in [target] (one self-contained file, no log beside it), taken while Prism
     * runs: SQLite's `VACUUM INTO` reads one snapshot, so a play written meanwhile is either all in it or not at all. A
     * swap waits for it ([replaceWith]). Blocking. [target] must not exist yet.
     */
    fun snapshotTo(target: File) = gate.read {
        check(!closed) { "the database is closed" }
        require(!target.exists()) { "already there: $target" }
        target.parentFile?.mkdirs()
        runBlocking {
            room.useWriterConnection { t ->
                t.usePrepared("VACUUM INTO ?") { st ->
                    st.bindText(1, target.absolutePath)
                    st.step()
                }
            }
        }
    }

    /** Opens a copy of [file] (beside it, deleted after) with Room and closes it: throws what Room would. */
    private fun checkOpens(file: File) {
        val dir = Files.createTempDirectory(file.absoluteFile.parentFile.toPath(), "check").toFile()
        try {
            val copy = File(dir, "check.db")
            file.copyTo(copy)
            val r = build(copy)
            try {
                forceOpen(r)
            } finally {
                r.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    /** A name in [keepIn] for the copy kept before a swap: `prism-<date>-<time>.db`. */
    private fun keptName(keepIn: File): File {
        keepIn.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        return generateSequence(0) { it + 1 }.map { n -> File(keepIn, "prism-$stamp${if (n == 0) "" else "-$n"}.db") }.first { !it.exists() }
    }

    /** Puts [kept] back in [file]'s place: the failed file's log goes first (it isn't the old file's), then one rename. */
    private fun restore(kept: File) {
        for (s in SIDECARS) {
            val f = sidecar(file, s)
            if (f.exists() && !f.delete()) throw IOException("couldn't remove ${f.name} to put the old database back")
        }
        val back = File(file.path + RESTORING)
        copySynced(kept, back)
        Files.move(back.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Closes it for good, after the writes in progress; a swap can't start after this. */
    override fun close() {
        gate.write {
            if (closed) return
            closed = true
            current.value = null
            room.close()
        }
    }

    companion object {
        private val SIDECARS = listOf("-wal", "-shm", "-journal")
        private val SQLITE_MAGIC = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        /** The new file beside the old one, until one rename puts it in place. */
        private const val STAGED = ".incoming"
        /** The kept copy on its way back after a new file didn't open. */
        private const val RESTORING = ".restoring"

        /**
         * Opens [file] (made if missing), migrating an older one. Throws [DatabaseTooNewException] for a file from a
         * newer Prism and [NotADatabaseException] for something else, both before anything is written.
         */
        fun open(file: File = DesktopPaths.databaseFile): DesktopDatabase {
            // Left by a swap that was cut short: only ever copies, never the database itself.
            File(file.path + STAGED).delete()
            File(file.path + RESTORING).delete()
            checkVersion(file)
            file.parentFile?.mkdirs()
            val room = build(file)
            try {
                forceOpen(room)
            } catch (e: Throwable) {
                room.close()
                throw e
            }
            return DesktopDatabase(file, room)
        }

        /**
         * Room's own threads, never [Dispatchers.IO]'s: [read] and [write] block the thread they're called on until Room
         * answers, and callers are mostly on IO. Enough of them at once (a page asking every artist's genre) held all its
         * threads, so the answers had none to run on (W2, 1.9.0 check). A limited view of IO has threads besides IO's own.
         */
        private val databaseThreads = Dispatchers.IO.limitedParallelism(8, "prism-db")

        /** Room on the bundled SQLite, with the phone's migrations and none of its fallbacks: nothing is ever wiped. */
        internal fun build(file: File): PrismDatabase =
            Room.databaseBuilder<PrismDatabase>(name = file.absolutePath)
                .setDriver(BundledSQLiteDriver())
                .setQueryCoroutineContext(databaseThreads)
                .addMigrations(*PrismDatabase.MIGRATIONS)
                .build()

        /** Room opens (and migrates) on first use: done here, so a problem shows at start and not mid-song. */
        internal fun forceOpen(room: PrismDatabase) {
            runBlocking { room.desktopLibrary().songCount() }
        }

        /**
         * Refuses [file] when it is newer than this Prism reads, or not Prism's: not SQLite, or SQLite with tables of its
         * own but no version (another program's; Room would add its tables to it). A missing or empty file is fine.
         */
        internal fun checkVersion(file: File, work: File = DesktopPaths.workDir) {
            val v = versionOf(file, work) ?: return
            if (v > PrismDatabase.VERSION) throw DatabaseTooNewException(file, v)
            if (v == 0 && onCopy(file, work) { c -> c.prepare("SELECT COUNT(*) FROM sqlite_master").use { it.step(); it.getLong(0) } } > 0) {
                throw NotADatabaseException(file, "it holds another program's tables")
            }
        }

        /**
         * The schema version of [file] (SQLite's user_version), without changing it; null when there's no file yet. Read
         * from the header, or, when a write-ahead log beside it may hold a newer one, from a copy of both in [work].
         */
        fun versionOf(file: File, work: File = DesktopPaths.workDir): Int? {
            if (!file.exists() || file.length() == 0L) return null
            if (file.length() < 100) throw NotADatabaseException(file, "too short")
            val header = ByteArray(100)
            RandomAccessFile(file, "r").use { it.readFully(header) }
            if (!header.copyOfRange(0, 16).contentEquals(SQLITE_MAGIC)) throw NotADatabaseException(file, "not an SQLite file")
            val wal = sidecar(file, "-wal")
            if (!wal.exists() || wal.length() == 0L) {
                return ((header[60].toInt() and 0xff) shl 24) or ((header[61].toInt() and 0xff) shl 16) or
                    ((header[62].toInt() and 0xff) shl 8) or (header[63].toInt() and 0xff)
            }
            return onCopy(file, work) { c -> c.prepare("PRAGMA user_version").use { s -> if (s.step()) s.getLong(0).toInt() else 0 } }
        }

        /**
         * Runs [read] on a copy of [file] and its log, made in a folder of its own in [work] and deleted after, so SQLite
         * folding the log in or making its index never touches the file itself.
         */
        private fun <T> onCopy(file: File, work: File, read: (SQLiteConnection) -> T): T {
            work.mkdirs()
            val dir = Files.createTempDirectory(work.toPath(), "check").toFile()
            try {
                val copy = File(dir, "check.db")
                file.copyTo(copy)
                sidecar(file, "-wal").takeIf { it.exists() }?.copyTo(sidecar(copy, "-wal"))
                val c = BundledSQLiteDriver().open(copy.absolutePath)
                try {
                    return read(c)
                } finally {
                    c.close()
                }
            } finally {
                dir.deleteRecursively()
            }
        }

        /** Folds [file]'s write-ahead log into it and leaves it in rollback-journal mode, one self-contained file. */
        internal fun foldLog(file: File) {
            val c = BundledSQLiteDriver().open(file.absolutePath)
            try {
                c.execSQL("PRAGMA wal_checkpoint(TRUNCATE)")
                c.prepare("PRAGMA journal_mode=DELETE").use { it.step() }
            } finally {
                c.close()
            }
        }

        internal fun sidecar(file: File, suffix: String) = File(file.path + suffix)

        /** Copies [from] to [to] and makes sure it is on the disk (not only in Windows' cache) before returning. */
        private fun copySynced(from: File, to: File) {
            to.parentFile?.mkdirs()
            from.inputStream().use { input ->
                FileOutputStream(to).use { out ->
                    input.copyTo(out, 1 shl 16)
                    out.fd.sync()
                }
            }
        }

        /** Copies [from] to [to] under a temporary name, renamed when whole: [to] is never half a file. */
        private fun copyWhole(from: File, to: File) {
            val part = File(to.path + ".part")
            copySynced(from, part)
            Files.move(part.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
