package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.MenuAction
import com.prism.music.data.prefs.PlayerParts
import com.prism.music.data.prefs.ViewLook
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.components.ListMenuSlot
import com.prism.music.ui.components.SongActionsSheet
import com.prism.music.ui.components.listMenu
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** I166 (#710): the song menu in lists follows the player's "Edit this menu"; untouched, it is exactly as before. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp-xhdpi", application = android.app.Application::class)
class ListMenuLayoutTest {
    @get:Rule val compose = createComposeRule()

    private fun s(a: MenuAction?, name: String) = ListMenuSlot(a, name)
    // The list menu as SongActionsSheet builds it for an ordinary YouTube song.
    private val quick = listOf(s(null, "next"), s(null, "queue"), s(MenuAction.RADIO, "radio"), s(MenuAction.DOWNLOAD, "download"))
    private val go = listOf(
        s(null, "best part"), s(MenuAction.ADD_TO_PLAYLIST, "playlist"), s(MenuAction.TAGS, "tag"), s(MenuAction.ALBUM, "album"),
        s(MenuAction.ARTIST, "artist"), s(MenuAction.CREDITS, "credits"), s(MenuAction.DETAILS, "details"),
    )
    private val more = listOf(
        s(MenuAction.VERSION, "version"), s(MenuAction.COVER, "cover"), s(MenuAction.VIDEO_DOWNLOAD, "video"),
        s(MenuAction.NOT_FOR_ME, "not for me"), s(null, "leave out"),
    )

    @Test fun untouchedGivesTodaysMenuItemForItem() {
        val m = PlayerParts().listMenu(quick, go, more)
        assertEquals(listOf("next", "queue", "radio", "download"), m.tiles)
        assertEquals(go.map { it.item }, m.go)
        assertEquals(more.map { it.item }, m.more)
        assertEquals(emptyList<String>(), m.folded)
    }

    @Test fun aFoldedActionIsUnderMore() {
        val m = PlayerParts(menuHidden = setOf(MenuAction.CREDITS, MenuAction.COVER)).listMenu(quick, go, more)
        assertEquals(listOf("next", "queue", "radio", "download"), m.tiles)
        assertEquals(listOf("best part", "playlist", "tag", "album", "artist", "details"), m.go)
        assertEquals(listOf("version", "video", "not for me", "leave out"), m.more)
        // In the player's order.
        assertEquals(listOf("credits", "cover"), m.folded)
    }

    @Test fun pickedTilesLeadAndTheDisplacedOnesBecomeRows() {
        val m = PlayerParts(menuTiles = listOf(MenuAction.ADD_TO_PLAYLIST, MenuAction.ALBUM, MenuAction.SLEEP)).listMenu(quick, go, more)
        // Shared tiles in the player's order, then the list-only ones, four at most.
        assertEquals(listOf("playlist", "album", "next", "queue"), m.tiles)
        // Radio and Download lost their tile: first rows. List-only rows keep their places.
        assertEquals(listOf("radio", "download", "best part", "tag", "artist", "credits", "details"), m.go)
        assertEquals(more.map { it.item }, m.more)
    }

    @Test fun anActionThatIsATileIsNeverFolded() {
        val m = PlayerParts(menuHidden = setOf(MenuAction.DOWNLOAD), menuTiles = listOf(MenuAction.DOWNLOAD)).listMenu(quick, go, more)
        assertEquals(listOf("download", "next", "queue"), m.tiles)
        assertEquals(emptyList<String>(), m.folded)
    }

    @Test fun actionsOnlyInPlayerAreIgnored() {
        val m = PlayerParts(menuHidden = setOf(MenuAction.SLEEP, MenuAction.EQUALIZER)).listMenu(quick, go, more)
        assertEquals(go.map { it.item }, m.go)
        assertEquals(emptyList<String>(), m.folded)
    }

    // ---- on screen
    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val container by made
    @org.junit.After fun close() { made.closeAfterTest() }
    private val song = Song(id = "dQw4w9WgXcQ", title = "A song", artists = emptyList(), album = null, durationSec = 200, thumbnail = null)

    private fun show(parts: PlayerParts) {
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides nav) {
                PrismTheme(AppSettings(view = ViewLook(parts = parts)), artworkColor = null) { SongActionsSheet(song) {} }
            }
        }
        compose.waitForIdle()
    }

    @Test fun onScreenAFoldedActionIsUnderMoreAndOpensWithIt() {
        show(PlayerParts(menuHidden = setOf(MenuAction.CREDITS)))
        compose.onNodeWithText("Song credits", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("More", useUnmergedTree = true).assertExists().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Song credits", useUnmergedTree = true).assertExists()
    }

    @Test fun onScreenUntouchedHasNoMoreRowAndKeepsCredits() {
        show(PlayerParts())
        compose.onNodeWithText("More", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Song credits", useUnmergedTree = true).assertExists()
    }
}
