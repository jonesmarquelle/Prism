package desktop.ui.homelib

import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.ListRows
import desktop.data.ArtistYou
import desktop.data.recentAlbums
import desktop.ui.components.RowLook
import desktop.ui.components.rowLook
import desktop.ui.homelib.HomeLibKit.plays
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.screens.HomeBlock
import desktop.ui.screens.LibraryTab
import desktop.ui.screens.SearchTab
import desktop.ui.screens.homeBlocks
import desktop.ui.screens.homeGreeting
import desktop.ui.screens.libraryStartTab
import desktop.ui.screens.prismQuickPicks
import desktop.ui.screens.searchTabOrder
import desktop.ui.screens.speedDialPages
import desktop.ui.screens.speedDialTiles
import desktop.ui.screens.visibleLibraryTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The plain rules under Home & library's settings on the desktop (as the phone's). */
class HomeLibRulesTest {
    private val today = LocalDate.of(2026, 6, 1)
    private val picks = Shelf("Quick picks", items = listOf(SongItem(song(1))))
    private val mixed = Shelf("Mixed for you", items = listOf(AlbumItem("a", "A", "", null)))
    private val other = Shelf("Made-up other", items = listOf(AlbumItem("b", "B", "", null)))

    @Test
    fun homeFollowsTheLayoutThenAddsTheRest() {
        val blocks = homeBlocks(AppSettings(), listOf(other, picks, mixed), owner = null, today = today)
        val keys = blocks.map { it.key }
        // The fresh install's layout: Replay's card, tiles, Quick picks, Made for you, New from your artists, On repeat, Mixed
        // for you; then the other shelf (the holiday mixes wait for their season).
        assertEquals(
            listOf(
                HomeSections.REPLAY, HomeSections.GREETING, HomeSections.QUICK_PICKS, HomeSections.MADE_FOR_YOU, HomeSections.NEW_RELEASES,
                HomeSections.ON_REPEAT, "yt:shelf:mixed for you", "yt:shelf:made-up other",
            ),
            keys,
        )
        // YouTube's Quick picks is never a shelf of its own beside the section.
        assertTrue(blocks.none { it is HomeBlock.YouTube && it.shelf === picks })
    }

    @Test
    fun aHiddenSectionAndAMovedOneFollowTheLayout() {
        val layout = listOf(
            HomeSectionConfig("yt:shelf:mixed for you", "Mixed for you"),
            HomeSectionConfig(HomeSections.QUICK_PICKS, "Quick picks", visible = false),
            HomeSectionConfig(HomeSections.GREETING, HomeSections.TILES_TITLE),
        )
        val s = AppSettings().let { it.copy(home = it.home.copy(layout = layout), autoAddSections = false) }
        assertEquals(listOf("yt:shelf:mixed for you", HomeSections.GREETING), homeBlocks(s, listOf(picks, mixed, other), null, today).map { it.key })
    }

    @Test
    fun greetingIsTheListenersOrTheHours() {
        assertEquals("Good morning", homeGreeting(AppSettings(), 9))
        assertEquals("Good afternoon", homeGreeting(AppSettings(), 17))
        assertEquals("Good evening", homeGreeting(AppSettings(), 22))
        assertEquals("Hi there", homeGreeting(AppSettings(greetingText = "  Hi there "), 9))
    }

    @Test
    fun speedDialPagesHoldThreeAcrossAndTheRows() {
        val items = (1..40).map { AlbumItem("d$it", "D$it", "", null) }
        assertEquals(listOf(9, 9, 9), speedDialPages(speedDialTiles(items, emptyList(), emptyList(), youtubeOnly = true, rows = 3), keepShortPage = true, rows = 3).map { it.size })
        assertEquals(listOf(15, 15, 10), speedDialPages(speedDialTiles(items, emptyList(), emptyList(), youtubeOnly = true, rows = 5), keepShortPage = true, rows = 5).map { it.size })
        assertEquals(listOf(18, 18), speedDialPages(speedDialTiles(items, emptyList(), emptyList(), youtubeOnly = false, rows = 6), rows = 6).map { it.size })
        // Anything else is three rows.
        assertEquals(9, speedDialPages(items, rows = 4).first().size)
    }

    @Test
    fun prismPicksAreYouTubesWithLittleHistory() {
        val yt = (1..5).map { song(it) }
        assertEquals(yt, prismQuickPicks(yt, plays(listOf(song(30)), 5), emptyList()))
    }

    @Test
    fun searchTabsFollowTheChips() {
        assertEquals(SearchTab.entries.toList(), searchTabOrder(emptyList()))
        assertEquals(listOf(SearchTab.ARTISTS, SearchTab.PLAYLISTS, SearchTab.ALL, SearchTab.SONGS, SearchTab.ALBUMS), searchTabOrder(listOf("ARTISTS", "FEATURED_PLAYLISTS", "VIDEOS")))
    }

    @Test
    fun libraryTabsAndWhereItOpens() {
        val tabs = visibleLibraryTabs(setOf("SONGS", "PLAYLISTS"))
        assertEquals(listOf(LibraryTab.PLAYLISTS, LibraryTab.ALBUMS, LibraryTab.ARTISTS, LibraryTab.HISTORY), tabs)
        assertEquals(LibraryTab.HISTORY, libraryStartTab(tabs, "HISTORY"))
        assertEquals(LibraryTab.PLAYLISTS, libraryStartTab(tabs, "SONGS"))
        assertEquals(LibraryTab.PLAYLISTS, libraryStartTab(tabs, "DOWNLOADS"))
    }

    @Test
    fun rowsLook() {
        assertEquals(RowLook.CARD, rowLook(ListRows.PLAIN, 3))
        assertEquals(RowLook.LINE, rowLook(ListRows.LINES, 0))
        assertEquals(RowLook.PLAIN, rowLook(ListRows.ALTERNATING, 0))
        assertEquals(RowLook.STRIPE, rowLook(ListRows.ALTERNATING, 1))
        assertEquals(RowLook.CARD, rowLook(ListRows.LINES, null))
    }

    @Test
    fun youAndThisArtistCountsTheirPlaysOnly() {
        val theirs = song(1, artist = "Made-up Band", artistId = "UCband")
        val someoneElse = song(2, artist = "Made-up Singer", artistId = "UCsinger")
        val you = ArtistYou.of(plays(listOf(theirs, theirs, someoneElse), 6), "UCband", "Made-up Band")!!
        assertEquals(4, you.plays)
        assertEquals(theirs, you.topSong)
        assertNull(ArtistYou.of(plays(listOf(someoneElse), 2), "UCband", "Made-up Band"))
    }

    @Test
    fun recentAlbumsAreNewestFirstEachOnce() {
        val p = plays(listOf(song(1, album = 1), song(2, album = 2), song(3, album = 1)), 3)
        assertEquals(listOf("alb1", "alb2"), recentAlbums(p).map { it.id })
    }
}
