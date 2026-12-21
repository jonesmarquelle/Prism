package com.prism.music.data

import androidx.room.immediateTransaction
import androidx.room.useReaderConnection
import androidx.room.useWriterConnection
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import com.prism.music.data.db.PrismDatabase
import kotlinx.coroutines.runBlocking

/*
 * Desktop stand-ins for the two Android-only parts of Room the shared smart playlists (SmartPlaylists.kt) use:
 * `db.runInTransaction { }` and `db.openHelper.readableDatabase / writableDatabase` with raw SQL. Room on the JVM has
 * neither; these run the same SQL on Room's own connections. Inside [runInTransaction] every call goes to the
 * transaction's connection (so the temporary table the phone's code makes and the queries after it meet); outside, each
 * call takes a connection of its own for that one call.
 *
 * Room hands out its raw connection through RawConnectionAccessor, an interface internal to Room (so reached by name
 * here): the only way, on the JVM, to run SQL synchronously inside one of its transactions. DesktopSqlTest checks it.
 */

private val rawConnection = Class.forName("androidx.room.coroutines.RawConnectionAccessor").getMethod("getRawConnection")

/** The SQLite connection under Room's [connection] (a Transactor). */
internal fun raw(connection: Any): SQLiteConnection = rawConnection.invoke(connection) as SQLiteConnection

/** The transaction's connection on this thread, while [runInTransaction] runs its block. */
private val inTransaction = ThreadLocal<SQLiteConnection?>()

class DesktopOpenHelper internal constructor(private val db: PrismDatabase) {
    val writableDatabase: SupportSQLiteDatabase get() = SupportSQLiteDatabase { block -> on(write = true, block) }
    val readableDatabase: SupportSQLiteDatabase get() = SupportSQLiteDatabase { block -> on(write = false, block) }

    private fun on(write: Boolean, block: (SQLiteConnection) -> Any?): Any? {
        inTransaction.get()?.let { return block(it) }
        return runBlocking {
            if (write) db.useWriterConnection { t -> block(raw(t)) }
            else db.useReaderConnection { t -> block(raw(t)) }
        }
    }
}

val PrismDatabase.openHelper: DesktopOpenHelper get() = DesktopOpenHelper(this)

/** [block] in one immediate transaction on the writer's connection: all of it is written, or (it throws) none. Blocking. */
fun <T> PrismDatabase.runInTransaction(block: () -> T): T {
    inTransaction.get()?.let { return block() }
    return runBlocking {
        useWriterConnection { t ->
            t.immediateTransaction {
                inTransaction.set(raw(t))
                try { block() } finally { inTransaction.set(null) }
            }
        }
    }
}
