package desktop.data.backup

import com.prism.music.R
import com.prism.music.data.db.PrismDatabase
import com.prism.music.tr
import desktop.data.DesktopDatabase
import desktop.data.NotADatabaseException
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Restoring a backup (the phone's or the desktop's own, [DesktopBackup]) on this computer, the phone's way: the backup
 * is checked and unpacked first, then put in place at the next start ([PendingRestore]), before anything opens the
 * files it replaces. Only the parts it holds are replaced; the rest stay as they are.
 *
 * [stage] never touches the live data: it reads every entry it takes in full (so a damaged or cut-short zip is refused
 * before anything is written), unpacks into a folder of its own, gets the database ready (migrated and checked on a
 * copy), and only once all of that worked renames the folder to [PENDING], which is what the next start looks for.
 */
object BackupRestore {
    /** A restore checked and ready, put in place at the next start. */
    const val PENDING = "restore_pending"
    private const val INCOMING = "restore_pending.incoming"
    const val STAGED_MANIFEST = "restore.json"

    /** How much may be taken out of a backup. */
    data class Limits(
        val manifest: Long = 32L shl 20,
        val settings: Long = 16L shl 20,
        val database: Long = 4L shl 30,
        val wal: Long = 1L shl 30,
        val file: Long = 512L shl 20,
        val total: Long = 8L shl 30,
    )

    /** What a staged restore holds ([PendingRestore] reads it). */
    @Serializable
    data class Staged(
        val parts: List<String>,
        /** Made on this computer (the desktop's own copies are in it), not a phone. */
        val desktopMade: Boolean,
        /** The backup holds a database (Listening history): it is `db/prism.db`, ready. */
        val database: Boolean,
        /** The backup holds the sign-in's part: `settings.json`'s account values put the sign-in in place (or none: signed out). */
        val accounts: Boolean,
        val createdAt: Long = 0,
        val versionName: String = "",
    ) {
        val partSet: Set<BackupPart> get() = parts.mapNotNull { n -> BackupPart.entries.firstOrNull { it.name == n } }.toSet()
    }

    /** The parts the backup at [zip] holds that this computer restores (Downloads stay on the phone); throws when it isn't one. */
    fun partsOf(zip: File): Set<BackupPart> {
        val z = try {
            ZipFile(zip)
        } catch (e: IOException) {
            throw refused(e)
        }
        return z.use { readManifest(it, Limits()).second - BackupPart.DOWNLOADS }
    }

