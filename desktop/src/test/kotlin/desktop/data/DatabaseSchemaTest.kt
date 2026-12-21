package desktop.data

import com.prism.music.data.db.PrismDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The desktop's database must be the phone's, so a phone's prism.db opens here as it is: the schema Room exports for
 * the desktop (desktop/schemas, written by the build) is compared with the phone's (app/schemas) piece by piece.
 */
class DatabaseSchemaTest {
    private val schemaDir = "com.prism.music.data.db.PrismDatabase"
    private val phoneDir = File("../app/schemas/$schemaDir")
    private val desktopDir = File("schemas/$schemaDir")

    private fun database(f: File): JsonObject = Json.parseToJsonElement(f.readText()).jsonObject["database"]!!.jsonObject

    @Test
    fun theDesktopSchemaIsThePhonesVersion13() {
        val phone = database(File(phoneDir, "${PrismDatabase.VERSION}.json"))
        val desktop = database(File(desktopDir, "${PrismDatabase.VERSION}.json"))
        assertEquals("schema differences from the phone's ${PrismDatabase.VERSION}.json", emptyList<String>(), SchemaDiff.of(phone, desktop))
    }

    /** When the phone's database moves on (a 14.json), the desktop must follow before it can read new backups. */
    @Test
    fun thePhonesNewestSchemaIsTheOneTheDesktopReads() {
        val newest = phoneDir.listFiles()!!.mapNotNull { it.name.removeSuffix(".json").toIntOrNull() }.max()
        assertEquals("the phone's database is at version $newest: copy its new tables and migration to the desktop", PrismDatabase.VERSION, newest)
    }

    /** The comparison itself finds each kind of difference (a check that can't fail checks nothing). */
    @Test
    fun theComparisonCatchesEveryKindOfDifference() {
        val phone = database(File(phoneDir, "${PrismDatabase.VERSION}.json"))
        fun changed(edit: (MutableMap<String, Any?>) -> Unit): List<String> {
            @Suppress("UNCHECKED_CAST")
            val m = toPlain(phone) as MutableMap<String, Any?>
            edit(m)
            return SchemaDiff.of(phone, toJson(m) as JsonObject)
        }
        @Suppress("UNCHECKED_CAST")
        fun table(m: MutableMap<String, Any?>, name: String) =
            (m["entities"] as List<MutableMap<String, Any?>>).first { it["tableName"] == name }
        @Suppress("UNCHECKED_CAST")
        fun field(m: MutableMap<String, Any?>, t: String, col: String) =
            (table(m, t)["fields"] as List<MutableMap<String, Any?>>).first { it["columnName"] == col }

        assertTrue(changed { it["identityHash"] = "0" }.any { "identity hash" in it })
        assertTrue(changed { field(it, "songs", "artistId")["notNull"] = true }.any { "songs.artistId" in it && "notNull" in it })
        assertTrue(changed { field(it, "songs", "durationSec")["affinity"] = "TEXT" }.any { "songs.durationSec" in it })
        assertTrue(changed { field(it, "songs", "primaryArtist").remove("defaultValue") }.any { "songs.primaryArtist" in it })
        assertTrue(changed { @Suppress("UNCHECKED_CAST") (table(it, "songs")["fields"] as MutableList<Any?>).removeLast() }.any { "songs" in it })
        assertTrue(changed { (table(it, "play_events")["primaryKey"] as MutableMap<String, Any?>)["autoGenerate"] = false }.any { "play_events" in it && "primary key" in it })
        assertTrue(changed { (table(it, "releases")["indices"] as MutableList<Any?>).clear() }.any { "releases" in it && "index" in it })
        assertTrue(changed { (it["entities"] as MutableList<Any?>).removeAt(0) }.any { "songs" in it })
        assertTrue(changed { (it["views"] as MutableList<Any?>).clear() }.any { "counted_plays" in it })
        // The phone's version 13 has no foreign keys: one added on either side is a difference.
        val fk = mutableMapOf<String, Any?>("table" to "songs", "onDelete" to "CASCADE", "onUpdate" to "NO ACTION",
            "columns" to mutableListOf<Any?>("songId"), "referencedColumns" to mutableListOf<Any?>("id"))
        assertTrue(changed { table(it, "play_events")["foreignKeys"] = mutableListOf<Any?>(fk) }.any { "play_events" in it && "foreign key" in it })
        assertTrue(changed { (it["setupQueries"] as MutableList<Any?>).removeLast() }.any { "setup quer" in it })
        assertTrue(changed { it.remove("setupQueries") }.any { "setup quer" in it })
    }

    /** The comparison looks at foreign keys and setup queries on purpose (Room checks the first when it opens a file). */
    @Test
    fun foreignKeysAndSetupQueriesAreCompared() {
        val phone = database(File(phoneDir, "${PrismDatabase.VERSION}.json"))
        val desktop = database(File(desktopDir, "${PrismDatabase.VERSION}.json"))
        assertEquals(SchemaDiff.setupQueries(phone), SchemaDiff.setupQueries(desktop))
        assertTrue("the setup queries are read", SchemaDiff.setupQueries(phone).isNotEmpty())
        val tables = (phone["entities"] as JsonArray).map { it.jsonObject["tableName"]!!.jsonPrimitive.content }
        for (t in tables) assertEquals(t, SchemaDiff.foreignKeys(phone, t), SchemaDiff.foreignKeys(desktop, t))
    }

