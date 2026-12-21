package desktop.data

import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.db.PrismDatabase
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

/**
 * The phone's migrations on the desktop, checked with the phone's own exported schemas (app/schemas 1 to 13): each old
 * schema is made as the phone made it, given rows, migrated, and must come out as version 13 with the rows still there.
 */
class MigrationTest {
    @get:Rule val tmp = TemporaryFolder()

    private val phoneSchemas = File("../app/schemas").absoluteFile.toPath()

    private fun helper(file: File) = MigrationTestHelper(
        schemaDirectoryPath = phoneSchemas,
        databasePath = file.toPath(),
        driver = BundledSQLiteDriver(),
        databaseClass = PrismDatabase::class,
    )

    /** A song and two plays, in columns every version has. */
    private fun SQLiteConnection.addHistory() {
        execSQL("INSERT INTO songs (id, title, artistName, artistId, albumTitle, albumId, durationSec, thumbnail, isVideo, liked, likedAt, lastPlayed, smartDownload) VALUES ('s1', 'Made-up song', 'Some Artist, Other Artist', 'UC1', 'An album', 'MPRE1', 200, NULL, 0, 1, 5, 6, 0)")
        execSQL("INSERT INTO play_events (songId, timestamp, playedMs) VALUES ('s1', 1000, 60000)")
        execSQL("INSERT INTO play_events (songId, timestamp, playedMs) VALUES ('s1', 2000, 120000)")
    }

    @Test
    fun everyOldVersionMigratesTo13KeepingTheHistory() {
        val reference = helper(tmp.newFile("reference.db").also { it.delete() }).createDatabase(PrismDatabase.VERSION)
        val expected = SchemaDump.of(reference)
        reference.close()
        for (from in 1 until PrismDatabase.VERSION) {
            val file = File(tmp.root, "from-$from.db")
            val h = helper(file)
            h.createDatabase(from).apply { addHistory(); close() }
            // Room's own check of every table, column, index and view against the desktop's (= the phone's) schema.
            val migrated = h.runMigrationsAndValidate(PrismDatabase.VERSION, PrismDatabase.MIGRATIONS.toList())
            assertEquals("from $from: schema after migrating", expected, SchemaDump.of(migrated))
            assertEquals("from $from: plays kept", listOf(1000L to 60000L, 2000L to 120000L),
                migrated.rows("SELECT timestamp, playedMs FROM play_events ORDER BY timestamp") { it.getLong(0) to it.getLong(1) })
            assertEquals("from $from: song kept", listOf("Made-up song"), migrated.rows("SELECT title FROM songs") { it.getText(0) })
            assertEquals("from $from: user_version", 13L, migrated.rows("PRAGMA user_version") { it.getLong(0) }.single())
            migrated.close()
        }
    }

    /** 7 → 8 fills in each song's main artist and drops genres guessed for untagged files, as on the phone. */
    @Test
    fun version8WorksOutTheMainArtist() {
        val file = File(tmp.root, "v7.db")
        val h = helper(file)
        h.createDatabase(7).apply {
            execSQL("INSERT INTO songs (id, title, artistName, artistId, albumTitle, albumId, durationSec, thumbnail, isVideo, liked, likedAt, lastPlayed, smartDownload) VALUES ('a', 'One', 'First Name, Second Name', 'UC1', NULL, NULL, 100, NULL, 0, 0, 0, 0, 0)")
            execSQL("INSERT INTO songs (id, title, artistName, artistId, albumTitle, albumId, durationSec, thumbnail, isVideo, liked, likedAt, lastPlayed, smartDownload) VALUES ('local:9', 'Two', 'Unknown artist', NULL, NULL, NULL, 100, NULL, 0, 0, 0, 0, 0)")
            execSQL("INSERT INTO songs (id, title, artistName, artistId, albumTitle, albumId, durationSec, thumbnail, isVideo, liked, likedAt, lastPlayed, smartDownload) VALUES ('b', 'Three', 'Solo', 'UC2', NULL, NULL, 100, NULL, 0, 0, 0, 0, 0)")
            execSQL("INSERT INTO genres (`key`, genre, fetchedAt) VALUES ('song2:local:9', 'pop', 1), ('artist2:unknownartist', 'rock', 1), ('song2:b', 'jazz', 1)")
            close()
        }
        val c = h.runMigrationsAndValidate(8, PrismDatabase.MIGRATIONS.toList())
        assertEquals(listOf("a" to "First Name", "b" to "Solo", "local:9" to ""),
            c.rows("SELECT id, primaryArtist FROM songs ORDER BY id") { it.getText(0) to it.getText(1) })
        assertEquals(listOf("song2:b"), c.rows("SELECT `key` FROM genres") { it.getText(0) })
        c.close()
    }

