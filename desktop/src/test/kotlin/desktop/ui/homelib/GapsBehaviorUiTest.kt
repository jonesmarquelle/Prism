package desktop.ui.homelib

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ExplicitContent
import desktop.data.LibraryData
import desktop.player.QueueSource
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.screens.AlbumScreen
import desktop.ui.screens.LibraryScreen
import desktop.ui.screens.homeShelves
import desktop.ui.screens.searchShown
import desktop.ui.state.SearchSections
import desktop.ui.tapSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/**
 * Settings the desktop showed but didn't act on: what clicking a song does and the Shuffle buttons on Library, and
 * "Hide them" for explicit songs on Home, Search and the album and playlist pages.
 */
class GapsBehaviorUiTest {
    @get:Rule val rule = createComposeRule()

    private var s by mutableStateOf(AppSettings())
    private fun set(edit: AppSettings.() -> AppSettings) { s = s.edit(); rule.waitForIdle() }
    private fun hide() = AppSettings().let { it.copy(behavior = it.behavior.copy(explicitContent = ExplicitContent.HIDE)) }
    private fun explicit(n: Int) = song(n).copy(explicit = true)

    @Test fun libraryClicksAndShuffleGoThroughThePlayersOwnCalls() {
        val calls = ArrayList<String>()
        val liked = listOf(song(1), song(2), song(3))
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                LibraryScreen(
                    isLoggedIn = true, musicSource = FakeSource(library = LibraryData(likedSongs = liked)),
                    onPlaySongs = { l, i -> calls += "play ${l.size} $i" }, onNavigate = {},
                    onPlayTapped = { l, i -> calls += "tap ${l.size} $i" },
                    onShuffleSongs = { l -> calls += "shuffle ${l.map { it.id }}" },
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("library_tab_songs").performClick(); rule.waitForIdle()
        rule.onNodeWithTag("library_song_s2", useUnmergedTree = true).performClick()
        rule.onNodeWithTag("library_liked_shuffle", useUnmergedTree = true).performClick()
        rule.onNodeWithTag("library_liked_play", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        // A click goes as a click (Clicking a song decides), Shuffle as the list's own Shuffle (in order: the player shuffles).
        assertEquals(listOf("tap 3 1", "shuffle [s1, s2, s3]", "play 3 0"), calls)
    }

    @Test fun aSongAloneIsASingleAndAListIsTheList() {
        assertEquals(QueueSource.Kind.SINGLE, tapSource(listOf(song(1))).kind)
        assertEquals("s1", tapSource(listOf(song(1))).id)
        assertEquals(QueueSource.NONE, tapSource(listOf(song(1), song(2))))
        val artist = QueueSource(QueueSource.Kind.OTHER, "UCband")
        assertEquals(artist, tapSource(listOf(song(1), song(2)), artist))
    }

    @Test fun hideThemLeavesExplicitSongsOffTheAlbumPage() {
        s = AppSettings()
        val songs = listOf(song(1), explicit(2), song(3))
        val source = FakeSource(onAlbum = { id -> CollectionPage(id, CollectionKind.ALBUM, "Made-up album", "Made-up Band", thumbnail = null, songs = songs) })
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) { AlbumScreen("alb1", "Made-up album", source, onPlaySongs = { _, _ -> }, onNavigate = {}) }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("album_track_s2", useUnmergedTree = true).assertExists()
        set { hide() }
        rule.onNodeWithTag("album_track_s2", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("album_track_s3", useUnmergedTree = true).assertExists()
        // "Skip them" still lists them (they don't play), as on the phone.
        set { copy(behavior = behavior.copy(explicitContent = ExplicitContent.SKIP)) }
        rule.onNodeWithTag("album_track_s2", useUnmergedTree = true).assertExists()
    }

    @Test fun hideThemLeavesExplicitSongsOffHomesShelvesAndSearch() {
        val album = AlbumItem("alb1", "Made-up album", "Album", null)
        val shelves = listOf(
            Shelf("Mixed", items = listOf(SongItem(song(1)), SongItem(explicit(2)), album)),
            Shelf("All explicit", items = listOf(SongItem(explicit(3)))),
        )
        val hidden = homeShelves(shelves, ExplicitContent.HIDE)
        assertEquals("a shelf of nothing else goes", listOf("Mixed"), hidden.map { it.title })
        assertEquals("albums stay", listOf("s1", "alb1"), hidden.single().items.map { it.id })
        assertEquals(shelves, homeShelves(shelves, ExplicitContent.SKIP))

        val sections = SearchSections(songs = listOf(song(1), explicit(2)), albums = listOf(album))
        assertEquals(listOf("s1"), searchShown(sections, ExplicitContent.HIDE).songs.map(Song::id))
        assertEquals(listOf(album), searchShown(sections, ExplicitContent.HIDE).albums)
        assertEquals(sections, searchShown(sections, ExplicitContent.SHOW))
    }
}
