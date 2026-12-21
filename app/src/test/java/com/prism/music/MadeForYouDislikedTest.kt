package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.prism.music.data.foryou.MadeForYou
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.CollectionContent
import com.prism.music.ui.screens.CollectionType
import com.prism.music.ui.screens.LiveCollection
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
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

/**
 * 1.8.9.5 I38 (#625): disliked songs ("Not for me") stay out of YouTube's and Prism's made-for-you playlists when shown
 * and played, while the listener's own playlists stay untouched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp", application = Application::class)
class MadeForYouDislikedTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @After fun close() = made.closeAfterTest()

    private fun song(id: String, title: String) = Song(id, title, listOf(ArtistRef("Mira Vale")), durationSec = 200)

    private fun showPage(type: CollectionType, id: String, songs: List<Song>) {
        val page = CollectionPage(id, CollectionKind.PLAYLIST, "Mix", "YouTube Music", thumbnail = null, songs = songs, playlistId = id)
        val live = LiveCollection(page, c.scope, null)
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    CollectionContent(type, live, null, bottomPadding = 150.dp) {}
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun madeForYouIdsAreFilteredAndOwnPlaylistsAreUntouched() {
        val a = song("s1", "Keep Me")
        val b = song("s2", "Skip Me")
        val list = listOf(a, b)
        val disliked = setOf("s2")

        // YouTube's personalized mixes and Prism's own mixes leave disliked songs out.
        for (id in listOf("RDTMAK5uy_discover", "VLRDTMAK5uy_supermix", "RDATg123", "RDAMPLxyz", "daily:1", "time", "radar")) {
            assertTrue("expected made-for-you: $id", MadeForYou.isMadeForYouPlaylist(id))
            assertEquals("filtered for $id", listOf(a), MadeForYou.filterDisliked(id, list, disliked))
        }

        // The listener's own playlists, podcast lists, and YouTube's editorial featured lists stay as they are.
        for (id in listOf("PL_mine", "VLPL_mine", "LM", "SE", "prism:1", "RDPN", "RDCLAK5uy_hits")) {
            assertFalse("expected untouched: $id", MadeForYou.isMadeForYouPlaylist(id))
            assertEquals("untouched for $id", list, MadeForYou.filterDisliked(id, list, disliked))
        }
    }

    @Test fun youTubeMadeForYouPlaylistHidesDislikedSongsImmediately() {
        val keep = song("s1", "Tidewater")
        val bad = song("s2", "Low Light")
        val later = song("s3", "Still Water")
        c.library.setDisliked(bad, true)

        showPage(CollectionType.PLAYLIST, "RDTMAK5uy_discover", listOf(keep, bad, later))
        compose.onNodeWithText("Tidewater").assertIsDisplayed()
        compose.onNodeWithText("Still Water").assertIsDisplayed()
        compose.onNodeWithText("Low Light").assertDoesNotExist()

        // Disliking another song while viewing takes it out straight away.
        c.library.setDisliked(later, true)
        compose.waitForIdle()
        compose.onNodeWithText("Still Water").assertDoesNotExist()
        compose.onNodeWithText("Tidewater").assertIsDisplayed()
    }

    @Test fun prismMixHidesDislikedSongs() {
        val keep = song("s1", "Tidewater")
        val bad = song("s2", "Low Light")
        c.library.setDisliked(bad, true)

        showPage(CollectionType.MIX, "daily:1", listOf(keep, bad))
        compose.onNodeWithText("Tidewater").assertIsDisplayed()
        compose.onNodeWithText("Low Light").assertDoesNotExist()
    }

    @Test fun listenersOwnPlaylistKeepsDislikedSongs() {
        val keep = song("s1", "Tidewater")
        val bad = song("s2", "Low Light")
        c.library.setDisliked(bad, true)

        showPage(CollectionType.PLAYLIST, "PL_listeners_own", listOf(keep, bad))
        compose.onNodeWithText("Tidewater").assertIsDisplayed()
        compose.onNodeWithText("Low Light").assertIsDisplayed()
    }
}
