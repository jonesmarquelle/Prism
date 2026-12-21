package com.prism.music

import android.app.Application
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.prism.music.data.foryou.Discover
import com.prism.music.data.foryou.Mix
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.DiscoverMixSection
import com.prism.music.ui.screens.OwnSections
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.MutableStateFlow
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
import java.util.concurrent.ConcurrentHashMap

/**
 * 1.8.9.6 I338 (#625): songs removed with a dislike stay out of Home's previews of made-for-you playlists and mixes
 * (pinned sections, pinned tiles' Play/Shuffle, and Discover mixes), reacting right away even when cached, while the
 * listener's own pinned playlists stay untouched.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp", application = Application::class)
class HomeDislikedPreviewTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made

    @Before fun clearCache() = OwnSections.forget()

    @After fun close() {
        OwnSections.forget()
        made.closeAfterTest()
    }

    private fun song(id: String, title: String) = Song(id, title, listOf(ArtistRef("Mira Vale")), durationSec = 200)

    @Suppress("UNCHECKED_CAST")
    private fun seedOwnCache(key: String, songs: List<Song>) {
        val cache = OwnSections::class.java.getDeclaredField("cache").apply { isAccessible = true }.get(OwnSections) as MutableStateFlow<Map<String, List<Song>>>
        cache.value = cache.value + (key to songs)
        val loadedAt = OwnSections::class.java.getDeclaredField("loadedAt").apply { isAccessible = true }.get(OwnSections) as ConcurrentHashMap<String, Int>
        loadedAt[key] = 0
    }

    private fun showOwnSection(key: String) {
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c) {
                    val songs by OwnSections.rememberSongs(key, refreshes = 0)
                    Column {
                        songs.forEach { Text(it.title) }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test fun pinnedMadeForYouPlaylistHidesDislikedSongsImmediately() {
        val keep = song("s1", "Tidewater")
        val bad = song("s2", "Low Light")
        val later = song("s3", "Still Water")
        val key = HomeSections.pinKey("playlist", "RDTMAK5uy_discover")
        seedOwnCache(key, listOf(keep, bad, later))
        c.library.setDisliked(bad, true)

        showOwnSection(key)
        compose.onNodeWithText("Tidewater").assertIsDisplayed()
        compose.onNodeWithText("Still Water").assertIsDisplayed()
        compose.onNodeWithText("Low Light").assertDoesNotExist()

        c.library.setDisliked(later, true)
        compose.waitForIdle()
        compose.onNodeWithText("Still Water").assertDoesNotExist()
        compose.onNodeWithText("Tidewater").assertIsDisplayed()

        // Tapping Play/Shuffle on a pinned tile uses OwnSections.songs(c, key) too.
        val playable = runBlocking { OwnSections.songs(c, key) }
        assertEquals(listOf("s1"), playable.map { it.id })
    }

    @Test fun pinnedMixHidesDislikedSongsImmediately() {
        val keep = song("s1", "Tidewater")
        val bad = song("s2", "Low Light")
        val key = HomeSections.pinKey("mix", "RDAMVM123")
        seedOwnCache(key, listOf(keep, bad))
        c.library.setDisliked(bad, true)

        showOwnSection(key)
        compose.onNodeWithText("Tidewater").assertIsDisplayed()
        compose.onNodeWithText("Low Light").assertDoesNotExist()
        assertEquals(listOf("s1"), runBlocking { OwnSections.songs(c, key) }.map { it.id })
    }

    @Test fun pinnedListenersOwnPlaylistKeepsDislikedSongs() {
        val keep = song("s1", "Tidewater")
        val bad = song("s2", "Low Light")
        val key = HomeSections.pinKey("playlist", "PL_listeners_own")
        seedOwnCache(key, listOf(keep, bad))
        c.library.setDisliked(bad, true)

        showOwnSection(key)
        compose.onNodeWithText("Tidewater").assertIsDisplayed()
        compose.onNodeWithText("Low Light").assertIsDisplayed()
        assertEquals(listOf("s1", "s2"), runBlocking { OwnSections.songs(c, key) }.map { it.id })
    }

    @Test fun discoverMixOnHomeHidesDislikedSongsImmediately() {
        val keep = song("s1", "Tidewater")
        val bad = song("s2", "Low Light")
        runBlocking {
            c.forYou.saveMix(Discover.NEW, "New to you", "Fresh picks", listOf("Mira Vale"), 0xFF3D7BE0.toInt(), listOf(keep, bad))
        }
        c.library.setDisliked(bad, true)

        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    DiscoverMixSection(HomeSectionConfig(HomeSections.NEW_TO_YOU, "New to you"), online = true)
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("Tidewater")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Tidewater").assertIsDisplayed()
        compose.onNodeWithText("Low Light").assertDoesNotExist()
    }
}
