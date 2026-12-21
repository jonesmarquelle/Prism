package desktop.ui.chrome

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.MiniPlayerStyle
import com.prism.music.data.prefs.MiniProgress
import com.prism.music.data.prefs.NavBarFill
import com.prism.music.data.prefs.NavBarSize
import com.prism.music.data.prefs.NavBarStyle
import com.prism.music.data.prefs.NavBarTint
import com.prism.music.data.prefs.NavLabels
import com.prism.music.data.prefs.NavTab
import com.prism.music.data.prefs.ScrubberColor
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.theme.ClassicIcons
import com.prism.music.ui.theme.IconPack
import com.prism.music.ui.theme.IconStyle
import desktop.player.PlayerState
import desktop.ui.debug.FakePlayer
import desktop.ui.PrismDesktopShell
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.nio.file.Files

/** Each of Sidebar & player bar's settings changes what the window draws (the phone's Tabs & mini player). */
class SidebarPlayerBarUiTest {
    @get:Rule
    val rule = createComposeRule()

    private val base = AppSettings().copy(themeMode = ThemeMode.LIGHT)
    private val song = Song("t1", "Paper Lantern", listOf(ArtistRef("Quiet Coast")), durationSec = 200)
    private val playing = PlayerState(queue = listOf(song), index = 0, playing = true, positionMs = 50_000, durationMs = 200_000, volume = 0f)

    @After
    fun resetPack() { ChromeIcons.packOverride = null }

    private fun sidebar(settings: AppSettings, route: Route = Route.Home, onNavigate: (Route) -> Unit = {}) {
        rule.setContent {
            PrismDesktopTheme(settings = settings, systemDark = false) {
                Row(Modifier.height(700.dp)) {
                    DesktopSidebar(
                        currentRoute = route, searchQuery = "", searchFocusRequester = remember { FocusRequester() },
                        onSearchQueryChange = {}, onSearchSubmit = {}, onSearchFocusChanged = {}, onNavigate = onNavigate,
                    )
                }
            }
        }
    }

    private class Calls { var prev = 0; var play = 0; var next = 0; var seek = -1L }

    private fun bar(settings: AppSettings, state: PlayerState = playing, artwork: Color? = null, calls: Calls = Calls()): Calls {
        rule.setContent {
            PrismDesktopTheme(settings = settings, artworkColor = artwork, systemDark = false) {
                Column(Modifier.width(1200.dp)) {
                    BottomPlayerBar(
                        state = state, liked = false, lyricsActive = false, queueActive = false,
                        onToggleLike = {}, onToggleShuffle = {}, onPrevious = { calls.prev++ }, onTogglePlay = { calls.play++ },
                        onNext = { calls.next++ }, onCycleRepeat = {}, onSeek = { calls.seek = it }, onVolumeChange = {},
                        onToggleMute = {}, onOpenLyrics = {}, onOpenQueue = {}, onOpenFullPlayer = {},
                    )
                }
            }
        }
        return calls
    }

    private fun top(tag: String) = rule.onNodeWithTag(tag).getUnclippedBoundsInRoot().top

    // ---------------------------------------------------------------- Sidebar

    @Test
    fun defaultSidebarShowsThePhonesFourTabsInItsOrder() {
        sidebar(base)
        val order = listOf("nav_home", "nav_library", "nav_explore", "nav_replay")
        order.forEach { rule.onNodeWithTag(it).assertIsDisplayed() }
        assertEquals(order, order.sortedBy { top(it) })
        rule.onNodeWithTag("nav_explore").assert(hasText("Explore"))
    }

    @Test
    fun itemsFollowNavTabsAndTheirOrderLeavingOutTabsWithNoDesktopPage() {
        sidebar(base.copy(navTabs = listOf(NavTab.LIKED, NavTab.LOCAL, NavTab.LIBRARY, NavTab.HOME)))
        listOf("nav_explore", "nav_replay", "nav_local").forEach { rule.onAllNodesWithTag(it).assertCountEquals(0) }
        val order = listOf("nav_liked", "nav_library", "nav_home")
        assertEquals(order, order.sortedBy { top(it) })
    }

    @Test
    fun likedItemOpensLikedSongs() {
        var went: Route? = null
        sidebar(base.copy(navTabs = listOf(NavTab.HOME, NavTab.LIKED)), onNavigate = { went = it })
        rule.onNodeWithTag("nav_liked").performClick()
        assertEquals(LIKED_PLAYLIST_ID, (went as Route.PlaylistPage).id)
    }

    @Test
    fun renamedItemsShowTheirOwnNames() {
        sidebar(base.copy(tabNames = mapOf(NavTab.HOME to "Start", NavTab.SEARCH to "Browse")))
        rule.onNodeWithTag("nav_home").assert(hasText("Start"))
        rule.onNodeWithTag("nav_explore").assert(hasText("Browse"))
    }

