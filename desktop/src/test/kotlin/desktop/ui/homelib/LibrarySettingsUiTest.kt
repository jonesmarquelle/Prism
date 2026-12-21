package desktop.ui.homelib

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.prism.music.data.ArtistBio
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.FullWidthPictures
import com.prism.music.data.prefs.LibraryColumns
import com.prism.music.data.prefs.LibraryTile
import com.prism.music.data.prefs.LibraryView
import com.prism.music.data.prefs.ListRows
import com.prism.music.data.prefs.SearchSection
import desktop.data.LibraryData
import desktop.ui.components.RowLook
import desktop.ui.components.RowLookKey
import desktop.ui.homelib.HomeLibKit.plays
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.screens.AlbumScreen
import desktop.ui.screens.ArtistScreen
import desktop.ui.screens.LibraryScreen
import desktop.ui.screens.PlaylistScreen
import desktop.ui.screens.SearchScreen
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Library, Search and the album, artist and playlist pages follow Settings → Home & library. */
class LibrarySettingsUiTest {
    @get:Rule val rule = createComposeRule()

    private var s by mutableStateOf(AppSettings())
    private fun set(edit: AppSettings.() -> AppSettings) { s = s.edit(); rule.waitForIdle() }
    private fun exists(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).assertExists()
    private fun gone(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()
    private fun top(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
    private fun left(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left

    private val library = LibraryData(
        playlists = (1..4).map { PlaylistItem("pl$it", "Made-up list $it", "Playlist · 12 songs", null) },
        albums = (1..3).map { AlbumItem("alb$it", "Made-up album $it", "Album · 2026", null) },
        artists = listOf(ArtistItem("ar1", "Made-up Band", "Artist", null)),
        likedSongs = listOf(song(1), song(2)),
    )

    private fun library(start: AppSettings = AppSettings(), data: LibraryData = library, listening: FakeListening = FakeListening()) {
        s = start
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                LibraryScreen(
                    isLoggedIn = true, musicSource = FakeSource(library = data), onPlaySongs = { _, _ -> }, onNavigate = {},
                    onNewPlaylist = {}, listening = listening,
                )
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun libraryViewIsAGridOrAListPerTab() {
        library()
        exists("library_playlists_list")
        set { copy(library = library.copy(view = LibraryView.GRID)) }
        exists("library_playlists_grid")
        // Albums their own way: a list while the rest are a grid.
        set { copy(library = library.copy(views = mapOf("ALBUMS" to LibraryView.LIST))) }
        rule.onNodeWithTag("library_tab_albums").performClick(); rule.waitForIdle()
        exists("library_albums_list")
        rule.onNodeWithTag("library_tab_artists").performClick(); rule.waitForIdle()
        exists("library_artists_grid")
    }

    @Test
    fun libraryColumnsSetsCoversAcross() {
        library(start = HomeLibKit.settings { copy(library = library.copy(view = LibraryView.GRID, columns = LibraryColumns.TWO, tiles = emptyList())) })
        assertTrue("two across: the third is on the next row", top("library_playlists_item_pl3") > top("library_playlists_item_pl1"))
        set { copy(library = library.copy(columns = LibraryColumns.FOUR)) }
        assertTrue("four across: one row", top("library_playlists_item_pl3") == top("library_playlists_item_pl1"))
    }

    @Test
    fun librarySubtitlesShowDetailsUnderItems() {
        library(start = HomeLibKit.settings { copy(library = library.copy(view = LibraryView.GRID)) })
        exists("library_playlists_subtitle_pl1")
        set { copy(library = library.copy(subtitles = false)) }
        gone("library_playlists_subtitle_pl1")
    }

    @Test
    fun libraryStartTabOpensThere() {
        library(start = HomeLibKit.settings { copy(library = library.copy(startTab = "ALBUMS")) })
        exists("library_albums")
    }

    @Test
    fun libraryStartTabFallsBackToPlaylistsWhenHidden() {
        library(start = HomeLibKit.settings { copy(library = library.copy(startTab = "ALBUMS", hiddenTabs = setOf("ALBUMS"))) })
        exists("library_playlists")
    }

    @Test
    fun libraryHiddenTabsLeaveTheirChipsOut() {
        library()
        exists("library_tab_history")
        set { copy(library = library.copy(hiddenTabs = setOf("HISTORY", "ARTISTS"))) }
        gone("library_tab_history"); gone("library_tab_artists"); exists("library_tab_playlists")
    }

    @Test
    fun libraryTilesShowInTheirOrder() {
        library(start = HomeLibKit.settings { copy(library = library.copy(tiles = listOf(LibraryTile.HISTORY, LibraryTile.LIKED))) })
        assertTrue(top("library_tile_history") < top("library_tile_liked"))
        set { copy(library = library.copy(tiles = emptyList())) }
        gone("library_tiles")
    }

    @Test
    fun libraryPlaylistsFirstPutsThemAboveTheTiles() {
        library()
        assertTrue(top("library_tiles") < top("library_playlists_list"))
        set { copy(library = library.copy(playlistsFirst = true)) }
        assertTrue(top("library_playlists_list") < top("library_tiles"))
    }

    @Test
    fun mergeLikedVideosShowsASongAndItsVideoOnce() {
        val track = song(5, title = "Made-up tune")
        val clip = song(6, title = "Made-up tune (Official Video)", video = true)
        library(data = library.copy(likedSongs = listOf(clip, track)), start = HomeLibKit.settings { copy(library = library.copy(startTab = "SONGS")) })
        exists("library_song_s5"); gone("library_song_s6")
        set { copy(mergeLikedVideos = false) }
        exists("library_song_s6")
    }

    // ------------------------------------------------------------------ Lists

    private val many = (1..40).map { song(100 + it) }

    private fun playlist(songs: List<Song> = many.take(4), playing: String? = null, listening: FakeListening = FakeListening(), start: AppSettings = AppSettings()) {
        s = start
        val source = FakeSource(onPlaylist = { id -> CollectionPage(id, CollectionKind.PLAYLIST, "Made-up list", "You", thumbnail = null, songs = songs) })
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                PlaylistScreen("pl1", "Made-up list", source, onPlaySongs = { _, _ -> }, onNavigate = {}, playingId = playing, listening = listening)
            }
        }
        rule.waitForIdle()
    }

    private fun look(tag: String) = rule.onNodeWithTag(tag).fetchSemanticsNode().config[RowLookKey]

    @Test
    fun listRowsArePlainLinedOrAlternating() {
        playlist()
        assertTrue(look("playlist_track_s101") == RowLook.CARD)
        set { copy(view = view.copy(listRows = ListRows.LINES)) }
        assertTrue(look("playlist_track_s101") == RowLook.LINE && look("playlist_track_s102") == RowLook.LINE)
        set { copy(view = view.copy(listRows = ListRows.ALTERNATING)) }
        assertTrue(look("playlist_track_s101") == RowLook.PLAIN && look("playlist_track_s102") == RowLook.STRIPE)
    }

    @Test
    fun playlistHeroCoverRunsTheFullWidth() {
        playlist(start = HomeLibKit.settings { copy(playlistHeroCover = false) })
        exists("playlist_cover"); gone("playlist_hero")
        set { copy(playlistHeroCover = true) }
        exists("playlist_hero")
        assertTrue(s.fullWidthPictures == FullWidthPictures.PLAYLISTS)
    }

    @Test
    fun albumHeroCoverOnlyWithAlbumsAndPlaylists() {
        s = HomeLibKit.settings { copy(playlistHeroCover = true) }
        val source = FakeSource(onAlbum = { id -> CollectionPage(id, CollectionKind.ALBUM, "Made-up album", "Made-up Band", thumbnail = null, songs = many.take(3)) })
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) { AlbumScreen("alb1", "Made-up album", source, onPlaySongs = { _, _ -> }, onNavigate = {}) }
        }
        rule.waitForIdle()
        exists("album_cover"); gone("album_hero")
        set { copy(view = view.copy(albumHeroCover = true)) }
        exists("album_hero")
    }

