package com.prism.music

import android.app.Application
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.ArtistOpened
import com.prism.music.data.artistYou
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.ArtistContent
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * 1.8.9.6 I328: the artist page keeps its scroll position when navigating away and coming back with Back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp", application = Application::class)
class ArtistScrollBackTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @After fun close() = made.closeAfterTest()

    private fun artistPage(): ArtistPage {
        val songs = (1..4).map { i -> SongItem(Song("s$i", "Track $i", listOf(ArtistRef("Nova", "UCnova")), durationSec = 200)) }
        val albums = (1..3).map { i -> AlbumItem("al$i", "Album $i", "Album • ${2024 - i}", null) }
        val singles = (1..3).map { i -> AlbumItem("sg$i", "Single $i", "Single • ${2023 - i}", null) }
        val videos = (1..3).map { i -> SongItem(Song("v$i", "Video $i", listOf(ArtistRef("Nova", "UCnova")), isVideo = true)) }
        val similar = (1..3).map { i -> ArtistItem("ar$i", "Peer $i", "", null) }
        return ArtistPage(
            id = "UCnova",
            name = "Nova",
            description = "Long bio about Nova and their catalog.",
            thumbnail = null,
            subscribers = "1M monthly audience",
            radioPlaylistId = null,
            shufflePlaylistId = null,
            shelves = listOf(
                Shelf(title = "Songs", items = songs),
                Shelf(title = "Albums", items = albums),
                Shelf(title = "Singles & EPs", items = singles),
                Shelf(title = "Videos", items = videos),
                Shelf(title = "Fans might also like", items = similar),
            ),
        )
    }

    @Test fun artistPageKeepsScrollPositionAcrossBack() {
        // Seed a play so "You and this artist" loads asynchronously above Top songs / Albums / Singles.
        runBlocking {
            val s = Song("s1", "Track 1", listOf(ArtistRef("Nova", "UCnova")), durationSec = 200)
            c.db.songs().upsert(s.toEntity())
            c.db.plays().insert(PlayEventEntity(songId = "s1", timestamp = System.currentTimeMillis() - 60_000, playedMs = 180_000))
            assertNotNull("seeded play produces ArtistYou", c.artistYou("UCnova", "Nova"))
        }
        val opened = ArtistOpened(artistPage(), kept = false)
        lateinit var navController: NavHostController
        var currentList: LazyListState? = null

        compose.setContent {
            navController = rememberNavController()
            val nav = Navigator(navController, openPlayer = {})
            PrismTheme(AppSettings(behavior = com.prism.music.data.prefs.BehaviorPrefs(artistYou = true)), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    NavHost(navController, startDestination = "artist") {
                        composable("artist") { ArtistContent(opened, bottomPadding = 0.dp) { currentList = it } }
                        composable("album") { Text("Album detail") }
                    }
                }
            }
        }
        // Wait for the async "You and this artist" panel to load into the LazyColumn.
        compose.waitUntil(5_000) {
            runCatching { compose.onNodeWithTag("artistList").performScrollToKey("you") }.isSuccess
        }
        // Scroll down to "Albums".
        compose.onNodeWithTag("artistList").performScrollToKey("albums")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Album 1").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val beforeList = currentList!!
        val beforeIndex = beforeList.firstVisibleItemIndex
        val beforeKey = beforeList.layoutInfo.visibleItemsInfo.first().key
        assertEquals("scrolled to Albums", "albums", beforeKey)

        // Navigate away to an album, then press Back.
        compose.runOnUiThread { navController.navigate("album") }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Album detail").fetchSemanticsNodes().isNotEmpty() }
        compose.runOnUiThread { navController.popBackStack() }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("artistList")).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()

        val afterList = checkNotNull(currentList)
        val afterIndex = afterList.firstVisibleItemIndex
        val afterKey = afterList.layoutInfo.visibleItemsInfo.first().key
        assertEquals("first visible item key unchanged after Back", beforeKey, afterKey)
        assertEquals("first visible item index unchanged after Back", beforeIndex, afterIndex)
        compose.onNodeWithText("Album 1").assertIsDisplayed()
    }
}
