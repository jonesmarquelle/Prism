package desktop.data.backup

import com.prism.music.data.prefs.SettingsRepository
import desktop.data.DesktopDatabase
import desktop.data.DesktopPaths
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Backs Prism on this computer up to one file, in the phone's backup format (data/Backup.kt): a zip with
 * `prism-backup.json` first, `settings.json` (settings and the sign-in as tagged values, each with its part),
 * `databases/prism.db` (Listening history), the library's tags and transitions (`files/library/`), and the phone's
 * preference files (`shared_prefs/<name>.xml`) and `files/` for what the phone keeps. So a backup made here restores on
 * the phone, and one made on the phone restores here ([BackupRestore]).
 *
 * The phone skips what it doesn't know; the desktop's own copies go under `desktop/` (its preference files exactly as
 * they are, its own files such as screen-background photos), so a backup made here restores here exactly. What a phone
 * backup brought that the desktop doesn't use yet ([DesktopParts.PHONE_DIR]) goes out again with its part.
 *
 * Never in it: the sealed sign-in file itself (its values go in Accounts, as on the phone), paired phones, caches,
 * window places, copies kept from earlier swaps.
 */
class DesktopBackup(
    private val dataDir: File,
    private val database: DesktopDatabase?,
    private val settings: SettingsRepository,
    private val workRoot: File = DesktopPaths.workDir,
    private val versionName: String = "",
) {
    /** Writes a backup of [parts] to [out], whole or not at all (written beside it, then put in place). Blocking. */
    fun export(out: File, parts: Set<BackupPart>) {
        require(parts.isNotEmpty()) { "nothing to back up" }
        workRoot.mkdirs()
        val work = Files.createTempDirectory(workRoot.toPath(), "backup-out").toFile()
        val part = File(out.absoluteFile.parentFile, out.name + ".part")
        try {
            val snapshot = if (database != null && (BackupPart.HISTORY in parts || BackupPart.LIBRARY in parts)) {
                File(work, "prism.db").also { database.snapshotTo(it) }
            } else null
            val values = if (BackupPart.SETTINGS in parts || BackupPart.ACCOUNTS in parts) {
                runBlocking { settings.forBackup(settings = BackupPart.SETTINGS in parts, accounts = BackupPart.ACCOUNTS in parts) }
            } else emptyMap()
            ZipOutputStream(part.outputStream().buffered()).use { zip ->
                fun put(name: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry() }
                fun putFile(name: String, f: File) { zip.putNextEntry(ZipEntry(name)); f.inputStream().use { it.copyTo(zip) }; zip.closeEntry() }

                put(PhoneBackup.MANIFEST, MANIFEST_JSON.encodeToString(PhoneBackup.Manifest.serializer(), manifest(parts)).toByteArray())
                if (values.isNotEmpty()) put(PhoneBackup.SETTINGS_ENTRY, MANIFEST_JSON.encodeToString(VALUES, values).toByteArray())
                if (snapshot != null && BackupPart.HISTORY in parts) putFile(PhoneBackup.DB_ENTRY, snapshot)
                if (BackupPart.LIBRARY in parts) {
                    val (tags, transitions) = snapshot?.let { BackupLibrary.read(it) } ?: (TagsFile() to TransitionsFile())
                    put(BackupLibrary.TAGS_ENTRY, BackupLibrary.tagsJson(tags).toByteArray())
                    put(BackupLibrary.TRANSITIONS_ENTRY, BackupLibrary.transitionsJson(transitions).toByteArray())
                }
                for ((dir, name, file) in prefsFiles(dataDir)) {
                    if (PhoneParts.prefsPart(name) !in parts) continue
                    putFile("$DESKTOP/$dir/$name.json", file)
                    val kinds = DesktopParts.PHONE_KINDS[name] ?: continue
                    val text = readPrefs(file) ?: continue
                    put("${PhoneParts.SHARED_PREFS}$name.xml", AndroidPrefs.write(AndroidPrefs.fromDesktop(text, kinds)).toByteArray())
                }
                for ((name, p) in DesktopParts.OWN) {
                    if (p !in parts) continue
                    filesUnder(File(dataDir, name)).forEach { (rel, f) -> putFile("$DESKTOP/$name$rel", f) }
                }
                for ((rel, f) in filesUnder(File(dataDir, DesktopParts.PHONE_DIR))) {
                    val name = rel.removePrefix("/")
                    val p = PhoneParts.partOf(name) ?: continue
                    if (p in parts && p != BackupPart.DOWNLOADS) putFile(name, f)
                }
            }
            Files.move(part.toPath(), out.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            part.delete()
            work.deleteRecursively()
        }
    }

    /** About how big a backup of [parts] would be, in bytes (the files it takes; the settings are small). */
    fun estimate(parts: Set<BackupPart>): Long {
        var n = 0L
        if (BackupPart.HISTORY in parts) n += listOf("", "-wal").sumOf { File(dataDir, "prism.db$it").length() }
        prefsFiles(dataDir).forEach { (_, name, f) -> if (PhoneParts.prefsPart(name) in parts) n += f.length() }
        DesktopParts.OWN.forEach { (name, p) -> if (p in parts) n += filesUnder(File(dataDir, name)).sumOf { it.second.length() } }
        filesUnder(File(dataDir, DesktopParts.PHONE_DIR)).forEach { (rel, f) -> if (PhoneParts.partOf(rel.removePrefix("/")) in parts) n += f.length() }
        return n
    }

    private fun manifest(parts: Set<BackupPart>) = PhoneBackup.Manifest(
        format = PhoneBackup.FORMAT, app = APP, versionCode = 0, versionName = versionName, createdAt = System.currentTimeMillis(),
        withDownloads = false, parts = BackupPart.entries.filter { it in parts }.map { it.name }, bring = false,
    )

    companion object {
        /** What the desktop's backups name as their app (the phone only asks that it names one). */
        const val APP = "com.prism.music.desktop"
        /** The desktop's own entries: the phone skips them. */
        const val DESKTOP = "desktop"
        private val MANIFEST_JSON = Json { encodeDefaults = true }
        private val VALUES = MapSerializer(String.serializer(), String.serializer())

        /** The desktop's preference files: (folder, name, file) for each `<name>.json` in [DesktopParts.PREFS_DIRS]. */
        internal fun prefsFiles(dataDir: File): List<Triple<String, String, File>> = DesktopParts.PREFS_DIRS.flatMap { dir ->
            File(dataDir, dir).listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".json") }
                .sortedBy { it.name }.map { Triple(dir, it.name.removeSuffix(".json"), it) }
        }

        /** A desktop preference file's values, or null when it doesn't read. */
        internal fun readPrefs(f: File): Map<String, String>? = runCatching { Json.decodeFromString(VALUES, f.readText()) }.getOrNull()

        /** Every file under [root] (or [root] itself, a file) with its path below it ("" for [root], "/a/b" below). */
        internal fun filesUnder(root: File): List<Pair<String, File>> = when {
            root.isFile -> listOf("" to root)
            root.isDirectory -> root.walkTopDown().filter { it.isFile }.sortedBy { it.path }
                .map { "/" + it.relativeTo(root).invariantSeparatorsPath to it }.toList()
            else -> emptyList()
        }
    }
}
