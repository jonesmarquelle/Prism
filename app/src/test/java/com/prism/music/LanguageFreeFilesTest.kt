package com.prism.music

import com.prism.music.data.Backup
import com.prism.music.data.BringContent
import com.prism.music.data.BringHistory
import com.prism.music.data.BringPlay
import com.prism.music.data.BringSong
import com.prism.music.data.imports.ParsedPlay
import com.prism.music.data.imports.TakeoutHistory
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.lyrics.Lrc
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookCode
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LookValue
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * C46 (release check, 1.8.8.5): what Prism writes to keep or to read back (lyrics it turns into LRC, a Look's code, the
 * "Bring your Prism" backup, Look values) and what it reads in (Takeout history) comes out the same whatever language the
 * phone is in. German writes 1,5 for 1.5, Arabic and Persian write their own digits (٠١٢), Turkish lower-cases I as ı:
 * any of those inside a saved file makes it unreadable later or on another phone.
 * Written for the release check (C46).
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34], application = android.app.Application::class)
class LanguageFreeFilesTest {
    private val before = Locale.getDefault()
    // A settings store made here keeps reading on its scope until that ends: ended after each test, so it can't hold
    // the one per-process store for later classes (SolidColorBackdropTest's backup restore never came round).
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @After fun back() { Locale.setDefault(before); scope.cancel(); Strings.resources = null }

    private val languages = listOf("en-US", "de-DE", "ar", "ar-EG", "fa-IR", "tr-TR", "ja-JP", "zh-CN", "hi-IN")
    private fun <T> inEach(block: (String) -> T): Map<String, T> = languages.associateWith { tag ->
        Locale.setDefault(Locale.forLanguageTag(tag)); try { block(tag) } finally { Locale.setDefault(before) }
    }

    /** YouTube Music's timed lyrics as its Android app's lyrics page sends them. */
    private val timed = """{"contents":{"timedLyricsData":[
        {"lyricLine":"First line","cueRange":{"startTimeMilliseconds":"5250","endTimeMilliseconds":"9000"}},
        {"lyricLine":"Second line","cueRange":{"startTimeMilliseconds":"83450","endTimeMilliseconds":"90000"}},
        {"lyricLine":"Last line","cueRange":{"startTimeMilliseconds":"612340","endTimeMilliseconds":"615000"}}]}}"""

    private fun ytm(): YouTubeMusic {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).message("Test").code(200)
                .body(timed.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return YouTubeMusic(InnerTube(http, { AppSettings() }))
    }

    @Test fun youTubeMusicsSyncedLyricsReadBackInEveryLanguage() {
        val got = inEach { runBlocking { ytm().syncedLyrics("MPLYt_test") } }
        val english = Lrc.parse(got.getValue("en-US")!!).filter { it.text.isNotBlank() }.map { it.timeMs to it.text }
        assertEquals("in English", listOf(5250L to "First line", 83450L to "Second line", 612340L to "Last line"), english)
        val wrong = got.filterValues { lrc -> lrc == null || !Lrc.isLrc(lrc) || Lrc.parse(lrc).filter { it.text.isNotBlank() }.map { it.timeMs to it.text } != english }
        assertTrue("LRC Prism writes from YouTube Music's timed lyrics, unreadable in: " +
            wrong.entries.joinToString { "${it.key} → ${it.value?.lineSequence()?.firstOrNull()}" }, wrong.isEmpty())
    }

    @Test fun lookValuesAndCodesAreTheSameInEveryLanguage() {
        val kinds = SettingsRepository(org.robolectric.RuntimeEnvironment.getApplication(), scope).lookKinds
        val look = Look("x", "My Look", values = mapOf("text_scale" to LookValue.tag(1.15f)!!, "accent" to LookValue.tag(-13000000)!!, "corners" to "s:SHARP"))
        val tags = inEach { listOf(LookValue.tag(1.15f), LookValue.tag(0.35f), LookValue.tag(-13000000), LookValue.tag(1234567890123L)) }
        tags.forEach { (lang, t) -> assertEquals(lang, listOf("f:1.15", "f:0.35", "i:-13000000", "l:1234567890123"), t) }
        val codes = inEach { LookCode.encode(look) }
        assertEquals("one code in every language", 1, codes.values.toSet().size)
        inEach { lang ->
            val back = LookCode.decode(codes.getValue("en-US"), kinds)
            assertNotNull(lang, back)
            assertEquals(lang, 1.15f, LookValue.untag(back!!.values.getValue("text_scale"), 'f'))
        }
    }

    @Test fun bringYourPrismReadsBackInEveryLanguage() {
        val content = BringContent(
            history = BringHistory(
                songs = listOf(BringSong("abcdefghijk", "İstanbul Iİıi", "Ärtist", durationSec = 215, liked = true, likedAt = 1_764_000_000_000)),
                plays = listOf(BringPlay("abcdefghijk", 1_764_000_123_456, 183_250)),
            ),
            prefs = mapOf("prism_settings" to mapOf("text_scale" to "f:1.15", "accent" to "i:-13000000")),
            library = """{"playlists":[]}""", look = null,
        )
        val written = inEach { ByteArrayOutputStream().also { Backup.writeBring(it, content, "Prism") }.toByteArray() }
        // Each language's file, read in every other language.
        for ((wroteIn, bytes) in written) inEach { readIn ->
            val back = Backup.readBring(ByteArrayInputStream(bytes))
            assertNotNull("written in $wroteIn, read in $readIn", back)
            assertEquals("$wroteIn → $readIn", content.history, back!!.history)
            assertEquals("$wroteIn → $readIn", content.prefs, back.prefs)
        }
    }

    @Test fun takeoutHistoryIsFoundAndReadInEveryLanguage() {
        val play = """{"header":"YouTube Music","title":"Watched Song","titleUrl":"https://www.youtube.com/watch?v=abcdefghijk",""" +
            """"subtitles":[{"name":"Artist - Topic"}],"time":"2026-03-01T10:00:00.000Z","products":["YouTube"]}"""
        val got = inEach {
            val plays = ArrayList<ParsedPlay>()
            val found = TakeoutHistory.read("WATCH-HISTORY.JSON", ByteArrayInputStream("[$play]".toByteArray())) { plays += it }
            Triple(found, plays.map { it.youtubeId }, plays.map { it.timestamp })
        }
        val first = got.getValue("en-US")
        assertTrue(first.first)
        got.forEach { (lang, r) -> assertEquals(lang, first, r) }
    }
}
