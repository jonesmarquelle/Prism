package desktop.data.backup

import com.prism.music.R
import com.prism.music.data.db.PrismDatabase
import com.prism.music.tr
import desktop.data.DesktopDatabase
import desktop.data.DesktopPaths
import desktop.data.NotADatabaseException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/** The parts a phone backup can hold (the phone's data/Backup.kt BackupPart, by name). */
enum class BackupPart { SETTINGS, LIBRARY, HISTORY, ACCOUNTS, DOWNLOADS }

/** A backup that can't be read, in words for the listener (the phone's own messages where it has them). */
class PhoneBackupException(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A phone's backup file (data/Backup.kt: a zip with `prism-backup.json` first, `settings.json`, and the app's own
 * folders, the database as `databases/prism.db` with its -wal/-shm). [read] checks it and unpacks only what the desktop
 * uses into a folder of its own; [close] deletes that folder.
 *
 * The zip is never trusted: only the few entries named here are read, each by its exact name and never as a path, each
 * held to a size limit however big it says it is ([Limits]). A zip with two copies of one of them is refused (the
 * phone's reader would take the last, this one another), and so is one whose data doesn't unpack.
 */
class PhoneBackup private constructor(
    val manifest: Manifest,
    /** The parts it holds (every part but Downloads, unless it has them, for a backup from before 1.7.8). */
    val parts: Set<BackupPart>,
    /**
     * Its settings as plain values (Boolean, Int, Long, Float, Double, String, Set<String>), by the phone's key names.
     * Holds the sign-in keys only when the backup has [BackupPart.ACCOUNTS].
     */
    val settings: Map<String, Any>,
    /** The database files unpacked, or null when it has none (no listening history in it). */
    val database: DatabaseFiles?,
    private val workDir: File,
) : AutoCloseable {

    /** What's written first in every backup (the phone's BackupManifest; its download list isn't read). */
    @Serializable
    data class Manifest(
        val format: Int = 1,
        val app: String = "",
        val versionCode: Int = 0,
        val versionName: String = "",
        val createdAt: Long = 0,
        val withDownloads: Boolean = false,
        val parts: List<String>? = null,
        val bring: Boolean = false,
    )

    /**
     * The phone's `prism.db` and, when it was in the backup, its write-ahead log (its shared-memory index isn't needed:
     * SQLite builds it again).
     */
    class DatabaseFiles(val db: File, val wal: File?)

    /** How big each entry may be once unpacked. */
    data class Limits(
        val manifest: Long = 32L shl 20,
        val settings: Long = 16L shl 20,
        val database: Long = 4L shl 30,
        val wal: Long = 1L shl 30,
    )

    override fun close() {
        workDir.deleteRecursively()
    }

    companion object {
        /** The newest backup format this reads (the phone's Backup.FORMAT). */
        const val FORMAT = 2
        const val MANIFEST = "prism-backup.json"
        const val SETTINGS_ENTRY = "settings.json"
        const val DB_ENTRY = "databases/prism.db"
        const val WAL_ENTRY = "$DB_ENTRY-wal"

        /** The entries read: each must be there at most once. */
        private val READ = setOf(MANIFEST, SETTINGS_ENTRY, DB_ENTRY, WAL_ENTRY)

        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        /**
         * Reads the backup at [zip], unpacking into a new folder inside [workRoot]. Throws [PhoneBackupException] when
         * it isn't one of Prism's, is from a newer Prism, or holds an entry too big to be real. [withDatabase] false leaves
         * the database packed (a sign-in reads only the settings).
         */
        fun read(zip: File, workRoot: File = DesktopPaths.workDir, limits: Limits = Limits(), withDatabase: Boolean = true): PhoneBackup {
            val zf = try {
                ZipFile(zip)
            } catch (e: ZipException) {
                throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), e)
            } catch (e: IOException) {
                throw PhoneBackupException(tr(R.string.couldn_t_open_that_file), e)
            }
            val work = try {
                workRoot.mkdirs()
                Files.createTempDirectory(workRoot.toPath(), "backup").toFile()
            } catch (e: Throwable) {
                zf.close()
                throw e
            }
            try {
                zf.use { z ->
                    val names = z.entries().asSequence().map { it.name }.filter { it in READ }.toList()
                    if (names.size != names.toSet().size) throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2))
                    val manifestText = z.entry(MANIFEST)?.let { z.readText(it, limits.manifest) }
                        ?: throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2))
                    val m = runCatching { json.decodeFromString(Manifest.serializer(), manifestText) }
                        .getOrElse { throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), it) }
                    // Prism's when its manifest names an app (any of Prism's ids); a "Bring your Prism" bundle isn't a backup.
                    if (m.app.isBlank() || m.bring) throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2))
                    if (m.format > FORMAT) throw PhoneBackupException(tr(R.string.that_backup_is_from_a_newer))
                    val parts = m.parts?.mapNotNull { n -> BackupPart.entries.firstOrNull { it.name == n } }?.toSet()
                        ?: (BackupPart.entries.toSet() - if (m.withDownloads) emptySet() else setOf(BackupPart.DOWNLOADS))
                    val settings = z.entry(SETTINGS_ENTRY)?.let { e ->
                        val text = z.readText(e, limits.settings)
                        val raw = runCatching { json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), text) }
                            .getOrElse { throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), it) }
                        raw.mapNotNull { (k, v) -> decodeValue(v)?.let { k to it } }.toMap()
                    }.orEmpty()
                    val database = z.entry(DB_ENTRY)?.takeIf { withDatabase }?.let { e ->
                        val dbDir = File(work, "databases").apply { mkdirs() }
                        val db = File(dbDir, "prism.db").also { z.unpack(e, it, limits.database) }
                        val wal = z.entry(WAL_ENTRY)?.let { z.unpack(it, File(dbDir, "prism.db-wal"), limits.wal) }
                        DatabaseFiles(db, wal)
                    }
                    return PhoneBackup(m, parts, settings, database, work)
                }
            } catch (e: Throwable) {
                work.deleteRecursively()
                throw e
            }
        }

        /**
         * A setting as the phone's BackupValue tags it ("b:true", "i:3", "l:…", "f:0.5", "d:…", "s:…", "S:[…]") turned
         * into its plain value; null for a kind it doesn't know or text that doesn't read as its kind.
         */
        fun decodeValue(tagged: String): Any? {
            val kind = tagged.substringBefore(':', "")
            val text = tagged.substringAfter(':', "")
            return runCatching {
                when (kind) {
                    "b" -> text.toBooleanStrict()
                    "i" -> text.toInt()
                    "l" -> text.toLong()
                    "f" -> text.toFloat()
                    "d" -> text.toDouble()
                    "s" -> text
                    "S" -> Json.decodeFromString(ListSerializer(String.serializer()), text).toSet()
                    else -> null
                }
            }.getOrNull()
        }

        /** An entry by its exact name, a file (not a folder). */
        private fun ZipFile.entry(name: String): ZipEntry? = getEntry(name)?.takeIf { !it.isDirectory && it.name == name }

        private fun ZipFile.readText(e: ZipEntry, max: Long): String {
            val out = java.io.ByteArrayOutputStream()
            entryStream(e).use { copyLimited(it, out, max, e.name) }
            return out.toString(Charsets.UTF_8)
        }

        private fun ZipFile.unpack(e: ZipEntry, to: File, max: Long): File {
            to.outputStream().buffered().use { out -> entryStream(e).use { copyLimited(it, out, max, e.name) } }
            return to
        }

        /** An entry's data; a zip that can't give it (an unknown method, a broken header) isn't a backup to read. */
        private fun ZipFile.entryStream(e: ZipEntry): InputStream = try {
            getInputStream(e)
        } catch (x: IOException) {
            throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), x)
        }

        /**
         * Copies at most [max] bytes, whatever the entry claims; more than that and the backup is refused. Data that
         * doesn't unpack (broken compression) is refused in the same words; trouble writing is the desktop's and is left as it is.
         */
        private fun copyLimited(input: InputStream, out: java.io.OutputStream, max: Long, name: String) {
            val buf = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = try {
                    input.read(buf)
                } catch (x: IOException) {
                    throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), x)
                }
                if (n < 0) break
                total += n
                if (total > max) throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), IOException("$name is over $max bytes"))
                out.write(buf, 0, n)
            }
        }
    }
}

