package androidx.sqlite.db

import android.database.Cursor
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement

/**
 * Desktop stand-in for Android's SupportSQLiteDatabase, as far as the shared smart playlists use one (a temporary table,
 * then queries): each call runs on the connection [on] hands out (the transaction's own inside
 * com.prism.music.data.runInTransaction, so a temporary table and the queries after it share one connection).
 */
class SupportSQLiteDatabase(private val on: (block: (SQLiteConnection) -> Any?) -> Any?) {
    fun execSQL(sql: String) { on { c -> c.prepare(sql).use { it.step() } } }

    fun execSQL(sql: String, bindArgs: Array<out Any?>) { on { c -> c.prepare(sql).use { s -> bind(s, bindArgs.asList()); s.step() } } }

    fun query(sql: String): Cursor = on { c -> Cursor.readAll(c.prepare(sql)) } as Cursor

    fun query(q: SupportSQLiteQuery): Cursor = on { c ->
        val s = c.prepare(q.sql)
        try {
            bind(s, q.args)
        } catch (t: Throwable) {
            runCatching { s.close() }
            throw t
        }
        Cursor.readAll(s)
    } as Cursor

    companion object {
        /** [args] on [s]'s `?`s in order, each as SQLite takes its kind. */
        fun bind(s: SQLiteStatement, args: List<Any?>) = args.forEachIndexed { i, a ->
            val n = i + 1
            when (a) {
                null -> s.bindNull(n)
                is Boolean -> s.bindLong(n, if (a) 1 else 0)
                is Int -> s.bindLong(n, a.toLong())
                is Long -> s.bindLong(n, a)
                is Short -> s.bindLong(n, a.toLong())
                is Float -> s.bindDouble(n, a.toDouble())
                is Double -> s.bindDouble(n, a)
                is ByteArray -> s.bindBlob(n, a)
                else -> s.bindText(n, a.toString())
            }
        }
    }
}
