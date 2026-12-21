package desktop.data.backup

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.SongEntity
import desktop.data.DesktopDatabase
import desktop.data.TestDatabases
import desktop.data.TestDatabases.songIds
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A phone's backup, built here with made-up rows and a made-up sign-in (never a real backup). */
class PhoneBackupTest {
    @get:Rule val tmp = TemporaryFolder()

    private val work get() = File(tmp.root, "work")

    private fun manifest(app: String = "com.prism.music", format: Int = 2, parts: String? = "\"SETTINGS\",\"HISTORY\",\"ACCOUNTS\"", bring: Boolean = false) =
        """{"format":$format,"app":"$app","versionCode":72,"versionName":"1.8.9.5","createdAt":1,"withDownloads":false,""" +
            """"downloads":[{"id":"x","title":"Made-up download"}],${parts?.let { "\"parts\":[$it]," } ?: ""}"bring":$bring}"""

    private fun zip(vararg entries: Pair<String, ByteArray>): File {
        val f = File(tmp.root, "backup-${System.nanoTime()}.zip")
        ZipOutputStream(f.outputStream()).use { z -> entries.forEach { (name, bytes) -> z.putNextEntry(ZipEntry(name)); z.write(bytes); z.closeEntry() } }
        return f
    }

    private fun text(name: String, s: String) = name to s.toByteArray()

    /** A phone database at version 13 with a song, two plays and a lyric. */
    private fun phoneDb(): File {
        val f = File(tmp.newFolder(), "prism.db")
        DesktopDatabase.open(f).use { d ->
            runBlocking {
                d.db.songs().upsert(SongEntity("p1", "Made-up phone song", "Phone Artist", "UCp", null, null, 210, null, liked = true, likedAt = 9, primaryArtist = "Phone Artist"))
                d.db.plays().insert(PlayEventEntity(songId = "p1", timestamp = 100, playedMs = 50_000, source = "album"))
                d.db.plays().insert(PlayEventEntity(songId = "p1", timestamp = 200, playedMs = 60_000))
                d.lyrics.put(LyricsEntity("p1", "LRCLIB", true, "[00:01.00] made-up line", 1))
            }
        }
        return f
    }

    /** A phone database at an older version, made from the phone's exported schema. */
    private fun oldPhoneDb(version: Int): File {
        val f = File(tmp.newFolder(), "prism.db")
        MigrationTestHelper(File("../app/schemas").absoluteFile.toPath(), f.toPath(), BundledSQLiteDriver(), PrismDatabase::class)
            .createDatabase(version).apply {
                execSQL("INSERT INTO songs (id, title, artistName, artistId, albumTitle, albumId, durationSec, thumbnail, isVideo, liked, likedAt, lastPlayed, smartDownload) VALUES ('old1', 'Made-up old song', 'Old Artist', NULL, NULL, NULL, 100, NULL, 0, 0, 0, 0, 0)")
                execSQL("INSERT INTO play_events (songId, timestamp, playedMs) VALUES ('old1', 5, 30000)")
                close()
            }
        return f
    }

    private fun backupWith(db: File?, settings: String? = """{"cookie":"s:SAPISID=test; HSID=test","auth_user":"i:1","dark_mode":"b:true","volume_boost":"f:0.5","saved_at":"l:123","ratio":"d:1.5","pins":"S:[\"a\",\"b\"]","weird":"x:1"}""") =
        zip(*listOfNotNull(
            text("prism-backup.json", manifest()),
            settings?.let { text("settings.json", it) },
            db?.let { "databases/prism.db" to it.readBytes() },
            text("shared_prefs/something.xml", "<map/>"),
        ).toTypedArray())

    @Test
    fun readsTheManifestPartsAndSettings() {
        PhoneBackup.read(backupWith(phoneDb()), work).use { b ->
            assertEquals("com.prism.music", b.manifest.app)
            assertEquals("1.8.9.5", b.manifest.versionName)
            assertEquals(setOf(BackupPart.SETTINGS, BackupPart.HISTORY, BackupPart.ACCOUNTS), b.parts)
            assertEquals("SAPISID=test; HSID=test", b.settings["cookie"])
            assertEquals(1, b.settings["auth_user"])
            assertEquals(true, b.settings["dark_mode"])
            assertEquals(0.5f, b.settings["volume_boost"])
            assertEquals(123L, b.settings["saved_at"])
            assertEquals(1.5, b.settings["ratio"])
            assertEquals(setOf("a", "b"), b.settings["pins"])
            assertFalse("weird" in b.settings)
            assertTrue(b.database!!.db.isFile)
            assertNull(b.database!!.wal)
        }
        // Closing deletes what it unpacked.
        assertEquals(emptyList<String>(), work.list()!!.toList())
    }

