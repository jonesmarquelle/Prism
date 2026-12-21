package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LibraryTile
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.LibraryScreen
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #565 (1.8.8.5): a "Your artists" tile among Library's tiles opens the Artists tab, and shows only when there are artists. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp", application = Application::class)
class YourArtistsTileTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @org.junit.After fun close() = made.closeAfterTest()

    private fun show() {
        val s = AppSettings().let { it.copy(library = it.library.copy(startTab = "PLAYLISTS", tiles = listOf(LibraryTile.LIKED, LibraryTile.ARTISTS))) }
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) { LibraryScreen(bottomPadding = 0.dp) }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Liked songs").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun notOnANewInstall() = assertFalse(LibraryTile.ARTISTS in LibraryTile.initial)

    @Test fun theTileOpensArtists() {
        c.library.setLiked(Song("s1", "Tidewater", listOf(ArtistRef("Mira Vale", "UCmira")), durationSec = 200), true)
        show()
        compose.waitUntil(10_000) { compose.onAllNodes(hasTestTag("tile-artists")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("tile-artists").performClick()
        // The Artists tab (four pages along, not drawn beside Playlists): its sort bar counts them.
        val count = RuntimeEnvironment.getApplication().resources.getQuantityString(R.plurals.n_artists, 1, 1)
        compose.waitUntil(10_000) { compose.onAllNodesWithText(count, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun noArtistsNoTile() {
        show()
        compose.waitForIdle()
        assert(compose.onAllNodes(hasTestTag("tile-artists")).fetchSemanticsNodes().isEmpty())
    }
}
