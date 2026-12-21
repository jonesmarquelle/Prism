package com.prism.music.core

import com.prism.music.data.model.kindName
import com.prism.music.data.model.songCount
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.prefs.AudioQuality
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.stream.RefusedChunk
import com.prism.music.data.stream.queryParameter
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.IOException

/**
 * :core's seams (1.9.0 desktop plan, D1): with nothing set, as on a plain JVM, text is English and logs go nowhere; an
 * app's [CoreStrings.Source] puts every label in its language, read each time it's shown.
 */
class CoreSeamsTest {
    @After fun unset() {
        CoreStrings.source = null
        CoreLog.sink = null
    }

    @Test fun withNoSourceTextIsEnglish() {
        assertEquals("Top results", SearchFilter.TOP.label)
        assertEquals("High", AudioQuality.HIGH.label)
        assertEquals("Better Lyrics", LyricsSource.APPLE.label)
        assertEquals("Apple Music's lyrics · word by word", LyricsSource.APPLE.detail)
        assertEquals("LRCLIB", LyricsSource.LRCLIB.label)
        assertEquals("Translate returned HTTP 429", CoreStrings.text(CoreText.TRANSLATE_RETURNED_HTTP, 429))
        assertEquals("1 song", songCount(1))
        assertEquals("12 songs", songCount(12))
        assertEquals("EP", kindName("EP"))
        assertNull(kindName("Mixtape"))
    }

    @Test fun anAppsSourceTranslatesAndIsReadEachTime() {
        CoreStrings.source = object : CoreStrings.Source {
            override fun text(text: CoreText, args: Array<out Any?>) = if (text == CoreText.SONGS) "Titel" else null
            override fun plural(plural: CorePlural, n: Int, args: Array<out Any?>) = "$n Titel"
        }
        assertEquals("Titel", SearchFilter.SONGS.label)
        assertEquals("what it doesn't have stays English", "Videos", SearchFilter.VIDEOS.label)
        assertEquals("3 Titel", songCount(3))
        // Brand names aren't looked up.
        assertEquals("LRCLIB", LyricsSource.LRCLIB.label)
        CoreStrings.source = null
        assertEquals("Songs", SearchFilter.SONGS.label)
    }

    @Test fun aSourceThatThrowsFallsBackToEnglish() {
        CoreStrings.source = object : CoreStrings.Source {
            override fun text(text: CoreText, args: Array<out Any?>): String = error("no resources yet")
            override fun plural(plural: CorePlural, n: Int, args: Array<out Any?>): String = error("no resources yet")
        }
        assertEquals("Low", AudioQuality.LOW.label)
        assertEquals("1 song", songCount(1))
    }

    @Test fun logsGoToTheAppsSinkAndNeverThrow() {
        val lines = mutableListOf<String>()
        CoreLog.sink = object : CoreLog.Sink {
            override fun info(tag: String, message: String) { lines += "I $tag $message" }
            override fun warn(tag: String, message: String, error: Throwable?) { lines += "W $tag $message ${error?.message}" }
            override fun diag(area: String, line: String) { lines += "D $area $line"; error("the log is full") }
        }
        CoreLog.i("PrismStream", "resolved")
        CoreLog.w("StreamResolver", "failed", IOException("timeout"))
        CoreLog.diag("stream", "refused")
        assertEquals(listOf("I PrismStream resolved", "W StreamResolver failed timeout", "D stream refused"), lines)
        CoreLog.sink = null
        CoreLog.diag("stream", "nobody listening")
    }

    @Test fun memoryStoreKeepsStrings() {
        val store: KeyValueStore = MemoryStore(mapOf("a" to "1"))
        store.putString("b", "2")
        store.putAll(mapOf("c" to "3", "a" to "4"))
        store.remove("b")
        assertEquals(mapOf("a" to "4", "c" to "3"), store.all())
        assertNull(store.getString("b"))
    }

    @Test fun aRefusedChunkIsAPlainIoExceptionUnlessTheAppSaysOtherwise() {
        val e = RefusedChunk.PLAIN.error(403, "Forbidden", IOException("Stream chunk at 1048576 failed: HTTP 403"), emptyMap(), "https://x", 1L shl 20)
        assertEquals(IOException::class.java, e.javaClass)
        assertEquals("Stream chunk at 1048576 failed: HTTP 403", e.message)
    }

    @Test fun queryParametersAreReadWithoutAndroid() {
        val url = "https://rr1---sn-x.googlevideo.com/videoplayback?expire=1765000000&itag=251&c=WEB_REMIX&clen=3456789"
        assertEquals("3456789", queryParameter(url, "clen"))
        assertEquals("WEB_REMIX", queryParameter(url, "c"))
        assertEquals("1765000000", queryParameter(url, "expire"))
        assertNull(queryParameter(url, "pot"))
        assertNull(queryParameter("not a url", "clen"))
    }
}