    @Test
    fun aBackupFromBefore178HoldsEveryPartButDownloads() {
        PhoneBackup.read(zip(text("prism-backup.json", manifest(format = 1, parts = null))), work).use { b ->
            assertEquals(setOf(BackupPart.SETTINGS, BackupPart.LIBRARY, BackupPart.HISTORY, BackupPart.ACCOUNTS), b.parts)
            assertEquals(emptyMap<String, Any>(), b.settings)
            assertNull(b.database)
        }
    }

    @Test
    fun theDatabasesLogFilesComeOutToo() {
        val f = zip(text("prism-backup.json", manifest()), "databases/prism.db" to phoneDb().readBytes(),
            "databases/prism.db-wal" to ByteArray(0), "databases/prism.db-shm" to ByteArray(32))
        PhoneBackup.read(f, work).use { b ->
            assertNotNull(b.database!!.wal)
            // The shared-memory index isn't needed (SQLite builds it again), so it isn't unpacked.
            assertFalse(File(b.database!!.db.parentFile, "prism.db-shm").exists())
        }
    }

    /** Copies of the same entry: the phone's reader takes the last, Java's ZipFile some other one, so neither is trusted. */
    @Test
    fun aBackupWithTwoCopiesOfAnEntryIsRefused() {
        fun twice(name: String, first: String, second: String): File {
            val stand = name.dropLast(1) + "~"
            val start = if (name == "prism-backup.json") emptyList() else listOf(text("prism-backup.json", manifest()))
            val f = zip(*(start + listOf(text(name, first), text(stand, second))).toTypedArray())
            val bytes = f.readBytes()
            val from = stand.toByteArray()
            val to = name.toByteArray()
            var i = 0
            while (i <= bytes.size - from.size) {
                if ((from.indices).all { bytes[i + it] == from[it] }) { to.copyInto(bytes, i); i += from.size } else i++
            }
            return f.apply { writeBytes(bytes) }
        }
        for (f in listOf(
            twice("settings.json", "{\"cookie\":\"s:A=1\"}", "{\"cookie\":\"s:B=2\"}"),
            twice("prism-backup.json", manifest(), manifest(app = "com.prism.music.dev")),
        )) {
            try {
                PhoneBackup.read(f, work).close()
                fail("read a backup with an entry twice")
            } catch (e: PhoneBackupException) {
                assertEquals("That file isn't a Prism backup", e.message)
            }
            assertEquals(emptyList<String>(), work.list()?.toList().orEmpty())
        }
    }

    /** A damaged entry (its compressed data broken) is the plain "isn't a Prism backup", never a raw zip error. */
    @Test
    fun aDamagedEntryIsRefusedInPlainWords() {
        val f = backupWith(phoneDb())
        val bytes = f.readBytes()
        val name = "databases/prism.db".toByteArray()
        val at = (0..bytes.size - name.size).first { i -> name.indices.all { bytes[i + it] == name[it] } } - 30
        fun u16(o: Int) = (bytes[o].toInt() and 0xff) or ((bytes[o + 1].toInt() and 0xff) shl 8)
        val data = at + 30 + u16(at + 26) + u16(at + 28)
        for (i in data until data + 64) bytes[i] = 0xFF.toByte() // a deflate block of the reserved type
        f.writeBytes(bytes)
        try {
            PhoneBackup.read(f, work).close()
            fail("read a damaged backup")
        } catch (e: PhoneBackupException) {
            assertEquals("That file isn't a Prism backup", e.message)
        }
        assertEquals(emptyList<String>(), work.list()?.toList().orEmpty())
    }

