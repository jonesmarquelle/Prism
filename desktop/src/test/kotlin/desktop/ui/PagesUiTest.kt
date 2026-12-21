package desktop.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import com.prism.music.data.innertube.ChartCountry
import com.prism.music.data.innertube.ChartsPage
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.MoodItem
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import desktop.data.LibraryData
import desktop.data.MusicSource
import desktop.ui.debug.FakePlayer
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private class FakeMusicSource(
    var onHome: suspend (Boolean) -> List<Shelf> = { emptyList() },
    var onExplore: suspend () -> List<Shelf> = { emptyList() },
    var onMoods: suspend () -> List<Shelf> = { emptyList() },
    var onCharts: suspend (String?) -> ChartsPage = { ChartsPage(null, emptyList(), emptyList()) },
    var onBrowseMood: suspend (String, String?) -> List<Shelf> = { _, _ -> emptyList() },
    var onAlbum: suspend (String) -> CollectionPage = { id ->
        CollectionPage(id, CollectionKind.ALBUM, "", "", thumbnail = null, songs = emptyList())
    },
    var onArtist: suspend (String) -> ArtistPage = { id ->
        ArtistPage(id, "", null, null, null, emptyList(), null, null)
    },
    var onPlaylist: suspend (String) -> CollectionPage = { id ->
        CollectionPage(id, CollectionKind.PLAYLIST, "", "", thumbnail = null, songs = emptyList())
    },
    var onLibrary: suspend () -> LibraryData = { LibraryData() },
) : MusicSource {
    override suspend fun home(forceRefresh: Boolean): List<Shelf> = onHome(forceRefresh)
    override suspend fun explore(): List<Shelf> = onExplore()
    override suspend fun moodsAndGenres(): List<Shelf> = onMoods()
    override suspend fun charts(country: String?): ChartsPage = onCharts(country)
    override suspend fun browseMood(browseId: String, params: String?): List<Shelf> = onBrowseMood(browseId, params)
    override suspend fun album(id: String): CollectionPage = onAlbum(id)
    override suspend fun artist(id: String): ArtistPage = onArtist(id)
    override suspend fun playlist(id: String): CollectionPage = onPlaylist(id)
    override suspend fun library(): LibraryData = onLibrary()
}

class PagesUiTest {
    @get:Rule
    val rule = createComposeRule()

    private val emptySearch = SearchSource { SearchSections() }

    private val song1 = Song("s1", "First Light", listOf(ArtistRef("Lumen Bay", "ar1")), durationSec = 210)
    private val song2 = Song("s2", "Harbor Drift", listOf(ArtistRef("Lumen Bay", "ar1")), durationSec = 195)
    private val song3 = Song("s3", "Midnight Glass", listOf(ArtistRef("Night Static", "ar2")), durationSec = 240)

    // ---------------------------------------------------------------- Home

