package desktop.ui.settings

import android.content.FilePrefs
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.AppContainer
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.spotify.SessionToken
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.ui.theme.LocalContainer
import desktop.data.DesktopDatabase
import desktop.services.SealedPrefs
import desktop.spotify.DesktopSpotify
import desktop.spotify.SpotifyCookieJar
import desktop.spotify.SpotifyWebSession
import desktop.spotify.SpotifyWebSessionTest
import desktop.test.TestSettings
import desktop.ui.settings.pages.SpotifyPageTags
import desktop.ui.theme.PrismDesktopTheme
import desktop.web.FakeBrowser
import desktop.web.obj
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Settings → Accounts & sharing → Spotify → "Sign in to Spotify" (B7): "Before you sign in" first, "Not now" leaves
 * nothing behind, the waiting line with Cancel, and the sign-in's own switches once connected. A made-up browser; no
 * network at all.
 */
@OptIn(ExperimentalTestApi::class)
class SpotifySignInUiTest {
    @get:Rule val rule = createComposeRule()

    private val dir: File = Files.createTempDirectory("spotify-signin-ui-").toFile()
    private val db = DesktopDatabase.open(File(dir, "prism.db"))
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** A sign-in page where the listener never finishes: no session cookie ever. */
    private val browser = FakeBrowser { method, _ -> if (method == "Storage.getCookies") obj("cookies" to emptyList<Any>()) else obj() }
    private val noNetwork = OkHttpClient.Builder().addInterceptor { error("no network in this test") }.build()

    private fun store() = SpotifyStore(
        SealedPrefs(File(dir, "accounts/spotify_auth.bin"), SpotifyWebSessionTest.XorProtector), FilePrefs(File(dir, "prefs/spotify.json")), DesktopSpotify.PlainBox,
    )

    private fun spotify(store: SpotifyStore = store(), b: FakeBrowser = browser) = DesktopSpotify(
        store, noNetwork, File(dir, "spotify"), { db.db }, HistoryImporter(db), search = { emptyList() }, scope = scope,
        openBrowser = { true }, port = 0, apiPause = {}, matchPause = {},
        web = SpotifyWebSession(SpotifyCookieJar(File(dir, "accounts/spotify_web.bin"), SpotifyWebSessionTest.XorProtector), b, noNetwork, pollMs = 20, log = {}),
    )

    @After fun tearDown() {
        scope.cancel()
        db.close()
        dir.deleteRecursively()
    }

    private fun show(s: DesktopSpotify) {
        val repo = TestSettings.fresh()
        rule.setContent {
            val st by repo.flow.collectAsState()
            PrismDesktopTheme(settings = st, systemDark = true) {
                CompositionLocalProvider(LocalContainer provides remember { AppContainer() }) {
                    SettingsScreen(repo, SettingsPage.ACCOUNTS_SHARING, {}, actions = SettingsActions(copy = {}, spotify = s))
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag(SpotifyPageTags.ROW).performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun shown(tag: String) = rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    @Test fun beforeYouSignInComesFirstAndNotNowLeavesNothing() {
        val s = spotify()
        show(s)
        rule.onNodeWithTag(SpotifyPageTags.SIGN_IN).performScrollTo().performClick()
        rule.waitUntil(5_000) { shown(SpotifyPageTags.SIGN_IN_NOT_NOW) }
        assertEquals("the window waits for the listener's yes", 0, browser.opened)
        rule.onNodeWithTag(SpotifyPageTags.SIGN_IN_NOT_NOW).performClick()
        rule.waitForIdle()
        assertEquals(0, browser.opened)
        assertEquals(DesktopSpotify.Connection.None, s.connection.value)
    }

    @Test fun signingInShowsTheWaitingLineAndCancelClosesTheWindow() {
        val s = spotify()
        show(s)
        rule.onNodeWithTag(SpotifyPageTags.SIGN_IN).performScrollTo().performClick()
        rule.waitUntil(5_000) { shown(SpotifyPageTags.SIGN_IN_GO) }
        rule.onNodeWithTag(SpotifyPageTags.SIGN_IN_GO).performClick()
        rule.waitUntil(5_000) { shown(SpotifyPageTags.SIGN_IN_CANCEL) }
        rule.waitUntil(5_000) { browser.visibleOpens == 1 }
        rule.onNodeWithTag(SpotifyPageTags.SIGN_IN_CANCEL).performScrollTo().performClick()
        rule.waitUntil(5_000) { browser.closed == 1 && shown(SpotifyPageTags.SIGN_IN) }
        assertEquals(DesktopSpotify.Connection.None, s.connection.value)
    }

    @Test fun withoutABrowserTheButtonIsOff() {
        show(spotify(b = FakeBrowser(available = false)))
        rule.onNodeWithTag(SpotifyPageTags.SIGN_IN).performScrollTo().assertIsNotEnabled()
    }

    @Test fun signedInTheSignInsOwnSwitchesShow() {
        val st = store()
        st.saveSession(SessionToken("MADEUP-UI-TOKEN", System.currentTimeMillis() + 3_600_000))
        st.userId = "mina-ui"
        st.userName = "Mina"
        val s = spotify(st)
        show(s)
        rule.waitUntil(5_000) { shown(SpotifyPageTags.LIKES) }
        assertTrue("followed playlists too needs Your playlists on", !shown(SpotifyPageTags.FOLLOWED_TOO))
        assertTrue("no Client ID for a sign-in", !shown(SpotifyPageTags.CLIENT_ID))
        // Not "official access": the sign-in's own line. Spotify's canvas is off until turned on, and its switch is
        // under Canvas now (desktop/picture), not here.
        assertTrue(rule.onAllNodesWithText("Signed in on Spotify's own page", substring = true).fetchSemanticsNodes().isNotEmpty())
        assertTrue(rule.onAllNodesWithText(com.prism.music.tr(com.prism.music.R.string.spot_official)).fetchSemanticsNodes().isEmpty())
        assertTrue(!shown(SpotifyPageTags.CANVAS))
        assertTrue(!s.options.value.canvas)
    }
}
