package desktop.ui.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.data.PrismList
import com.prism.music.data.SavedAlbum
import com.prism.music.data.SavedPlaylist
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.data.LibraryData
import desktop.library.OwnLibrary
import desktop.ui.components.SongActions
import desktop.ui.homelib.FakeSource
import desktop.ui.screens.LibraryScreen
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 1.9.0 check, Q4: playlists made in Prism on a phone reached this computer over sync and showed nowhere on it. Library
 * lists them, signed in or not, and each opens with its songs.
 */
class KeptHereUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: DesktopDatabase
    private lateinit var own: OwnLibrary
    private var route by mutableStateOf<Route>(Route.Library)
    private val drive = listOf(
        Song("d1", "Made-Up Headlights", listOf(ArtistRef("Night Crew"))),
        Song("d2", "Made-Up Overpass", listOf(ArtistRef("Night Crew"))),
    )

    @Before fun setUp() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        own = OwnLibrary(tmp.root, db)
    }

    @After fun tearDown() = db.close()

    /** As sync writes it: the playlist first, then its songs. */
    private fun fromThePhone(id: String = "prism:drive", title: String = "Late night drive") {
        own.playlists.syncLists(mapOf(id to PrismList(id, title, createdAt = 1, updatedAt = 2)))
        own.playlists.syncSongs(mapOf(id to drive))
    }

    private fun show(signedIn: Boolean, account: LibraryData = LibraryData(), played: MutableList<String> = mutableListOf()) {
        rule.setContent {
            PrismDesktopTheme {
                when (val r = route) {
                    is Route.SmartPlaylist -> SmartPlaylistScreen(
                        r.id, r.title, own, null, SongActions.None, onPlaySongs = { s, _ -> played += s.map { it.id } }, onNavigate = { route = it }, onBack = {},
                    )
                    else -> LibraryScreen(
                        isLoggedIn = signedIn, musicSource = FakeSource(library = account), onPlaySongs = { _, _ -> }, onNavigate = { route = it }, ownLibrary = own,
                    )
                }
            }
        }
        rule.waitForIdle()
    }

    private fun soon(tag: String) = rule.waitUntil(5_000) { rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    private fun count(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().size

    @Test fun signedOutAPhonesPlaylistShowsAndOpensWithItsSongs() {
        val played = mutableListOf<String>()
        show(signedIn = false, played = played)
        rule.onNodeWithTag("library_signed_out").assertIsDisplayed()
        // It arrives while the page is open.
        rule.runOnIdle { fromThePhone() }
        soon("library_playlists_item_prism:drive")
        assertEquals(0, count("library_signed_out"))
        rule.onNodeWithTag("library_sign_in").assertIsDisplayed()
        rule.onNodeWithTag("library_playlists_item_prism:drive").performScrollTo().performClick()
        soon("smart_song_d1")
        rule.onNodeWithText("Late night drive").assertIsDisplayed()
        rule.onNodeWithText("Prism playlist", substring = true).assertIsDisplayed()
        // No rules to edit, and it isn't deleted (on the phone too) from here.
        assertEquals(0, count("smart_edit_rules")); assertEquals(0, count("smart_delete"))
        rule.onNodeWithTag("smart_play").performClick()
        assertEquals(listOf("d1", "d2"), played)
    }

    @Test fun signedInItShowsBesideTheAccountsOwn() {
        fromThePhone()
        show(signedIn = true, account = LibraryData(playlists = listOf(PlaylistItem("PLmine", "Made-up list", "12 songs", null))))
        soon("library_playlists_item_prism:drive")
        assertEquals(1, count("library_playlists_item_PLmine"))
    }

    @Test fun oneTheAccountHasACopyOfShowsOnce() {
        fromThePhone()
        own.playlists.savePlaylist(SavedPlaylist("VLPLmine", "Made-up list", "", savedAt = 1))
        show(signedIn = true, account = LibraryData(playlists = listOf(PlaylistItem("PLcopy", "Late night drive", "2 songs", null), PlaylistItem("PLmine", "Made-up list", "", null))))
        soon("library_playlists_item_PLcopy")
        assertEquals(0, count("library_playlists_item_prism:drive")); assertEquals(0, count("library_playlists_item_VLPLmine"))
    }

    /** Another playlist with the same name hides nothing: Library is the only way to the phone's. */
    @Test fun anotherPlaylistOfTheSameNameHidesNothing() {
        fromThePhone()
        show(signedIn = true, account = LibraryData(playlists = listOf(PlaylistItem("PLother", "Late night drive", "40 songs", null), PlaylistItem("PLbare", "Late night drive", "You", null))))
        soon("library_playlists_item_prism:drive")
        assertEquals(1, count("library_playlists_item_PLother")); assertEquals(1, count("library_playlists_item_PLbare"))
    }

    @Test fun signedOutSavedAlbumsAndLikesShowInTheirTabs() {
        own.playlists.saveAlbum(SavedAlbum("MPREb1", "Made-up album", "Night Crew", savedAt = 1))
        runBlocking { db.write { it.songs().upsert(drive[0].toEntity().copy(liked = true, likedAt = 5)) } }
        show(signedIn = false)
        soon("library_tab_albums")
        rule.onNodeWithTag("library_tab_albums").performClick()
        soon("library_albums_item_MPREb1")
        rule.onNodeWithTag("library_tab_songs").performClick()
        soon("library_song_d1")
    }
}
