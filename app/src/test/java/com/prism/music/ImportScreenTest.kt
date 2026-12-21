package com.prism.music

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.prism.music.data.imports.LibraryNews
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.Routes
import com.prism.music.ui.screens.ImportScreen
import com.prism.music.ui.screens.linkBroughtMessage
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Library → Import playlist ([ImportScreen]): the Spotify link section works signed out and signed in, in light and
 * dark mode, and rejects non-Spotify links cleanly before touching the network.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xhdpi", application = android.app.Application::class)
class ImportScreenTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val container by made

    @Before fun emptyStore() = runBlocking { container.settings.editNow { it.clear() } }

    @After fun close() {
        runBlocking { runCatching { container.settings.editNow { it.clear() } } }
        made.closeAfterTest()
    }

    private fun render(settings: AppSettings) {
        compose.setContent {
            val controller = rememberNavController()
            val nav = Navigator(controller, openPlayer = {})
            CompositionLocalProvider(LocalContainer provides container, LocalNavigator provides nav) {
                PrismTheme(settings, artworkColor = null) {
                    CompositionLocalProvider(LocalAppSettings provides settings) {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                            NavHost(controller, Routes.IMPORT) {
                                composable(Routes.IMPORT) { ImportScreen(0.dp) }
                                composable(Routes.LOGIN) { Box(Modifier.fillMaxSize()) }
                                composable(Routes.IMPORT_REVIEW) { Box(Modifier.fillMaxSize()) }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun signedOutDarkShowsSpotifyLinkSectionAndSignInForTuneMyMusic() {
        render(AppSettings(themeMode = ThemeMode.DARK))
        compose.onNodeWithText(tr(R.string.imp_link_group), ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithTag("import-link-field").assertIsDisplayed()
        compose.onNodeWithTag("import-link-load").assertIsDisplayed().assertIsNotEnabled()
        compose.onNodeWithText(tr(R.string.imp_link_paste)).assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.imp_link_tunemymusic), ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.sign_in)).assertIsDisplayed()
    }

    @Test fun signedInLightShowsSpotifyLinkAndTuneMyMusicButtons() {
        render(AppSettings(themeMode = ThemeMode.LIGHT, cookie = "SAPISID=test"))
        compose.onNodeWithText(tr(R.string.imp_link_group), ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithTag("import-link-field").assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.imp_link_tunemymusic), ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithText(tr(R.string.from_spotify)).assertIsDisplayed()
    }

    @Test fun invalidLinkShowsHelpfulErrorOffline() {
        render(AppSettings(themeMode = ThemeMode.DARK))
        compose.onNodeWithTag("import-link-field").performTextInput("https://example.com/not-spotify")
        compose.onNodeWithTag("import-link-load").assertIsEnabled().performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText(tr(R.string.imp_link_bad))).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(tr(R.string.imp_link_bad)).assertIsDisplayed()
    }

    @Test fun broughtMessagesCoverNewPlaylistAddedSongsAndAlreadyHere() {
        assertEquals(tr(R.string.imp_added, trp(R.plurals.imp_n_new_playlists, 1)), linkBroughtMessage(LibraryNews(playlists = 1)))
        assertEquals(tr(R.string.imp_added, trp(R.plurals.imp_n_playlist_songs, 4)), linkBroughtMessage(LibraryNews(playlistSongs = 4)))
        assertEquals(tr(R.string.imp_link_already_here), linkBroughtMessage(LibraryNews()))
    }
}