    /** When the folder to unpack into can't be made, the backup file isn't left open (Windows would lock it). */
    @Test
    fun theBackupIsClosedWhenTheWorkFolderCantBeMade() {
        val f = backupWith(phoneDb())
        val notAFolder = tmp.newFile("work-is-a-file")
        try {
            PhoneBackup.read(f, notAFolder).close()
            fail("unpacked into a file")
        } catch (_: java.io.IOException) {
        }
        assertTrue("the backup is still open", f.delete())
    }

    /** A backup taken mid-use: the rows still in the phone's write-ahead log come in too. */
    @Test
    fun rowsInThePhonesLogComeIn() {
        val base = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        val db = TestDatabases.withRowsInTheLog(base, File(tmp.newFolder(), "prism.db")) {
            execSQL(TestDatabases.songSql("inlog", "Made-up song in the log"))
            execSQL(TestDatabases.playSql("inlog", 2))
        }
        val f = zip(text("prism-backup.json", manifest()), "databases/prism.db" to db.readBytes(),
            "databases/prism.db-wal" to File(db.path + "-wal").readBytes())
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        DesktopDatabase.open(desktopFile).use { desktop ->
            val done = PhoneBackup.read(f, work).use { importLibrary(it, desktop, keepIn = File(tmp.root, "kept")) } as LibraryImport.Imported
            assertEquals(2, done.songs)
            assertEquals(2, done.plays)
            assertEquals("Made-up song in the log", runBlocking { desktop.db.songs().get("inlog") }?.title)
        }
        // One self-contained file: nothing of the phone's log beside it.
        assertEquals(listOf("base", "inlog"), TestDatabases.peek(desktopFile) { songIds() })
    }

    /** Version 14 only in the phone's log is still a newer database. */
    @Test
    fun aNewerVersionOnlyInThePhonesLogIsRefused() {
        val base = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        val db = TestDatabases.withRowsInTheLog(base, File(tmp.newFolder(), "prism.db")) { execSQL("PRAGMA user_version = 14") }
        val f = zip(text("prism-backup.json", manifest()), "databases/prism.db" to db.readBytes(),
            "databases/prism.db-wal" to File(db.path + "-wal").readBytes())
        DesktopDatabase.open(File(tmp.newFolder("desktop"), "prism.db")).use { desktop ->
            try {
                PhoneBackup.read(f, work).use { importLibrary(it, desktop, keepIn = File(tmp.root, "kept")) }
                fail("a version 14 database came in")
            } catch (e: PhoneBackupException) {
                assertEquals("That backup is from a newer Prism; update first", e.message)
            }
            assertEquals(0, runBlocking { desktop.db.desktopLibrary().songCount() })
        }
    }

    /** A log that's junk (not SQLite's) is ignored as SQLite ignores it: what the main file holds comes in. */
    @Test
    fun aJunkLogIsIgnored() {
        val db = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        val f = zip(text("prism-backup.json", manifest()), "databases/prism.db" to db.readBytes(),
            "databases/prism.db-wal" to ByteArray(8192) { (it * 31).toByte() })
        DesktopDatabase.open(File(tmp.newFolder("desktop"), "prism.db")).use { desktop ->
            val done = PhoneBackup.read(f, work).use { importLibrary(it, desktop, keepIn = File(tmp.root, "kept")) } as LibraryImport.Imported
            assertEquals(1, done.songs)
        }
    }

    /** A database whose pages are broken past a good header: SQLite's own error becomes the plain words. */
    @Test
    fun aBrokenDatabaseWithALogIsRefusedInPlainWords() {
        val good = TestDatabases.phoneBuilt(File(tmp.newFolder(), "prism.db"))
        val base = TestDatabases.withRowsInTheLog(good, File(tmp.newFolder(), "prism.db")) { execSQL(TestDatabases.songSql("x", "Made-up x")) }
        val broken = base.readBytes().also { b -> for (i in 100 until b.size) b[i] = (i * 7).toByte() }
        val f = zip(text("prism-backup.json", manifest()), "databases/prism.db" to broken,
            "databases/prism.db-wal" to File(base.path + "-wal").readBytes().also { w -> for (i in 32 until w.size) w[i] = (i * 13).toByte() })
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        DesktopDatabase.open(desktopFile).use { desktop ->
            runBlocking { desktop.lyrics.put(LyricsEntity("d1", "LRCLIB", true, "[00:02.00] desktop line", 2)) }
            try {
                PhoneBackup.read(f, work).use { importLibrary(it, desktop, keepIn = File(tmp.root, "kept")) }
                fail("a broken database came in")
            } catch (e: PhoneBackupException) {
                assertEquals("That file isn't a Prism backup", e.message)
            }
            assertEquals("[00:02.00] desktop line", runBlocking { desktop.lyrics.get("d1", "LRCLIB") }?.content)
        }
    }

