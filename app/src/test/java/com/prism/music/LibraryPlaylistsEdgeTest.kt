package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LibraryView
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.LibraryScreen
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I218 (#749): Library > Playlists on a phone. The chip row (Open a link, New folder, Smart playlist...) stopped 8 dp short
 * of the edge the sort row reaches, and in a list the count and "Open a link" sat 8 dp from the screen's edge. Both rows
 * now end at the same edge, and the header keeps the same margin (20 dp) in a list and in a grid.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp-xhdpi", application = Application::class)
class LibraryPlaylistsEdgeTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @After fun close() = made.closeAfterTest()

    /** The count's left edge and both rows' right edges, in dp, with Library's playlists tab in [view]. */
    private fun measure(view: LibraryView): Triple<Float, Float, Float> {
        c.prismLibrary.create("Alpha List")
        c.prismLibrary.create("Beta List")
        val s = AppSettings().let { it.copy(library = it.library.copy(startTab = "PLAYLISTS", view = view, tiles = emptyList())) }
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) { LibraryScreen(bottomPadding = 0.dp) }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("2 playlists").fetchSemanticsNodes().isNotEmpty() }
        val count = compose.onNodeWithText("2 playlists").getBoundsInRoot()
        val sort = compose.onNodeWithTag("playlistSortBar").getBoundsInRoot()
        val chips = compose.onNodeWithTag("playlistChipRow").getBoundsInRoot()
        return Triple(count.left.value, sort.right.value, chips.right.value)
    }

    @Test fun listRowsReachTheEdgeAndLineUpWithTheRows() {
        val (countLeft, sortRight, chipsRight) = measure(LibraryView.LIST)
        assertEquals("the chip row scrolls to the screen's edge, like the tab chips above", 400f, chipsRight, 0.5f)
        assertEquals("the count lines up with the rows (16 dp), not 8 dp from the edge", 16f, countLeft, 0.5f)
        assertEquals("the sort keeps its 8 dp from the edge, as before", 392f, sortRight, 0.5f)
    }

    @Test fun gridRowsReachTheSameEdgeAndKeepTheirMargin() {
        val (countLeft, sortRight, chipsRight) = measure(LibraryView.GRID)
        assertEquals("the chip row runs to the grid's edge, 8 dp past the sort", sortRight + 8f, chipsRight, 0.5f)
        assertEquals("the count sits 12 dp (the grid's margin) + 8 dp in, as in a grid", 20f, countLeft, 0.5f)
    }
}
