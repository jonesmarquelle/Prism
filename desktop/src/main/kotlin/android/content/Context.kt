package android.content

/**
 * Desktop stand-in for the few parts of Android's Context the shared engine touches (spike only). A real :core module
 * would take these as small interfaces instead (see .claude/plan-desktop.md).
 */
open class Context(val dataDir: java.io.File = java.io.File(System.getProperty("user.home"), ".prism-desktop-spike")) {
    open val applicationContext: Context get() = this
    open val cacheDir: java.io.File get() = java.io.File(dataDir, "cache").apply { mkdirs() }
    /** The data folder itself, as on Android (the shared AppFonts keeps imported fonts in `fonts/` under it). */
    open val filesDir: java.io.File get() = dataDir
    /** Opens picked files (a file: URI on the desktop) for the shared code that reads them. */
    open val contentResolver: ContentResolver get() = ContentResolver

    @Suppress("UNCHECKED_CAST")
    open fun <T> getSystemService(c: Class<T>): T? = when (c) {
        android.net.ConnectivityManager::class.java -> android.net.ConnectivityManager() as T
        else -> null
    }
    /** The memory callbacks the shared seasonal backgrounds register (a computer never asks to trim memory). */
    @Suppress("UNUSED_PARAMETER") open fun registerComponentCallbacks(callbacks: ComponentCallbacks2) {}
    @Suppress("UNUSED_PARAMETER") open fun unregisterComponentCallbacks(callbacks: ComponentCallbacks2) {}
    open fun getSharedPreferences(name: String, mode: Int): SharedPreferences = MemoryPrefs()
    /** desktop/picture (B28) and desktop/sound: the shared VideoSync's and Mix scan's debug dump folder (both off on the
     *  desktop unless a debug folder is made there): the data folder. */
    @Suppress("UNUSED_PARAMETER") open fun getExternalFilesDir(type: String?): java.io.File? = dataDir
    /** The app's packed files (the phone's assets/): read from the desktop's resources, under `assets/`. */
    open val assets: AssetManager get() = AssetManager
    /** Prism's id, as Android names the app (the shared support asks read it with [packageManager]). */
    open val packageName: String get() = "com.prism.music"
    /** When Prism was first run with this folder (the shared support asks' quiet first week): [android.content.pm.PackageManager]. */
    open val packageManager: android.content.pm.PackageManager get() = android.content.pm.PackageManager(dataDir)
    /** The screen's size, for the shared player's cover decode size (a large desktop screen; the window may be any size). */
    open val resources: Resources get() = Resources
    companion object { const val MODE_PRIVATE = 0 }
}

interface SharedPreferences {
    fun getString(key: String, def: String?): String?
    val all: Map<String, *>
    fun edit(): Editor

    // Booleans and sets of strings are kept as text ("true", a JSON list) in the same map.
    fun getBoolean(key: String, def: Boolean): Boolean = getString(key, null)?.toBooleanStrictOrNull() ?: def
    // Numbers too (the shared Last.fm client keeps a time): as text in the same map.
    fun getLong(key: String, def: Long): Long = getString(key, null)?.toLongOrNull() ?: def
    // And counts (the shared Spotify guard's failures).
    fun getInt(key: String, def: Int): Int = getString(key, null)?.toIntOrNull() ?: def
    fun getFloat(key: String, def: Float): Float = getString(key, null)?.toFloatOrNull() ?: def
    fun contains(key: String): Boolean = getString(key, null) != null
    fun getStringSet(key: String, def: Set<String>?): Set<String>? =
        getString(key, null)?.let { runCatching { kotlinx.serialization.json.Json.decodeFromString<List<String>>(it).toSet() }.getOrNull() } ?: def

