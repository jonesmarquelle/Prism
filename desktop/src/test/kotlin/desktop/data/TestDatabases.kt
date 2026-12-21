package desktop.data

import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import com.prism.music.data.db.PrismDatabase
import java.io.File

/**
 * Databases as a phone leaves them, made with made-up rows: built from the phone's own exported schema (app/schemas),
 * and, for the write-ahead log cases, copied while a connection is still open, so rows are still in the -wal and not
 * yet in the main file (what a backup taken mid-use holds).
 */
object TestDatabases {
    private val phoneSchemas = File("../app/schemas").absoluteFile.toPath()

    fun songSql(id: String, title: String) =
        "INSERT INTO songs (id, title, artistName, artistId, albumTitle, albumId, durationSec, thumbnail, isVideo, liked, likedAt, lastPlayed, smartDownload) " +
            "VALUES ('$id', '$title', 'Made-up Artist', NULL, NULL, NULL, 200, NULL, 0, 0, 0, 0, 0)"

    fun playSql(id: String, at: Long) = "INSERT INTO play_events (songId, timestamp, playedMs) VALUES ('$id', $at, 60000)"

    /** A database at [version] made the phone's way (its exported schema, its identity hash), with one song and play. */
    fun phoneBuilt(file: File, version: Int = PrismDatabase.VERSION): File {
        file.parentFile.mkdirs()
        MigrationTestHelper(phoneSchemas, file.toPath(), BundledSQLiteDriver(), PrismDatabase::class)
            .createDatabase(version).apply {
                execSQL(songSql("base", "Made-up base song"))
                execSQL(playSql("base", 1))
                close()
            }
        return file
    }

    /**
     * [source] in WAL mode with [inLog] run on it and left in the log (no checkpoint), copied with its -wal to [to] while
     * still open. Returns [to].
     */
    fun withRowsInTheLog(source: File, to: File, inLog: SQLiteConnection.() -> Unit): File {
        val c = BundledSQLiteDriver().open(source.absolutePath)
        try {
            c.prepare("PRAGMA journal_mode=WAL").use { it.step() }
            c.prepare("PRAGMA wal_autocheckpoint=0").use { it.step() }
            c.inLog()
            to.parentFile.mkdirs()
            source.copyTo(to, overwrite = true)
            File(source.path + "-wal").copyTo(File(to.path + "-wal"), overwrite = true)
        } finally {
            c.close()
        }
        check(File(to.path + "-wal").length() > 0) { "nothing was left in the log" }
        return to
    }

    /** SQLite's own reading of [file] (and its log, if any), on a copy so nothing beside it changes. */
    fun <T> peek(file: File, read: SQLiteConnection.() -> T): T {
        val dir = kotlin.io.path.createTempDirectory("peek").toFile()
        try {
            val copy = File(dir, "x.db")
            file.copyTo(copy)
            File(file.path + "-wal").takeIf { it.exists() }?.copyTo(File(copy.path + "-wal"))
            val c = BundledSQLiteDriver().open(copy.absolutePath)
            try { return c.read() } finally { c.close() }
        } finally {
            dir.deleteRecursively()
        }
    }

    fun SQLiteConnection.songIds(): List<String> = rows("SELECT id FROM songs ORDER BY id") { it.getText(0) }
}