    @Test
    fun settingsAsAnItemLeavesTheFootWithoutItsOwn() {
        sidebar(base.copy(navTabs = listOf(NavTab.HOME, NavTab.SETTINGS)))
        rule.onAllNodesWithTag("nav_settings").assertCountEquals(1)
        assertTrue(top("nav_settings") < top("nav_signin"))
    }

    @Test
    fun labelsNeverMakesAnIconsOnlyRail() {
        sidebar(base.copy(navLabels = NavLabels.NEVER))
        rule.onNodeWithTag("sidebar_panel").assertWidthIsEqualTo(72.dp)
        rule.onAllNodesWithText("Home").assertCountEquals(0)
        rule.onAllNodesWithContentDescription("Home").assertCountEquals(1)
        rule.onAllNodesWithTag("sidebar_search_input").assertCountEquals(0)
        rule.onNodeWithTag("sidebar_search_button").performClick()
        rule.onNodeWithTag("sidebar_search_input").assertIsDisplayed()
    }

    @Test
    fun labelsSelectedNamesOnlyTheCurrentItem() {
        sidebar(base.copy(navLabels = NavLabels.SELECTED), route = Route.Library)
        rule.onAllNodesWithText("Library").assertCountEquals(1)
        rule.onAllNodesWithText("Home").assertCountEquals(0)
    }

    @Test
    fun wordsOnlyDropsTheIcons() {
        sidebar(base.copy(navLabels = NavLabels.WORDS))
        rule.onNodeWithTag("nav_library").assert(hasText("Library"))
        rule.onAllNodesWithContentDescription("Library").assertCountEquals(0)
    }

