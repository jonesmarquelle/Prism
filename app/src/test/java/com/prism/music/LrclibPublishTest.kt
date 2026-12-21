package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.prism.music.data.lyrics.LrclibPayload
import com.prism.music.data.lyrics.LrclibPow
import com.prism.music.data.lyrics.LrclibPublisher
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.MenuAction
import com.prism.music.data.prefs.MenuGroup
import com.prism.music.ui.player.LyricsState
import com.prism.music.ui.player.LyricsSyncDialog
import com.prism.music.ui.player.ShareToLrclibContent
import com.prism.music.ui.player.formatLrclibPreview
import com.prism.music.ui.player.menuIcon
import com.prism.music.ui.player.menuLabel
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger

/**
 * 1.8.9 (S2) "Share to LRCLIB" + "Report wrong lyrics" offline tests.
 * Never talks to real lrclib.net — all HTTP calls use an offline fake OkHttp interceptor.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w384dp-h800dp", application = Application::class)
class LrclibPublishTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    private var prevResources: android.content.res.Resources? = null

    @Before fun setUp() {
        prevResources = Strings.resources
        Strings.resources = RuntimeEnvironment.getApplication().resources
    }

    @After fun close() {
        made.closeAfterTest()
        Strings.resources = prevResources
    }

    private val song = Song(
        id = "yt_abc123",
        title = "Midnight Rain",
        artists = listOf(ArtistRef("Aurora")),
        album = AlbumRef("Night Sky"),
        durationSec = 214,
    )
    private val syncedLrc = "[00:01.25]First line\n[00:04.50]Second line"

    @Test fun publishBodyHasOnlyExpectedSixFieldsAndValidToken() = runBlocking {
        val easyPrefix = "testprefix42"
        val easyTarget = "0FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF"
        var capturedPublishBody: String? = null
        var capturedToken: String? = null
        var capturedUa: String? = null
        val paths = mutableListOf<String>()

        val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            val req = chain.request()
            paths += req.url.encodedPath
            when (req.url.encodedPath) {
                "/api/request-challenge" -> Response.Builder()
                    .request(req).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"prefix":"$easyPrefix","target":"$easyTarget"}""".toResponseBody("application/json".toMediaType()))
                    .build()
                "/api/publish" -> {
                    capturedToken = req.header("X-Publish-Token")
                    capturedUa = req.header("User-Agent")
                    val buf = Buffer()
                    req.body?.writeTo(buf)
                    capturedPublishBody = buf.readUtf8()
                    Response.Builder()
                        .request(req).protocol(Protocol.HTTP_1_1).code(201).message("Created")
                        .body("".toResponseBody("application/json".toMediaType()))
                        .build()
                }
                else -> error("Unexpected path: ${req.url}")
            }
        }).build()

        val payload = LrclibPayload.from(song, syncedLrc)
        val publisher = LrclibPublisher(http, baseUrl = "https://lrclib.test")
        val result = publisher.publish(payload)

        assertEquals(LrclibPublisher.Result.Published, result)
        assertEquals(listOf("/api/request-challenge", "/api/publish"), paths)
        assertNotNull(capturedUa)
        assertTrue("User-Agent identifies Prism", capturedUa!!.startsWith("Prism/"))

        // Verify X-Publish-Token satisfies SHA-256(prefix + nonce) <= target
        val token = capturedToken!!
        assertTrue(token.startsWith("$easyPrefix:"))
        val nonce = token.substringAfter(':')
        val hash = MessageDigest.getInstance("SHA-256").digest("$easyPrefix$nonce".toByteArray(Charsets.UTF_8))
        val targetBytes = LrclibPow.hexToBytes(easyTarget)!!
        assertTrue("Solved token must pass PoW verification", LrclibPow.verifyNonce(hash, targetBytes))

        // Verify JSON body has ONLY the 6 fields and nothing about the listener or song ID
        val json = Json.parseToJsonElement(capturedPublishBody!!) as JsonObject
        assertEquals(
            setOf("trackName", "artistName", "albumName", "duration", "plainLyrics", "syncedLyrics"),
            json.keys,
        )
        assertEquals("Midnight Rain", json["trackName"]!!.jsonPrimitive.content)
        assertEquals("Aurora", json["artistName"]!!.jsonPrimitive.content)
        assertEquals("Night Sky", json["albumName"]!!.jsonPrimitive.content)
        assertEquals(214, json["duration"]!!.jsonPrimitive.int)
        assertEquals("First line\nSecond line", json["plainLyrics"]!!.jsonPrimitive.content)
        assertEquals(syncedLrc, json["syncedLyrics"]!!.jsonPrimitive.content)
    }

    @Test fun nothingIsSentWithoutConfirmInShareUi() {
        val payload = LrclibPayload.from(song, syncedLrc)
        val publishCalls = AtomicInteger(0)
        var closed = false

        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                ShareToLrclibContent(
                    payload = payload,
                    justSaved = true,
                    onPublish = { _, _ ->
                        publishCalls.incrementAndGet()
                        LrclibPublisher.Result.Published
                    },
                    onClose = { closed = true },
                )
            }
        }

        // Preview shows all fields, and nothing has been sent yet.
        compose.onNodeWithText("Midnight Rain").assertIsDisplayed()
        compose.onNodeWithText("Aurora").assertIsDisplayed()
        compose.onNodeWithText("Night Sky").assertIsDisplayed()
        compose.onNodeWithText("214 s").assertIsDisplayed()
        compose.onNodeWithTag("lrclibPreviewSynced").assertIsDisplayed()
        compose.onNodeWithTag("lrclibPreviewPlain").assertIsDisplayed()
        assertEquals("Nothing may be sent before confirm", 0, publishCalls.get())

        // Tapping "Not now" closes without sending anything.
        compose.onNodeWithTag("lrclibCancelButton").performClick()
        compose.waitForIdle()
        assertTrue(closed)
        assertEquals("Declining must not send anything", 0, publishCalls.get())
    }

    @Test fun confirmingSharePublishesAndShowsDone() {
        val payload = LrclibPayload.from(song, syncedLrc)
        val publishCalls = AtomicInteger(0)

        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                ShareToLrclibContent(
                    payload = payload,
                    justSaved = false,
                    onPublish = { _, _ ->
                        publishCalls.incrementAndGet()
                        LrclibPublisher.Result.Published
                    },
                    onClose = {},
                )
            }
        }

        assertEquals(0, publishCalls.get())
        compose.onNodeWithTag("lrclibConfirmButton").assertIsEnabled().performClick()
        compose.waitForIdle()
        assertEquals(1, publishCalls.get())
        compose.onNodeWithTag("lrclibDoneText").assertIsDisplayed()
    }

    @Test fun failedSendKeepsSavedUserLyricsAndShowsPlainError() = runBlocking {
        val store = UserLyricsStore(tmp.newFolder("user_lyrics"))
        store.put(song.id, syncedLrc)

        val failingHttp = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
            Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(500).message("Server Error")
                .body("""{"message":"Service busy"}""".toResponseBody("application/json".toMediaType()))
                .build()
        }).build()

        val payload = LrclibPayload.from(song, syncedLrc)
        val result = LrclibPublisher(failingHttp, baseUrl = "https://lrclib.test").publish(payload)
        assertTrue(result is LrclibPublisher.Result.Failed)
        assertEquals("Service busy", (result as LrclibPublisher.Result.Failed).reason)
        assertEquals("Saved lyrics must remain intact after a failed send", syncedLrc, store.get(song.id))

        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                ShareToLrclibContent(
                    payload = payload,
                    justSaved = true,
                    onPublish = { _, _ -> LrclibPublisher.Result.Failed("Service busy") },
                    onClose = {},
                )
            }
        }
        compose.onNodeWithTag("lrclibConfirmButton").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("lrclibFailedText").assertIsDisplayed()
        compose.onNodeWithTag("lrclibKeptText").assertIsDisplayed()
        assertEquals(syncedLrc, store.get(song.id))
    }

    @Test fun powSolverFindsValidNonceAndStopsWhenCancelled() = runBlocking {
        // 1. Easy target: finds a valid nonce quickly.
        val prefix = "prism-test"
        val easyTarget = "00FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFF"
        val nonce = LrclibPow.solve(prefix, easyTarget)
        val digest = MessageDigest.getInstance("SHA-256").digest("$prefix$nonce".toByteArray(Charsets.UTF_8))
        assertTrue(LrclibPow.verifyNonce(digest, LrclibPow.hexToBytes(easyTarget)!!))

        // 2. Impossible target: stops promptly when cancelled.
        val impossibleTarget = "0000000000000000000000000000000000000000000000000000000000000000"
        var cancelled = false
        val job = launch {
            try {
                LrclibPow.solve(prefix, impossibleTarget)
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        delay(50L)
        job.cancel()
        withTimeout(2_000L) { job.join() }
        assertTrue("Solver coroutine should cancel cleanly", cancelled)
    }

    @Test fun reportWrongLyricsOpensAdjustStepAndMenuActionsLiveInLyricsGroup() {
        // Menu actions live in MenuGroup.LYRICS with non-null icons and labels.
        assertEquals(MenuGroup.LYRICS, MenuAction.SHARE_LYRICS_LRCLIB.group)
        assertEquals(MenuGroup.LYRICS, MenuAction.REPORT_WRONG_LYRICS.group)
        assertNotNull(menuIcon(MenuAction.SHARE_LYRICS_LRCLIB))
        assertNotNull(menuIcon(MenuAction.REPORT_WRONG_LYRICS))

        // Opening LyricsSyncDialog with startOnAdjust = true lands directly on the adjust step (Save enabled).
        val state = LyricsState(c.lyrics, song, c.scope).apply {
            lyrics = Lyrics(
                LyricsSource.LRCLIB,
                true,
                listOf(LyricLine(1_250L, "First line"), LyricLine(4_500L, "Second line")),
            )
        }
        var shareLabel = ""
        var reportLabel = ""
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                shareLabel = menuLabel(MenuAction.SHARE_LYRICS_LRCLIB)
                reportLabel = menuLabel(MenuAction.REPORT_WRONG_LYRICS)
                CompositionLocalProvider(LocalContainer provides c) {
                    LyricsSyncDialog(song, state, startOnAdjust = true) {}
                }
            }
        }
        assertEquals("Share to LRCLIB", shareLabel)
        assertEquals("Report wrong lyrics", reportLabel)
        compose.onNodeWithTag("syncSaveButton").assertIsDisplayed().assertIsEnabled()
    }

    /** Plain lyrics have no timings to fix: "Report wrong lyrics" starts with tapping instead of an empty adjust step. */
    @Test fun reportWrongLyricsOnPlainLyricsStartsWithTapping() {
        val state = LyricsState(c.lyrics, song, c.scope).apply {
            lyrics = Lyrics(LyricsSource.LRCLIB, false, listOf(LyricLine(-1, "First line"), LyricLine(-1, "Second line")))
        }
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) { LyricsSyncDialog(song, state, startOnAdjust = true) {} }
            }
        }
        compose.onNodeWithTag("syncTapButton").assertIsDisplayed()
        compose.onNodeWithTag("syncSaveButton").assertDoesNotExist()
    }

    /** M3: Arabic (RTL) lyric lines keep their LRC timestamp isolated at the start in the preview, while payload stays raw. */
    @Test fun previewIsolatesLrcTimestampsForRtlLines() {
        val arabicLrc = "[00:01.25]مرحبا بالعالم\n[00:04.50]سطر ثاني\nPlain line"
        val formatted = formatLrclibPreview(arabicLrc)
        assertEquals(
            "\u200E\u2066[00:01.25]\u2069مرحبا بالعالم\n\u200E\u2066[00:04.50]\u2069سطر ثاني\nPlain line",
            formatted,
        )
        // Published payload remains raw LRC without bidi control characters.
        val payload = LrclibPayload.from(song, arabicLrc)
        assertEquals(arabicLrc, payload.syncedLyrics)
    }
}
