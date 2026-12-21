package desktop.core

import android.content.SharedPreferences
import com.prism.music.STRING_NAMES
import com.prism.music.PLURAL_NAMES
import com.prism.music.Strings
import com.prism.music.core.CoreLog
import com.prism.music.core.CorePlural
import com.prism.music.core.CoreStrings
import com.prism.music.core.CoreText
import com.prism.music.core.KeyValueStore
import com.prism.music.data.db.LyricsDao
import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.lyrics.CachedLyrics
import com.prism.music.data.lyrics.LyricsCache
import com.prism.music.data.stream.JsContext
import com.prism.music.data.stream.JsEngine
import com.prism.music.data.stream.JsScriptException
import com.prism.music.data.stream.StreamPlatform
import com.prism.music.playback.AudioDiagnostics
import java.io.IOException
import java.net.NetworkInterface
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/*
 * The desktop's side of :core's seams (plan-desktop.md §2, D1): the engine (YouTube Music, models, lyrics, streams) is
 * the phone's own :core module, and what it needs from the computer comes in here. [DesktopCore.install] runs first
 * thing in Main.kt, before anything resolves a stream or reads a label.
 */
object DesktopCore {
    /** :core's words and logs through the desktop's own ([DesktopCoreText], [DesktopCoreLog]). Harmless to call again. */
    fun install() {
        if (CoreStrings.source !== DesktopCoreText) CoreStrings.source = DesktopCoreText
        if (CoreLog.sink !== DesktopCoreLog) CoreLog.sink = DesktopCoreLog
    }
}

/**
 * :core's words in the listener's language: each [CoreText] is a string of the phone's strings.xml by its [CoreText.key],
 * looked up as every other desktop word is ([Strings], 31 languages, the desktop's own wording where it overrides).
 */
object DesktopCoreText : CoreStrings.Source {
    private val stringIds: Map<String, Int> by lazy { STRING_NAMES.withIndex().associate { (i, n) -> n to STRING_BASE + i } }
    private val pluralIds: Map<String, Int> by lazy { PLURAL_NAMES.withIndex().associate { (i, n) -> n to PLURAL_BASE + i } }

    override fun text(text: CoreText, args: Array<out Any?>): String? = stringIds[text.key]?.let { Strings.get(it, args) }
    override fun plural(plural: CorePlural, n: Int, args: Array<out Any?>): String? = pluralIds[plural.key]?.let { Strings.plural(it, n, args) }

    /** Whether [text] is one of the desktop's strings (DesktopCoreTest checks every one is). */
    fun has(text: CoreText): Boolean = text.key in stringIds
    fun has(plural: CorePlural): Boolean = plural.key in pluralIds

    private const val STRING_BASE = 0x7f100000
    private const val PLURAL_BASE = 0x7f110000
}

/**
 * :core's logs: the developer log to the console (android.util.Log's stand-in), its diagnostics lines to the desktop's
 * [AudioDiagnostics], which scrubs every line (cookies, tokens, keys, e-mail addresses, stream links) before it's kept.
 */
object DesktopCoreLog : CoreLog.Sink {
    override fun info(tag: String, message: String) { android.util.Log.i(tag, message) }
    override fun warn(tag: String, message: String, error: Throwable?) { android.util.Log.w(tag, message, error) }
    override fun diag(area: String, line: String) = AudioDiagnostics.log(area, line)
}

/** This prefs file as :core's [KeyValueStore]: the same keys and values the desktop has always kept in it. */
fun SharedPreferences.asStore(): KeyValueStore = PrefsStore(this)

private class PrefsStore(private val prefs: SharedPreferences) : KeyValueStore {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) = prefs.edit().putString(key, value).apply()
    override fun putAll(values: Map<String, String>) = prefs.edit().apply { values.forEach { (k, v) -> putString(k, v) } }.apply()
    override fun remove(key: String) = prefs.edit().remove(key).apply()
    override fun all(): Map<String, String> = prefs.all.mapNotNull { (k, v) -> (v as? String)?.let { k to it } }.toMap()
}

