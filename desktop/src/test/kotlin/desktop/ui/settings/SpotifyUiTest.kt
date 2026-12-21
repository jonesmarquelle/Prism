package desktop.ui.settings

import android.content.FilePrefs
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.prism.music.AppContainer
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.spotify.SpotifyOAuth
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.data.spotify.SpotifyTokens
import com.prism.music.ui.theme.LocalContainer
import desktop.data.DesktopDatabase
import desktop.services.SealedPrefs
import desktop.signin.Protector
import desktop.spotify.DesktopSpotify
import desktop.test.TestSettings
import desktop.ui.settings.pages.SpotifyPageTags
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Settings → Accounts & sharing → Spotify (B6): redirect copy, Client ID check, loopback sign-in,
 * Your playlists, Keep in step, Refresh now, Cancel, and Disconnect (all against a fake Spotify).
 */
@OptIn(ExperimentalTestApi::class)
class SpotifyUiTest {
    @get:Rule val rule = createComposeRule()

    private object FakeProtector : Protector {
        override fun protect(plain: ByteArray): ByteArray = plain.map { (it.toInt() xor 0x33).toByte() }.toByteArray()
        override fun unprotect(sealed: ByteArray): ByteArray = sealed.map { (it.toInt() xor 0x33).toByte() }.toByteArray()
    }