    @Test
    fun playlistGenresShowChipsThatFilter() {
        val songs = many.take(4)
        val genres = mapOf("s101" to "Rock", "s102" to "Rock", "s103" to "Jazz", "s104" to "Jazz")
        playlist(songs = songs, listening = FakeListening(genres = genres))
        exists("playlist_genres"); exists("playlist_genre_Jazz")
        rule.onNodeWithTag("playlist_genre_Jazz").performClick(); rule.waitForIdle()
        exists("playlist_track_s103"); gone("playlist_track_s101")
        set { copy(behavior = behavior.copy(playlistGenres = false)) }
        gone("playlist_genres"); exists("playlist_track_s101")
    }

    @Test
    fun locatePlayingFindsThePlayingSong() {
        playlist(songs = many, playing = "s140", start = HomeLibKit.settings { copy(behavior = behavior.copy(locatePlaying = true)) })
        rule.onNodeWithTag("playlist_track_s140").assertIsNotDisplayed()
        rule.onNodeWithTag("playlist_locate").performClick()
        rule.waitForIdle()
        rule.onNodeWithTag("playlist_track_s140").assertIsDisplayed()
        gone("playlist_locate")
    }

    @Test
    fun locatePlayingOffShowsNoButton() {
        playlist(songs = many, playing = "s140")
        gone("playlist_locate")
    }

