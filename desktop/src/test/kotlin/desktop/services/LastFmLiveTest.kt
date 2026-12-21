package desktop.services

import com.prism.music.data.lastfm.LastFm
import desktop.app.BuildInfo
import desktop.test.LiveNetwork
import desktop.test.TestSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.experimental.categories.Category
import java.io.File
import kotlin.test.assertTrue

/** The real Last.fm gives Prism's key a token for connecting (only with -PliveOnly, and only in a build with the key). */
@Category(LiveNetwork::class)
class LastFmLiveTest {
    @Test fun lastFmGivesATokenForConnecting() = runBlocking {
        assumeTrue("no Last.fm key in this build", BuildInfo.LASTFM_KEY.isNotBlank() && BuildInfo.LASTFM_SECRET.isNotBlank())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val http = OkHttpClient()
        val ctx = SealedPrefsContext(File(TestSettings.newDir(), "accounts")) { desktop.signin.Dpapi(it) }
        val lf = DesktopLastFm(LastFm(ctx, http, scope, BuildInfo.LASTFM_KEY, BuildInfo.LASTFM_SECRET), http, scope, BuildInfo.LASTFM_KEY, BuildInfo.LASTFM_SECRET, { false })
        val token = lf.token()
        scope.cancel()
        assertTrue(!token.isNullOrBlank())
    }
}
