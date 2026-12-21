package desktop.core

import android.content.FilePrefs
import android.content.FilePrefsContext
import com.prism.music.R
import com.prism.music.Strings
import com.prism.music.core.CoreLog
import com.prism.music.core.CorePlural
import com.prism.music.core.CoreStrings
import com.prism.music.core.CoreText
import com.prism.music.data.lyrics.CachedLyrics
import com.prism.music.data.prefs.AudioQuality
import com.prism.music.data.stream.JsScriptException
import com.prism.music.data.stream.WayMemory
import com.prism.music.playback.AudioDiagnostics
import com.prism.music.tr
import desktop.data.DesktopDatabase
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** The desktop's side of :core's seams (desktop.core): words, logs, small stores, the lyric cache, the network, V8. */
class DesktopCoreTest {
    private val dir: File = Files.createTempDirectory("prism-core-seams").toFile().apply { deleteOnExit() }

    @Before fun install() = DesktopCore.install()

    @Test fun coreLabelsComeOutInTheListenersLanguage() {
        Strings.withLanguage("de") {
            assertEquals(tr(R.string.high), AudioQuality.HIGH.label)
            assertEquals("Hoch", AudioQuality.HIGH.label)
            assertEquals(tr(R.string.songs), CoreStrings.text(CoreText.SONGS))
        }
        Strings.withLanguage("en") { assertEquals("High", AudioQuality.HIGH.label) }
        Strings.withLanguage("ja") { assertNotEquals("High", AudioQuality.HIGH.label) }
    }

    @Test fun everyCoreWordIsADesktopString() {
        val missing = CoreText.entries.filterNot { DesktopCoreText.has(it) }
        assertTrue("not in strings.xml: $missing", missing.isEmpty())
        assertTrue(CorePlural.entries.all { DesktopCoreText.has(it) })
        Strings.withLanguage("en") { assertEquals("3 songs", CoreStrings.plural(CorePlural.N_SONGS, 3)) }
    }

    @Test fun theLogSinkScrubsWhatItKeeps() {
        AudioDiagnostics.init(File(dir, "diagnostics"))
        AudioDiagnostics.setEnabled(true) { "test" }
        try {
            CoreLog.diag("stream", "asked with Cookie: SID=madeUpCookie123; HSID=alsoMadeUp456")
            CoreLog.diag("stream", "link https://rr1.googlevideo.com/videoplayback?ip=10.0.0.1&sig=madeUpSig789")
            val log = AudioDiagnostics.text()
            assertTrue(log, log.contains("[stream] asked with"))
            for (secret in listOf("madeUpCookie123", "alsoMadeUp456", "10.0.0.1", "madeUpSig789")) assertFalse("$secret kept: $log", log.contains(secret))
        } finally {
            AudioDiagnostics.setEnabled(false) { "" }
        }
    }

    @Test fun aStoreKeepsItsValuesInThePrefsFileAcrossRuns() {
        val file = File(dir, "prefs/stream_ways.json")
        FilePrefs(file).asStore().apply {
            putString("a", "1")
            putAll(mapOf("b" to "2", "c" to "3"))
            remove("c")
            assertEquals(mapOf("a" to "1", "b" to "2"), all())
        }
        // A fresh read of the file (the next run), and the same keys as the desktop's prefs file had them.
        assertEquals(mapOf("a" to "1", "b" to "2"), FilePrefs(file).asStore().all())
        assertEquals("2", FilePrefs(file).getString("b", null))
        // The stream platform's stores are the context's prefs files, by name.
        val platform = DesktopStreamPlatform(FilePrefsContext(File(dir, "prefs")), jsEngine = V8JsEngine())
        assertEquals("1", platform.store(WayMemory.PREFS).getString("a"))
        assertFalse("a computer's network is never metered", platform.isMetered())
        assertEquals("the same network answers the same", platform.networkId(), platform.networkId())
    }

    @Test fun theLyricCacheIsTheDatabasesTable() = runBlocking {
        DesktopDatabase.open(File(dir, "prism.db")).use { db ->
            val cache = DaoLyricsCache(db.lyrics)
            assertNull("a miss", cache.get("song1", "LRCLIB"))
            val row = CachedLyrics("song1", "LRCLIB", synced = true, content = "[00:01.00] a made-up line", fetchedAt = 1_000L)
            cache.put(row)
            cache.put(CachedLyrics("song1", "GENIUS", synced = false, content = "", fetchedAt = 2_000L))
            assertEquals("a hit", row, cache.get("song1", "LRCLIB"))
            assertEquals("a cached \"not found\" stays out of allFor", listOf(row), cache.allFor("song1"))
            assertEquals("", cache.get("song1", "GENIUS")?.content)
            assertNull(cache.get("song2", "LRCLIB"))
        }
    }

    @Test fun v8EvaluatesAndSurvivesAScriptError() {
        val engine = V8JsEngine()
        assertTrue(engine.ejs("yt.solver.lib.min.js").isNotEmpty())
        val cx = engine.open()
        try {
            assertEquals("3", cx.evaluate("var x = 1 + 2; String(x)", 10))
            try {
                cx.evaluate("throw new Error('made up')", 10)
                fail("the script threw")
            } catch (e: JsScriptException) {
                assertTrue(e.message!!, e.message!!.contains("made up"))
            }
            assertEquals("the context keeps what was loaded", "4", cx.evaluate("String(x + 1)", 10))
            try {
                cx.evaluate("while (true) {}", 1)
                fail("a script that never ends is stopped")
            } catch (e: IOException) {
                assertFalse("a stuck context isn't a script error", e is JsScriptException)
            }
        } finally {
            cx.close()
        }
    }
}
