package desktop.data.backup

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.w3c.dom.Element
import java.io.InputStream
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Android's saved-preference files (`shared_prefs/<name>.xml`) as a phone backup holds them, read and written:
 * `<map>` with `<string name="k">v</string>`, `<boolean name="k" value="true" />`, `<int>`, `<long>`, `<float>` and
 * `<set name="k"><string>a</string></set>`. The desktop keeps the same preferences as text (android.content.FilePrefs:
 * booleans as "true", sets as a JSON list), so [toDesktop] turns a file into that and [write] back into the phone's,
 * each value with the kind the phone reads it as.
 */
object AndroidPrefs {
    enum class Kind { STRING, BOOLEAN, INT, LONG, FLOAT, SET }

    /** One value with its kind. */
    data class Value(val kind: Kind, val text: String = "", val set: List<String> = emptyList())

    /** The largest file read (a phone's preference files are small; one this big isn't one). */
    const val MAX_BYTES = 32L shl 20

    /** The values of a phone's preference file by key; throws when it isn't one. */
    fun read(input: InputStream): Map<String, Value> {
        val f = DocumentBuilderFactory.newInstance().apply {
            // Nothing outside the file is ever read: no DTD, no entities.
            setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            setFeature("http://xml.org/sax/features/external-general-entities", false)
            setFeature("http://xml.org/sax/features/external-parameter-entities", false)
            isExpandEntityReferences = false
            isXIncludeAware = false
            isNamespaceAware = false
        }
        val doc = f.newDocumentBuilder().parse(input)
        val root = doc.documentElement ?: error("no root")
        require(root.tagName == "map") { "not a preferences file" }
        val out = LinkedHashMap<String, Value>()
        val kids = root.childNodes
        for (i in 0 until kids.length) {
            val e = kids.item(i) as? Element ?: continue
            val name = e.getAttribute("name").takeIf { e.hasAttribute("name") } ?: continue
            val v = when (e.tagName) {
                "string" -> Value(Kind.STRING, e.textContent.orEmpty())
                "boolean" -> e.getAttribute("value").toBooleanStrictOrNull()?.let { Value(Kind.BOOLEAN, it.toString()) }
                "int" -> e.getAttribute("value").toIntOrNull()?.let { Value(Kind.INT, it.toString()) }
                "long" -> e.getAttribute("value").toLongOrNull()?.let { Value(Kind.LONG, it.toString()) }
                "float" -> e.getAttribute("value").toFloatOrNull()?.let { Value(Kind.FLOAT, it.toString()) }
                "set" -> {
                    val items = e.childNodes
                    val list = (0 until items.length).mapNotNull { j -> (items.item(j) as? Element)?.takeIf { it.tagName == "string" }?.textContent }
                    Value(Kind.SET, set = list)
                }
                else -> null
            } ?: continue
            out[name] = v
        }
        return out
    }

    /** In a kinds map: the kind of every key not named (a file keyed by song ids, all one kind). */
    const val ANY_KEY = "*"

    /** [values] as the desktop keeps them (all text: a set as a JSON list). */
    fun toDesktop(values: Map<String, Value>): Map<String, String> = values.mapValues { (_, v) ->
        if (v.kind == Kind.SET) Json.encodeToString(STRINGS, v.set) else v.text
    }

    /**
     * The desktop's text values as the phone's file, each key the kind [kinds] names (every other key the kind named for
     * [ANY_KEY], else text). A value that doesn't read as its kind is left out rather than written as something the phone
     * would fail on.
     */
    fun fromDesktop(values: Map<String, String>, kinds: Map<String, Kind>): Map<String, Value> = values.entries
        .sortedBy { it.key }
        .mapNotNull { (k, text) ->
            val v = when (kinds[k] ?: kinds[ANY_KEY] ?: Kind.STRING) {
                Kind.STRING -> Value(Kind.STRING, text)
                Kind.BOOLEAN -> text.toBooleanStrictOrNull()?.let { Value(Kind.BOOLEAN, it.toString()) }
                Kind.INT -> text.toIntOrNull()?.let { Value(Kind.INT, it.toString()) }
                Kind.LONG -> text.toLongOrNull()?.let { Value(Kind.LONG, it.toString()) }
                Kind.FLOAT -> text.toFloatOrNull()?.let { Value(Kind.FLOAT, it.toString()) }
                Kind.SET -> runCatching { Json.decodeFromString(STRINGS, text) }.getOrNull()?.let { Value(Kind.SET, set = it) }
            }
            v?.let { k to it }
        }.toMap(LinkedHashMap())

    /** The phone's file for [values], as Android writes one. */
    fun write(values: Map<String, Value>): String = buildString {
        append("<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n")
        for ((k, v) in values) {
            val name = escape(k)
            when (v.kind) {
                Kind.STRING -> append("    <string name=\"").append(name).append("\">").append(escape(v.text)).append("</string>\n")
                Kind.SET -> {
                    append("    <set name=\"").append(name).append("\">\n")
                    v.set.forEach { append("        <string>").append(escape(it)).append("</string>\n") }
                    append("    </set>\n")
                }
                else -> append("    <").append(v.kind.name.lowercase()).append(" name=\"").append(name).append("\" value=\"").append(escape(v.text)).append("\" />\n")
            }
        }
        append("</map>\n")
    }

    /** Text safe in an XML file: the five marks escaped, and characters XML can't hold at all dropped. */
    private fun escape(s: String): String = buildString(s.length) {
        for (ch in s) when (ch) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            '"' -> append("&quot;")
            '\'' -> append("&apos;")
            '\t', '\n', '\r' -> append("&#").append(ch.code).append(';')
            else -> if (ch >= ' ' && ch != '￾' && ch != '￿') append(ch)
        }
    }

    private val STRINGS = ListSerializer(String.serializer())
}
