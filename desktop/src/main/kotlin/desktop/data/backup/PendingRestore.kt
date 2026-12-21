package desktop.data.backup

import androidx.datastore.preferences.DesktopDataStores
import androidx.datastore.preferences.SecretKeys
import com.prism.music.data.prefs.BackupValue
import desktop.data.DesktopDatabase
import desktop.data.DesktopSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Puts a staged restore ([BackupRestore.stage]) in place. Runs first thing at start, before the database, the settings
 * or any preference file is opened, so nothing holds the files it replaces (the phone's Backup.applyPending).
 *
 * Every file it replaces is first moved aside into [PREVIOUS], each move written down in a journal before it's made;
 * the new files are moved in; the new database is opened once to be sure; the settings are written last, in one write.
 * If any step fails, or the computer stops half way (the next start finds the journal), every move is undone in
 * reverse and the data is exactly as it was. Once it all worked, the replaced database is kept in `kept/` (as bringing
 * a phone's library keeps it) and the rest of the old files go.
 */
object PendingRestore {
    const val PREVIOUS = "restore_previous"
    /** Sync's folder in the data folder (desktop.sync.DesktopSync.DIR): emptied by a restore. */
    const val SYNC_DIR = "sync"
    private const val JOURNAL = "journal.txt"
    private const val DONE = "DONE"
    private val DB_FILES = listOf("prism.db", "prism.db-wal", "prism.db-shm", "prism.db-journal")

    sealed interface Result {
        /** No restore was waiting. */
        data object Nothing : Result

        /**
         * It's in place. [accounts]: when the backup held the sign-in's part, its values (tagged, the phone's way) for
         * the sign-in to take (an empty map: the backup was made signed out); null when that part wasn't restored.
         */
        data class Done(val staged: BackupRestore.Staged, val accounts: Map<String, String>?) : Result

        /** It couldn't be put in place: everything is as it was before. */
        data class Failed(val why: String) : Result
    }

    /** Tests: called with each step's name; a step that throws stops the restore there. */
    internal var onStep: (String) -> Unit = {}

    /** Tests: a step that throws leaves its moves as they are, as when the computer stops there; the next start undoes them. */
    internal var cutOff = false

    fun apply(dataDir: File, keepIn: File = File(dataDir, "kept")): Result {
        val previous = File(dataDir, PREVIOUS)
        val pending = File(dataDir, BackupRestore.PENDING)
        // A restore cut short (the computer stopped half way): finished if it got to the end, else undone.
        if (File(previous, JOURNAL).isFile) {
            val finished = recover(dataDir, previous, keepIn)
            pending.deleteRecursively()
            return if (finished) Result.Nothing else Result.Failed("a restore was cut short and undone")
        }
        previous.deleteRecursively()
        val manifest = File(pending, BackupRestore.STAGED_MANIFEST)
        if (!manifest.isFile) {
            pending.deleteRecursively()
            return Result.Nothing
        }
        val staged = runCatching { JSON.decodeFromString(BackupRestore.Staged.serializer(), manifest.readText()) }.getOrElse {
            pending.deleteRecursively()
            return Result.Failed("the waiting restore didn't read")
        }
        val values = File(pending, PhoneBackup.SETTINGS_ENTRY).takeIf { it.isFile }?.let { JSON.decodeFromString(VALUES, it.readText()) }.orEmpty()
        val journal = Journal(previous)
        try {
            put(dataDir, pending, staged, journal, values)
            journal.write(DONE)
        } catch (e: Throwable) {
            if (cutOff) throw e
            runCatching { undo(dataDir, previous) }.onFailure { e.addSuppressed(it) }
            previous.deleteRecursively()
            pending.deleteRecursively()
            System.err.println("restore not put in place, nothing changed: $e")
            return Result.Failed(e.message ?: e.toString())
        }
        finish(previous, keepIn)
        pending.deleteRecursively()
        // Sync starts afresh, as a new device (desktop.sync.DesktopSync): it never reuses its old change numbers, and its
        // first exchange with each other device only adds.
        runCatching { File(dataDir, SYNC_DIR).deleteRecursively() }
        val accounts = if (staged.accounts) values.filterKeys { it in SecretKeys.NAMES } else null
        return Result.Done(staged, accounts)
    }

    private fun put(dataDir: File, pending: File, staged: BackupRestore.Staged, journal: Journal, values: Map<String, String>) {
        val parts = staged.partSet
        val live = File(dataDir, "prism.db")
        val tags = File(pending, "library/tags.json").takeIf { it.isFile }?.let { BackupLibrary.tags(it.readText()) }
        val transitions = File(pending, "library/transitions.json").takeIf { it.isFile }?.let { BackupLibrary.transitions(it.readText()) }

        // The database: the backup's (Listening history), and the library's tags and transitions in whichever one stays.
        var newDb: File? = File(pending, "db/prism.db").takeIf { staged.database && it.isFile }
        onStep("database")
        if (newDb != null && BackupPart.LIBRARY !in parts && hasDatabase(live)) {
            // Only the history is replaced: this computer's tags and transitions stay with it.
            val (mine, myTransitions) = BackupLibrary.read(copyOf(live, File(pending, "mine")))
            BackupLibrary.replace(newDb, mine, myTransitions)
        }
        if (BackupPart.LIBRARY in parts && (tags != null || transitions != null)) {
            // Only the library is replaced: into a copy of this computer's database (or a new one, when the history
            // is replaced by none or there was none).
            val target = newDb ?: if (BackupPart.HISTORY !in parts && hasDatabase(live)) copyOf(live, File(pending, "db")) else emptyDatabase(File(pending, "db"))
            BackupLibrary.replace(target, tags, transitions)
            newDb = target
        }
        val replaceDb = BackupPart.HISTORY in parts || newDb != null
        if (replaceDb) {
            DB_FILES.forEach { journal.moveOut(dataDir, it) }
            newDb?.let { journal.putIn(it, dataDir, "prism.db") }
        }

        // The desktop's preference files of the parts: out with this computer's, in with the backup's.
        onStep("prefs")
        for ((dir, name, _) in DesktopBackup.prefsFiles(dataDir)) if (PhoneParts.prefsPart(name) in parts) journal.moveOut(dataDir, "$dir/$name.json")
        DesktopBackup.filesUnder(File(pending, "prefs")).forEach { (rel, f) -> journal.putIn(f, dataDir, rel.removePrefix("/")) }

        // The desktop's own files: only a backup made on a computer has them.
        onStep("own")
        if (staged.desktopMade) for ((name, p) in DesktopParts.OWN) {
            if (p !in parts) continue
            journal.moveOut(dataDir, name)
            File(pending, "own/$name").takeIf { it.exists() }?.let { journal.putIn(it, dataDir, name) }
        }

        // What's kept for the phone, by part.
        onStep("phone")
        DesktopBackup.filesUnder(File(dataDir, DesktopParts.PHONE_DIR)).forEach { (rel, _) ->
            if (PhoneParts.partOf(rel.removePrefix("/")) in parts) journal.moveOut(dataDir, DesktopParts.PHONE_DIR + rel)
        }
        DesktopBackup.filesUnder(File(pending, DesktopParts.PHONE_DIR)).forEach { (rel, f) -> journal.putIn(f, dataDir, DesktopParts.PHONE_DIR + rel) }

        // The new database opens (a migrated, checked copy, so it should): if not, all of the above is undone.
        onStep("open")
        if (replaceDb && live.exists()) DesktopDatabase.open(live).close()

        // The settings, last, in one write: every setting but the sign-in replaced by the backup's (the phone's fromBackup).
        // This computer's own are written into the journal first, so an undo (now, or at the next start after the computer
        // stopped before the restore was marked done) puts them back.
        onStep("settings")
        if (BackupPart.SETTINGS in parts) {
            val store = DesktopDataStores.forFile(DesktopSettings.file(dataDir))
            val mine = runBlocking { store.data.first() }.asMap()
                .mapNotNull { (k, v) -> if (k.name in SecretKeys.NAMES) null else BackupValue.tag(v)?.let { k.name to it } }.toMap()
            journal.settings(mine)
            runBlocking { replaceSettings(store, values) }
        }
        onStep("done")
    }

    /** Whether there's a database at [file] with anything in it. */
    private fun hasDatabase(file: File) = file.isFile && file.length() > 0

    /** A self-contained copy of the database [file] (and its log) in [dir]. */
    private fun copyOf(file: File, dir: File): File {
        dir.mkdirs()
        val copy = File(dir, "prism.db")
        file.copyTo(copy, overwrite = true)
        DesktopDatabase.sidecar(file, "-wal").takeIf { it.isFile }?.copyTo(DesktopDatabase.sidecar(copy, "-wal"), overwrite = true)
        DesktopDatabase.foldLog(copy)
        DesktopDatabase.sidecar(copy, "-shm").delete()
        return copy
    }

    /** A new, empty database in [dir] (this computer had none yet). */
    private fun emptyDatabase(dir: File): File {
        dir.mkdirs()
        val f = File(dir, "prism.db")
        val room = DesktopDatabase.build(f)
        try { DesktopDatabase.forceOpen(room) } finally { room.close() }
        DesktopDatabase.foldLog(f)
        DesktopDatabase.sidecar(f, "-shm").delete()
        return f
    }

    /** At start, after a cut-short restore: finished (true) when its journal got to the end, else every move undone. */
    private fun recover(dataDir: File, previous: File, keepIn: File): Boolean {
        val lines = File(previous, JOURNAL).readLines()
        return if (lines.lastOrNull() == DONE) {
            finish(previous, keepIn)
            true
        } else {
            undo(dataDir, previous)
            previous.deleteRecursively()
            false
        }
    }

    /** Every move in [previous]'s journal undone, last first: what came in goes, what went out comes back. */
    private fun undo(dataDir: File, previous: File) {
        val journal = File(previous, JOURNAL)
        if (!journal.isFile) return
        for (line in journal.readLines().asReversed()) {
            val rel = line.substringAfter(' ', "")
            if (rel.isEmpty() && line != "SETTINGS") continue
            val liveFile = File(dataDir, rel)
            when (line.substringBefore(' ')) {
                "SETTINGS" -> {
                    val before = File(previous, SETTINGS_BEFORE).takeIf { it.isFile }?.let { JSON.decodeFromString(VALUES, it.readText()) }
                    if (before != null) runBlocking { replaceSettings(DesktopDataStores.forFile(DesktopSettings.file(dataDir)), before) }
                }
                "IN" -> if (liveFile.exists() && !liveFile.deleteRecursively()) error("couldn't take $rel back out")
                "OUT" -> {
                    val kept = File(File(previous, "files"), rel)
                    if (kept.exists()) {
                        liveFile.parentFile?.mkdirs()
                        Files.move(kept.toPath(), liveFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
                    }
                }
            }
        }
    }

    /** After a restore that worked: the database it replaced is kept in [keepIn]; the rest of [previous] goes. */
    private fun finish(previous: File, keepIn: File) {
        val oldDb = File(previous, "files/prism.db")
        if (oldDb.isFile && oldDb.length() > 0) runCatching {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val dir = generateSequence(0) { it + 1 }.map { n -> File(keepIn, "before-restore-$stamp${if (n == 0) "" else "-$n"}") }.first { !it.exists() }
            dir.mkdirs()
            DB_FILES.take(2).forEach { name -> File(previous, "files/$name").takeIf { it.isFile }?.let { Files.move(it.toPath(), File(dir, name).toPath()) } }
        }.onFailure { System.err.println("restore: couldn't keep the old database: $it") }
        previous.deleteRecursively()
    }

    /**
     * The journal in [previous]: each move written (and on the disk) before it's made, so a restore cut short at any
     * point can be undone. A file moved out goes to `files/<its path>` inside [previous].
     */
    private class Journal(private val previous: File) {
        private val file = File(previous, JOURNAL)

        fun write(line: String) {
            previous.mkdirs()
            FileOutputStream(file, true).use { out ->
                out.write((line + "\n").toByteArray())
                out.fd.sync()
            }
        }

        /** This computer's settings ([values], tagged), kept before the backup's are written, so an undo can put them back. */
        fun settings(values: Map<String, String>) {
            previous.mkdirs()
            val f = File(previous, SETTINGS_BEFORE)
            FileOutputStream(f).use { out -> out.write(JSON.encodeToString(VALUES, values).toByteArray()); out.fd.sync() }
            write("SETTINGS")
        }

        /** [rel] (a file or a folder) moved out of [dataDir] into the journal's folder, if it's there. */
        fun moveOut(dataDir: File, rel: String) {
            val from = File(dataDir, rel)
            if (!from.exists()) return
            val to = File(File(previous, "files"), rel)
            write("OUT $rel")
            to.parentFile.mkdirs()
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }

        /** [from] (a staged file or folder) moved into [dataDir] at [rel]. */
        fun putIn(from: File, dataDir: File, rel: String) {
            val to = File(dataDir, rel)
            write("IN $rel")
            to.parentFile?.mkdirs()
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        }
    }

    /** Every setting but the sign-in replaced by [values] (tagged, the phone's way), in one write. */
    private suspend fun replaceSettings(store: androidx.datastore.core.DataStore<androidx.datastore.preferences.core.Preferences>, values: Map<String, String>) {
        store.updateData { p ->
            val m = p.toMutablePreferences()
            m.asMap().keys.filter { it.name !in SecretKeys.NAMES }.forEach {
                @Suppress("UNCHECKED_CAST") m.remove(it as androidx.datastore.preferences.core.Preferences.Key<Any>)
            }
            values.forEach { (name, tagged) -> if (name !in SecretKeys.NAMES) BackupValue.put(m, name, tagged) }
            m.toPreferences()
        }
    }

    private const val SETTINGS_BEFORE = "settings-before.json"
    private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
    private val VALUES = MapSerializer(String.serializer(), String.serializer())
}
