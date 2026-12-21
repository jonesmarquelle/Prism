package desktop.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.prism.music.data.db.toEntity
import com.prism.music.data.innertube.ChartsPage
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.data.FakeLibraryActions
import desktop.data.LibraryData
import desktop.data.LibraryRemote
import desktop.data.MusicSource
import desktop.data.YouTubeLibraryActions
import desktop.ui.debug.FakePlayer
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private class TestLibraryMusicSource(
    var playlists: MutableList<PlaylistItem> = mutableListOf(),
    var playlistPages: MutableMap<String, CollectionPage> = mutableMapOf(),
) : MusicSource {
    override suspend fun home(forceRefresh: Boolean): List<Shelf> = emptyList()
    override suspend fun explore(): List<Shelf> = emptyList()
    override suspend fun moodsAndGenres(): List<Shelf> = emptyList()
    override suspend fun charts(country: String?): ChartsPage = ChartsPage(null, emptyList(), emptyList())
    override suspend fun browseMood(browseId: String, params: String?): List<Shelf> = emptyList()
    override suspend fun album(id: String): CollectionPage =
        CollectionPage(id, CollectionKind.ALBUM, "", "", thumbnail = null, songs = emptyList())
    override suspend fun artist(id: String): ArtistPage =
        ArtistPage(id, "", null, null, null, emptyList(), null, null)
    override suspend fun playlist(id: String): CollectionPage =
        playlistPages[id] ?: CollectionPage(id, CollectionKind.PLAYLIST, "", "", thumbnail = null, songs = emptyList())
    /** A read that fails (offline, YouTube refusing). */
    @Volatile var failLibrary = false
    var likedSongs: List<Song> = emptyList()
    override suspend fun library(): LibraryData {
        if (failLibrary) throw java.io.IOException("made-up failure")
        return LibraryData(playlists = playlists.toList(), likedSongs = likedSongs)
    }
}

@OptIn(ExperimentalTestApi::class)
class LibraryEditingUiTest {
    @get:Rule
    val rule = createComposeRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private val song1 = Song("s1", "Midnight Signal", listOf(ArtistRef("Aurora Wave")), durationSec = 200)
    private val song2 = Song("s2", "Silver Tide", listOf(ArtistRef("Coastline")), durationSec = 185)

