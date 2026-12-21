package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.media3.exoplayer.offline.Download
import com.prism.music.data.LibraryDownloaded
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.download.DownloadInfo
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.LibraryScreen
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** #537 (1.8.8.5): Library's Songs, Playlists and Albums have a "Downloaded" chip: only what has downloads, in order. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp", application = Application::class)
class LibraryDownloadedTest {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @org.junit.After fun close() = made.closeAfterTest()

    private fun song(id: String, title: String) = Song(id, title, listOf(ArtistRef("Mira Vale")), durationSec = 200)

    @Test fun songsKeepTheirOrder() {
        val list = listOf(song("a", "A"), song("b", "B"), song("c", "C"))
        assertEquals(listOf("c", "a"), LibraryDownloaded.songs(list.reversed(), setOf("a", "c")::contains).map { it.id })
    }

    @Test fun albumsWithADownloadedSong() {
        val albums = listOf(AlbumItem("MPa", "Tidewater", "", null), AlbumItem("MPb", "Harbour", "", null), AlbumItem("MPc", "Other Edition", "", null))
        val shown = LibraryDownloaded.albums(albums, perId = mapOf("MPa" to 2), perTitle = mapOf("other edition" to 1))
        assertEquals(listOf("MPa", "MPc"), shown.map { it.id })
    }

    @Test fun playlistsKeptOrWithDownloadedSongs() {
        val lists = listOf(PlaylistItem("VLPLkept", "Kept", "", null), PlaylistItem("prism:1", "Mine", "", null), PlaylistItem("VLPLnone", "Online", "", null))
        val songs = mapOf("prism:1" to listOf(song("x", "X"), song("y", "Y")), "VLPLnone" to listOf(song("z", "Z")))
        val shown = LibraryDownloaded.playlists(lists, kept = setOf("PLkept"), songsOf = { songs[it] }, done = setOf("y")::contains)
        assertEquals(listOf("VLPLkept", "prism:1"), shown.map { it.id })
    }

    @Test fun theSongsTabsChipShowsOnlyDownloadedOnes() {
        val kept = song("dl1", "Downloaded Tune")
        val online = song("on1", "Online Tune")
        c.library.setLiked(online, true)
        c.library.setLiked(kept, true)
        val s = AppSettings().let { it.copy(library = it.library.copy(startTab = "SONGS")) }
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) { LibraryScreen(bottomPadding = 0.dp) }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Online Tune").fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithText("Downloaded Tune").fetchSemanticsNodes().let { assert(it.isNotEmpty()) }
        // No chip until something is downloaded.
        assert(compose.onAllNodes(androidx.compose.ui.test.hasTestTag("downloadedSongs")).fetchSemanticsNodes().isEmpty())
        // Once the downloads have been read (they publish their own list at the start).
        compose.waitUntil(10_000) {
            c.downloadState.value = mapOf(kept.id to DownloadInfo(kept, Download.STATE_COMPLETED, 100f, 1L))
            compose.onAllNodes(androidx.compose.ui.test.hasTestTag("downloadedSongs")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag("downloadedSongs").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Online Tune").fetchSemanticsNodes().isEmpty() }
        assert(compose.onAllNodesWithText("Downloaded Tune").fetchSemanticsNodes().isNotEmpty())
    }
}
