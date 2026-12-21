package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.getBoundsInRoot
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.components.PlaylistPicker
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reddit, 2026-11-28 (u/Acrobatic_Machine855, 1.8.8.5): "I can choose which playlists to add to, but there is no option
 * to complete the request". With many playlists on a phone that isn't tall, the list took its full 440 dp and pushed
 * "Add to N playlists" (L5, #430) below the screen's edge. The button has to stay in sight on a 640 dp tall phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi", application = android.app.Application::class)
class PlaylistPickShortScreenTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val container by made

    @org.junit.After fun close() = made.closeAfterTest()

    @Test fun withTwentyPlaylistsTheAddButtonStaysOnScreen() {
        val lists = (1..20).map { container.prismLibrary.create("Playlist $it") }
        compose.setContent {
            val nav = Navigator(rememberNavController(), openPlayer = {})
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides nav) {
                PrismTheme(AppSettings(), artworkColor = null) { PlaylistPicker(Song(id = "dQw4w9WgXcQ", title = "A song")) {} }
            }
        }
        compose.waitForIdle()
        // Whichever tick box shows first (the list's order is the Library's, newest first).
        val firstTick = androidx.compose.ui.test.SemanticsMatcher("a tick box") { n ->
            androidx.compose.ui.semantics.SemanticsProperties.TestTag in n.config &&
                n.config[androidx.compose.ui.semantics.SemanticsProperties.TestTag].startsWith("tick:")
        }
        assertTrue(lists.size == 20)
        compose.onAllNodes(firstTick, useUnmergedTree = true)[0].performClick()
        compose.waitForIdle()
        val button = compose.onNodeWithTag("addToTicked", useUnmergedTree = true)
        button.assertIsDisplayed()
        // The sheet is its own window, as tall as the phone (640 dp here).
        val b = button.getBoundsInRoot()
        assertTrue("button bottom ${b.bottom} within the 640 dp screen", b.bottom <= androidx.compose.ui.unit.Dp(640f))
    }
}
