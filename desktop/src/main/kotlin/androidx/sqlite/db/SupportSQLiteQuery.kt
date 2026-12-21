package androidx.sqlite.db

/**
 * Desktop stand-in for Android's SupportSQLiteQuery, as far as the shared listening clock builds one
 * (com.prism.music.data.imports.LocalClock): its SQL and the values for its `?`, in order. Room on the JVM runs it as a
 * RoomRawQuery (com.prism.music.data.imports.DesktopClock.kt).
 */
interface SupportSQLiteQuery {
    val sql: String
    val args: List<Any?>
}

class SimpleSQLiteQuery(override val sql: String, bindArgs: Array<out Any?>? = null) : SupportSQLiteQuery {
    override val args: List<Any?> = bindArgs?.toList().orEmpty()
}
