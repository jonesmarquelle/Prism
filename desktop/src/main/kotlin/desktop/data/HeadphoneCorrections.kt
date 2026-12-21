package desktop.data

import com.prism.music.R
import com.prism.music.playback.EqProfile
import com.prism.music.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.net.URLDecoder

/**
 * Headphone correction on the desktop (the phone's HeadphoneEq): measured correction curves for thousands of headphones
 * from the AutoEq project on GitHub (MIT), each kept for the sound device it was picked for. Windows says which device
 * Prism's sound goes to ([outputName], desktop.os.OutputDeviceName); its correction plays whenever that device does, and
 * a device without one plays as it is. Kept in `headphone_eq.json` in Prism's data folder, the phone's bindings' shape.
 */
class HeadphoneCorrections(
    private val file: File?,
    private val http: OkHttpClient? = null,
    /** Where AutoEq's index is kept between runs (refreshed monthly). */
    private val cacheDir: File? = null,
    /** The name of the device Windows plays to now (null: unknown). */
    private val outputName: () -> String? = { null },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** One headphone in AutoEq's index: its name, who measured it (and on what), and its folder. */
    data class Entry(val name: String, val source: String, val rig: String?, val path: List<String>) {
        val by: String get() = if (rig != null) tr(R.string.on_4, source, rig) else source
    }

    /** Where the music is going: a sound device by its key and its name. */
    data class Output(val key: String, val name: String)

    @Serializable
    data class Binding(val deviceName: String, val profile: EqProfile, val strength: Float = 1f)

    private val json = Json { ignoreUnknownKeys = true }
    private val _bindings = MutableStateFlow(load())
    /** Device key → the correction picked for it. */
    val bindings: StateFlow<Map<String, Binding>> = _bindings

    @Volatile private var cachedOutput: Output? = null
    /** When [cachedOutput] was read (null: never, or a fresh read was asked for). */
    @Volatile private var outputReadAt: Long? = null
    private val reading = AtomicBoolean(false)
    /** Reads the device's name for [outputNow], so the player's thread never waits on Windows' audio service. */
    private val reader by lazy { Executors.newSingleThreadExecutor { r -> Thread(r, "prism-output-name").apply { isDaemon = true } } }

    private fun fresh(): Output? {
        val at = outputReadAt ?: return null
        return cachedOutput?.takeIf { clock() - at < OUTPUT_EVERY_MS }
    }

    /** The device playing now, looked at again at most every two seconds (reading it takes a few milliseconds). */
    fun output(): Output = fresh() ?: readNow()

    /** Reads the device again now (the page opening, a device changed). */
    fun refreshOutput(): Output = readNow()

    private fun readNow(): Output {
        val name = runCatching(outputName).getOrNull()?.takeIf { it.isNotBlank() }
        return (if (name == null) Output(DEFAULT_KEY, tr(R.string.headphones)) else Output("win:$name", name))
            .also { cachedOutput = it; outputReadAt = clock() }
    }

    /**
     * The device as last read, without ever waiting (the player asks each tick): when a look is due it's made on a thread
     * of its own, and the answer is here from the next call. Null until the first read has come back.
     */
    fun outputNow(): Output? {
        if (fresh() == null) readInBackground()
        return cachedOutput
    }

    private fun readInBackground() {
        if (!reading.compareAndSet(false, true)) return
        runCatching { reader.execute { try { readNow() } finally { reading.set(false) } } }.onFailure { reading.set(false) }
    }

    /** The correction for the device playing now, if one was picked for it. */
    fun active(): Binding? = _bindings.value[output().key]

    /** [active] without waiting ([outputNow]): for the player's thread. */
    fun activeNow(): Binding? = outputNow()?.let { _bindings.value[it.key] }

    fun bind(output: Output, profile: EqProfile, strength: Float = 1f) {
        _bindings.value = _bindings.value + (output.key to Binding(output.name, profile, strength.coerceIn(0f, 1f)))
        save()
    }

    fun setStrength(key: String, strength: Float) {
        val b = _bindings.value[key] ?: return
        _bindings.value = _bindings.value + (key to b.copy(strength = strength.coerceIn(0f, 1f)))
        save()
    }

    fun unbind(key: String) {
        _bindings.value = _bindings.value - key
        save()
    }

    private fun load(): Map<String, Binding> = runCatching {
        file?.takeIf { it.isFile }?.let { json.decodeFromString<Map<String, Binding>>(it.readText()) }
    }.getOrNull().orEmpty()

    @Synchronized private fun save() {
        val f = file ?: return
        runCatching {
            f.absoluteFile.parentFile?.mkdirs()
            val tmp = File(f.absoluteFile.parentFile, f.name + ".tmp")
            tmp.writeText(json.encodeToString(_bindings.value))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    // ------------------------------------------------------------------ AutoEq

    @Volatile private var indexCache: List<Entry>? = null

    /** Every headphone AutoEq has a correction for. Downloaded once (~0.9 MB) and refreshed monthly. */
    suspend fun index(): List<Entry> = withContext(Dispatchers.IO) {
        indexCache?.let { return@withContext it }
        val file = cacheDir?.let { File(it, "autoeq/INDEX.md") }
        val stale = file == null || !file.isFile || clock() - file.lastModified() > MONTH_MS
        val text = if (stale) {
            runCatching { get("$RAW/results/INDEX.md").also { t -> file?.let { it.parentFile?.mkdirs(); it.writeText(t) } } }
                .getOrElse { e -> if (file != null && file.isFile) file.readText() else throw e }
        } else file!!.readText()
        parseIndex(text).also { indexCache = it }
    }

    /** The headphones matching [query] (every word of it), best matches first; one row per measurement. */
    suspend fun search(query: String): List<Entry> = searchIn(index(), query)

    /** The correction for [e], from its ParametricEQ.txt. */
    suspend fun profile(e: Entry): EqProfile = withContext(Dispatchers.IO) {
        val url = HttpUrl.Builder().scheme("https").host("raw.githubusercontent.com")
            .addPathSegments("jaakkopasanen/AutoEq/master/results")
            .apply { e.path.forEach { addPathSegment(it) } }
            .addPathSegment("${e.name} ParametricEQ.txt")
            .build()
        EqProfile.parse(e.name, get(url.toString()), e.by) ?: throw IOException(tr(R.string.autoeq_s_file_for_had_no, e.name))
    }

    private fun get(url: String): String {
        val client = http ?: throw IOException(tr(R.string.you_re_offline_check_your_connection))
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException(tr(R.string.github_answered_http, resp.code))
            return resp.body.string()
        }
    }

    companion object {
        /** The key when Windows doesn't say which device plays (not on Windows, or it couldn't be read). */
        const val DEFAULT_KEY = "default"
        private const val OUTPUT_EVERY_MS = 2_000L
        private const val RAW = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master"
        private const val MONTH_MS = 30L * 24 * 3600 * 1000
        /** AutoEq's own recommendation order for measurement sources. */
        private val SOURCE_RANK = listOf("oratory1990", "crinacle", "Rtings", "Innerfidelity", "Headphone.com Legacy")
        private val LINE = Regex("""^- \[(.+?)]\(\./(.+?)\) by (.+?)(?: on (.+))?\s*$""")

        /** AutoEq's INDEX.md, as the phone reads it. */
        fun parseIndex(text: String): List<Entry> = text.lineSequence().mapNotNull { line ->
            val m = LINE.find(line) ?: return@mapNotNull null
            // The headphone's own folder (source / rig / name), which holds its "<name> ParametricEQ.txt".
            val segments = m.groupValues[2].split('/').map { URLDecoder.decode(it.replace("+", "%2B"), "UTF-8") }
            Entry(m.groupValues[1], m.groupValues[3].trim(), m.groupValues[4].takeIf { it.isNotBlank() }?.trim(), segments)
        }.toList()

        /** The phone's search: every word, names that start with the first word first, then AutoEq's source order, then the shortest. */
        fun searchIn(index: List<Entry>, query: String): List<Entry> {
            val words = normalize(query).split(' ').filter { it.isNotBlank() }
            if (words.isEmpty()) return emptyList()
            return index.asSequence()
                .map { it to normalize(it.name) }
                .filter { (_, n) -> words.all { w -> n.contains(w) } }
                .sortedWith(compareBy({ (_, n) -> if (n.startsWith(words.first())) 0 else 1 }, { (e, _) -> SOURCE_RANK.indexOf(e.source).let { if (it < 0) 99 else it } }, { (_, n) -> n.length }))
                .map { it.first }
                .take(60)
                .toList()
        }

        private fun normalize(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

        /**
         * The model in a device name to start the search with: Windows' "Headphones (WH-1000XM5)" → "WH-1000XM5", a
         * name people personalised ("Sam's AirPods Pro" → "AirPods Pro"). Generic names start it empty.
         */
        fun modelOf(deviceName: String): String {
            val inner = Regex("""\(([^()]+)\)\s*$""").find(deviceName)?.groupValues?.get(1)?.trim()
            val name = inner ?: deviceName
            if (name == tr(R.string.headphones) || name.contains("High Definition Audio", true) || name.contains("Realtek", true)) return ""
            return name.replace(Regex("""^.{1,30}?['’]s\s+"""), "").trim()
        }
    }
}