    @Test
    fun minimalIsARailWithoutTheMark() {
        sidebar(base.copy(navStyle = NavBarStyle.MINIMAL, navLabels = NavLabels.ALWAYS))
        rule.onNodeWithTag("sidebar_panel").assertWidthIsEqualTo(72.dp)
        rule.onAllNodesWithText("Home").assertCountEquals(0)
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SelectionMark)).assertCountEquals(0)
    }

    @Test
    fun sizeSetsTheWidth() {
        sidebar(base.copy(navStyle = NavBarStyle.DOCKED, navBarSize = NavBarSize.TALL))
        rule.onNodeWithTag("sidebar_panel").assertWidthIsEqualTo(264.dp)
    }

    @Test
    fun compactSizeIsNarrower() {
        sidebar(base.copy(navStyle = NavBarStyle.DOCKED, navBarSize = NavBarSize.COMPACT))
        rule.onNodeWithTag("sidebar_panel").assertWidthIsEqualTo(204.dp)
    }

    @Test
    fun theCurrentItemCarriesTheMarkUnlessHidden() {
        sidebar(base)
        rule.onNodeWithTag("nav_home").assert(SemanticsMatcher.expectValue(SelectionMark, true))
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SelectionMark)).assertCountEquals(1)
    }

    @Test
    fun hiddenMarkIsNotDrawn() {
        sidebar(base.copy(shapes = base.shapes.copy(tabLineHidden = true)))
        rule.onAllNodes(SemanticsMatcher.keyIsDefined(SelectionMark)).assertCountEquals(0)
    }

    @Test
    fun exploreItemStandsForSearchResultsToo() {
        sidebar(base, route = Route.Search("lantern"))
        rule.onNodeWithTag("nav_explore").assert(SemanticsMatcher.expectValue(SelectionMark, true))
    }

    // ---------------------------------------------------------------- Player bar

    @Test
    fun defaultBarHasPlayAndNextButNotPrevious() {
        bar(base)
        rule.onAllNodesWithTag("player_bar_prev").assertCountEquals(0)
        rule.onNodeWithTag("player_bar_play_pause").assertIsDisplayed()
        rule.onNodeWithTag("player_bar_next").assertIsDisplayed()
    }

    @Test
    fun previousButtonShowsWhenAskedAndWorks() {
        val calls = bar(base.copy(miniPrevButton = true))
        rule.onNodeWithTag("player_bar_prev").performClick()
        assertEquals(1, calls.prev)
    }

    @Test
    fun playAndNextCanBeLeftOff() {
        bar(base.copy(miniSkipButtons = false, view = base.view.copy(miniPlayButton = false)))
        rule.onAllNodesWithTag("player_bar_play_pause").assertCountEquals(0)
        rule.onAllNodesWithTag("player_bar_next").assertCountEquals(0)
        rule.onNodeWithTag("player_bar_shuffle").assertIsDisplayed()
    }

    @Test
    fun lineProgressIsASeekLine() {
        bar(base)
        rule.onNodeWithTag("player_bar_seek").assertIsDisplayed()
        rule.onAllNodesWithTag("player_bar_fill").assertCountEquals(0)
    }

    @Test
    fun fillProgressTintsTheBarAndSeeksAcrossIt() {
        val calls = bar(base.copy(miniProgress = MiniProgress.FILL))
        rule.onAllNodesWithTag("player_bar_seek").assertCountEquals(0)
        rule.onNodeWithTag("player_bar_position").assertIsDisplayed()
        rule.onNodeWithTag("player_bar_fill").performTouchInput { click(Offset(width * 0.45f, height - 3f)) }
        assertEquals(90_000.0, calls.seek.toDouble(), 2_000.0)
    }

    @Test
    fun noProgressShowsNoLineAndNoTimes() {
        bar(base.copy(miniProgress = MiniProgress.NONE))
        listOf("player_bar_seek", "player_bar_fill", "player_bar_position", "player_bar_duration").forEach {
            rule.onAllNodesWithTag(it).assertCountEquals(0)
        }
    }

    @Test
    fun coverColorTintsTheBar() {
        bar(base.copy(view = base.view.copy(miniCoverColor = true)), artwork = Color(0xFF2266AA))
        rule.onNodeWithTag("player_bar_cover_tint").assertIsDisplayed()
    }

    @Test
    fun noCoverTintByDefault() {
        bar(base, artwork = Color(0xFF2266AA))
        rule.onAllNodesWithTag("player_bar_cover_tint").assertCountEquals(0)
    }

    @Test
    fun cardCoverIsLargerWhenAsked() {
        bar(base.copy(view = base.view.copy(miniLargeCover = true)))
        rule.onNodeWithTag("player_bar_cover").assertWidthIsEqualTo(64.dp)
    }

    @Test
    fun cardCoverByDefault() {
        bar(base)
        rule.onNodeWithTag("player_bar_cover").assertWidthIsEqualTo(52.dp)
        rule.onNodeWithTag("player_bar").assertHeightIsEqualTo(85.dp)
    }

    @Test
    fun slimIsALowerPieceWithASmallerCover() {
        bar(base.copy(miniPlayerStyle = MiniPlayerStyle.SLIM, view = base.view.copy(miniLargeCover = true)))
        rule.onNodeWithTag("player_bar").assertHeightIsEqualTo(60.dp)
        rule.onNodeWithTag("player_bar_cover").assertWidthIsEqualTo(40.dp)
    }

    @Test
    fun pillHasARoundCoverSize() {
        bar(base.copy(miniPlayerStyle = MiniPlayerStyle.PILL))
        rule.onNodeWithTag("player_bar").assertHeightIsEqualTo(60.dp)
        rule.onNodeWithTag("player_bar_cover").assertWidthIsEqualTo(44.dp)
    }

    // ---------------------------------------------------------------- Both, in the window

    @Composable
    private fun Shell(settings: AppSettings) {
        PrismDesktopTheme(settings = settings, systemDark = false) {
            PrismDesktopShell(player = remember { FakePlayer.withDemoQueue() }, searchSource = SearchSource { SearchSections() }, navigator = remember { DesktopNavigator() })
        }
    }

    @Test
    fun joinedDrawsThemAsOnePiece() {
        rule.setContent { Shell(base.copy(miniPlayerJoined = true)) }
        rule.onNodeWithTag("joined_page").assertIsDisplayed()
        // Flush with the window's edge, not floating.
        assertEquals(0f, rule.onNodeWithTag("sidebar_panel").getUnclippedBoundsInRoot().left.value, 0.5f)
    }

    @Test
    fun notJoinedByDefault() {
        rule.setContent { Shell(base) }
        rule.onAllNodesWithTag("joined_page").assertCountEquals(0)
        assertTrue(rule.onNodeWithTag("sidebar_panel").getUnclippedBoundsInRoot().left.value >= 10f)
    }

    // ---------------------------------------------------------------- Icons

    @Test
    fun classicPackDrawsPrism16sIcons() {
        ChromeIcons.packOverride = IconPack.CLASSIC
        assertSame(ClassicIcons.Home, ChromeIcons.tab(NavTab.HOME, selected = false))
        assertSame(ClassicIcons.HomeFilled, ChromeIcons.tab(NavTab.HOME, selected = true))
        assertSame(ClassicIcons.Next, ChromeIcons.Next)
        ChromeIcons.packOverride = IconPack.PRISM
        assertSame(desktop.ui.theme.PrismIcons.Home, ChromeIcons.tab(NavTab.HOME, selected = true))
    }

    @Test
    fun packIsReadFromWhereALookSavesIt() {
        val dir = Files.createTempDirectory("icon-style").toFile()
        try {
            val context = android.content.FilePrefsContext(dir)
            IconStyle.savePack(context, IconPack.CLASSIC)
            IconStyle.load(context)
            assertTrue(ChromeIcons.classic)
        } finally {
            IconStyle.load(android.content.FilePrefsContext(Files.createTempDirectory("icon-style-empty").toFile()))
            dir.deleteRecursively()
        }
        assertEquals(IconPack.PRISM, IconStyle.pack)
    }
}

