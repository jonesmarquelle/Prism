package desktop.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongEntity
import desktop.data.TestDatabases.songIds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Opening, and putting a phone's library in place, never loses or mixes up the listener's history. */
class DatabaseSafetyTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun songs(db: DesktopDatabase) = runBlocking { db.db.desktopLibrary().songCount() }

    /** A version 13 file exactly as the phone makes it opens as it is, rows and all. */
    @Test
    fun aVersion13DatabaseMadeThePhonesWayOpensDirectly() {
        val file = TestDatabases.phoneBuilt(File(tmp.root, "prism.db"))
        DesktopDatabase.open(file).use { db ->
            assertEquals("Made-up base song", runBlocking { db.db.songs().get("base") }?.title)
            assertEquals(1, runBlocking { db.db.desktopLibrary().playCount() })
        }
        assertEquals(13, DesktopDatabase.versionOf(file))
    }

    /** Rows a phone hadn't yet moved from its write-ahead log into the main file are read too. */
    @Test
    fun rowsStillInTheLogAreThere() {
        val base = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        val file = TestDatabases.withRowsInTheLog(base, File(tmp.newFolder(), "prism.db")) {
            execSQL(TestDatabases.songSql("inlog", "Made-up song in the log"))
            execSQL(TestDatabases.playSql("inlog", 2))
        }
        // The main file alone doesn't have it.
        assertFalse(String(file.readBytes(), Charsets.ISO_8859_1).contains("Made-up song in the log"))
        DesktopDatabase.open(file).use { db ->
            assertEquals("Made-up song in the log", runBlocking { db.db.songs().get("inlog") }?.title)
            assertEquals(2, runBlocking { db.db.desktopLibrary().playCount() })
        }
    }

    /** Version 14 only in the log (the header still says 13): still a newer database, refused, and nothing changes. */
    @Test
    fun aNewerVersionOnlyInTheLogIsRefusedAndLeftAlone() {
        val base = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        val file = TestDatabases.withRowsInTheLog(base, File(tmp.newFolder(), "prism.db")) { execSQL("PRAGMA user_version = 14") }
        val wal = File(file.path + "-wal")
        val before = file.readBytes() to wal.readBytes()
        try {
            DesktopDatabase.open(file).close()
            fail("a version 14 database was opened")
        } catch (e: DatabaseTooNewException) {
            assertEquals(14, e.version)
        }
        assertArrayEquals(before.first, file.readBytes())
        assertArrayEquals(before.second, wal.readBytes())
        assertFalse(File(file.path + "-shm").exists())
    }

    /**
     * An SQLite file that isn't Prism's (user_version 0, tables of its own) is refused before Room touches it: Room would
     * otherwise add its tables, turn on its log and stamp it version 13.
     */
    @Test
    fun anotherProgramsDatabaseIsNeverOpened() {
        val file = File(tmp.root, "prism.db")
        BundledSQLiteDriver().open(file.absolutePath).apply {
            execSQL("CREATE TABLE notes (id INTEGER PRIMARY KEY, text TEXT)")
            execSQL("INSERT INTO notes (text) VALUES ('made-up note')")
            close()
        }
        val before = file.readBytes()
        try {
            DesktopDatabase.open(file).close()
            fail("another program's database was opened")
        } catch (_: NotADatabaseException) {
        }
        assertArrayEquals(before, file.readBytes())
        assertFalse(File(file.path + "-wal").exists())
    }

    /** A file a first start left with nothing in it yet (SQLite's header, no tables) opens and is made Prism's. */
    @Test
    fun anEmptyFileFromAnInterruptedFirstStartOpens() {
        val file = File(tmp.root, "prism.db")
        BundledSQLiteDriver().open(file.absolutePath).apply {
            prepare("PRAGMA journal_mode=WAL").use { it.step() }
            close()
        }
        assertTrue(file.length() > 0)
        DesktopDatabase.open(file).use { assertEquals(0, songs(it)) }
        assertEquals(13, DesktopDatabase.versionOf(file))
    }

    private fun desktopWithASong(dir: File = tmp.newFolder("desktop")): DesktopDatabase {
        val db = DesktopDatabase.open(File(dir, "prism.db"))
        runBlocking {
            db.db.songs().upsert(SongEntity("d1", "Made-up desktop song", "Desk", null, null, null, 100, null))
            db.db.plays().insert(PlayEventEntity(songId = "d1", timestamp = 1, playedMs = 20_000))
            db.lyrics.put(LyricsEntity("d1", "LRCLIB", true, "[00:01.00] made-up line", 1))
        }
        return db
    }

    /** A prepared file Room won't open (version 13 on the outside, none of Prism's tables inside). */
    private fun unopenable(): File {
        val f = File(tmp.newFolder(), "prism.db")
        BundledSQLiteDriver().open(f.absolutePath).apply {
            execSQL("CREATE TABLE something (x INTEGER)")
            execSQL("PRAGMA user_version = 13")
            close()
        }
        return f
    }

    /**
     * The new file doesn't open (Room refuses it): the old one stays, whole, and keeps working. (Room leaves a file it
     * couldn't open held open, so this is found on a copy before the real file is touched; a failure after the swap is
     * [aFailureAtAnyStepPutsTheOldDatabaseBack].)
     */
    @Test
    fun aReplacementThatDoesntOpenIsRolledBack() {
        val db = desktopWithASong()
        db.use {
            try {
                db.replaceWith(unopenable(), File(tmp.root, "kept"))
                fail("an unopenable database was put in place")
            } catch (_: IllegalStateException) {
            }
            // Never put in place, so nothing of it is left beside the database.
            assertEquals(listOf("prism.db"), db.file.parentFile.list()!!.filter { it.startsWith("prism.db") && !it.endsWith(".lck") && !it.endsWith("-wal") && !it.endsWith("-shm") })
            assertEquals("Made-up desktop song", runBlocking { db.db.songs().get("d1") }?.title)
            assertEquals("[00:01.00] made-up line", runBlocking { db.lyrics.get("d1", "LRCLIB") }?.content)
            // Still writable.
            runBlocking { db.db.plays().insert(PlayEventEntity(songId = "d1", timestamp = 2, playedMs = 30_000)) }
        }
        assertEquals(listOf("d1"), TestDatabases.peek(db.file) { songIds() })
        DesktopDatabase.open(db.file).use { assertEquals(2, runBlocking { it.db.desktopLibrary().playCount() }) }
    }

    /** Once closed (Prism quitting), nothing can be swapped in any more. */
    @Test
    fun nothingIsReplacedAfterClose() {
        val db = desktopWithASong()
        db.close()
        val prepared = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        try {
            db.replaceWith(prepared, File(tmp.root, "kept"))
            fail("replaced a closed database")
        } catch (_: IllegalStateException) {
        }
        assertEquals(listOf("d1"), TestDatabases.peek(db.file) { songIds() })
        assertFalse(File(tmp.root, "kept").exists() && File(tmp.root, "kept").list()!!.isNotEmpty())
    }

    /** What a folder holds, read the way the next start reads it: through [DesktopDatabase.open], on a copy. */
    private fun whatOpens(snapshot: File): List<String> =
        DesktopDatabase.open(File(snapshot, "prism.db")).use { db -> runBlocking { listOf("d1", "base").filter { db.db.songs().get(it) != null } } }

    /**
     * A power cut at any step of a swap: the folder as it was on the disk at that moment opens as the old database,
     * whole, or the new one, whole; never an empty one, a mix, or one cut off from its log.
     */
    @Test
    fun aCutAtAnyStepLeavesOneWholeDatabase() {
        val dir = tmp.newFolder("desktop")
        val db = desktopWithASong(dir)
        // Some of the desktop's rows still in its log when the swap starts.
        runBlocking { db.db.plays().insert(PlayEventEntity(songId = "d1", timestamp = 3, playedMs = 40_000)) }
        val snapshots = linkedMapOf<ReplaceStep, File>()
        db.onStep = { step ->
            val to = File(tmp.root, "cut-$step").apply { mkdirs() }
            dir.listFiles()!!.filter { it.isFile }.forEach { it.copyTo(File(to, it.name)) }
            snapshots[step] = to
        }
        db.use { it.replaceWith(TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db")), File(tmp.root, "kept")) }
        assertEquals(ReplaceStep.entries.toList(), snapshots.keys.toList())
        for ((step, snap) in snapshots) {
            val found = whatOpens(snap)
            val expected = if (step < ReplaceStep.MOVED) listOf("d1") else listOf("base")
            assertEquals("cut at $step", expected, found)
            if (found == listOf("d1")) DesktopDatabase.open(File(snap, "prism.db")).use {
                assertEquals("cut at $step: the old plays, all of them", 2, runBlocking { it.db.desktopLibrary().playCount() })
            }
            // A cut short swap leaves nothing the next start would mistake for the database.
            assertFalse(File(snap, "prism.db.incoming").exists())
        }
    }

    /** A failure at any step (a full disk, a file Windows holds) leaves the old database in place, whole and working. */
    @Test
    fun aFailureAtAnyStepPutsTheOldDatabaseBack() {
        for (failAt in ReplaceStep.entries) {
            val dir = tmp.newFolder("desktop-$failAt")
            val db = desktopWithASong(dir)
            db.use {
                db.onStep = { if (it == failAt) throw java.io.IOException("made-up failure at $it") }
                try {
                    db.replaceWith(TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db")), File(tmp.root, "kept-$failAt"))
                    fail("no failure at $failAt")
                } catch (e: java.io.IOException) {
                    assertEquals("made-up failure at $failAt", e.message)
                }
                db.onStep = {}
                assertEquals("failed at $failAt", "Made-up desktop song", runBlocking { db.db.songs().get("d1") }?.title)
                assertEquals("failed at $failAt", null, runBlocking { db.db.songs().get("base") })
                db.write { d -> d.plays().insert(PlayEventEntity(songId = "d1", timestamp = 9, playedMs = 11_000)) }
            }
            assertEquals("failed at $failAt", listOf("d1"), TestDatabases.peek(File(dir, "prism.db")) { songIds() })
            assertFalse(File(dir, "prism.db.incoming").exists())
            assertFalse(File(dir, "prism.db.restoring").exists())
        }
    }

    /** "Only if the desktop has no library" is decided inside the swap: a play written meanwhile keeps the desktop's. */
    @Test
    fun aLibraryThatAppearedBeforeTheSwapIsKept() {
        val db = DesktopDatabase.open(File(tmp.newFolder("desktop"), "prism.db"))
        db.use {
            assertFalse(runBlocking { db.hasLibrary() })
            db.write { d -> d.plays().insert(PlayEventEntity(songId = "late", timestamp = 1, playedMs = 30_000)) }
            assertEquals(null, db.replaceWith(TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db")), File(tmp.root, "kept"), keepIfLibrary = true))
            assertEquals(1, runBlocking { db.db.desktopLibrary().playCount() })
            assertEquals(null, runBlocking { db.db.songs().get("base") })
        }
        assertFalse(File(tmp.root, "kept").exists() && File(tmp.root, "kept").list()!!.isNotEmpty())
    }

    /** After close, writes are refused rather than reaching a closed database (or a reopened one). */
    @Test
    fun writesAfterCloseAreRefused() {
        val db = desktopWithASong()
        db.close()
        try {
            db.write { d -> d.plays().insert(PlayEventEntity(songId = "d1", timestamp = 5, playedMs = 11_000)) }
            fail("wrote to a closed database")
        } catch (_: IllegalStateException) {
        }
    }

    /** Checking a file with a log beside it is done on a copy in Prism's own work folder, which is emptied after. */
    @Test
    fun checksAreDoneInTheWorkFolderAndCleanedUp() {
        val base = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        val file = TestDatabases.withRowsInTheLog(base, File(tmp.newFolder(), "prism.db")) { execSQL(TestDatabases.songSql("inlog", "Made-up")) }
        val work = File(tmp.root, "work")
        val before = file.readBytes() to File(file.path + "-wal").readBytes()
        assertEquals(13, DesktopDatabase.versionOf(file, work))
        assertEquals(emptyList<String>(), work.list()!!.toList())
        assertArrayEquals(before.first, file.readBytes())
        assertArrayEquals(before.second, File(file.path + "-wal").readBytes())
    }
}