    private val dir: File = Files.createTempDirectory("spotify-ui-").toFile()
    private val db = DesktopDatabase.open(File(dir, "prism.db"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val asked = CopyOnWriteArrayList<String>()
    private var copied: String? = null
    private var lastAuthUrl: String? = null

    private fun track(title: String) =
        """{"type":"track","uri":"spotify:track:${title.replace(" ", "")}","name":"$title","duration_ms":200000,"explicit":false,""" +
            """"is_local":false,"external_ids":{"isrc":"ZZ${title.length}"},"artists":[{"name":"Made-up Artist"}],"album":{"name":"Made-up Album","images":[]}}"""

    private val http = OkHttpClient.Builder().addInterceptor(Interceptor { chain ->
        val req = chain.request()
        val url = req.url
        asked += "${req.method} ${url.host}${url.encodedPath}"
        val (code, body) = when {
            url.host == "accounts.spotify.com" && url.encodedPath == "/api/token" -> {
                val form = Buffer().also { req.body?.writeTo(it) }.readUtf8()
                if ("code=fake-ui-code" in form) {
                    200 to """{"access_token":"ACCESS-ui-1","token_type":"Bearer","expires_in":3600,"refresh_token":"REFRESH-ui-1","scope":"playlist-read-private"}"""
                } else {
                    400 to """{"error":"invalid_request"}"""
                }
            }
            url.host != "api.spotify.com" -> throw IOException("unexpected host: ${url.host}")
            url.encodedPath == "/v1/me" -> 200 to """{"id":"mina-ui","display_name":"Mina"}"""
            url.encodedPath == "/v1/me/playlists" -> 200 to """{"next":null,"total":1,"items":[
                {"id":"pl1","name":"Evening Drive","owner":{"id":"mina-ui","display_name":"Mina"},"collaborative":false,"snapshot_id":"s1","tracks":{"total":1},"images":[],"description":""}]}"""
            url.encodedPath == "/v1/playlists/pl1/items" -> 200 to """{"next":null,"total":1,"items":[{"is_local":false,"item":${track("Paper Lanterns")}}]}"""
            else -> 404 to """{"error":{"status":404,"message":"Not found"}}"""
        }
        Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(code).message("ok")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }).build()

    private fun makeSpotify(
        preConnected: Boolean = false,
        openBrowser: (String) -> Boolean = { url -> lastAuthUrl = url; true },
    ): DesktopSpotify {
        val authFile = File(dir, "accounts/spotify_auth.bin")
        val prefsFile = File(dir, "prefs/spotify.json")
        val store = SpotifyStore(SealedPrefs(authFile, FakeProtector), FilePrefs(prefsFile), DesktopSpotify.PlainBox)
        if (preConnected) {
            store.clientId = VALID_CLIENT_ID
            store.saveTokens(SpotifyTokens("ACCESS-ui-1", "REFRESH-ui-1", System.currentTimeMillis() + 3_600_000L, "playlist-read-private"))
            store.userId = "mina-ui"
            store.userName = "Mina"
        }
        return DesktopSpotify(
            store = store,
            http = http,
            dir = File(dir, "spotify"),
            database = { db.db },
            importer = HistoryImporter(db),
            search = { emptyList() },
            scope = scope,
            openBrowser = openBrowser,
            port = 0,
            apiPause = {},
            matchPause = {},
            matchForTest = { t -> Song("yt_${t.title.replace(" ", "")}", t.title, listOf(ArtistRef(t.artist)), durationSec = 200) },
        )
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun show(spotify: DesktopSpotify?) {
        val repo = TestSettings.fresh()
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(
                        repo, SettingsPage.ACCOUNTS_SHARING, {},
                        actions = SettingsActions(copy = { copied = it }, spotify = spotify),
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun waitFor(tag: String) = rule.waitUntil(15_000) { rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun waitForText(text: String) = rule.waitUntil(15_000) { rule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }

    @Test
    fun withoutSpotifyTheRowIsntThere() {
        show(spotify = null)
        assertTrue(rule.onAllNodesWithTag(SpotifyPageTags.ROW).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun setUpCopiesRedirectValidatesClientIdAndConnectsOverLoopback() {
        val sp = makeSpotify(openBrowser = { url ->
            lastAuthUrl = url
            // Call the loopback listener in the background as the browser would.
            Thread {
                val q = URI(url).rawQuery.split('&').associate {
                    val p = it.split('=', limit = 2)
                    java.net.URLDecoder.decode(p[0], "UTF-8") to java.net.URLDecoder.decode(p.getOrElse(1) { "" }, "UTF-8")
                }
                val cb = "${q["redirect_uri"]}?code=fake-ui-code&state=${q["state"]}"
                (URL(cb).openConnection() as HttpURLConnection).run {
                    connectTimeout = 5000; readTimeout = 5000
                    assertEquals(200, responseCode)
                    inputStream.readBytes()
                    disconnect()
                }
            }.start()
            true
        })
        show(sp)

        rule.onNodeWithTag(SpotifyPageTags.ROW).performScrollTo().performClick()
        waitFor(SpotifyPageTags.PAGE)

        // Copy redirect URI
        rule.onNodeWithTag(SpotifyPageTags.COPY_REDIRECT).performScrollTo().performClick()
        assertEquals(SpotifyOAuth.REDIRECT_TO_REGISTER, copied)

        // Invalid client ID disables Connect
        rule.onNodeWithTag(SpotifyPageTags.CLIENT_ID).performScrollTo().performTextInput("not-hex")
        rule.waitForIdle()
        rule.onNodeWithTag(SpotifyPageTags.CONNECT).performScrollTo().assertIsNotEnabled()

        // Valid client ID enables Connect and finishes loopback OAuth
        rule.onNodeWithTag(SpotifyPageTags.CLIENT_ID).performTextClearance()
        rule.onNodeWithTag(SpotifyPageTags.CLIENT_ID).performTextInput(VALID_CLIENT_ID)
        rule.waitForIdle()
        rule.onNodeWithTag(SpotifyPageTags.CONNECT).performScrollTo().assertIsEnabled().performClick()

        waitForText("Connected as Mina")
        assertTrue(sp.connected)
        // Tokens must be sealed in accounts/spotify_auth.bin, never plaintext.
        val raw = File(dir, "accounts/spotify_auth.bin").readText()
        assertFalse("access token must not be stored in plaintext", raw.contains("ACCESS-ui-1"))
    }

    @Test
    fun cancelConnectStopsWaitingAndClosesListener() {
        val sp = makeSpotify(openBrowser = { url -> lastAuthUrl = url; true })
        show(sp)
        rule.onNodeWithTag(SpotifyPageTags.ROW).performScrollTo().performClick()
        waitFor(SpotifyPageTags.PAGE)

        rule.onNodeWithTag(SpotifyPageTags.CLIENT_ID).performScrollTo().performTextInput(VALID_CLIENT_ID)
        rule.onNodeWithTag(SpotifyPageTags.CONNECT).performScrollTo().performClick()
        waitFor(SpotifyPageTags.CANCEL)
        rule.onNodeWithTag(SpotifyPageTags.CANCEL).performClick()
        waitFor(SpotifyPageTags.CONNECT)
        assertEquals(DesktopSpotify.Connection.None, sp.connection.value)
    }

    @Test
    fun connectedTogglesPlaylistsKeepInStepRefreshAndDisconnect() {
        val sp = makeSpotify(preConnected = true)
        show(sp)
        rule.onNodeWithTag(SpotifyPageTags.ROW).performScrollTo().performClick()
        waitForText("Connected as Mina")

        // Turn on Your playlists -> loads mirrored playlists and reveals Keep in step & Refresh now
        rule.onNodeWithTag(SpotifyPageTags.PLAYLISTS).performScrollTo().performClick()
        waitFor(SpotifyPageTags.KEEP_IN_STEP)
        rule.waitUntil(15_000) { sp.shown.value.size == 1 }
        assertEquals("Evening Drive", sp.shown.value.first().item.title)

        // Toggle Keep in step off
        assertTrue(sp.options.value.keepInStep)
        rule.onNodeWithTag(SpotifyPageTags.KEEP_IN_STEP).performScrollTo().performClick()
        rule.waitUntil(5_000) { !sp.options.value.keepInStep }

        // Click Refresh now
        val beforeCount = asked.count { it.endsWith("/v1/me/playlists") }
        rule.onNodeWithTag(SpotifyPageTags.REFRESH).performScrollTo().performClick()
        rule.waitUntil(15_000) { asked.count { it.endsWith("/v1/me/playlists") } > beforeCount }

        // Disconnect with confirmation
        rule.onNodeWithTag(SpotifyPageTags.DISCONNECT).performScrollTo().performClick()
        waitFor(SpotifyPageTags.DISCONNECT_YES)
        rule.onNodeWithTag(SpotifyPageTags.DISCONNECT_YES).performClick()
        waitFor(SpotifyPageTags.CONNECT)
        assertFalse(sp.connected)
        assertTrue(sp.shown.value.isEmpty())
    }

    private companion object {
        const val VALID_CLIENT_ID = "0123456789abcdef0123456789abcdef"
    }
}
