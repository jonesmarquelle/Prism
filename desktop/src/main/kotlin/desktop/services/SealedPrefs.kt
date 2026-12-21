package desktop.services

import android.content.Context
import android.content.SharedPreferences
import desktop.signin.Protector
import desktop.signin.SealedFile
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * A prefs file that holds a secret (Last.fm's session), sealed for this Windows user as the sign-in is ([SealedFile],
 * Windows' DPAPI): the shared code keeps its prefs the phone's way, and on this computer they are never in a readable
 * file, nor in the settings file. Written whole on each [SharedPreferences.Editor.apply].
 */
class SealedPrefs(file: File, protector: Protector) : SharedPreferences {
    private val sealed = SealedFile(file, MAGIC, protector)
    private val map = ConcurrentHashMap<String, String>(load())

    private fun load(): Map<String, String> = runCatching {
        sealed.read()?.let { JSON.decodeFromString(SERIALIZER, it.decodeToString()) } ?: emptyMap()
    }.getOrElse {
        System.err.println("prefs: a sealed prefs file didn't open, starting empty: ${it.javaClass.simpleName}")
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
        override fun commit(): Boolean = synchronized(this@SealedPrefs) {
            if (clear) map.clear()
            puts.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
            runCatching {
                if (map.isEmpty()) sealed.delete() else sealed.write(JSON.encodeToString(SERIALIZER, HashMap(map)).encodeToByteArray())
                true
            }.getOrElse {
                System.err.println("prefs: couldn't save a sealed prefs file: ${it.javaClass.simpleName}")
                false
            }
        }
    }

    private companion object {
        const val MAGIC = "PRISMSP"
        val JSON = Json { ignoreUnknownKeys = true }
        val SERIALIZER = MapSerializer(String.serializer(), String.serializer())
    }
}

/** A [Context] for the shared clients whose prefs hold secrets: each prefs name is a [SealedPrefs] file in [dir]. */
class SealedPrefsContext(private val dir: File, private val protector: (purpose: String) -> Protector) : Context(dir) {
    private val opened = ConcurrentHashMap<String, SealedPrefs>()
    override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        opened.getOrPut(name) { SealedPrefs(File(dir, "$name.bin"), protector(name)) }
}
