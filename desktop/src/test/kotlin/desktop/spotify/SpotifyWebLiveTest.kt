package desktop.spotify

import com.prism.music.data.spotify.SessionFetch
import desktop.test.LiveNetwork
import desktop.web.EdgeBrowser
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.experimental.categories.Category
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The browser piece against this computer's real Edge (or Chrome) and Spotify's real web player, with no sign-in at
 * all: no account, no cookie. Run by hand (`-PliveOnly`). Muted, headless, its own profile, deleted after.
 */
@Category(LiveNetwork::class)
class SpotifyWebLiveTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun edgeStartsHeadlessAnswersAndLeavesNoProfile() = runBlocking<Unit> {
        val profiles = File(tmp.root, "web")
        val b = EdgeBrowser(profiles)
        assumeTrue("no Edge or Chrome here", b.available)
        val started = System.currentTimeMillis()
        val w = b.open(visible = false) ?: error("didn't start")
        val ms = System.currentTimeMillis() - started
        try {
            assertTrue(w.userAgent().contains("Chrome/"))
            assertFalse(w.userAgent().contains("Headless"))
            println("browser answered in $ms ms")
        } finally {
            w.close()
        }
        assertEquals(emptyList(), profiles.listFiles().orEmpty().toList(), "the profile is deleted")
    }

    /** The phone's carrying, on Edge: signed out, Spotify's page still asks for a token, which answers "for nobody". */
    @Test fun theSignedOutPlayerAsksForItsTokenAndItIsCarried() = runBlocking<Unit> {
        val b = EdgeBrowser(File(tmp.root, "web"))
        assumeTrue("no Edge or Chrome here", b.available)
        val web = SpotifyWebSession(SpotifyCookieJar(File(tmp.root, "jar.bin"), SpotifyWebSessionTest.XorProtector), b, OkHttpClient())
        val started = System.currentTimeMillis()
        val got = web.fetchWith(emptyList())
        println("signed-out token fetch: ${got.javaClass.simpleName} in ${System.currentTimeMillis() - started} ms" + ((got as? SessionFetch.Failed)?.let { " (${it.why})" } ?: ""))
        assertEquals(SessionFetch.SignedOut, got)
    }
}