    @Test
    fun whatIsntAPrismBackupIsRefused() {
        fun refused(f: File, words: String) {
            try {
                PhoneBackup.read(f, work).close()
                fail("read $f")
            } catch (e: PhoneBackupException) {
                assertEquals(words, e.message)
            }
            assertEquals("nothing left unpacked", emptyList<String>(), work.list()?.toList().orEmpty())
        }
        val notPrism = "That file isn't a Prism backup"
        refused(zip(text("prism-backup.json", manifest(app = ""))), notPrism)
        refused(zip(text("prism-backup.json", manifest(bring = true))), notPrism)
        refused(zip(text("readme.txt", "hello")), notPrism)
        refused(zip(text("prism-backup.json", "{not json")), notPrism)
        refused(File(tmp.root, "plain.zip").apply { writeText("not a zip at all") }, notPrism)
        refused(zip(text("prism-backup.json", manifest(format = 3))), "That backup is from a newer Prism; update first")
    }

    /** Entries that try to climb out, or are bigger than they could be, never land anywhere. */
    @Test
    fun theZipIsNotTrusted() {
        val outside = File(tmp.root, "evil.txt")
        val f = zip(text("prism-backup.json", manifest()), text("../evil.txt", "x"), text("databases/../../evil.txt", "x"),
            text("/evil.txt", "x"), "databases/prism.db" to phoneDb().readBytes())
        PhoneBackup.read(f, work).use { b -> assertTrue(b.database!!.db.canonicalPath.startsWith(work.canonicalPath)) }
        assertFalse(outside.exists())
        // An entry over its limit is refused, whatever it says its size is.
        try {
            PhoneBackup.read(backupWith(phoneDb()), work, PhoneBackup.Limits(database = 1024)).close()
            fail("a database over the limit was read")
        } catch (e: PhoneBackupException) {
            assertTrue(e.cause!!.message!!, "over 1024 bytes" in e.cause!!.message!!)
        }
        try {
            PhoneBackup.read(zip(text("prism-backup.json", manifest() + " ".repeat(5000))), work, PhoneBackup.Limits(manifest = 4096)).close()
            fail("a manifest over the limit was read")
        } catch (_: PhoneBackupException) {
        }
        assertEquals(emptyList<String>(), work.list()!!.toList())
    }