    @Test
    fun heartTogglesAndFollowsDatabaseLive() {
        val db = DesktopDatabase.open(File(tmp.newFolder("db"), "prism.db"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val noOpRemote = object : LibraryRemote {
            override suspend fun like(videoId: String, liked: Boolean) {}
            override suspend fun addToPlaylist(playlistId: String, videoId: String) = true
            override suspend fun createPlaylist(title: String, videoIds: List<String>) = "PL_1"
            override suspend fun editPlaylist(playlistId: String, title: String) {}
            override suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?) {}
            override suspend fun deletePlaylist(playlistId: String) {}
        }
        try {
            val actions = YouTubeLibraryActions(noOpRemote, db, isSignedIn = { true }, scope = scope, waitingFile = File(tmp.root, "like-waiting.json"))
            val player = FakePlayer().apply { playQueue(listOf(song1, song2), 0) }

            rule.setContent {
                PrismDesktopTheme {
                    PrismDesktopShell(
                        player = player,
                        searchSource = SearchSource { SearchSections() },
                        isLoggedIn = true,
                        libraryActions = actions,
                    )
                }
            }

            // Initially unliked -> clicking heart likes it in the DB.
            rule.onNodeWithContentDescription("Like").assertIsDisplayed()
            rule.onNodeWithTag("player_bar_like").performClick()
            rule.waitUntil(3_000) { song1.id in actions.likedIds.value }
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Unlike").assertIsDisplayed()
            assertTrue(runBlocking { db.db.songs().get(song1.id)?.liked == true })

            // External DB write for song2 reflects live when switching to song2 and in full player.
            runBlocking {
                db.db.songs().upsert(song2.toEntity().copy(liked = true, likedAt = 1_000L))
            }
            player.next()
            rule.waitUntil(3_000) { song2.id in actions.likedIds.value }
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Unlike").assertIsDisplayed()

            // Open full player and verify its heart reflects liked state and toggles off.
            rule.onNodeWithTag("player_bar_cover").performClick()
            rule.waitForIdle()
            rule.onNodeWithTag("full_player_like").assertIsDisplayed()
            rule.onNodeWithContentDescription("Unlike").assertIsDisplayed()
            rule.onNodeWithTag("full_player_like").performClick()
            rule.waitUntil(3_000) { song2.id !in actions.likedIds.value }
            rule.waitForIdle()
            rule.onNodeWithContentDescription("Like").assertIsDisplayed()
        } finally {
            scope.cancel()
            db.close()
        }
    }

    @Test
    fun signedOutLikesWorkAndPlaylistEditsAskForSignIn() {
        var signInClicks = 0
        val player = FakePlayer().apply { playQueue(listOf(song1), 0) }
        val search = SearchSource { SearchSections(songs = listOf(song1)) }

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = search,
                    isLoggedIn = false,
                    onSignIn = { signInClicks++ },
                    libraryActions = FakeLibraryActions(signedIn = false),
                )
            }
        }

        // As on the phone, the heart likes signed out too (kept here; it reaches the account after signing in).
        rule.onNodeWithContentDescription("Like").assertIsDisplayed()
        rule.onNodeWithTag("player_bar_like").performClick()
        rule.waitForIdle()
        rule.onNodeWithContentDescription("Unlike").assertIsDisplayed()
        assertEquals(0, signInClicks)

        // Song menu in Search: Unlike works, "Sign in to add to playlist" asks for sign-in.
        rule.onNodeWithTag("sidebar_search_input").performClick()
        rule.onNodeWithTag("sidebar_search_input").performTextInput("midnight")
        rule.waitForIdle()
        rule.onNodeWithTag("song_menu_${song1.id}").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Unlike").assertIsDisplayed()
        rule.onNodeWithText("Sign in to add to playlist").assertIsDisplayed()
        rule.onNodeWithTag("song_menu_add_playlist").performClick()
        rule.waitForIdle()
        assertEquals(1, signInClicks)
    }

    @Test
    fun songMenuAddToPlaylistDialogAddsToChosenPlaylist() {
        val player = FakePlayer()
        val playlists = mutableListOf(
            PlaylistItem("LM", "Liked songs", "Auto playlist", null),
            PlaylistItem("pl_chill", "Chill Drive", "Playlist", null),
        )
        val musicSource = TestLibraryMusicSource(playlists = playlists)
        val search = SearchSource { SearchSections(songs = listOf(song1, song2)) }
        val actions = FakeLibraryActions(signedIn = true)

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = search,
                    musicSource = musicSource,
                    isLoggedIn = true,
                    libraryActions = actions,
                )
            }
        }

        // Wait for sidebar playlists to load.
        rule.waitForIdle()
        rule.onNodeWithTag("sidebar_playlist_pl_chill").assertIsDisplayed()

        // Search and open the song menu.
        rule.onNodeWithTag("sidebar_search_input").performClick()
        rule.onNodeWithTag("sidebar_search_input").performTextInput("midnight")
        rule.waitForIdle()

        rule.onNodeWithTag("song_menu_${song1.id}").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("song_menu_add_playlist").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("dialog_add_to_playlist").assertIsDisplayed()
        rule.onNodeWithTag("dialog_playlist_pl_chill").performClick()
        rule.waitForIdle()

        assertEquals(listOf("pl_chill" to song1.id), actions.addCalls)
    }

    /** #12: a library read that fails once keeps the sidebar's playlists (as on the phone). */
    @Test
    fun aFailedReadKeepsTheSidebarsPlaylists() {
        val musicSource = TestLibraryMusicSource(playlists = mutableListOf(PlaylistItem("pl_chill", "Chill Drive", "Playlist", null)))
        val actions = FakeLibraryActions(signedIn = true)
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = SearchSource { SearchSections() },
                    musicSource = musicSource,
                    isLoggedIn = true,
                    libraryActions = actions,
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("sidebar_playlist_pl_chill").assertIsDisplayed()
        // Read again (a playlist made), and the read fails.
        musicSource.failLibrary = true
        runBlocking { actions.createPlaylist("Made-up list") }
        rule.waitForIdle()
        rule.onNodeWithTag("sidebar_playlist_pl_chill").assertIsDisplayed()
    }

    /** #12: Library's Liked songs is read once; an unlike made here shows at once. */
    @Test
    fun anUnlikeLeavesLibrarysLikedSongsAtOnce() {
        val musicSource = TestLibraryMusicSource().apply { likedSongs = listOf(song1, song2) }
        val actions = FakeLibraryActions(signedIn = true, initialLikedIds = setOf(song1.id, song2.id))
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = SearchSource { SearchSections() },
                    musicSource = musicSource,
                    isLoggedIn = true,
                    libraryActions = actions,
                )
            }
        }
        rule.onNodeWithTag("nav_library").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("library_tab_songs").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("library_song_${song1.id}").assertIsDisplayed()
        actions.setExternalLikedIds(setOf(song2.id))
        rule.waitForIdle()
        rule.onAllNodesWithTag("library_song_${song1.id}").assertCountEquals(0)
        rule.onNodeWithTag("library_song_${song2.id}").assertIsDisplayed()
    }

    @Test
    fun newPlaylistInLibraryCreatesAndShowsInSidebar() {
        val player = FakePlayer()
        val playlists = mutableListOf(
            PlaylistItem("pl_existing", "Existing Mix", "Playlist", null),
        )
        val musicSource = TestLibraryMusicSource(playlists = playlists)
        val actions = FakeLibraryActions(
            signedIn = true,
            onCreated = { id, title, _ ->
                playlists += PlaylistItem(id, title, "Playlist", null)
            },
        )

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = SearchSource { SearchSections() },
                    musicSource = musicSource,
                    isLoggedIn = true,
                    libraryActions = actions,
                )
            }
        }

        rule.onNodeWithTag("nav_library").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("library_new_playlist").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("dialog_playlist_name").assertIsDisplayed()
        rule.onNodeWithTag("dialog_playlist_name_input").performTextInput("Late Night Focus")
        rule.onNodeWithTag("dialog_playlist_name_confirm").performClick()
        rule.waitForIdle()

        assertEquals(listOf("Late Night Focus" to null), actions.createCalls)
        rule.onNodeWithTag("sidebar_playlist_PL_FAKE_1").assertIsDisplayed()
    }

    @Test
    fun ownedPlaylistMenuSupportsRemoveSongRenameAndDelete() {
        val player = FakePlayer()
        val playlists = mutableListOf(
            PlaylistItem("pl_own", "My Favorites", "Playlist", null),
        )
        val pageSongs = mutableListOf(song1, song2)
        var pageTitle = "My Favorites"
        val musicSource = TestLibraryMusicSource(
            playlists = playlists,
            playlistPages = mutableMapOf(
                "pl_own" to CollectionPage(
                    id = "pl_own",
                    kind = CollectionKind.PLAYLIST,
                    title = pageTitle,
                    subtitle = "Playlist",
                    thumbnail = null,
                    songs = pageSongs,
                    playlistId = "pl_own",
                    owned = true,
                    setVideoIds = mapOf(song1.id to "SET_S1", song2.id to "SET_S2"),
                ),
            ),
        )
        val actions = FakeLibraryActions(
            signedIn = true,
            onRenamed = { id, title ->
                pageTitle = title
                val idx = playlists.indexOfFirst { it.id == id }
                if (idx >= 0) playlists[idx] = playlists[idx].copy(title = title)
                musicSource.playlistPages[id] = musicSource.playlistPages[id]!!.copy(title = title)
            },
            onDeleted = { id ->
                playlists.removeAll { it.id == id }
            },
        )
        val nav = DesktopNavigator(Route.PlaylistPage("pl_own", "My Favorites"))

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = SearchSource { SearchSections() },
                    musicSource = musicSource,
                    navigator = nav,
                    isLoggedIn = true,
                    libraryActions = actions,
                )
            }
        }

        rule.waitForIdle()

        // Remove song1 from owned playlist -> uses setVideoId.
        rule.onNodeWithTag("song_menu_${song1.id}").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("song_menu_remove_playlist").performClick()
        rule.waitForIdle()
        assertEquals(listOf(Triple("pl_own", song1.id, "SET_S1")), actions.removeCalls)

        // Rename owned playlist -> updates title and sidebar.
        rule.onNodeWithTag("playlist_menu").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("playlist_menu_rename").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("dialog_playlist_name_input").performTextClearance()
        rule.onNodeWithTag("dialog_playlist_name_input").performTextInput("Renamed Picks")
        rule.onNodeWithTag("dialog_playlist_name_confirm").performClick()
        rule.waitForIdle()
        assertEquals(listOf("pl_own" to "Renamed Picks"), actions.renameCalls)
        rule.onNodeWithTag("playlist_title").assertTextEquals("Renamed Picks")
        rule.onNodeWithTag("sidebar_playlist_pl_own").assertTextEquals("Renamed Picks")

        // Delete owned playlist -> confirm dialog -> calls delete and leaves page.
        rule.onNodeWithTag("playlist_menu").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("playlist_menu_delete").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("dialog_delete_playlist").assertIsDisplayed()
        rule.onNodeWithTag("dialog_delete_playlist_confirm").performClick()
        rule.waitForIdle()
        assertEquals(listOf("pl_own"), actions.deleteCalls)
        assertTrue(nav.current is Route.Library)
    }
}