    /** Changes aren't announced on the desktop (the shared Spotify store registers one; nothing calls it here). */
    fun interface OnSharedPreferenceChangeListener { fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) }
    fun registerOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {}
    fun unregisterOnSharedPreferenceChangeListener(listener: OnSharedPreferenceChangeListener) {}

    interface Editor {
        fun putString(key: String, value: String?): Editor
        fun remove(key: String): Editor
        fun clear(): Editor
        fun apply()
        fun commit(): Boolean
        fun putBoolean(key: String, value: Boolean): Editor = putString(key, value.toString())
        fun putLong(key: String, value: Long): Editor = putString(key, value.toString())
        fun putInt(key: String, value: Int): Editor = putString(key, value.toString())
        fun putFloat(key: String, value: Float): Editor = putString(key, value.toString())
        fun putStringSet(key: String, value: Set<String>?): Editor =
            putString(key, value?.let { kotlinx.serialization.json.Json.encodeToString(it.toList()) })
    }
}

/** Kept in memory for the spike; the real app would back it with a file. */
class MemoryPrefs : SharedPreferences {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun getString(key: String, def: String?) = map[key] ?: def
    override val all: Map<String, *> get() = HashMap(map)
    override fun edit() = object : SharedPreferences.Editor {
        override fun putString(key: String, value: String?) = apply { if (value == null) map.remove(key) else map[key] = value }
        override fun remove(key: String) = apply { map.remove(key) }
        override fun clear() = apply { map.clear() }
        override fun apply() {}
        override fun commit() = true
    }
}

/**
 * Desktop stand-in for Android's ContentResolver: a picked file is a plain `file:` URI here, so it opens as a file and
 * its display name is the file's name.
 */
object ContentResolver {
    fun openInputStream(uri: android.net.Uri): java.io.InputStream? = runCatching { fileOf(uri).inputStream() }.getOrNull()

    // desktop/offline: a file's descriptor (the shared EmbeddedLyrics.kt's reader opens one).
    @Suppress("UNUSED_PARAMETER")
    fun openFileDescriptor(uri: android.net.Uri, mode: String): android.os.ParcelFileDescriptor? =
        runCatching { android.os.ParcelFileDescriptor(fileOf(uri).inputStream()) }.getOrNull()

    @Suppress("UNUSED_PARAMETER")
    fun query(uri: android.net.Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? =
        runCatching { fileOf(uri).name }.getOrNull()?.let { name -> Cursor(listOf(name)) }

    private fun fileOf(uri: android.net.Uri): java.io.File = java.io.File(java.net.URI(uri.toString()))
}

/** One row of [ContentResolver.query]'s answer. */
class Cursor(private val row: List<String>) : java.io.Closeable {
    fun moveToFirst(): Boolean = row.isNotEmpty()
    fun getString(column: Int): String? = row.getOrNull(column)
    override fun close() {}
}

/** Desktop stand-in for Android's AssetManager: the phone's assets the desktop packs (resources under `assets/`). */
object AssetManager {
    fun open(name: String): java.io.InputStream =
        AssetManager::class.java.getResourceAsStream("/assets/$name") ?: throw java.io.FileNotFoundException(name)
}

/** Desktop stand-in for Android's Resources: only the screen's size the shared player reads. */
object Resources {
    class DisplayMetrics(@JvmField val widthPixels: Int, @JvmField val heightPixels: Int)
    val displayMetrics = DisplayMetrics(1920, 1080)
    /** The language Prism shows (the shared holiday covers name their picture files by it). */
    val configuration: LocaleConfiguration get() = LocaleConfiguration
    object LocaleConfiguration {
        val locales: List<java.util.Locale> get() = listOf(com.prism.music.Strings.activeLocale())
    }
}

/** Desktop stand-in for Android's memory callbacks (the shared seasonal backgrounds let their picture go on these). */
interface ComponentCallbacks2 {
    fun onTrimMemory(level: Int)
    fun onConfigurationChanged(newConfig: android.content.res.Configuration)
    fun onLowMemory()
    companion object { const val TRIM_MEMORY_UI_HIDDEN = 20 }
}
