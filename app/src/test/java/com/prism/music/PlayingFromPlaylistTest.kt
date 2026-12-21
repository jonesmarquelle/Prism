package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.ExoPlayer
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.player.InlineQueue
import com.prism.music.ui.player.NowPlayingScreen
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalWindowLayout
import com.prism.music.ui.theme.PrismTheme
import com.prism.music.ui.theme.WindowLayout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9.6 I321 (#622): "Playing from <playlist>" on the player and in the queue, opening the playlist on tap,
 * gated behind Settings -> Player -> What's on the player -> "Show where it's playing from" (off by default).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xhdpi")
class PlayingFromPlaylistTest {
    @get:Rule val compose = createComposeRule()

    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val track = Song(
        id = "s0000000001",
        title = "Midnight Drive",
        artists = listOf(ArtistRef("The Cruisers")),
        album = AlbumRef("Night Album", "MPREb_night"),
        durationSec = 210,
    )
    private val playlistItem = PlaylistItem("VLPL_roadtrip", "Road Trip", "12 songs", null)
    private val playlistSource = QueueSource(QueueKind.PLAYLIST, "Road Trip", originId = "PL_roadtrip", page = playlistItem)
    private val albumSource = QueueSource(QueueKind.ALBUM, "Night Album", originId = "MPREb_night")
    private val radioSource = QueueSource(QueueKind.RADIO, "Midnight Drive radio", seedId = track.id)
    private val prismMixSource = QueueSource(QueueKind.PLAYLIST, "Daily Mix 1", originId = "daily:1")
    private val ytMixSource = QueueSource(
        QueueKind.PLAYLIST,
        "My Supermix",
        originId = "RDTMAK5uy_test",
        page = PlaylistItem("RDTMAK5uy_test", "My Supermix", "Mix", null, isMix = true),
    )

    private var lastRoute: String? = null
    private var collapsed = false

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        settled { !it.player.showPlayingFromPlaylist }
        player = ExoPlayer.Builder(app).build()
        c.player.testPlayer = player
        lastRoute = null
        collapsed = false
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    private fun enableSwitch(on: Boolean) {
        c.settings.setShowPlayingFromPlaylist(on)
        settled { it.player.showPlayingFromPlaylist == on }
    }

    private fun startWith(source: QueueSource) {
        c.player.playQueue(listOf(track), 0, source)
        c.player.refreshForTest()
    }

    private fun showPlayer() {
        val phone = WindowLayout(412, 915, landscape = false)
        compose.setContent {
            val navController = rememberNavController()
            val nav = Navigator(navController, openPlayer = {})
            PrismTheme(c.settings.current, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav, LocalWindowLayout provides phone) {
                    NavHost(navController, startDestination = "root") {
                        composable("root") {
                            Box(Modifier.fillMaxSize()) { NowPlayingScreen(onCollapse = { collapsed = true }) }
                        }
                        composable("playlist/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                            lastRoute = "playlist/${it.arguments?.getString("id")}"
                        }
                        composable("mix/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                            lastRoute = "mix/${it.arguments?.getString("id")}"
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun showQueue() {
        compose.setContent {
            val navController = rememberNavController()
            val nav = Navigator(navController, openPlayer = {})
            PrismTheme(c.settings.current, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    NavHost(navController, startDestination = "root") {
                        composable("root") {
                            Box(Modifier.height(900.dp)) {
                                InlineQueue(onRevealPlayer = {}, onHidePlayer = {}, onCollapse = { collapsed = true })
                            }
                        }
                        composable("playlist/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                            lastRoute = "playlist/${it.arguments?.getString("id")}"
                        }
                        composable("mix/{id}", listOf(navArgument("id") { type = NavType.StringType })) {
                            lastRoute = "mix/${it.arguments?.getString("id")}"
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun offByDefault() {
        assertFalse(AppSettings().player.showPlayingFromPlaylist)
    }

    @Test fun playerShowsPlaylistLineAndNavigatesWhenSwitchOn() {
        enableSwitch(true)
        startWith(playlistSource)
        showPlayer()

        val expected = tr(R.string.tv_playing_from, "Road Trip")
        compose.onNodeWithText(expected, useUnmergedTree = true).assertIsDisplayed()
        // When both could show, the playlist line wins over "From the album".
        assertTrue(compose.onAllNodesWithText(tr(R.string.from_the_album_2, "Night Album"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        compose.onNodeWithText(expected, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertTrue("player collapses on tap", collapsed)
        assertEquals("playlist/VLPL_roadtrip", lastRoute)
    }

    @Test fun playerHidesPlaylistLineAndKeepsAlbumWhenSwitchOff() {
        enableSwitch(false)
        startWith(playlistSource)
        showPlayer()

        assertTrue(compose.onAllNodesWithText(tr(R.string.tv_playing_from, "Road Trip"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(tr(R.string.from_the_album_2, "Night Album"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test fun playerHidesPlaylistLineForAlbumAndRadioQueues() {
        enableSwitch(true)
        startWith(albumSource)
        showPlayer()
        assertTrue(compose.onAllNodesWithText(tr(R.string.tv_playing_from, "Night Album"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText(tr(R.string.from_the_album_2, "Night Album"), useUnmergedTree = true).assertIsDisplayed()

        c.player.playQueue(listOf(track), 0, radioSource)
        c.player.refreshForTest()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(tr(R.string.tv_playing_from, "Midnight Drive radio"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }

    @Test fun playerOpensPrismMixAndSkipsYouTubeMix() {
        enableSwitch(true)
        startWith(ytMixSource)
        showPlayer()
        assertTrue(compose.onAllNodesWithText(tr(R.string.tv_playing_from, "My Supermix"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        c.player.playQueue(listOf(track), 0, prismMixSource)
        c.player.refreshForTest()
        compose.waitForIdle()
        val mixLabel = tr(R.string.tv_playing_from, "Daily Mix 1")
        compose.onNodeWithText(mixLabel, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(mixLabel, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertTrue(collapsed)
        assertEquals("mix/daily:1", lastRoute)
    }

    @Test fun queueHeaderShowsPlaylistLineAndNavigatesWhenSwitchOn() {
        enableSwitch(true)
        startWith(playlistSource)
        showQueue()

        val expected = tr(R.string.tv_playing_from, "Road Trip")
        compose.onNodeWithText(expected, useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText(expected, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        assertTrue("player collapses on queue header tap", collapsed)
        assertEquals("playlist/VLPL_roadtrip", lastRoute)
    }

    @Test fun queueHeaderHiddenWhenSwitchOffOrNotPlaylist() {
        enableSwitch(false)
        startWith(playlistSource)
        showQueue()
        assertTrue(compose.onAllNodesWithText(tr(R.string.tv_playing_from, "Road Trip"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        enableSwitch(true)
        c.player.playQueue(listOf(track), 0, albumSource)
        c.player.refreshForTest()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(tr(R.string.tv_playing_from, "Night Album"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())

        c.player.playQueue(listOf(track), 0, radioSource)
        c.player.refreshForTest()
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(tr(R.string.tv_playing_from, "Midnight Drive radio"), useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
    }
}