    /**
     * Checks [zip] and stages it in [dataDir] for the next start. Throws [PhoneBackupException] in the listener's words
     * when it isn't a backup Prism can restore (not one, from a newer Prism, damaged); nothing of the live data is
     * changed either way. A restore staged before and not yet put in place is replaced.
     */
    fun stage(zip: File, dataDir: File, limits: Limits = Limits()): Staged {
        val incoming = File(dataDir, INCOMING)
        incoming.deleteRecursively()
        try {
            val staged = unpack(zip, incoming, limits)
            val pending = File(dataDir, PENDING)
            pending.deleteRecursively()
            if (pending.exists()) throw IOException("couldn't clear the restore waiting before")
            Files.move(incoming.toPath(), pending.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return staged
        } catch (e: Throwable) {
            incoming.deleteRecursively()
            throw e
        }
    }

    /** Whether a restore is waiting for the next start. */
    fun isPending(dataDir: File): Boolean = File(File(dataDir, PENDING), STAGED_MANIFEST).isFile

    private fun unpack(zip: File, into: File, limits: Limits): Staged {
        val zf = try {
            ZipFile(zip)
        } catch (e: ZipException) {
            throw PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), e)
        } catch (e: IOException) {
            throw PhoneBackupException(tr(R.string.couldn_t_open_that_file), e)
        }
        zf.use { z ->
            val (manifest, holds) = readManifest(z, limits)
            val parts = holds - BackupPart.DOWNLOADS
            val desktopMade = manifest.app == DesktopBackup.APP
            // What's taken, by name; anything else in the zip is passed over unread (the phone does the same).
            val taken = z.entries().asSequence().filter { !it.isDirectory && takes(it.name, parts) }.toList()
            val names = taken.map { it.name }
            if (names.size != names.toSet().size) throw refused()
            val zipDir = File(into, "zip").apply { mkdirs() }
            var total = 0L
            for (e in taken) {
                val max = when (e.name) {
                    PhoneBackup.SETTINGS_ENTRY -> limits.settings
                    PhoneBackup.DB_ENTRY -> limits.database
                    PhoneBackup.WAL_ENTRY -> limits.wal
                    else -> limits.file
                }
                val target = safeFile(zipDir, e.name) ?: continue
                target.parentFile.mkdirs()
                total += z.unpack(e, target, max, limits.total - total)
            }
            val staged = Staged(
                parts = BackupPart.entries.filter { it in parts }.map { it.name },
                desktopMade = desktopMade,
                database = BackupPart.HISTORY in parts && File(zipDir, PhoneBackup.DB_ENTRY).isFile,
                accounts = BackupPart.ACCOUNTS in parts,
                createdAt = manifest.createdAt, versionName = manifest.versionName.take(40),
            )
            build(zipDir, into, staged)
            zipDir.deleteRecursively()
            File(into, STAGED_MANIFEST).writeText(JSON.encodeToString(Staged.serializer(), staged))
            return staged
        }
    }

    /**
     * The staged restore, from the unpacked [zipDir], in [into]: `settings.json` (checked), `db/prism.db` (migrated to
     * this version and checked), `library/` (tags and transitions, checked), `prefs/<folder>/<name>.json` (the desktop's
     * preference files of the parts), `own/` (the desktop's own files) and `phone/` (what the desktop keeps for the phone).
     */
    private fun build(zipDir: File, into: File, staged: Staged) {
        val parts = staged.partSet
        File(zipDir, PhoneBackup.SETTINGS_ENTRY).takeIf { it.isFile }?.let { f ->
            runCatching { JSON.decodeFromString(VALUES, f.readText()) }.getOrElse { throw refused(it) }
            f.copyTo(File(into, PhoneBackup.SETTINGS_ENTRY))
        }
        if (staged.database) {
            val dir = File(into, "db").apply { mkdirs() }
            val db = File(dir, "prism.db")
            File(zipDir, PhoneBackup.DB_ENTRY).copyTo(db)
            File(zipDir, PhoneBackup.WAL_ENTRY).takeIf { it.isFile }?.copyTo(DesktopDatabase.sidecar(db, "-wal"))
            prepareDatabase(db, dir)
        }
        if (BackupPart.LIBRARY in parts) {
            val lib = File(into, "library").apply { mkdirs() }
            File(zipDir, BackupLibrary.TAGS_ENTRY).takeIf { it.isFile }?.let { f ->
                runCatching { BackupLibrary.tags(f.readText()) }.getOrElse { throw refused(it) }
                f.copyTo(File(lib, "tags.json"))
            }
            File(zipDir, BackupLibrary.TRANSITIONS_ENTRY).takeIf { it.isFile }?.let { f ->
                runCatching { BackupLibrary.transitions(f.readText()) }.getOrElse { throw refused(it) }
                f.copyTo(File(lib, "transitions.json"))
            }
        }
        // The desktop's preference files: its own copies when the backup was made here, else read from the phone's.
        val prefs = File(into, "prefs")
        val fromDesktop = HashSet<String>()
        File(zipDir, DesktopBackup.DESKTOP).takeIf { it.isDirectory }?.let { d ->
            for (dir in DesktopParts.PREFS_DIRS) File(d, dir).listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".json") }.forEach { f ->
                val name = f.name.removeSuffix(".json")
                if (PhoneParts.prefsPart(name) !in parts) return@forEach
                runCatching { JSON.decodeFromString(VALUES, f.readText()) }.getOrElse { throw refused(it) }
                File(prefs, "$dir/${f.name}").also { it.parentFile.mkdirs(); f.copyTo(it) }
                fromDesktop += name
            }
        }
        val sharedPrefs = File(zipDir, PhoneParts.SHARED_PREFS.removeSuffix("/"))
        sharedPrefs.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".xml") }.forEach { f ->
            val name = f.name.removeSuffix(".xml")
            val home = DesktopParts.PREFS_HOME[name]
            if (home == null) {
                // Not one the desktop keeps itself: kept as it came, for the phone.
                File(into, "phone/${PhoneParts.SHARED_PREFS}${f.name}").also { it.parentFile.mkdirs(); f.copyTo(it) }
            } else if (name !in fromDesktop) {
                val values = runCatching { f.inputStream().use { AndroidPrefs.read(it) } }.getOrElse { throw refused(it) }
                File(prefs, "$home/$name.json").also { it.parentFile.mkdirs(); it.writeText(JSON.encodeToString(VALUES, AndroidPrefs.toDesktop(values))) }
            }
        }
        // The phone's files: kept as they came (the library's tags and transitions went into the database above).
        val files = File(zipDir, PhoneParts.FILES_DIR.removeSuffix("/"))
        if (files.isDirectory) files.walkTopDown().filter { it.isFile }.forEach { f ->
            val rel = PhoneParts.FILES_DIR + f.relativeTo(files).invariantSeparatorsPath
            if (rel == BackupLibrary.TAGS_ENTRY || rel == BackupLibrary.TRANSITIONS_ENTRY) return@forEach
            File(into, "phone/$rel").also { it.parentFile.mkdirs(); f.copyTo(it) }
        }
        // The desktop's own files (screen-background photos, its equalizer's headphone list, songs' loudness).
        if (staged.desktopMade) for ((name, p) in DesktopParts.OWN) {
            if (p !in parts) continue
            val from = File(zipDir, "${DesktopBackup.DESKTOP}/$name")
            if (from.exists()) from.copyRecursively(File(into, "own/$name"))
        }
    }

    /**
     * Gets the backup's database ready in place: its version checked (a newer Prism's or another program's is refused),
     * migrated to this version and opened by Room once (so it will open at the next start), then made one self-contained file.
     */
    private fun prepareDatabase(db: File, work: File) {
        try {
            val version = try {
                DesktopDatabase.versionOf(db, work) ?: throw refused()
            } catch (e: NotADatabaseException) {
                throw refused(e)
            }
            if (version > PrismDatabase.VERSION) throw PhoneBackupException(tr(R.string.that_backup_is_from_a_newer))
            if (version < 1) throw refused()
            val room = DesktopDatabase.build(db)
            try {
                DesktopDatabase.forceOpen(room)
            } finally {
                room.close()
            }
            DesktopDatabase.foldLog(db)
            DesktopDatabase.sidecar(db, "-shm").delete()
        } catch (e: PhoneBackupException) {
            throw e
        } catch (e: Exception) {
            // SQLite or Room on the backup's file: the backup's trouble, not the desktop's.
            throw refused(e)
        }
    }

    /** The manifest and the parts it says the backup holds; refused when it isn't a backup Prism can restore. */
    private fun readManifest(z: ZipFile, limits: Limits): Pair<PhoneBackup.Manifest, Set<BackupPart>> {
        val manifests = z.entries().asSequence().filter { it.name == PhoneBackup.MANIFEST }.toList()
        if (manifests.size != 1 || manifests[0].isDirectory) throw refused()
        val text = java.io.ByteArrayOutputStream().also { out -> z.entryStream(manifests[0]).use { copyLimited(it, out, limits.manifest) } }.toString(Charsets.UTF_8)
        val m = runCatching { JSON.decodeFromString(PhoneBackup.Manifest.serializer(), text) }.getOrElse { throw refused(it) }
        if (m.app.isBlank() || m.bring) throw refused()
        if (m.format > PhoneBackup.FORMAT) throw PhoneBackupException(tr(R.string.that_backup_is_from_a_newer))
        val parts = m.parts?.mapNotNull { n -> BackupPart.entries.firstOrNull { it.name == n } }?.toSet()
            ?: (BackupPart.entries.toSet() - if (m.withDownloads) emptySet() else setOf(BackupPart.DOWNLOADS))
        return m to parts
    }

    /** Whether the entry [name] is one the restore of [parts] takes. */
    internal fun takes(name: String, parts: Set<BackupPart>): Boolean {
        if (!safeName(name)) return false
        return when {
            name == PhoneBackup.MANIFEST -> false
            name == PhoneBackup.SETTINGS_ENTRY -> BackupPart.SETTINGS in parts || BackupPart.ACCOUNTS in parts
            name == PhoneBackup.DB_ENTRY || name == PhoneBackup.WAL_ENTRY -> BackupPart.HISTORY in parts
            name.startsWith("${DesktopBackup.DESKTOP}/") -> {
                val rest = name.removePrefix("${DesktopBackup.DESKTOP}/")
                val top = rest.substringBefore('/')
                when {
                    top in DesktopParts.PREFS_DIRS -> rest.count { it == '/' } == 1 && rest.endsWith(".json") &&
                        PhoneParts.prefsPart(rest.substringAfter('/').removeSuffix(".json")) in parts
                    else -> DesktopParts.OWN[top]?.let { it in parts } == true
                }
            }
            name.startsWith(PhoneParts.SHARED_PREFS) -> name.count { it == '/' } == 1 && name.endsWith(".xml") && keeps(PhoneParts.partOf(name), parts)
            name.startsWith(PhoneParts.FILES_DIR) -> keeps(PhoneParts.partOf(name), parts)
            else -> false
        }
    }

    /**
     * Whether a phone file of [part] is taken. Never Downloads (the audio stays on the phone) and never the Accounts
     * part's files: those are the Last.fm, Spotify and Prism Account connections, keys to those accounts, which the
     * computer would have to keep in plain files. Only the YouTube Music sign-in comes over (sealed, from `settings.json`);
     * the others are connected again on the computer.
     */
    private fun keeps(part: BackupPart?, parts: Set<BackupPart>) =
        part != null && part != BackupPart.DOWNLOADS && part != BackupPart.ACCOUNTS && part in parts

    /** A plain relative path: no climbing out, no drive or root, no empty or odd segments. */
    internal fun safeName(name: String): Boolean {
        if (name.isEmpty() || name.length > 512 || name.startsWith("/") || name.contains('\\') || name.contains(':')) return false
        return name.split('/').all { s -> s.isNotEmpty() && s != "." && s != ".." && s.none { it.isISOControl() } && !s.endsWith(".") && !s.endsWith(" ") }
    }

    /** [name] under [root], or null when it would land anywhere else. */
    private fun safeFile(root: File, name: String): File? {
        val f = File(root, name)
        return f.takeIf { it.canonicalPath.startsWith(root.canonicalPath + File.separator) }
    }

    /** Unpacks [e] to [to], at most [max] bytes and at most [room] more in all; returns its size. */
    private fun ZipFile.unpack(e: ZipEntry, to: File, max: Long, room: Long): Long =
        to.outputStream().buffered().use { out -> entryStream(e).use { copyLimited(it, out, minOf(max, room), e) } }

    private fun ZipFile.entryStream(e: ZipEntry): InputStream = try {
        getInputStream(e)
    } catch (x: IOException) {
        throw refused(x)
    }

    /**
     * Copies at most [max] bytes, whatever the entry claims; more and the backup is refused. Data that doesn't unpack or
     * doesn't match its checksum (a damaged or cut-short zip) is refused too.
     */
    private fun copyLimited(input: InputStream, out: java.io.OutputStream, max: Long, entry: ZipEntry? = null): Long {
        val buf = ByteArray(64 * 1024)
        val crc = java.util.zip.CRC32()
        var total = 0L
        while (true) {
            val n = try {
                input.read(buf)
            } catch (x: IOException) {
                throw refused(x)
            }
            if (n < 0) break
            total += n
            if (total > max) throw refused(IOException("an entry is over $max bytes"))
            crc.update(buf, 0, n)
            out.write(buf, 0, n)
        }
        // ZipFile doesn't check an entry's data against its checksum: a damaged stored entry would read as good.
        if (entry != null) {
            if (entry.size >= 0 && entry.size != total) throw refused(IOException("${entry.name} is cut short"))
            if (entry.crc >= 0 && entry.crc != crc.value) throw refused(IOException("${entry.name} is damaged"))
        }
        return total
    }

    private fun refused(cause: Throwable? = null) = PhoneBackupException(tr(R.string.that_file_isn_t_a_prism_2), cause)

    private val JSON = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }
    private val VALUES = MapSerializer(String.serializer(), String.serializer())
}
