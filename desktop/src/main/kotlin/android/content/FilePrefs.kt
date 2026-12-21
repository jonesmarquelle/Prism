package android.content

import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Desktop stand-in for a SharedPreferences file: the values in memory, written to [file] (JSON) on each [Editor.apply],
 * whole or not at all (a temporary file, then one rename). What the phone keeps in its prefs files (Made for you's
 * feedback, the exclusions) survives a restart the same way here.
 */
class FilePrefs(private val file: File) : SharedPreferences {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>(load())

    private fun load(): Map<String, String> = runCatching {
        if (!file.isFile) emptyMap() else JSON.decodeFromString(SERIALIZER, file.readText())
    }.getOrElse {
        System.err.println("prefs: couldn't read ${file.name}, starting empty: $it")
        emptyMap()
    }

    override fun getString(key: String, def: String?) = map[key] ?: def
    override val all: Map<String, *> get() = HashMap(map)

    override fun edit() = object : SharedPreferences.Editor {
        private val puts = LinkedHashMap<String, String?>()
        private var clear = false
        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun remove(key: String) = apply { puts[key] = null }
        override fun clear() = apply { clear = true }
        override fun apply() { commit() }
        override fun commit(): Boolean = synchronized(this@FilePrefs) {
            if (clear) map.clear()
            puts.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            save()
        }
    }

    private fun save(): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val part = File(file.path + ".part")
        part.writeText(JSON.encodeToString(SERIALIZER, HashMap(map)))
        Files.move(part.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        true
    }.getOrElse {
        System.err.println("prefs: couldn't save ${file.name}: $it")
        false
    }

    private companion object {
        val JSON = Json { ignoreUnknownKeys = true }
        val SERIALIZER = MapSerializer(String.serializer(), String.serializer())
    }
}

/** A [Context] whose prefs files live in [prefsDir] (one `<name>.json` each), kept once per name. */
class FilePrefsContext(private val prefsDir: File) : Context(prefsDir) {
    private val opened = java.util.concurrent.ConcurrentHashMap<String, FilePrefs>()
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        opened.getOrPut(name) { FilePrefs(File(prefsDir, "$name.json")) }

    companion object {
        private val shared = java.util.concurrent.ConcurrentHashMap<String, FilePrefsContext>()

        /**
         * The one context for [prefsDir] in this run: every part that reads or writes the same file (the song extras,
         * Made for you, smart downloads, sync) then holds the same [FilePrefs], so one never writes over another's change
         * with an old copy of the file.
         */
        fun shared(prefsDir: File): FilePrefsContext = shared.getOrPut(prefsDir.absoluteFile.normalize().path) { FilePrefsContext(prefsDir) }
    }
}