/** What each value means for a window, without drawing. */
class ChromeLookTest {
    private val d = AppSettings()

    @Test
    fun startPageIsTheStartTabWhenItIsAnItem() {
        assertEquals(Route.Library, startRoute(d.copy(startTab = NavTab.LIBRARY)))
        assertEquals(Route.Explore, startRoute(d.copy(startTab = NavTab.SEARCH)))
    }

    @Test
    fun startPageFallsBackToTheFirstItem() {
        assertEquals(Route.Replay, startRoute(d.copy(navTabs = listOf(NavTab.REPLAY, NavTab.HOME), startTab = NavTab.LIBRARY)))
        assertEquals(Route.Home, startRoute(d))
    }

    @Test
    fun startPageOnLikedOpensLikedSongs() {
        val r = startRoute(d.copy(navTabs = listOf(NavTab.LIKED, NavTab.HOME), startTab = NavTab.LIKED))
        assertEquals(LIKED_PLAYLIST_ID, (r as Route.PlaylistPage).id)
    }

    @Test
    fun tabsWithNoDesktopPageFallBackToHome() {
        assertEquals(listOf(NavTab.HOME), sidebarTabs(d.copy(navTabs = listOf(NavTab.LOCAL, NavTab.DOWNLOADS))))
        assertEquals(Route.Home, startRoute(d.copy(navTabs = listOf(NavTab.DOWNLOADS), startTab = NavTab.DOWNLOADS)))
        assertEquals(Route.Podcasts, routeOf(NavTab.PODCASTS))
    }

    @Test
    fun fillMatchesThePhonesTabBar() {
        val surface = Color(0xFF202020)
        val accent = Color(0xFF3366FF)
        assertEquals(Color.Unspecified, chromeFillColor(NavBarFill.GLASS, NavBarTint.USUAL, surface, accent, dark = true))
        assertEquals(surface, chromeFillColor(NavBarFill.SOLID, NavBarTint.USUAL, surface, accent, dark = true))
        assertEquals(0.28f, chromeFillColor(NavBarFill.LIGHT, NavBarTint.USUAL, surface, accent, dark = true).alpha, 0.005f)
        val tinted = chromeFillColor(NavBarFill.SOLID, NavBarTint.ACCENT, surface, accent, dark = true)
        assertTrue(tinted.blue > surface.blue)
        assertEquals(0.62f, chromeFillColor(NavBarFill.GLASS, NavBarTint.ACCENT, surface, accent, dark = true).alpha, 0.005f)
    }

    @Test
    fun progressColorFollowsTheSetting() {
        val ink = Color.Black
        val accent = Color(0xFF3366FF)
        val cover = Color(0xFFAA3300)
        assertEquals(SolidColor(ink), barProgressBrush(ScrubberColor.WHITE, emptyList(), ink, accent, cover, false))
        assertEquals(SolidColor(accent), barProgressBrush(ScrubberColor.ACCENT, emptyList(), ink, accent, cover, false))
        assertEquals(SolidColor(cover), barProgressBrush(ScrubberColor.COVER, emptyList(), ink, accent, cover, false))
        assertEquals(SolidColor(accent), barProgressBrush(ScrubberColor.COVER, emptyList(), ink, accent, null, false))
        assertTrue(barProgressBrush(ScrubberColor.SPECTRUM, listOf(Color.Red, Color.Blue), ink, accent, cover, false) !is SolidColor)
    }

    @Test
    fun aDeepCoverColorIsLiftedOnADarkBar() {
        val deep = Color(0xFF101830)
        assertTrue(coverOnBar(deep, dark = true).red > deep.red)
        assertEquals(deep, coverOnBar(deep, dark = false))
    }

    @Test
    fun fillStrengthSetsTheTint() {
        assertEquals(0.5f, barTintAlpha(0.5f, dark = true), 0.0001f)
        assertEquals(0.41f, barTintAlpha(0.5f, dark = false), 0.0001f)
    }

    @Test
    fun railWhenLabelsAreOffOrMinimal() {
        assertTrue(!sidebarIsRail(d))
        assertTrue(sidebarIsRail(d.copy(navLabels = NavLabels.NEVER)))
        assertTrue(sidebarIsRail(d.copy(navStyle = NavBarStyle.MINIMAL)))
        assertTrue(!sidebarIsRail(d.copy(navLabels = NavLabels.WORDS)))
    }
}
