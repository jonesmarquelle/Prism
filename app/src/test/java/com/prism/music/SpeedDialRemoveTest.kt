package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.prism.music.data.LibraryRepository
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.SpeedDialPages
import com.prism.music.ui.screens.speedDialTiles
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #521 (1.8.8.5 L11): a Speed dial tile can be removed (hold → Remove from Speed dial), and stays away after Home refreshes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp", application = Application::class)
class SpeedDialRemoveTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @org.junit.After fun close() = made.closeAfterTest()

    private fun album(id: String) = AlbumItem(id, "Album $id", "Someone", null)
    private val youtube: List<BrowseItem> = (1..9).map { album("y$it") }
    private val mine: List<BrowseItem> = (1..9).map { album("m$it") }

    @Test fun aRemovedTileStaysAwayAfterARefresh() {
        c.library.removeFromSpeedDial("y3")
        // Home reads YouTube's Speed dial again: the same tiles come back from it.
        val tiles = speedDialTiles(youtube, mine, emptyList(), youtubeOnly = false, removed = c.library.speedDialRemoved.value)
        assertFalse(tiles.any { it.id == "y3" })
        // The other 8 of YouTube's, then yours.
        assertEquals(youtube.map { it.id } - "y3" + mine.map { it.id }, tiles.map { it.id })
        // Also with "YouTube Music's only" and with your plays first.
        assertFalse(speedDialTiles(youtube, mine, emptyList(), youtubeOnly = true, removed = setOf("y3")).any { it.id == "y3" })
        assertFalse(speedDialTiles(youtube, mine, emptyList(), youtubeOnly = false, yoursFirst = true, removed = setOf("m1")).any { it.id == "m1" })
        // Kept on the phone: the next start still leaves it out.
        assertEquals(setOf("y3"), LibraryRepository(c).speedDialRemoved.value)
    }

    @Test fun holdingATileOffersRemove() {
        var removed: BrowseItem? = null
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    SpeedDialPages(youtube, open = {}, onRemove = { removed = it })
                }
            }
        }
        compose.onNodeWithText("Album y2").performTouchInput { longClick() }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Remove from Speed dial").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Remove from Speed dial")[0].performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitUntil(5_000) { removed != null }
        assertEquals("y2", removed?.id)
    }
}