/** The database's `lyrics` table (the phone's schema, [LyricsDao]) as :core's [LyricsCache]. */
class DaoLyricsCache(private val dao: LyricsDao) : LyricsCache {
    override suspend fun get(songId: String, source: String): CachedLyrics? = dao.get(songId, source)?.cached()
    override suspend fun allFor(songId: String): List<CachedLyrics> = dao.allFor(songId).map { it.cached() }
    override suspend fun put(row: CachedLyrics) = dao.put(LyricsEntity(row.songId, row.source, row.synced, row.content, row.fetchedAt))

    private fun LyricsEntity.cached() = CachedLyrics(songId, source, synced, content, fetchedAt)
}

/**
 * What the stream resolver needs from this computer: never metered (Data saver and the mobile-data quality are the
 * phone's), the network told apart by its adapters, the small stores in [context]'s prefs files, and V8 for the player's
 * JavaScript.
 */
class DesktopStreamPlatform(
    private val context: android.content.Context,
    override val jsEngine: JsEngine = V8JsEngine(),
) : StreamPlatform {
    @Volatile private var network: Pair<Long, String>? = null

    override fun isMetered(): Boolean = false

    /** The connected adapters (by name and hardware address, hashed): opaque, and kept a minute (listing them is slow). */
    override fun networkId(): String {
        val now = System.currentTimeMillis()
        network?.let { (at, id) -> if (now - at < 60_000) return id }
        val id = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && !it.isVirtual }
                .map { it.name + ":" + (it.hardwareAddress?.joinToString("") { b -> "%02x".format(b) } ?: "") }
                .sorted().joinToString(",")
        }.getOrDefault("").let { if (it.isEmpty()) "" else Integer.toHexString(it.hashCode()) }
        network = now to id
        return id
    }

    override fun store(name: String): KeyValueStore = context.getSharedPreferences(name, android.content.Context.MODE_PRIVATE).asStore()
}

/**
 * V8 through Javet (Apache-2.0; V8 is BSD-3), the engine the phone's WebView sandbox runs, as :core's [JsEngine]. Each
 * context is one V8 runtime on a thread of its own (a runtime is used from one thread), with a large stack for EJS.
 */
class V8JsEngine : JsEngine {
    override fun open(): JsContext = try {
        V8Context()
    } catch (e: Throwable) {
        throw IOException("V8 didn't start: $e", e)
    }

    override fun ejs(name: String): String =
        (V8JsEngine::class.java.getResourceAsStream("/ejs/$name") ?: throw IOException("No EJS script $name")).use { it.readBytes().decodeToString() }

    private class V8Context : JsContext {
        private val thread = Executors.newSingleThreadExecutor { r -> Thread(null, r, "prism-v8", 64L * 1024 * 1024).apply { isDaemon = true } }
        private val runtime: com.caoccao.javet.interop.V8Runtime = run {
            try {
                thread.submit<com.caoccao.javet.interop.V8Runtime> {
                    com.caoccao.javet.interop.V8Host.getV8Instance().createV8Runtime()
                }.get(30, TimeUnit.SECONDS)
            } catch (e: Throwable) {
                thread.shutdownNow()
                throw e
            }
        }

        override fun evaluate(script: String, timeoutS: Long, large: Boolean): String {
            val job = try {
                thread.submit<String> { runtime.getExecutor(script).executeString() }
            } catch (e: Exception) {
                throw IOException("Player JS failed: $e", e)
            }
            return try {
                job.get(timeoutS, TimeUnit.SECONDS)
            } catch (e: TimeoutException) {
                runCatching { runtime.terminateExecution() }
                throw IOException("Player JS took over $timeoutS s")
            } catch (e: ExecutionException) {
                val cause = e.cause ?: e
                // The script threw (or wouldn't compile): the runtime is still good. Anything else, it's dropped.
                if (cause is com.caoccao.javet.exceptions.BaseJavetScriptingException) throw JsScriptException("Player JS failed: ${cause.message}", cause)
                throw IOException("Player JS failed: $cause", cause)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Player JS interrupted", e)
            }
        }

        override fun close() {
            runCatching { runtime.terminateExecution() }
            runCatching { thread.submit { runtime.close() }.get(10, TimeUnit.SECONDS) }
            thread.shutdownNow()
        }
    }
}
