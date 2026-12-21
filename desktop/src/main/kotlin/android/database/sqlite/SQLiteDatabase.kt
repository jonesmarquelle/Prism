package android.database.sqlite

import android.database.Cursor
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import java.io.Closeable

/**
 * Desktop stand-in for Android's SQLiteDatabase, as far as the shared tags read a database file Room hasn't opened
 * (TagStore.readFrom, after a restore): opened read-only on the bundled SQLite, queried, closed.
 */
class SQLiteDatabase private constructor(private val c: SQLiteConnection) : Closeable {
    fun rawQuery(sql: String, args: Array<out String?>?): Cursor {
        val s = c.prepare(sql)
        try {
            args?.forEachIndexed { i, a -> if (a == null) s.bindNull(i + 1) else s.bindText(i + 1, a) }
        } catch (t: Throwable) {
            runCatching { s.close() }
            throw t
        }
        return Cursor.readAll(s)
    }

    override fun close() = c.close()

    companion object {
        /** SQLite's own SQLITE_OPEN_READONLY, which the bundled driver takes as it is. */
        const val OPEN_READONLY = 1

        @Suppress("UNUSED_PARAMETER")
        fun openDatabase(path: String, factory: Any?, flags: Int): SQLiteDatabase =
            SQLiteDatabase(BundledSQLiteDriver().open(path, OPEN_READONLY))
    }
}
