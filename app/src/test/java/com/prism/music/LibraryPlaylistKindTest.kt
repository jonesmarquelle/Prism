package com.prism.music

import android.app.Application
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.prism.music.data.OfflineLibrary
import com.prism.music.data.SavedPlaylist
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.spotify.MirroredPlaylist
import com.prism.music.data.spotify.PlaylistMirror
import com.prism.music.data.spotify.Spotify
import com.prism.music.data.spotify.SpotifyPlaylist
import com.prism.music.data.spotify.SpotifyStore
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.LibraryScreen
import com.prism.music.ui.screens.LibraryScrollMemory
import com.prism.music.ui.screens.LibraryViews
import com.prism.music.ui.screens.PlaylistKind
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * I283 (#801): Library → Playlists source filter chips (All / Yours / Saved / From Spotify).
 * Each chip shows only when its kind exists, filters to that kind, and remembers the choice.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp-xhdpi", application = Application::class)
class LibraryPlaylistKindTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @After fun close() {
        LibraryScrollMemory.clear()
        made.closeAfterTest()
    }

    private fun seedSpotifyMirror(prismId: String, name: String) {
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences(SpotifyStore.PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean("on_playlists", true).commit()
        val dir = File(app.filesDir, Spotify.DIR).apply { mkdirs() }
        val mirror = PlaylistMirror(
            lists = listOf(MirroredPlaylist(SpotifyPlaylist("sp1", name, "user1"), prismId = prismId)),
        )
        File(dir, "playlists.json").writeText(Json.encodeToString(PlaylistMirror.serializer(), mirror))
    }

    private fun setLibraryContent(settings: AppSettings = AppSettings().let { it.copy(library = it.library.copy(tiles = emptyList())) }) {
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(settings, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    LibraryScreen(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun eachChipShowsOnlyItsKindAndPersistsChoice() {
        c.prismLibrary.create("My Local Mix")
        val spotId = c.prismLibrary.create("Spotify Discover")
        seedSpotifyMirror(spotId, "Spotify Discover")
        c.library.playlists.value = listOf(
            PlaylistItem("PLown1", "My YT Mix", "You • 10 songs", null, owned = true),
            PlaylistItem("PLsaved1", "Curated Hits", "YouTube Music • 50 songs", null, owned = false),
        )

        setLibraryContent()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("My Local Mix").fetchSemanticsNodes().isNotEmpty() }

        // Default (All): every playlist is shown and all four chips exist.
        compose.onNodeWithText("My Local Mix").assertIsDisplayed()
        compose.onNodeWithText("My YT Mix").assertIsDisplayed()
        compose.onNodeWithText("Curated Hits").assertIsDisplayed()
        compose.onNodeWithText("Spotify Discover").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithTag("playlistKind:ALL").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithTag("playlistKind:YOURS").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithTag("playlistKind:SAVED").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithTag("playlistKind:SPOTIFY").fetchSemanticsNodes().isNotEmpty())

        // Yours: only Prism local + owned YouTube playlists.
        compose.onNodeWithTag("playlistKind:YOURS").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("YOURS", c.library.sortOf(PlaylistKind.KEY))
        compose.onNodeWithText("My Local Mix").assertIsDisplayed()
        compose.onNodeWithText("My YT Mix").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Curated Hits").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Spotify Discover").fetchSemanticsNodes().isEmpty())

        // Saved: only saved YouTube playlists.
        compose.onNodeWithTag("playlistKind:SAVED").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("SAVED", c.library.sortOf(PlaylistKind.KEY))
        compose.onNodeWithText("Curated Hits").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("My Local Mix").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("My YT Mix").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Spotify Discover").fetchSemanticsNodes().isEmpty())

        // From Spotify: only Spotify mirrored playlists.
        compose.onNodeWithTag("playlistKind:SPOTIFY").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("SPOTIFY", c.library.sortOf(PlaylistKind.KEY))
        compose.onNodeWithText("Spotify Discover").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("My Local Mix").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("My YT Mix").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Curated Hits").fetchSemanticsNodes().isEmpty())

        // Back to All.
        compose.onNodeWithTag("playlistKind:ALL").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals("ALL", c.library.sortOf(PlaylistKind.KEY))
        compose.onNodeWithText("My Local Mix").assertIsDisplayed()
        compose.onNodeWithText("Curated Hits").assertIsDisplayed()
        compose.onNodeWithText("Spotify Discover").assertIsDisplayed()
    }

    @Test fun chipsHideWhenOnlyOneKindExistsAndOmitAbsentKinds() {
        c.prismLibrary.create("Only Mine 1")
        c.prismLibrary.create("Only Mine 2")
        setLibraryContent()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Only Mine 1").fetchSemanticsNodes().isNotEmpty() }

        // Only one kind exists -> no source filter chips.
        assertTrue(compose.onAllNodesWithTag("playlistKind:ALL").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithTag("playlistKind:YOURS").fetchSemanticsNodes().isEmpty())

        // Add a saved playlist (signed out) -> All, Yours, Saved appear; From Spotify stays hidden.
        c.prismLibrary.savePlaylist(SavedPlaylist("PLsaved9", "Saved One", "Someone", null, System.currentTimeMillis()))
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("playlistKind:SAVED").fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodesWithTag("playlistKind:ALL").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithTag("playlistKind:YOURS").fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithTag("playlistKind:SPOTIFY").fetchSemanticsNodes().isEmpty())
    }

    @Test fun offlineLibraryPreservesOwnedFlagAndRearrangeBlockedWhileFiltered() {
        val offline = OfflineLibrary(RuntimeEnvironment.getApplication())
        offline.saveLibrary(
            playlists = listOf(
                PlaylistItem("PLown", "Mine", "You", null, owned = true),
                PlaylistItem("PLsaved", "Theirs", "Other", null, owned = false),
            ),
            albums = emptyList(),
            artists = emptyList(),
        )
        val loaded = offline.library()!!.playlists.filterIsInstance<PlaylistItem>().associateBy { it.id }
        assertTrue(loaded.getValue("PLown").owned)
        assertFalse(loaded.getValue("PLsaved").owned)

        assertFalse(LibraryViews.mayRearrange(3, onlyHidden = false, onlyFolders = false, onlyDownloaded = false, filtered = true))
        assertTrue(LibraryViews.mayRearrange(3, onlyHidden = false, onlyFolders = false, onlyDownloaded = false, filtered = false))
    }
}