    /** A missing step is an error, never a fresh empty database: the history stays. */
    @Test
    fun aMissingMigrationNeverWipesTheHistory() {
        val file = File(tmp.root, "v12.db")
        helper(file).createDatabase(12).apply { addHistory(); close() }
        val room = Room.databaseBuilder<PrismDatabase>(name = file.absolutePath)
            .setDriver(BundledSQLiteDriver())
            .addMigrations(*PrismDatabase.MIGRATIONS.dropLast(1).toTypedArray())
            .build()
        try {
            runBlocking { room.desktopLibrary().songCount() }
            fail("opened without the 12 → 13 migration")
        } catch (_: IllegalStateException) {
        } finally {
            room.close()
        }
        val c = BundledSQLiteDriver().open(file.absolutePath)
        assertEquals(2L, c.rows("SELECT COUNT(*) FROM play_events") { it.getLong(0) }.single())
        assertEquals(12L, c.rows("PRAGMA user_version") { it.getLong(0) }.single())
        c.close()
    }

    @Test
    fun anOldDatabaseOpensThroughDesktopDatabase() {
        val file = File(tmp.root, "prism.db")
        helper(file).createDatabase(3).apply { addHistory(); close() }
        DesktopDatabase.open(file).use { db ->
            assertEquals(2, runBlocking { db.db.desktopLibrary().playCount() })
            assertEquals("Some Artist", runBlocking { db.db.songs().get("s1") }!!.primaryArtist)
        }
        assertEquals(13, DesktopDatabase.versionOf(file))
    }

    /** A database from a newer Prism is refused with a clear message, and not one byte of it changes. */
    @Test
    fun aNewerDatabaseIsRefusedAndLeftAlone() {
        val file = File(tmp.root, "newer.db")
        BundledSQLiteDriver().open(file.absolutePath).apply {
            execSQL("CREATE TABLE something_new (x INTEGER)")
            execSQL("PRAGMA user_version = 14")
            close()
        }
        val before = file.readBytes()
        try {
            DesktopDatabase.open(file).close()
            fail("a version 14 database was opened")
        } catch (e: DatabaseTooNewException) {
            assertEquals(14, e.version)
            assertTrue(e.message!!, "newer Prism" in e.message!! && "nothing was changed" in e.message!!)
        }
        assertArrayEquals(before, file.readBytes())
        assertFalse(File(file.path + "-wal").exists())
        assertFalse(File(file.path + "-shm").exists())
    }

    @Test
    fun somethingThatIsntADatabaseIsRefused() {
        val file = tmp.newFile("notes.db").apply { writeText("not a database".repeat(20)) }
        try {
            DesktopDatabase.open(file).close()
            fail("opened a text file")
        } catch (_: NotADatabaseException) {
        }
        assertEquals("not a database".repeat(20), file.readText())
    }

    /** The lyric cache is the real table now: what's saved is there after closing and opening again. */
    @Test
    fun lyricsSurviveReopening() {
        val file = File(tmp.root, "prism.db")
        DesktopDatabase.open(file).use { db ->
            runBlocking {
                db.lyrics.put(LyricsEntity("song1", "LRCLIB", synced = true, content = "[00:01.00] made-up line", fetchedAt = 42))
                db.lyrics.put(LyricsEntity("song1", "GENIUS", synced = false, content = "", fetchedAt = 43))
            }
        }
        DesktopDatabase.open(file).use { db ->
            runBlocking {
                assertEquals("[00:01.00] made-up line", db.lyrics.get("song1", "LRCLIB")?.content)
                // A cached "not found" is kept, but isn't lyrics.
                assertEquals("", db.lyrics.get("song1", "GENIUS")?.content)
                assertEquals(listOf("LRCLIB"), db.lyrics.allFor("song1").map { it.source })
            }
        }
    }
}

/** A database's shape as SQLite sees it: each table's columns, primary key and indices, and each view's SQL. */
object SchemaDump {
    fun of(c: SQLiteConnection): Map<String, Any> {
        val out = sortedMapOf<String, Any>()
        val objects = c.rows("SELECT type, name, sql FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' AND name NOT IN ('room_master_table', 'android_metadata')") {
            Triple(it.getText(0), it.getText(1), if (it.isNull(2)) "" else it.getText(2))
        }
        for ((type, name, sql) in objects) when (type) {
            "table" -> {
                out["table $name"] = c.rows("PRAGMA table_info(`$name`)") {
                    listOf(it.getText(1), it.getText(2).uppercase(), it.getLong(3), if (it.isNull(4)) null else it.getText(4), it.getLong(5))
                }
                out["indices $name"] = c.rows("PRAGMA index_list(`$name`)") { it.getText(1) to it.getLong(2) }
                    .filter { !it.first.startsWith("sqlite_autoindex") }
                    .map { (index, unique) -> listOf(index, unique, c.rows("PRAGMA index_info(`$index`)") { r -> r.getText(2) }) }
                    .sortedBy { it[0] as String }
                out["autoincrement $name"] = "AUTOINCREMENT" in sql.uppercase()
            }
            "view" -> out["view $name"] = sql.replace(Regex("\\s+"), " ").trim()
        }
        return out
    }
}

internal fun <T> SQLiteConnection.rows(sql: String, read: (androidx.sqlite.SQLiteStatement) -> T): List<T> =
    prepare(sql).use { s -> buildList { while (s.step()) add(read(s)) } }