    @Test
    fun aPhoneLibraryReplacesAnEmptyDesktopOne() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        val kept = File(tmp.root, "kept")
        DesktopDatabase.open(desktopFile).use { desktop ->
            runBlocking { desktop.lyrics.put(LyricsEntity("d1", "LRCLIB", true, "[00:02.00] desktop line", 2)) }
            val result = PhoneBackup.read(backupWith(phoneDb()), work).use { importLibrary(it, desktop, keepIn = kept) }
            result as LibraryImport.Imported
            assertEquals(13, result.fromVersion)
            assertEquals(1, result.songs)
            assertEquals(2, result.plays)
            // The phone's rows are the desktop's now, through the same holder (and its lyric cache).
            runBlocking {
                assertEquals(2, desktop.db.desktopLibrary().playCount())
                assertEquals("Made-up phone song", desktop.db.songs().get("p1")?.title)
                assertEquals("[00:01.00] made-up line", desktop.lyrics.get("p1", "LRCLIB")?.content)
            }
            // The desktop's own file was kept first.
            assertTrue(result.keptCopy.isFile)
            assertEquals(kept.canonicalFile, result.keptCopy.parentFile.canonicalFile)
        }
        // And it all stays after closing.
        DesktopDatabase.open(desktopFile).use { assertEquals(2, runBlocking { it.db.desktopLibrary().playCount() }) }
        assertEquals(emptyList<String>(), work.list()!!.toList())
    }

    @Test
    fun aDesktopWithItsOwnLibraryIsOnlyReplacedWhenAsked() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        val kept = File(tmp.root, "kept")
        DesktopDatabase.open(desktopFile).use { desktop ->
            runBlocking {
                desktop.db.songs().upsert(SongEntity("d1", "Made-up desktop song", "Desk", null, null, null, 100, null))
                desktop.db.plays().insert(PlayEventEntity(songId = "d1", timestamp = 1, playedMs = 20_000))
            }
            PhoneBackup.read(backupWith(phoneDb()), work).use { b ->
                assertEquals(LibraryImport.DesktopHasLibrary, importLibrary(b, desktop, keepIn = kept))
                assertEquals("nothing changed", "Made-up desktop song", runBlocking { desktop.db.songs().get("d1") }?.title)
                assertFalse(kept.exists() && kept.list()!!.isNotEmpty())

                val done = importLibrary(b, desktop, replace = true, keepIn = kept) as LibraryImport.Imported
                assertNull(runBlocking { desktop.db.songs().get("d1") })
                // The desktop's library is in the kept copy, whole.
                DesktopDatabase.open(done.keptCopy).use { old ->
                    assertEquals("Made-up desktop song", runBlocking { old.db.songs().get("d1") }?.title)
                }
            }
        }
    }

    @Test
    fun anOlderPhoneDatabaseIsMigratedOnTheWayIn() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        DesktopDatabase.open(desktopFile).use { desktop ->
            val result = PhoneBackup.read(backupWith(oldPhoneDb(4)), work).use { importLibrary(it, desktop, keepIn = File(tmp.root, "kept")) }
            assertEquals(4, (result as LibraryImport.Imported).fromVersion)
            runBlocking {
                assertEquals("Old Artist", desktop.db.songs().get("old1")?.primaryArtist)
                assertEquals(1, desktop.db.desktopLibrary().playCount())
            }
        }
        assertEquals(13, DesktopDatabase.versionOf(desktopFile))
    }

    @Test
    fun aNewerPhoneDatabaseIsRefusedAndTheDesktopsStaysAsItWas() {
        val newer = File(tmp.newFolder(), "prism.db")
        BundledSQLiteDriver().open(newer.absolutePath).apply {
            execSQL("CREATE TABLE songs (id TEXT)")
            execSQL("PRAGMA user_version = 14")
            close()
        }
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        DesktopDatabase.open(desktopFile).use { desktop ->
            runBlocking { desktop.lyrics.put(LyricsEntity("d1", "LRCLIB", true, "[00:02.00] desktop line", 2)) }
            PhoneBackup.read(backupWith(newer), work).use { b ->
                try {
                    importLibrary(b, desktop, keepIn = File(tmp.root, "kept"))
                    fail("a version 14 database was brought in")
                } catch (e: PhoneBackupException) {
                    assertEquals("That backup is from a newer Prism; update first", e.message)
                }
                // The backup's own file wasn't touched either.
                assertArrayEquals(newer.readBytes(), b.database!!.db.readBytes())
            }
            assertEquals("[00:02.00] desktop line", runBlocking { desktop.lyrics.get("d1", "LRCLIB") }?.content)
        }
        assertFalse(File(tmp.root, "kept").exists())
    }

    @Test
    fun aBackupWithoutHistoryHasNoLibraryToBringIn() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        DesktopDatabase.open(desktopFile).use { desktop ->
            PhoneBackup.read(backupWith(null), work).use { assertEquals(LibraryImport.NoLibraryInBackup, importLibrary(it, desktop)) }
        }
    }

    @Test
    fun aCorruptDatabaseInABackupIsRefused() {
        val desktopFile = File(tmp.newFolder("desktop"), "prism.db")
        val junk = File(tmp.newFolder(), "prism.db").apply { writeBytes(ByteArray(4096) { 7 }) }
        DesktopDatabase.open(desktopFile).use { desktop ->
            PhoneBackup.read(backupWith(junk), work).use { b ->
                try {
                    importLibrary(b, desktop, keepIn = File(tmp.root, "kept"))
                    fail("junk was brought in")
                } catch (e: PhoneBackupException) {
                    assertEquals("That file isn't a Prism backup", e.message)
                }
            }
            assertEquals(0, runBlocking { desktop.db.desktopLibrary().songCount() })
        }
    }
}