    private fun toPlain(e: JsonElement): Any? = when (e) {
        is JsonObject -> e.mapValuesTo(LinkedHashMap()) { toPlain(it.value) }
        is JsonArray -> e.mapTo(ArrayList()) { toPlain(it) }
        JsonNull -> null
        is JsonPrimitive -> if (e.isString) e.content else e.content.toBooleanStrictOrNull() ?: e.content.toLongOrNull() ?: e.content
    }

    private fun toJson(v: Any?): JsonElement = when (v) {
        null -> JsonNull
        is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k as String to toJson(x) })
        is List<*> -> JsonArray(v.map { toJson(it) })
        is Boolean -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        else -> JsonPrimitive(v.toString())
    }
}

/** The differences between two exported Room schemas ("database" objects), in words; empty when they're the same. */
object SchemaDiff {
    fun of(expected: JsonObject, actual: JsonObject): List<String> {
        val out = mutableListOf<String>()
        fun s(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content
        if (s(expected, "version") != s(actual, "version")) out += "version: ${s(expected, "version")} vs ${s(actual, "version")}"
        if (s(expected, "identityHash") != s(actual, "identityHash")) out += "identity hash: ${s(expected, "identityHash")} vs ${s(actual, "identityHash")}"

        fun byName(o: JsonObject, list: String, key: String) =
            (o[list] as? JsonArray).orEmpty().associateBy { it.jsonObject[key]!!.jsonPrimitive.content }.mapValues { it.value.jsonObject }
        val et = byName(expected, "entities", "tableName")
        val at = byName(actual, "entities", "tableName")
        (et.keys - at.keys).forEach { out += "table $it: missing" }
        (at.keys - et.keys).forEach { out += "table $it: not in the phone's" }
        for (name in et.keys.intersect(at.keys)) {
            val e = et[name]!!
            val a = at[name]!!
            if (s(e, "createSql") != s(a, "createSql")) out += "$name: create SQL differs:\n  ${s(e, "createSql")}\n  ${s(a, "createSql")}"
            val ef = byName(e, "fields", "columnName")
            val af = byName(a, "fields", "columnName")
            (ef.keys - af.keys).forEach { out += "$name.$it: missing column" }
            (af.keys - ef.keys).forEach { out += "$name.$it: extra column" }
            if (ef.keys.toList() != af.keys.toList() && ef.keys == af.keys) out += "$name: column order differs"
            for (col in ef.keys.intersect(af.keys)) {
                for (k in listOf("affinity", "notNull", "defaultValue")) {
                    val x = s(ef[col]!!, k)
                    val y = s(af[col]!!, k)
                    if (x != y) out += "$name.$col: $k $x vs $y"
                }
            }
            fun pk(o: JsonObject) = o["primaryKey"]?.jsonObject?.let { p ->
                (p["columnNames"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content } to s(p, "autoGenerate")
            }
            if (pk(e) != pk(a)) out += "$name: primary key ${pk(e)} vs ${pk(a)}"
            val ei = byName(e, "indices", "name")
            val ai = byName(a, "indices", "name")
            (ei.keys - ai.keys).forEach { out += "$name: index $it missing" }
            (ai.keys - ei.keys).forEach { out += "$name: index $it extra" }
            for (i in ei.keys.intersect(ai.keys)) if (ei[i] != ai[i]) out += "$name: index $i differs: ${ei[i]} vs ${ai[i]}"
            val efk = foreignKeys(expected, name)
            val afk = foreignKeys(actual, name)
            (efk - afk).forEach { out += "$name: foreign key $it missing" }
            (afk - efk).forEach { out += "$name: foreign key $it extra" }
        }
        if (setupQueries(expected) != setupQueries(actual)) out += "setup queries differ: ${setupQueries(expected)} vs ${setupQueries(actual)}"
        val ev = byName(expected, "views", "viewName")
        val av = byName(actual, "views", "viewName")
        (ev.keys - av.keys).forEach { out += "view $it: missing" }
        (av.keys - ev.keys).forEach { out += "view $it: not in the phone's" }
        for (v in ev.keys.intersect(av.keys)) if (s(ev[v]!!, "createSql") != s(av[v]!!, "createSql")) out += "view $v: SQL differs"
        return out
    }

    /** A table's foreign keys (none when the export leaves them out), each as one comparable value. */
    fun foreignKeys(db: JsonObject, table: String): Set<JsonElement> =
        (db["entities"] as? JsonArray).orEmpty().map { it.jsonObject }.firstOrNull { it["tableName"]?.jsonPrimitive?.content == table }
            ?.let { (it["foreignKeys"] as? JsonArray).orEmpty().toSet() }.orEmpty()

    /** The statements Room runs on a new database (its master table and identity hash). */
    fun setupQueries(db: JsonObject): List<String> = (db["setupQueries"] as? JsonArray).orEmpty().map { it.jsonPrimitive.content }
}