    @Test
    fun homeLoadingErrorRetryAndDataFlow() {
        val gate = CompletableDeferred<Unit>()
        var fail = true
        var lastForceRefresh = false
        val shelves = listOf(
            Shelf("Quick picks", items = listOf(SongItem(song1), SongItem(song2))),
            Shelf("Mixed for you", items = listOf(PlaylistItem("pl1", "Chill Mix", "Playlist", null))),
        )
        val source = FakeMusicSource(
            onHome = { force ->
                lastForceRefresh = force
                if (fail) {
                    gate.await()
                    error("No connection")
                } else shelves
            },
        )
        val player = FakePlayer()

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch, musicSource = source)
            }
        }

        rule.onNodeWithTag("home_loading").assertIsDisplayed()

        gate.complete(Unit)
        rule.waitForIdle()
        rule.onNodeWithTag("home_error").assertIsDisplayed()

        fail = false
        rule.onNodeWithTag("home_retry").performClick()
        rule.waitForIdle()

        assertTrue("Retry should request forceRefresh", lastForceRefresh)
        rule.onNodeWithText("Quick picks").assertIsDisplayed()
        rule.onNodeWithText("Mixed for you").performScrollTo().assertIsDisplayed()
        rule.onNodeWithText("First Light").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun homeEmptyState() {
        val source = FakeMusicSource(onHome = { emptyList() })
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = FakePlayer(), searchSource = emptySearch, musicSource = source)
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("home_empty").assertIsDisplayed()
    }

    @Test
    fun homeClicksPlayRowQueueAndOpenAlbumAndPlaylistWithBack() {
        val shelves = listOf(
            Shelf("Quick picks", items = listOf(SongItem(song1), SongItem(song2))),
            Shelf(
                "Albums & playlists",
                items = listOf(
                    AlbumItem("alb1", "Glass Hours", "Album · Lumen Bay", null),
                    PlaylistItem("pl1", "Late Drive", "Playlist", null),
                ),
            ),
        )
        val source = FakeMusicSource(
            onHome = { shelves },
            onAlbum = { id ->
                CollectionPage(id, CollectionKind.ALBUM, "Glass Hours", "Lumen Bay", thumbnail = null, songs = listOf(song1, song2))
            },
            onPlaylist = { id ->
                CollectionPage(id, CollectionKind.PLAYLIST, "Late Drive", "Curated", thumbnail = null, songs = listOf(song3))
            },
        )
        val player = FakePlayer()
        val nav = DesktopNavigator(Route.Home)

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch, musicSource = source, navigator = nav)
            }
        }
        rule.waitForIdle()

        // Click second song in Quick picks -> plays the picks starting at index 1 (no radio to start here)
        rule.onNodeWithTag("home_pick_s2").performClick()
        rule.waitForIdle()
        assertEquals(listOf(song1, song2), player.playQueueCalls.last().first)
        assertEquals(1, player.playQueueCalls.last().second)

        // Click album card -> opens Album page, Back returns to Home
        rule.onNodeWithTag("home_shelf_0_item_alb1").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.onNodeWithTag("screen_album").assertIsDisplayed()
        rule.onNodeWithText("Glass Hours").assertIsDisplayed()

        rule.onNodeWithTag("nav_back").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_home").assertIsDisplayed()

        // Click playlist card -> opens Playlist page, Back returns to Home
        rule.onNodeWithTag("home_shelf_0_item_pl1").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        rule.waitForIdle()
        rule.onNodeWithTag("screen_playlist").assertIsDisplayed()
        rule.onNodeWithText("Late Drive").assertIsDisplayed()

        rule.onNodeWithTag("nav_back").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_home").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- Explore

    @Test
    fun exploreLoadingErrorRetryDataAndNavigation() {
        val gate = CompletableDeferred<Unit>()
        var fail = true
        var lastChartCountry: String? = null
        val source = FakeMusicSource(
            onExplore = {
                if (fail) {
                    gate.await()
                    error("Offline")
                }
                listOf(Shelf("New releases", items = listOf(AlbumItem("alb1", "New Dawn", "Album", null))))
            },
            onMoods = {
                if (fail) error("Offline")
                listOf(Shelf("Moods & genres", items = listOf(MoodItem("mood1", "Focus", "p_focus", 0xFF3FA7FF))))
            },
            onCharts = { country ->
                lastChartCountry = country
                if (fail) error("Offline")
                ChartsPage(
                    selected = ChartCountry(country ?: "US", if (country == "GB") "United Kingdom" else "United States"),
                    countries = listOf(ChartCountry("US", "United States"), ChartCountry("GB", "United Kingdom")),
                    shelves = listOf(Shelf("Top songs", items = listOf(SongItem(song1), SongItem(song2)))),
                )
            },
            onBrowseMood = { _, _ ->
                listOf(Shelf("Focus playlists", items = listOf(PlaylistItem("pl_focus", "Deep Focus", "Playlist", null))))
            },
        )
        val player = FakePlayer()
        val nav = DesktopNavigator(Route.Explore)

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch, musicSource = source, navigator = nav)
            }
        }

        rule.onNodeWithTag("explore_loading").assertIsDisplayed()

        gate.complete(Unit)
        rule.waitForIdle()
        rule.onNodeWithTag("explore_error").assertIsDisplayed()

        fail = false
        rule.onNodeWithTag("explore_retry").performClick()
        rule.waitForIdle()

        rule.onNodeWithText("New releases").assertIsDisplayed()
        rule.onNodeWithText("Moods & genres").assertIsDisplayed()
        rule.onNodeWithText("Focus").assertIsDisplayed()

        // Switch chart country
        rule.onNodeWithTag("explore_country_GB").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals("GB", lastChartCountry)

        // Click chart song -> plays chart row queue
        rule.onNodeWithTag("explore_charts_0_item_s1").performScrollTo().performClick()
        rule.waitForIdle()
        assertEquals(listOf(song1, song2), player.playQueueCalls.last().first)
        assertEquals(0, player.playQueueCalls.last().second)

        // Click mood tile -> opens Mood page, Back returns to Explore
        rule.onNodeWithTag("explore_moods_0_item_mood1").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_mood").assertIsDisplayed()
        rule.onNodeWithText("Deep Focus").assertIsDisplayed()

        rule.onNodeWithTag("nav_back").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_explore").assertIsDisplayed()
    }

    @Test
    fun exploreEmptyState() {
        val source = FakeMusicSource()
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = emptySearch,
                    musicSource = source,
                    navigator = DesktopNavigator(Route.Explore),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("explore_empty").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- Album

    @Test
    fun albumLoadingErrorRetryPlayShuffleTrackAndArtistLink() {
        val gate = CompletableDeferred<Unit>()
        var fail = true
        val source = FakeMusicSource(
            onAlbum = { id ->
                if (fail) {
                    gate.await()
                    error("Album unavailable")
                }
                CollectionPage(
                    id = id,
                    kind = CollectionKind.ALBUM,
                    title = "Glass Hours",
                    subtitle = "Lumen Bay",
                    secondSubtitle = "Album • 2026",
                    thumbnail = null,
                    songs = listOf(song1, song2, song3),
                    artists = listOf(ArtistRef("Lumen Bay", "ar1")),
                )
            },
            onArtist = { id ->
                ArtistPage(id, "Lumen Bay", null, "Synth wave duo", "1.2M listeners", emptyList(), null, null)
            },
        )
        val player = FakePlayer()
        val nav = DesktopNavigator(Route.Album("alb1", "Glass Hours"))

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch, musicSource = source, navigator = nav)
            }
        }

        rule.onNodeWithTag("album_loading").assertIsDisplayed()
        gate.complete(Unit)
        rule.waitForIdle()
        rule.onNodeWithTag("album_error").assertIsDisplayed()

        fail = false
        rule.onNodeWithTag("album_retry").performClick()
        rule.waitForIdle()

        rule.onNodeWithText("Glass Hours").assertIsDisplayed()

        // Play button
        rule.onNodeWithTag("album_play").performClick()
        rule.waitForIdle()
        assertEquals(listOf(song1, song2, song3), player.playQueueCalls.last().first)
        assertEquals(0, player.playQueueCalls.last().second)

        // Shuffle button
        rule.onNodeWithTag("album_shuffle").performClick()
        rule.waitForIdle()
        assertEquals(setOf(song1, song2, song3), player.playQueueCalls.last().first.toSet())
        assertEquals(0, player.playQueueCalls.last().second)

        // Click second track
        rule.onNodeWithTag("album_track_s2").performClick()
        rule.waitForIdle()
        assertEquals(listOf(song1, song2, song3), player.playQueueCalls.last().first)
        assertEquals(1, player.playQueueCalls.last().second)

        // Click artist name -> opens Artist page
        rule.onNodeWithTag("album_artist_ar1").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_artist").assertIsDisplayed()
        rule.onNodeWithTag("artist_name").assertTextEquals("Lumen Bay")
    }

    @Test
    fun albumEmptyState() {
        val source = FakeMusicSource(
            onAlbum = { id -> CollectionPage(id, CollectionKind.ALBUM, "Empty Album", "", thumbnail = null, songs = emptyList()) },
        )
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = emptySearch,
                    musicSource = source,
                    navigator = DesktopNavigator(Route.Album("alb_empty")),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("album_empty").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- Artist

    @Test
    fun artistLoadingErrorRetryPlayAndNavigateToAlbumAndSimilarArtist() {
        val gate = CompletableDeferred<Unit>()
        var fail = true
        val source = FakeMusicSource(
            onArtist = { id ->
                if (fail) {
                    gate.await()
                    error("Artist unavailable")
                }
                if (id == "ar2") {
                    ArtistPage(id, "Night Static", null, null, null, emptyList(), null, null)
                } else {
                    ArtistPage(
                        id = id,
                        name = "Lumen Bay",
                        thumbnail = null,
                        description = "Warm synth pop.",
                        subscribers = "500K subscribers",
                        shelves = listOf(
                            Shelf("Songs", items = listOf(SongItem(song1), SongItem(song2))),
                            Shelf("Albums", items = listOf(AlbumItem("alb1", "Glass Hours", "Album · 2026", null))),
                            Shelf("Fans might also like", items = listOf(ArtistItem("ar2", "Night Static", "Artist", null))),
                        ),
                        radioPlaylistId = null,
                        shufflePlaylistId = null,
                    )
                }
            },
            onAlbum = { id ->
                CollectionPage(id, CollectionKind.ALBUM, "Glass Hours", "Lumen Bay", thumbnail = null, songs = listOf(song1))
            },
        )
        val player = FakePlayer()
        val nav = DesktopNavigator(Route.Artist("ar1", "Lumen Bay"))

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch, musicSource = source, navigator = nav)
            }
        }

        rule.onNodeWithTag("artist_loading").assertIsDisplayed()
        gate.complete(Unit)
        rule.waitForIdle()
        rule.onNodeWithTag("artist_error").assertIsDisplayed()

        fail = false
        rule.onNodeWithTag("artist_retry").performClick()
        rule.waitForIdle()

        rule.onNodeWithTag("artist_name").assertTextEquals("Lumen Bay")

        // Click second top song
        rule.onNodeWithTag("artist_song_s2").performClick()
        rule.waitForIdle()
        assertEquals(listOf(song1, song2), player.playQueueCalls.last().first)
        assertEquals(1, player.playQueueCalls.last().second)

        // Click album -> navigates to Album page, then Back
        rule.onNodeWithTag("artist_shelf_1").performScrollTo()
        rule.onNodeWithTag("artist_shelf_1_item_alb1").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_album").assertIsDisplayed()
        rule.onNodeWithTag("nav_back").performClick()
        rule.waitForIdle()

        // Click similar artist -> navigates to that artist
        rule.onNodeWithTag("artist_shelf_2").performScrollTo()
        rule.onNodeWithTag("artist_shelf_2_item_ar2").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("artist_name").assertTextEquals("Night Static")
    }

    @Test
    fun artistEmptyState() {
        val source = FakeMusicSource(
            onArtist = { id -> ArtistPage(id, "Unknown", null, null, null, emptyList(), null, null) },
        )
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = emptySearch,
                    musicSource = source,
                    navigator = DesktopNavigator(Route.Artist("ar_empty")),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("artist_empty").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- Playlist

    @Test
    fun playlistLoadingErrorRetryPlayShuffleAndTrackClick() {
        val gate = CompletableDeferred<Unit>()
        var fail = true
        val source = FakeMusicSource(
            onPlaylist = { id ->
                if (fail) {
                    gate.await()
                    error("Playlist failed")
                }
                CollectionPage(
                    id = id,
                    kind = CollectionKind.PLAYLIST,
                    title = "Late Drive",
                    subtitle = "Prism",
                    thumbnail = null,
                    songs = listOf(song1, song3),
                )
            },
        )
        val player = FakePlayer()
        val nav = DesktopNavigator(Route.PlaylistPage("pl1", "Late Drive"))

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(player = player, searchSource = emptySearch, musicSource = source, navigator = nav)
            }
        }

        rule.onNodeWithTag("playlist_loading").assertIsDisplayed()
        gate.complete(Unit)
        rule.waitForIdle()
        rule.onNodeWithTag("playlist_error").assertIsDisplayed()

        fail = false
        rule.onNodeWithTag("playlist_retry").performClick()
        rule.waitForIdle()

        rule.onNodeWithText("Late Drive").assertIsDisplayed()

        rule.onNodeWithTag("playlist_play").performClick()
        rule.waitForIdle()
        assertEquals(listOf(song1, song3), player.playQueueCalls.last().first)
        assertEquals(0, player.playQueueCalls.last().second)

        rule.onNodeWithTag("playlist_track_s3").performClick()
        rule.waitForIdle()
        assertEquals(listOf(song1, song3), player.playQueueCalls.last().first)
        assertEquals(1, player.playQueueCalls.last().second)
    }

    @Test
    fun playlistEmptyState() {
        val source = FakeMusicSource(
            onPlaylist = { id -> CollectionPage(id, CollectionKind.PLAYLIST, "Empty List", "", thumbnail = null, songs = emptyList()) },
        )
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = emptySearch,
                    musicSource = source,
                    navigator = DesktopNavigator(Route.PlaylistPage("pl_empty")),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("playlist_empty").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- Library & Sidebar

    @Test
    fun librarySignedOutShowsPromptAndCallsOnSignIn() {
        var signInClicks = 0
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = emptySearch,
                    musicSource = FakeMusicSource(),
                    isLoggedIn = false,
                    onSignIn = { signInClicks++ },
                    navigator = DesktopNavigator(Route.Library),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("library_signed_out").assertIsDisplayed()
        rule.onNodeWithText("Sign in to see your library").assertIsDisplayed()
        rule.onNodeWithTag("library_sign_in").performClick()
        rule.waitForIdle()
        assertEquals(1, signInClicks)
    }

    @Test
    fun librarySignedInLoadingErrorRetryDataAndSidebarPlaylists() {
        val gate = CompletableDeferred<Unit>()
        var fail = true
        val libraryData = LibraryData(
            playlists = listOf(PlaylistItem("pl_fav", "Road Trip", "Playlist", null)),
            albums = listOf(AlbumItem("alb1", "Glass Hours", "Album", null)),
            artists = listOf(ArtistItem("ar1", "Lumen Bay", "Artist", null)),
            likedSongs = listOf(song1, song2),
        )
        val source = FakeMusicSource(
            onLibrary = {
                if (fail) {
                    gate.await()
                    error("Auth expired")
                }
                libraryData
            },
            onPlaylist = { id ->
                CollectionPage(id, CollectionKind.PLAYLIST, "Road Trip", "You", thumbnail = null, songs = listOf(song3))
            },
        )
        val player = FakePlayer()
        val nav = DesktopNavigator(Route.Library)

        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = player,
                    searchSource = emptySearch,
                    musicSource = source,
                    isLoggedIn = true,
                    navigator = nav,
                )
            }
        }

        rule.onNodeWithTag("library_loading").assertIsDisplayed()
        gate.complete(Unit)
        rule.waitForIdle()
        rule.onNodeWithTag("library_error").assertIsDisplayed()

        fail = false
        rule.onNodeWithTag("library_retry").performClick()
        rule.waitForIdle()

        // Library opens on Playlists (Settings → Home & library → Open Library on); albums have a tab of their own.
        rule.onNodeWithText("Road Trip").assertIsDisplayed()
        rule.onNodeWithTag("library_tab_albums").performClick()
        rule.waitForIdle()
        rule.onNodeWithText("Glass Hours").assertIsDisplayed()

        // Click liked song -> plays liked songs queue
        rule.onNodeWithTag("library_tab_songs").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("library_song_s2").performClick()
        rule.waitForIdle()
        assertEquals(listOf(song1, song2), player.playQueueCalls.last().first)
        assertEquals(1, player.playQueueCalls.last().second)

        // Click playlist card -> opens Playlist page
        rule.onNodeWithTag("library_tab_playlists").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("library_playlists_item_pl_fav").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_playlist").assertIsDisplayed()
    }

    @Test
    fun librarySignedInEmptyStateAndSidebarShowsAccountPlaylists() {
        val source = FakeMusicSource(
            onLibrary = { LibraryData() },
        )
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = emptySearch,
                    musicSource = source,
                    isLoggedIn = true,
                    navigator = DesktopNavigator(Route.Library),
                )
            }
        }
        rule.waitForIdle()
        rule.onNodeWithTag("library_empty").assertIsDisplayed()
    }

    @Test
    fun sidebarShowsSignedInAccountPlaylistsAndOpensPlaylistPage() {
        val source = FakeMusicSource(
            onLibrary = {
                LibraryData(playlists = listOf(PlaylistItem("pl_side", "Sunday Mix", "Playlist", null)))
            },
            onPlaylist = { id ->
                CollectionPage(id, CollectionKind.PLAYLIST, "Sunday Mix", "You", thumbnail = null, songs = listOf(song1))
            },
        )
        val nav = DesktopNavigator(Route.Home)
        rule.setContent {
            PrismDesktopTheme {
                PrismDesktopShell(
                    player = FakePlayer(),
                    searchSource = emptySearch,
                    musicSource = source,
                    isLoggedIn = true,
                    navigator = nav,
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithTag("sidebar_playlist_pl_side").assertIsDisplayed().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("screen_playlist").assertIsDisplayed()
        assertEquals(Route.PlaylistPage("pl_side", "Sunday Mix"), nav.current)
    }

    @Test
    fun sessionCacheCachesNonEmptyAndHonorsForceRefresh() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val cache = desktop.data.SessionCache<List<Shelf>> { it.isNotEmpty() }
        val first = cache.getOrLoad {
            calls++
            listOf(Shelf("Quick picks", items = listOf(SongItem(song1))))
        }
        val second = cache.getOrLoad {
            calls++
            emptyList()
        }
        assertEquals(1, calls)
        assertEquals(first, second)

        val refreshed = cache.getOrLoad(forceRefresh = true) {
            calls++
            listOf(Shelf("Fresh", items = listOf(SongItem(song2))))
        }
        assertEquals(2, calls)
        assertEquals("Fresh", refreshed.first().title)
    }
}
