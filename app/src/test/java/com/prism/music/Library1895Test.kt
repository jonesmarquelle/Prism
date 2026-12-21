package com.prism.music

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.prism.music.data.LibraryRepository
import com.prism.music.data.SongsFrom
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.LocalNavigator
import com.prism.music.ui.Navigator
import com.prism.music.ui.screens.FolderScreen
import com.prism.music.ui.screens.LibTab
import com.prism.music.ui.screens.LibraryScreen
import com.prism.music.ui.screens.LibraryScrollMemory
import com.prism.music.ui.screens.SongsFromSheet
import com.prism.music.ui.screens.songsFromLabel
import com.prism.music.ui.screens.artistSortKey
import com.prism.music.ui.screens.libraryStartPage
import com.prism.music.ui.screens.loadFolderSongs
import com.prism.music.ui.screens.sortArtistsByName
import com.prism.music.ui.screens.sortByNameAZ
import com.prism.music.ui.screens.visibleLibraryTabs
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.runBlocking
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
import org.robolectric.annotation.GraphicsMode
import java.util.Locale

/**
 * 1.8.9.5 Library batch tests:
 * - I167 (#711): show or hide Library tabs; Playlists always shows; start tab falls back when hidden.
 * - I168: Folders last in Library → Playlists; pinned folders stay on top.
 * - I170 (#713): Play, Shuffle, and Add folder to queue in FolderScreen; songs in folder order, duplicates once.
 * - I149 (#703): Artists sorted by name handle leading spaces, invisible characters, symbols, digits and "The ".
 * - I201 (#736): "Songs from" sheet search, A to Z, Select all / none.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h1600dp-xhdpi", application = Application::class)
class Library1895Test {
    @get:Rule val compose = createComposeRule()

    private val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
    private val c by made
    @After fun close() {
        LibraryScrollMemory.clear()
        made.closeAfterTest()
    }

    private fun song(id: String, title: String) = Song(id, title, listOf(ArtistRef("Artist")), durationSec = 180)

    // ---------------------------------------------------------------- I167 (#711)

    @Test fun hiddenTabsOmittedAndStartTabFallsBack() {
        val visible = visibleLibraryTabs(setOf("PLAYLISTS", "ALBUMS", "HISTORY"), hasTags = false)
        assertTrue("Playlists always shows", LibTab.PLAYLISTS in visible)
        assertFalse(LibTab.ALBUMS in visible)
        assertFalse(LibTab.HISTORY in visible)
        assertEquals(listOf(LibTab.PLAYLISTS, LibTab.SONGS, LibTab.ARTISTS, LibTab.DOWNLOADS), visible)

        // Start tab falls back to Playlists (0) when hidden.
        assertEquals(0, libraryStartPage(visible, "ALBUMS"))
        // Start tab resolves to its shifted index when an earlier tab is hidden.
        assertEquals(2, libraryStartPage(visible, "ARTISTS"))
        // Tags tab shows when tags exist, even if others are hidden.
        val withTags = visibleLibraryTabs(setOf("SONGS"), hasTags = true)
        assertTrue(LibTab.TAGS in withTags)
        assertEquals(1, libraryStartPage(withTags, "ALBUMS"))
    }

    @Test fun hiddenTabIsGoneFromLibraryChipRow() {
        val s = AppSettings().let {
            it.copy(library = it.library.copy(hiddenTabs = setOf("ALBUMS", "HISTORY"), startTab = "ALBUMS"))
        }
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    LibraryScreen(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(tr(R.string.playlists)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText(tr(R.string.songs)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText(tr(R.string.albums)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText(tr(R.string.history)).fetchSemanticsNodes().isEmpty())
    }

    @Test fun hidingTheOpenTabFallsBackToPlaylistsWithoutACrash() {
        c.prismLibrary.create("Alpha List")
        var s by androidx.compose.runtime.mutableStateOf(AppSettings().let { it.copy(library = it.library.copy(tiles = emptyList())) })
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    LibraryScreen(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Alpha List").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(tr(R.string.albums)).performClick()
        compose.waitForIdle()
        // Albums goes: the pager has one page fewer and Albums' place is another tab's. It lands on Playlists, not past the end.
        s = s.copy(library = s.library.copy(hiddenTabs = setOf("ALBUMS", "SONGS", "ARTISTS", "HISTORY", "DOWNLOADS")))
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(tr(R.string.albums)).fetchSemanticsNodes().isEmpty())
        compose.onNodeWithText("Alpha List").assertIsDisplayed()
    }

    // ---------------------------------------------------------------- I168 (Folders last)

    @Test fun foldersLastPutsUnpinnedFoldersAfterPlaylistsAndKeepsPinnedOnTop() {
        val p1 = c.prismLibrary.create("Alpha List")
        val p2 = c.prismLibrary.create("Beta List")
        val pInPinned = c.prismLibrary.create("In Pinned")
        val pInOther = c.prismLibrary.create("In Other")
        val pinnedFolderId = c.prismLibrary.createFolder("Pinned Folder", pInPinned)
        val otherFolderId = c.prismLibrary.createFolder("Other Folder", pInOther)
        c.library.setPinned(LibraryRepository.folderPin(pinnedFolderId), true)
        assertTrue(p1.isNotEmpty() && p2.isNotEmpty())

        val s = AppSettings().let {
            it.copy(library = it.library.copy(tiles = emptyList(), foldersLast = true))
        }
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    LibraryScreen(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Alpha List").fetchSemanticsNodes().isNotEmpty() &&
                compose.onAllNodesWithText("Other Folder").fetchSemanticsNodes().isNotEmpty()
        }
        val pinnedTop = compose.onNodeWithTag("folder:$pinnedFolderId").getBoundsInRoot().top
        val alphaTop = compose.onNodeWithText("Alpha List").getBoundsInRoot().top
        val betaTop = compose.onNodeWithText("Beta List").getBoundsInRoot().top
        val otherTop = compose.onNodeWithTag("folder:$otherFolderId").getBoundsInRoot().top

        assertTrue("pinned folder stays above playlists ($pinnedTop < $alphaTop)", pinnedTop < alphaTop)
        assertTrue("unpinned folder comes after Alpha List ($otherTop > $alphaTop)", otherTop > alphaTop)
        assertTrue("unpinned folder comes after Beta List ($otherTop > $betaTop)", otherTop > betaTop)
    }

    // ---------------------------------------------------------------- I170 (#713)

    @Test fun loadFolderSongsKeepsFolderOrderAndDeduplicates() = runBlocking {
        val s1 = song("s1", "One")
        val s2 = song("s2", "Two")
        val s3 = song("s3", "Three")
        val s4 = song("s4", "Four")
        val p1 = PlaylistItem("p1", "First", "", null)
        val p2 = PlaylistItem("p2", "Second", "", null)
        val byPlaylist = mapOf(
            "p1" to listOf(s1, s2),
            "p2" to listOf(s2, s3, s1, s4),
        )
        val all = loadFolderSongs(listOf(p1, p2)) { byPlaylist[it] }
        assertEquals(listOf("s1", "s2", "s3", "s4"), all.map { it.id })
    }

    @Test fun folderScreenShowsPlayShuffleAndAddToQueueMenu() {
        val p1 = c.prismLibrary.create("Jazz")
        c.prismLibrary.add(p1, listOf(song("j1", "Take Five")))
        val folderId = c.prismLibrary.createFolder("Genres", p1)

        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    FolderScreen(folderId, bottomPadding = 0.dp)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("folderPlay")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("folderPlay").assertIsEnabled()
        compose.onNodeWithTag("folderShuffle").assertIsEnabled()
        compose.onNodeWithTag("folderMore").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(tr(R.string.add_folder_to_queue)).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun withTestPlayer(body: (androidx.media3.exoplayer.ExoPlayer) -> Unit) {
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        player.setShuffleOrder(com.prism.music.playback.HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        try { body(player) } finally { c.player.testPlayer = null; player.release() }
    }

    private fun showFolder(): String {
        val p1 = c.prismLibrary.create("Jazz")
        val p2 = c.prismLibrary.create("Blues")
        c.prismLibrary.add(p1, listOf(song("a", "A"), song("b", "B")))
        c.prismLibrary.add(p2, listOf(song("b", "B"), song("c", "C")))
        val folderId = c.prismLibrary.createFolder("Genres", p1)
        c.prismLibrary.moveToFolder(p2, folderId)
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(AppSettings(), artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    FolderScreen(folderId, bottomPadding = 0.dp)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("folderPlay")).fetchSemanticsNodes().isNotEmpty() }
        return folderId
    }

    private fun ids(p: androidx.media3.exoplayer.ExoPlayer) = (0 until p.mediaItemCount).map { p.getMediaItemAt(it).mediaId }

    @Test fun folderPlayQueuesFolderOrderOnceEach() = withTestPlayer { player ->
        showFolder()
        compose.onNodeWithTag("folderPlay").performClick()
        compose.waitUntil(5_000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); player.mediaItemCount > 0 }
        assertEquals(listOf("a", "b", "c"), ids(player))
        assertFalse(player.shuffleModeEnabled)
    }

    @Test fun folderShuffleQueuesEverySongOnceAndShuffles() = withTestPlayer { player ->
        showFolder()
        compose.onNodeWithTag("folderShuffle").performClick()
        compose.waitUntil(5_000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); player.mediaItemCount > 0 }
        assertEquals(listOf("a", "b", "c"), ids(player).sorted())
        assertTrue(player.shuffleModeEnabled)
    }

    @Test fun folderAddToQueueQueuesFolderOrderOnceEach() = withTestPlayer { player ->
        showFolder()
        compose.onNodeWithTag("folderMore").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(tr(R.string.add_folder_to_queue)).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText(tr(R.string.add_folder_to_queue)).performClick()
        compose.waitUntil(5_000) { org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle(); player.mediaItemCount > 0 }
        assertEquals(listOf("a", "b", "c"), ids(player))
    }

    @Test fun loadFolderSongsStopsAtTheCap() = runBlocking {
        val p = PlaylistItem("p1", "First", "", null)
        val q = PlaylistItem("p2", "Second", "", null)
        val got = loadFolderSongs(listOf(p, q), max = 3) { id -> (1..5).map { song("$id-$it", "T") } }
        assertEquals(listOf("p1-1", "p1-2", "p1-3"), got.map { it.id })
    }

    // ---------------------------------------------------------------- I149 (#703)

    @Test fun artistsSortByNameHandlesSpacesSymbolsDigitsAndArticles() {
        assertEquals("Mavuthela", artistSortKey(" Mavuthela"))
        assertEquals("Mavuthela", artistSortKey("\u200BMavuthela"))
        assertEquals("NSYNC", artistSortKey("*NSYNC"))
        assertEquals("Beatles", artistSortKey("The Beatles"))
        assertEquals("2Pac", artistSortKey("2Pac"))
        assertEquals("!!!", artistSortKey("!!!"))

        val artists = listOf(
            ArtistItem("1", "*NSYNC", "", null),
            ArtistItem("2", " Mavuthela", "", null),
            ArtistItem("3", "2Pac", "", null),
            ArtistItem("4", "Ace of Base", "", null),
            ArtistItem("5", "The Beatles", "", null),
            ArtistItem("6", "Édith Piaf", "", null),
            ArtistItem("7", "!!!", "", null),
            ArtistItem("8", "Zara", "", null),
        )
        val sorted = sortArtistsByName(artists, isFavorite = { it.id == "8" }, title = { it.title }, locale = Locale.US)
        assertEquals(
            listOf("Zara", "!!!", "2Pac", "Ace of Base", "The Beatles", "Édith Piaf", " Mavuthela", "*NSYNC"),
            sorted.map { it.title },
        )
    }

    // ---------------------------------------------------------------- I201 (#736)

    @Test fun songsFromSheetSearchSortAZAndSelectAllNone() {
        val playlists = listOf(
            PlaylistItem("p1", "🍷🎶 Meloplaylist", "10 songs", null),
            PlaylistItem("p2", "😸Amapiano Mix", "20 songs", null),
            PlaylistItem("p3", "'10s Party", "30 songs", null),
            PlaylistItem("p4", "Chill Amapiano", "15 songs", null),
        )
        assertEquals(
            listOf("'10s Party", "😸Amapiano Mix", "Chill Amapiano", "🍷🎶 Meloplaylist"),
            sortByNameAZ(playlists, { it.title }, Locale.US).map { it.title },
        )

        var result: SongsFrom? = null
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                SongsFromSheet(
                    current = SongsFrom(liked = false, playlists = listOf("p1")),
                    playlists = playlists,
                    onDismiss = {},
                    onDone = { result = it },
                )
            }
        }
        compose.waitForIdle()

        // A to Z reorders shown playlists: '10s Party above Meloplaylist.
        compose.onNodeWithTag("fromSortAZ").performClick()
        compose.waitForIdle()
        val partyTop = compose.onNodeWithTag("from:p3").getBoundsInRoot().top
        val meloTop = compose.onNodeWithTag("from:p1").getBoundsInRoot().top
        assertTrue("A to Z puts '10s Party before Meloplaylist ($partyTop < $meloTop)", partyTop < meloTop)

        // Search narrows the list to Amapiano playlists only.
        compose.onNode(hasSetTextAction()).performTextInput("amapiano")
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("from:p3")).fetchSemanticsNodes().isEmpty() }
        assertTrue(compose.onAllNodes(hasTestTag("from:p2")).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodes(hasTestTag("from:p4")).fetchSemanticsNodes().isNotEmpty())

        // Select all ticks every shown row (p2 and p4), keeping already-picked hidden row p1.
        compose.onNodeWithTag("fromSelectAll").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("fromDone").assertIsEnabled()

        // Select none unticks the shown rows (p2 and p4); p1 is still ticked so Done stays enabled.
        compose.onNodeWithTag("fromSelectNone").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("fromDone").assertIsEnabled()

        // Tick all shown again and tap Done -> p1, p2, p4.
        compose.onNodeWithTag("fromSelectAll").performClick()
        compose.onNodeWithTag("fromDone").performClick()
        compose.waitForIdle()
        assertEquals(SongsFrom(liked = false, playlists = listOf("p1", "p2", "p4")), result)
    }

    @Test fun songsFromSelectNoneDisablesDoneWhenNothingLeftTicked() {
        val playlists = listOf(PlaylistItem("p1", "Rock", "5 songs", null))
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                SongsFromSheet(
                    current = SongsFrom(liked = true, playlists = listOf("p1")),
                    playlists = playlists,
                    onDismiss = {},
                    onDone = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("fromSelectNone").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("fromDone").assertIsNotEnabled()
    }

    // ---------------------------------------------------------------- C47 (1.8.9.5): names for a screen reader

    @Test fun songsFromCheckboxesAndSearchFieldAreNamed() {
        val playlists = listOf(PlaylistItem("p1", "Rock", "5 songs", null), PlaylistItem("p2", "Jazz", "9 songs", null))
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                SongsFromSheet(current = SongsFrom(liked = true, playlists = listOf("p1")), playlists = playlists, onDismiss = {}, onDone = {})
            }
        }
        compose.waitForIdle()
        // Every box is one checkbox node that carries its row's words, and the words say whether it's ticked.
        val boxes = compose.onAllNodes(androidx.compose.ui.test.isToggleable()).fetchSemanticsNodes()
        assertEquals("one checkbox for Liked songs and each playlist", 3, boxes.size)
        for (name in listOf(tr(R.string.liked_songs), "Rock", "Jazz")) {
            compose.onNode(androidx.compose.ui.test.isToggleable() and androidx.compose.ui.test.hasText(name, substring = true)).assertIsDisplayed()
        }
        compose.onNode(androidx.compose.ui.test.isToggleable() and androidx.compose.ui.test.hasText("Rock", substring = true)).assertIsOn()
        compose.onNode(androidx.compose.ui.test.isToggleable() and androidx.compose.ui.test.hasText("Jazz", substring = true)).assertIsOff()
        // The search field is named.
        compose.onNode(hasSetTextAction() and androidx.compose.ui.test.hasContentDescription(tr(R.string.search_playlists))).assertIsDisplayed()
        // A tap on a row still ticks it.
        compose.onNodeWithTag("from:p2").performClick()
        compose.waitForIdle()
        compose.onNode(androidx.compose.ui.test.isToggleable() and androidx.compose.ui.test.hasText("Jazz", substring = true)).assertIsOn()
    }

    // ---------------------------------------------------------------- I97 update (#760)

    @Test fun songsFromSummaryReflectsRealSelectionAndShowsNoneWhenEmpty() {
        assertEquals(tr(R.string.none_chosen), songsFromLabel(SongsFrom(liked = false, playlists = emptyList())))

        val playlists = listOf(PlaylistItem("VLPL1", "Road", "5 songs", null))
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                SongsFromSheet(
                    current = SongsFrom(liked = false, playlists = listOf("PL1")),
                    playlists = playlists,
                    onDismiss = {},
                    onDone = {},
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag("fromSummary").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText(trp(R.plurals.n_playlists, 1)).fetchSemanticsNodes().isNotEmpty())

        compose.onNodeWithTag("fromSelectNone").performClick()
        compose.waitForIdle()
        compose.onNodeWithTag("fromDone").assertIsNotEnabled()
        assertTrue(
            "Expected summary to show '${tr(R.string.none_chosen)}' when nothing is picked",
            compose.onAllNodesWithText(tr(R.string.none_chosen)).fetchSemanticsNodes().isNotEmpty(),
        )
        assertTrue(
            "Summary must not still say '1 playlist' when nothing is picked",
            compose.onAllNodesWithText(trp(R.plurals.n_playlists, 1)).fetchSemanticsNodes().isEmpty(),
        )
    }

    // ---------------------------------------------------------------- I319 (#736)

    @Test fun songsFromSelectNoneClearsShownAndSavedSelection() {
        val p1 = c.prismLibrary.create("Road")
        c.prismLibrary.add(p1, listOf(song("r1", "Highway Star")))
        c.library.setSort(SongsFrom.KEY, SongsFrom(liked = false, playlists = listOf(p1)).encode())
        val s = AppSettings().let { it.copy(library = it.library.copy(startTab = "SONGS")) }
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    LibraryScreen(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Highway Star").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("songsFrom").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("fromSelectNone")).fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithTag("fromSelectNone").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(tr(R.string.cancel)).performClick()
        compose.waitForIdle()

        assertEquals("saved From choice cleared", null, c.library.sortOf(SongsFrom.KEY))
        assertTrue(
            "cleared playlist's song is no longer shown",
            compose.onAllNodesWithText("Highway Star").fetchSemanticsNodes().isEmpty(),
        )
        compose.onNodeWithTag("songsFrom").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasTestTag("from:$p1")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("from:$p1").assertIsOff()
    }

    // ---------------------------------------------------------------- I285 (#799)

    @Test fun libraryStartPageResolvesLastUsedAndFallsBackWhenHidden() {
        val all = visibleLibraryTabs(emptySet(), hasTags = false)
        assertEquals(all.indexOf(LibTab.ALBUMS), libraryStartPage(all, "LAST", last = "ALBUMS"))
        assertEquals(all.indexOf(LibTab.HISTORY), libraryStartPage(all, "LAST", last = "HISTORY"))

        val withoutAlbums = visibleLibraryTabs(setOf("ALBUMS"), hasTags = false)
        assertEquals(0, libraryStartPage(withoutAlbums, "LAST", last = "ALBUMS"))
        assertEquals(0, libraryStartPage(all, "LAST", last = "UNKNOWN"))
    }

    @Test fun libraryKeepsScrollPositionWhenReopened() {
        LibraryScrollMemory.clear()
        repeat(60) { i -> c.prismLibrary.create("List %02d".format(i)) }
        var showLibrary by androidx.compose.runtime.mutableStateOf(true)
        val s = AppSettings().let { it.copy(library = it.library.copy(tiles = emptyList())) }
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    if (showLibrary) LibraryScreen(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("List 59").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("libraryGrid:PLAYLISTS").performScrollToIndex(45)
        compose.waitUntil(5_000) { compose.onAllNodesWithText("List 15").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("List 59 scrolled off", compose.onAllNodesWithText("List 59").fetchSemanticsNodes().isEmpty())

        // Leave Library and come back in the same process: scroll position stays.
        showLibrary = false
        compose.waitForIdle()
        showLibrary = true
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("List 15").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("List 59 stays scrolled off after returning", compose.onAllNodesWithText("List 59").fetchSemanticsNodes().isEmpty())
    }

    // ---------------------------------------------------------------- I167 rest (3.9)

    @Test fun hiddenLibraryButtonsAreGoneFromPlaylistChipRow() {
        var s by androidx.compose.runtime.mutableStateOf(AppSettings().let { it.copy(library = it.library.copy(tiles = emptyList())) })
        compose.setContent {
            val nav = Navigator(androidx.navigation.compose.rememberNavController(), openPlayer = {})
            PrismTheme(s, artworkColor = null) {
                CompositionLocalProvider(LocalContainer provides c, LocalNavigator provides nav) {
                    LibraryScreen(bottomPadding = 0.dp)
                }
            }
        }
        compose.waitForIdle()
        // Default shows all three buttons.
        assertTrue(compose.onAllNodesWithText(tr(R.string.open_a_link)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText(tr(R.string.new_folder)).fetchSemanticsNodes().isNotEmpty())
        assertTrue(compose.onAllNodesWithText(tr(R.string.smart_playlist)).fetchSemanticsNodes().isNotEmpty())

        // With all three hidden, the chip row has none of them.
        s = s.copy(library = s.library.copy(hideButtons = setOf("LINK", "FOLDER", "SMART")))
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText(tr(R.string.open_a_link)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText(tr(R.string.new_folder)).fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText(tr(R.string.smart_playlist)).fetchSemanticsNodes().isEmpty())
    }
}
