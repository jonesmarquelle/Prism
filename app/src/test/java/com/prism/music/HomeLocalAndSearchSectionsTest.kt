package com.prism.music

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.local.LocalMusic
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.Routes
import com.prism.music.ui.components.LocalFrosted
import com.prism.music.ui.screens.HomeScreen
import com.prism.music.ui.screens.SearchScreen
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9.6 3.8 (I262 parts 1 & 2, #791): Local files and Search as Home sections.
 * - Offered in Customize Home's Add a section sheet, not in the default or existing saved Home.
 * - Local files draws on Home when local music exists (and opens Local files on More), and stays hidden when empty.
 * - Search draws a search bar on Home that opens Search (honoring "Open the keyboard").
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h4000dp-xhdpi", application = android.app.Application::class)
class HomeLocalAndSearchSectionsTest : HomePagesHarness() {

    private fun localTrack(id: Long, title: String, artist: String) = LocalMusic.Track(
        song = Song("${Song.LOCAL_PREFIX}$id", title, listOf(ArtistRef(artist)), durationSec = 210),
        uri = Uri.parse("content://media/external/audio/media/$id"),
        albumId = id,
        trackNumber = 1,
        year = 2025,
        addedAt = 1_700_000_000L + id,
        mime = "audio/flac",
        size = 30_000_000L,
    )

    private fun showHome(start: String = Routes.HOME) {
        compose.setContent {
            val controller = rememberNavController().also { navController = it }
            val nav = Navigator(controller, openPlayer = {})
            val s by container.settings.stored.collectAsState()
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides nav) {
                PrismTheme(s, artworkColor = null) {
                    CompositionLocalProvider(LocalAppSettings provides s, LocalFrosted provides false) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                            NavHost(controller, start) {
                                composable(Routes.HOME) { HomeScreen(0.dp) }
                                composable(Routes.SEARCH) { SearchScreen(0.dp) }
                                composable(Routes.LOCAL) { Box(Modifier.fillMaxSize()) }
                                composable(Routes.RECOGNIZE) { Box(Modifier.fillMaxSize()) }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun addSectionSheetOffersLocalFilesAndSearch() {
        showAt(Routes.CATALOGUE)
        compose.onNode(hasText(tr(R.string.add_a_section)) and hasAnyAncestor(hasTestTag(SECTIONS))).performClick()
        compose.waitForIdle()

        compose.onNode(hasText(tr(R.string.local_files)) and hasAnyAncestor(isDialog())).assertIsDisplayed()
        compose.onNode(hasText(tr(R.string.search)) and hasAnyAncestor(isDialog())).assertIsDisplayed()

        // Tapping Local files adds it to Home's layout.
        compose.onNode(hasText(tr(R.string.local_files)) and hasAnyAncestor(isDialog())).performClick()
        until("local_files added") { s -> s.home.layout.any { it.key == HomeSections.LOCAL_FILES && it.visible } }

        // Open Add a section again and add Search too.
        compose.onNode(hasText(tr(R.string.add_a_section)) and hasAnyAncestor(hasTestTag(SECTIONS))).performClick()
        compose.waitForIdle()
        compose.onNode(hasText(tr(R.string.search)) and hasAnyAncestor(isDialog())).performClick()
        until("search added") { s -> s.home.layout.any { it.key == HomeSections.SEARCH && it.visible } }
    }

    @Test fun existingSavedHomeIsUnchangedAfterUpdate() {
        val saved = listOf(
            HomeSectionConfig(HomeSections.REPLAY, "Replay teaser"),
            HomeSectionConfig(HomeSections.QUICK_PICKS, "Quick picks"),
            HomeSectionConfig(HomeSections.MADE_FOR_YOU, "Made for you"),
            HomeSectionConfig(HomeSections.NEW_RELEASES, HomeSections.NEW_RELEASES_TITLE),
            HomeSectionConfig(HomeSections.ON_REPEAT, "On repeat"),
            HomeSectionConfig(HomeSections.SEASONAL, "Holiday music"),
        )
        container.settings.setHomeLayout(saved)
        until("saved layout") { it.home.layout.map { s -> s.key } == saved.map { s -> s.key } }

        container.settings.addNewHomeSections()
        compose.waitForIdle()
        val after = stored.home.layout.map { it.key }
        assertEquals(saved.map { it.key }, after)
        assertFalse(HomeSections.LOCAL_FILES in after)
        assertFalse(HomeSections.SEARCH in after)
    }

    @Test fun homeDrawsLocalFilesWhenPresentAndHidesWhenEmpty() {
        container.settings.setHomeLayout(listOf(HomeSectionConfig(HomeSections.LOCAL_FILES, "Local files")))
        until("only local_files") { it.home.layout.map { s -> s.key } == listOf(HomeSections.LOCAL_FILES) }

        container.localMusic.setTracksForTest(emptyList())
        showHome()
        assertEquals(0, compose.onAllNodesWithText(tr(R.string.local_files)).fetchSemanticsNodes().size)

        container.localMusic.setTracksForTest(listOf(localTrack(1, "Midnight Vinyl", "Analog Band")))
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Midnight Vinyl").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(tr(R.string.local_files)).assertIsDisplayed()
        compose.onNodeWithText("Midnight Vinyl").assertIsDisplayed()

        // Tapping the section's More button opens Local files.
        compose.onNodeWithText(tr(R.string.local_files)).performClick()
        compose.waitUntil(5_000) { route() == Routes.LOCAL }
        assertEquals(Routes.LOCAL, route())
    }

    @Test fun homeDrawsSearchBarAndOpensSearchHonoringKeyboardSetting() {
        container.settings.setHomeLayout(listOf(HomeSectionConfig(HomeSections.SEARCH, "Search")))
        container.settings.setSearchKeyboard(false)
        until("search section, keyboard off") {
            it.home.layout.map { s -> s.key } == listOf(HomeSections.SEARCH) && !it.searchKeyboard
        }

        showHome()
        compose.onNodeWithTag("homeSearchBar").assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.songs_albums_artists_lyrics)).assertIsDisplayed()

        // Tapping opens Search without focusing the text field when "Open the keyboard" is off.
        compose.onNodeWithTag("homeSearchBar").performClick()
        compose.waitUntil(5_000) { route() == Routes.SEARCH }
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsNotFocused()

        // Turning "Open the keyboard" on and opening Search from Home focuses the field.
        container.settings.setSearchKeyboard(true)
        until("keyboard on") { it.searchKeyboard }
        compose.runOnUiThread { navController!!.popBackStack() }
        compose.waitUntil(5_000) { route() == Routes.HOME }
        compose.onNodeWithTag("homeSearchBar").performClick()
        compose.waitUntil(5_000) { route() == Routes.SEARCH }
        compose.mainClock.advanceTimeBy(400)
        compose.waitForIdle()
        compose.onNode(hasSetTextAction()).assertIsFocused()

        // Renaming the Search section updates its bar placeholder on Home.
        container.settings.setHomeLayout(listOf(HomeSectionConfig(HomeSections.SEARCH, "Search", name = "Find music")))
        until("renamed") { it.home.layout.first().name == "Find music" }
        compose.runOnUiThread { navController!!.popBackStack() }
        compose.waitUntil(5_000) { route() == Routes.HOME }
        compose.onNodeWithText("Find music").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Find music").fetchSemanticsNodes().isNotEmpty())
    }
}
