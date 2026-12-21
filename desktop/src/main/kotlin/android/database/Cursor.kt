package android.database

import androidx.sqlite.SQLiteStatement
import java.io.Closeable

/**
 * Desktop stand-in for Android's Cursor, as far as the shared smart playlists and tags read one: rows read whole when
 * the query runs (so nothing stays open on a connection), then walked with [moveToFirst] / [moveToNext].
 */
class Cursor(private val names: List<String>, private val rows: List<Array<Any?>>) : Closeable {
    private var at = -1

    val count: Int get() = rows.size

    fun moveToFirst(): Boolean { at = 0; return rows.isNotEmpty() }
    fun moveToNext(): Boolean { at++; return at < rows.size }

    fun getColumnIndexOrThrow(name: String): Int = names.indexOf(name).takeIf { it >= 0 } ?: throw IllegalArgumentException("no column $name")
    fun getColumnIndex(name: String): Int = names.indexOf(name)

    private fun value(i: Int): Any? = rows[at][i]
    fun isNull(i: Int): Boolean = value(i) == null
    /**
     * The text in column [i]; null for NULL, as on Android, where it comes typed as Java's String (so the shared code
     * uses it both as a String and with `.orEmpty()`). Kotlin has no such type: an unchecked cast hands the null through.
     */
    fun getString(i: Int): String = platform(value(i)?.let { if (it is ByteArray) String(it) else it.toString() })
    fun getLong(i: Int): Long = when (val v = value(i)) { null -> 0L; is Long -> v; is Double -> v.toLong(); else -> v.toString().toLongOrNull() ?: 0L }
    fun getInt(i: Int): Int = getLong(i).toInt()
    fun getDouble(i: Int): Double = when (val v = value(i)) { null -> 0.0; is Double -> v; is Long -> v.toDouble(); else -> v.toString().toDoubleOrNull() ?: 0.0 }
    fun getFloat(i: Int): Float = getDouble(i).toFloat()

    override fun close() {}

    companion object {
        @Suppress("UNCHECKED_CAST")
        private fun <T> platform(v: Any?): T = v as T

        /** Every row [s] gives, read now; [s] is closed after. */
        fun readAll(s: SQLiteStatement): Cursor = s.use { st ->
            val names = st.getColumnNames()
            val rows = ArrayList<Array<Any?>>()
            while (st.step()) rows += Array(names.size) { i ->
                when (st.getColumnType(i)) {
                    androidx.sqlite.SQLITE_DATA_NULL -> null
                    androidx.sqlite.SQLITE_DATA_INTEGER -> st.getLong(i)
                    androidx.sqlite.SQLITE_DATA_FLOAT -> st.getDouble(i)
                    androidx.sqlite.SQLITE_DATA_BLOB -> st.getBlob(i)
                    else -> st.getText(i)
                }
            }
            Cursor(names, rows)
        }
    }
}