    // ------------------------------------------------------------------ Artist pages

    private val top = (1..5).map { song(200 + it, artist = "Made-up Band", artistId = "UCband") }
    private val artistPage = ArtistPage(
        "UCband", "Made-up Band", null, "A made-up band.", null,
        listOf(Shelf("Top songs", items = top.map(::SongItem)), Shelf("Albums", items = listOf(AlbumItem("alb1", "Made-up album 1", "Album", null)))),
        null, null,
    )

    private fun artist(listening: FakeListening) {
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                ArtistScreen("UCband", "Made-up Band", FakeSource(onArtist = { artistPage }), onPlaySongs = { _, _ -> }, onNavigate = {}, listening = listening)
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun artistExtrasEachFollowTheirSwitch() {
        val listening = FakeListening(
            plays = plays(listOf(top[4], top[4], top[3]), 9),
            liked = listOf(top[1]),
            bio = ArtistBio("Made-up Band", "Made-up Band is a made-up band from nowhere.", "https://example.org/wiki/Made-up", "CC BY-SA 4.0", "https://example.org/license", "en"),
        )
        artist(listening)
        gone("artist_you"); gone("artist_essentials"); gone("artist_liked"); gone("artist_bio")
        set { copy(behavior = behavior.copy(artistYou = true)) }
        exists("artist_you")
        set { copy(behavior = behavior.copy(artistEssentials = true)) }
        exists("artist_essentials")
        set { copy(behavior = behavior.copy(artistLiked = true)) }
        exists("artist_liked"); exists("artist_liked_s202")
        set { copy(behavior = behavior.copy(artistBio = true)) }
        exists("artist_bio")
        set { copy(behavior = behavior.copy(artistYou = false, artistEssentials = false, artistLiked = false, artistBio = false)) }
        gone("artist_you"); gone("artist_essentials"); gone("artist_liked"); gone("artist_bio")
    }

    // ------------------------------------------------------------------ Search

    private fun search(start: AppSettings, moods: List<Shelf> = emptyList(), listening: FakeListening = FakeListening()) {
        s = start
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                SearchScreen("", SearchSource { SearchSections() }, onPlaySongs = { _, _ -> }, musicSource = FakeSource(moods = moods), listening = listening)
            }
        }
        rule.waitForIdle()
    }

    @Test
    fun searchSectionsShowInTheirOrderAndHide() {
        val moods = listOf(Shelf("Moods", items = listOf(com.prism.music.data.model.MoodItem("m1", "Made-up mood", "p", 0xFF336699))))
        search(HomeLibKit.settings { copy(searchSections = listOf(SearchSection.EXPLORE, SearchSection.MOODS)) }, moods)
        assertTrue(top("search_landing_explore") < top("search_landing_moods"))
        set { copy(searchSections = listOf(SearchSection.MOODS)) }
        gone("search_landing_explore"); exists("search_landing_moods")
        set { copy(searchSections = listOf(SearchSection.ARTISTS)) }
        gone("search_landing_moods")
    }

    @Test
    fun searchSectionsShowYourArtists() {
        search(HomeLibKit.settings { copy(searchSections = listOf(SearchSection.ARTISTS)) }, listening = FakeListening(plays = plays(listOf(song(1)), 2)))
        exists("search_landing_artists")
    }

    @Test
    fun searchChipsComeInTheirOrderAndSearchOpensOnTheFirst() {
        search(AppSettings())
        assertTrue(left("search_tab_all") < left("search_tab_albums"))
        set { copy(searchChips = listOf("ALBUMS", "SONGS")) }
        assertTrue(left("search_tab_albums") < left("search_tab_songs"))
        assertTrue(left("search_tab_songs") < left("search_tab_all"))
    }
}
