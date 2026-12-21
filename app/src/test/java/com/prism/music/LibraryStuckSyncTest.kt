package com.prism.music

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.CollectionContent
import com.prism.music.ui.screens.CollectionType
import com.prism.music.ui.screens.LiveCollection
import com.prism.music.ui.screens.orSaved
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * I79 (1.8.9, Reddit: "playlist changes made on a PC never reached Prism; clearing data fixed it"). Online, a playlist
 * that didn't load showed the copy kept from the last visit without a word, so it looked as if nothing synced. It now
 * says it's the kept copy, with Try again. And a playlist whose next page repeats stops reading instead of going on to
 * 5000 songs (I108's "sync takes very long").
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class LibraryStuckSyncTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @After fun close() = made.closeAfterTest()

    private val songs = (1..5).map { Song("vid%08d".format(it), "Song $it") }
    private val page = CollectionPage("PLkept", CollectionKind.PLAYLIST, "Kept list", "5 songs", thumbnail = null, songs = songs)

    private fun online() {
        val cm = RuntimeEnvironment.getApplication().getSystemService(ConnectivityManager::class.java)
        val caps = ShadowNetworkCapabilities.newInstance().also { shadowOf(it).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        shadowOf(cm).setNetworkCapabilities(cm.activeNetwork, caps)
        assertTrue("the test's phone is online", c.network.isOnline())
    }

    @Test fun onlineAPageThatWontLoadShowsTheKeptCopyAsSuch() = runBlocking {
        online()
        c.offline.savePage(page.id, page)
        val shown = orSaved(c, page.id) { throw java.io.IOException("no answer") }
        assertTrue(shown.offline)
        assertNotNull("it says when the copy is from", shown.keptAt)
        // Loaded as usual: nothing to say.
        val fresh = orSaved(c, page.id) { LiveCollection(page, c.scope, null) }
        assertNull(fresh.keptAt)
    }

    @Test fun theKeptCopyLineOffersTryAgain() {
        online()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        var reloads = 0
        try {
            val live = LiveCollection(page, scope, null, offline = true, keptAt = System.currentTimeMillis() - 2 * 86_400_000L)
            compose.setContent {
                val nav = Navigator(rememberNavController(), openPlayer = {})
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    PrismTheme(AppSettings(), artworkColor = null) {
                        CollectionContent(CollectionType.PLAYLIST, live, initialGenre = null, bottomPadding = 0.dp) { reloads++ }
                    }
                }
            }
            compose.waitForIdle()
            compose.onNodeWithTag("olderCopy", useUnmergedTree = true).assertExists()
            compose.onNodeWithText(tr(R.string.try_again), useUnmergedTree = true).performClick()
            assertEquals(1, reloads)
        } finally {
            scope.cancel()
        }
    }

    @Test fun aPlaylistWhoseNextPageRepeatsStopsReading() = runBlocking {
        val first = """{"contents":{"x":{"musicResponsiveHeaderRenderer":{"title":{"runs":[{"text":"Likes"}]}}},
            "y":{"musicPlaylistShelfRenderer":{"contents":[${PlaylistEditsTest.row("s0000000001")},${PlaylistEditsTest.row("s0000000002")},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"again"}}}}]}}}}"""
        // Every next page: the same songs and the same token again.
        val again = """{"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
            ${PlaylistEditsTest.row("s0000000002")},${PlaylistEditsTest.row("s0000000003")},
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"again"}}}}]}}]}"""
        val yt = FakeYouTube { endpoint, body ->
            if (endpoint != "browse") 404 to "{}" else if (body["continuation"] != null) 200 to again else 200 to first
        }
        var notAll = false
        val read = yt.ytm.playlistAll("LM", limit = 5000) { notAll = true }
        assertEquals(listOf("s0000000001", "s0000000002", "s0000000003"), read.songs.map { it.id })
        assertTrue("at most one page asked for again (was: up to 5000 songs' worth)", yt.sentTo("browse").size <= 3)
        assertTrue("not all read: no like is taken away for it", notAll)
    }
}