/** What bringing a phone's library in did. */
sealed interface LibraryImport {
    /** The phone's database is the desktop's now. [keptCopy]: where the desktop's own file was put first. */
    data class Imported(val fromVersion: Int, val songs: Int, val plays: Int, val keptCopy: File) : LibraryImport

    /** The desktop already has a library of its own: nothing was changed (ask, then call again with replace = true). */
    data object DesktopHasLibrary : LibraryImport

    /** The backup holds no database (it was made without "Listening history"). */
    data object NoLibraryInBackup : LibraryImport
}

/**
 * Puts [backup]'s database in place of [into]'s: an older one is migrated to this version first, on a copy, and only a
 * copy that opened and checked out replaces anything. Refused, with nothing changed, when the desktop already has a
 * library and [replace] is false (checked again inside the swap, so plays written during the migration count). The
 * desktop's file is kept in [keepIn] before it's replaced. Blocking (file work and a migration): call it off the UI
 * thread. Throws [PhoneBackupException] when the backup's database is from a newer Prism or isn't Prism's (SQLite's own
 * errors about it included).
 */
fun importLibrary(backup: PhoneBackup, into: DesktopDatabase, replace: Boolean = false, keepIn: File = DesktopPaths.keptDir): LibraryImport {
    val files = backup.database ?: return LibraryImport.NoLibraryInBackup
    if (!replace && runBlocking { into.hasLibrary() }) return LibraryImport.DesktopHasLibrary
    val dir = Files.createTempDirectory(files.db.parentFile.toPath(), "prepare").toFile()
    try {
        // A copy of the phone's file and its log (not its shared-memory index, which SQLite builds again).
        val copy = File(dir, "prism.db")
        files.db.copyTo(copy)
        files.wal?.copyTo(DesktopDatabase.sidecar(copy, "-wal"))
        val (version, counts) = try {
            prepare(copy, dir)
        } catch (e: PhoneBackupException) {
            throw e
        } catch (e: Exception) {
            // SQLite or Room on the backup's file (broken pages, a log that won't fold): the phone's file, not the desktop.
            throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), e)
        }
        val kept = into.replaceWith(copy, keepIn, keepIfLibrary = !replace) ?: return LibraryImport.DesktopHasLibrary
        return LibraryImport.Imported(version, counts.first, counts.second, kept)
    } finally {
        dir.deleteRecursively()
    }
}

/**
 * Gets [copy] of the phone's database ready: its version checked, migrated (and checked by Room against this schema),
 * then made one self-contained file. Returns the version it was and its (songs, plays).
 */
private fun prepare(copy: File, work: File): Pair<Int, Pair<Int, Int>> {
    val version = try {
        DesktopDatabase.versionOf(copy, work) ?: throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2))
    } catch (e: NotADatabaseException) {
        throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), e)
    }
    if (version > PrismDatabase.VERSION) throw PhoneBackupException(tr(R.string.that_backup_is_from_a_newer))
    // Version 0 is nobody's Prism database: Room never gets to open it (it would make one of it).
    if (version < 1) throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2))
    val counts = DesktopDatabase.build(copy).let { room ->
        try {
            DesktopDatabase.forceOpen(room)
            runBlocking { room.desktopLibrary().songCount() to room.desktopLibrary().playCount() }
        } finally {
            room.close()
        }
    }
    DesktopDatabase.foldLog(copy)
    DesktopDatabase.sidecar(copy, "-shm").delete()
    return version to counts
}
