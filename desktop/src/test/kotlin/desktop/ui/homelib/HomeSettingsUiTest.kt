package desktop.ui.homelib

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeHeader
import com.prism.music.data.prefs.HomeHeaderHeight
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.HomeShortcut
import com.prism.music.data.prefs.QuickPicksSource
import com.prism.music.data.prefs.RecentShows
import com.prism.music.data.prefs.SectionStyle
import desktop.ui.homelib.HomeLibKit.plays
import desktop.ui.homelib.HomeLibKit.settings
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.screens.HomeScreen
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Home follows Settings → Home & library: each setting changes what Home shows. */
class HomeSettingsUiTest {
    @get:Rule val rule = createComposeRule()

    private val picks = (1..4).map { song(it) }
    private val quickPicks = Shelf("Quick picks", items = picks.map(::SongItem))
    private val mixedForYou = Shelf("Mixed for you", items = listOf(AlbumItem("albM", "Made-up mix album", "Album", null)))
    private val extra = Shelf("Made-up extra shelf", items = listOf(AlbumItem("albX", "Made-up extra album", "Album", null)))
    private val videos = Shelf("Made-up video shelf", items = (20..22).map { SongItem(song(it, video = true)) })

    private var s by mutableStateOf(AppSettings())
    private val navigated = mutableListOf<Route>()
    private val played = mutableListOf<Pair<List<Song>, Int>>()
    private val radios = mutableListOf<Song>()

    private fun home(
        shelves: List<Shelf> = listOf(quickPicks, mixedForYou, extra),
        listening: FakeListening = FakeListening(),
        accountName: String? = null,
        nowPlaying: Song? = null,
        start: AppSettings = AppSettings(),
    ) {
        s = start
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                HomeScreen(
                    musicSource = FakeSource(shelves = shelves),
                    onPlaySongs = { l, i -> played += l to i },
                    onNavigate = { navigated += it },
                    listening = listening,
                    accountName = accountName,
                    nowPlaying = nowPlaying,
                    onStartRadio = { radios += it },
                )
            }
        }
        rule.waitForIdle()
    }

    private fun set(edit: AppSettings.() -> AppSettings) { s = s.edit(); rule.waitForIdle() }
    private fun exists(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).assertExists()
    private fun gone(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).assertDoesNotExist()

    @Test
    fun autoAddSectionsAddsShelvesTheLayoutDoesNotName() {
        home()
        rule.onNodeWithText("Made-up extra shelf").assertExists()
        set { copy(autoAddSections = false) }
        rule.onNodeWithText("Made-up extra shelf").assertDoesNotExist()
        // A shelf the layout names stays.
        rule.onNodeWithText("Mixed for you").assertExists()
    }

    @Test
    fun hideKindsLeavesVideoShelvesOffHome() {
        home(shelves = listOf(quickPicks, videos))
        rule.onNodeWithText("Made-up video shelf").assertExists()
        set { copy(home = home.copy(hideKinds = setOf(HomeSections.KIND_VIDEOS))) }
        rule.onNodeWithText("Made-up video shelf").assertDoesNotExist()
    }

    @Test
    fun greetingTextReplacesTheTimeOfDay() {
        home()
        set { copy(greetingText = "Made-up hello") }
        rule.onNodeWithTag("home_greeting").assertTextEquals("Made-up hello")
    }

    @Test
    fun greetingShowNameShowsTheAccountName() {
        home(accountName = "Made-up Listener")
        rule.onNodeWithTag("home_name").assertTextEquals("Made-up Listener")
        set { copy(greetingShowName = false) }
        gone("home_name")
    }

    @Test
    fun shortcutsShowInTheirOrderAndOpenTheirPage() {
        home(start = settings { copy(home = home.copy(shortcuts = listOf(HomeShortcut.LIBRARY, HomeShortcut.SEARCH))) })
        exists("home_tile_LIBRARY"); exists("home_tile_SEARCH"); gone("home_tile_LIKED")
        rule.onNodeWithTag("home_tile_LIBRARY").performClick()
        assertEquals(Route.Library, navigated.last())
        set { copy(home = home.copy(shortcuts = listOf(HomeShortcut.MOODS))) }
        gone("home_tile_LIBRARY"); exists("home_tile_MOODS")
    }

    @Test
    fun theLikedSongsTileOpensLikedSongs() {
        home(start = settings { copy(home = home.copy(shortcuts = listOf(HomeShortcut.LIKED))) })
        rule.onNodeWithTag("home_tile_LIKED").performClick()
        val to = navigated.last()
        assertTrue("Liked songs' own page, not Library's first tab: $to", to is Route.PlaylistPage && to.id == desktop.ui.chrome.LIKED_PLAYLIST_ID)
    }

    @Test
    fun recentTilesShowThatManyAlbums() {
        val songs = (1..4).map { song(it, album = it) }
        home(listening = FakeListening(plays = plays(songs, 4)), start = settings { copy(home = home.copy(recentTiles = 2, shortcuts = emptyList())) })
        // Newest first: albums 4 and 3.
        exists("home_recent_tile_alb4"); exists("home_recent_tile_alb3"); gone("home_recent_tile_alb2")
        set { copy(home = home.copy(recentTiles = 0)) }
        gone("home_recent_tile_alb4"); gone("home_tiles")
    }

    @Test
    fun customizeButtonOpensHomeSettings() {
        home()
        rule.onNodeWithTag("home_customize").performScrollTo().performClick()
        assertEquals(Route.Settings("home_library"), navigated.last())
        set { copy(home = home.copy(customizeButton = false)) }
        gone("home_customize")
    }

    @Test
    fun continueLineNamesTheLastAlbum() {
        home(listening = FakeListening(plays = plays(listOf(song(1, album = 7)), 1)))
        exists("home_continue")
        rule.onNodeWithText("Continue Made-up album 7").assertExists()
        set { copy(home = home.copy(continueLine = false)) }
        gone("home_continue")
    }

    @Test
    fun quickPicksRadioStartsARadioOrPlaysThePicks() {
        home(start = settings { copy(behavior = behavior.copy(quickPicksSource = QuickPicksSource.YOUTUBE)) })
        rule.onNodeWithTag("home_pick_s2").performClick()
        assertEquals("radio of the pick", listOf(picks[1]), radios)
        set { copy(quickPicksRadio = false) }
        rule.onNodeWithTag("home_pick_s2").performClick()
        assertEquals(picks to 1, played.last())
        assertEquals(1, radios.size)
    }

    @Test
    fun quickPicksSourceIsPrismsOrYouTubes() {
        // Enough plays here (15+) of another made-up artist: Prism's picks bring in a favorite of theirs.
        val fav = (30..32).map { song(it, artist = "Made-up Singer", artistId = "UCsinger") }
        val listening = FakeListening(plays = plays(fav, 18, now = System.currentTimeMillis() - 4 * 86_400_000L))
        home(listening = listening)
        exists("home_quick_picks"); exists("home_pick_s30")
        set { copy(behavior = behavior.copy(quickPicksSource = QuickPicksSource.YOUTUBE)) }
        exists("home_quick_picks_youtube"); gone("home_pick_s30"); exists("home_pick_s1")
    }

    // On repeat and Holiday music (drawn since desktop/gaps-ui) would push the dial below the test window: these tests are about the dial.
    private val dialLayout = HomeSections.initial.filter { it.key != HomeSections.ON_REPEAT && it.key != HomeSections.SEASONAL } + HomeSectionConfig(HomeSections.SPEED_DIAL, "Speed dial", style = SectionStyle.GRID)
    private val dialShelf = Shelf("Speed dial", items = (1..9).map { AlbumItem("dial$it", "Made-up dial $it", "Album", null) })
    private val mine = (40..48).map { song(it) }

    @Test
    fun speedDialYouTubeOnlyLeavesYourTilesOut() {
        home(
            shelves = listOf(quickPicks, Shelf("Speed dial", items = dialShelf.items.take(4))),
            listening = FakeListening(plays = plays(mine, 18)),
            start = settings { copy(home = home.copy(layout = dialLayout)) },
        )
        exists("home_dial_tile_dial1"); exists("home_dial_tile_s48")
        set { copy(speedDialYouTubeOnly = true) }
        exists("home_dial_tile_dial1"); gone("home_dial_tile_s48")
    }

    @Test
    fun speedDialYoursFirstPutsYourTilesFirst() {
        home(
            shelves = listOf(quickPicks, dialShelf),
            listening = FakeListening(plays = plays(mine, 18)),
            start = settings { copy(home = home.copy(layout = dialLayout)) },
        )
        // YouTube's nine fill the first page; yours come after.
        exists("home_dial_tile_dial1")
        val youtubeFirst = rule.onNodeWithTag("home_dial_tile_dial1").fetchSemanticsNode().boundsInRoot.left
        set { copy(behavior = behavior.copy(speedDialYoursFirst = true)) }
        val yoursLeft = rule.onNodeWithTag("home_dial_tile_s40", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
        val dialLeft = rule.onNodeWithTag("home_dial_tile_dial1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.left
        assertTrue("yours lead: $yoursLeft < $dialLeft", yoursLeft < dialLeft)
        assertTrue(dialLeft > youtubeFirst)
    }

    @Test
    fun speedDialRowsSetsRowsPerPage() {
        val many = Shelf("Speed dial", items = (1..30).map { AlbumItem("dial$it", "Made-up dial $it", "Album", null) })
        home(shelves = listOf(quickPicks, many), start = settings { copy(home = home.copy(layout = dialLayout)) })
        exists("home_dial_page_0_row_2"); gone("home_dial_page_0_row_3")
        set { copy(home = home.copy(speedDialRows = 5)) }
        exists("home_dial_page_0_row_4"); gone("home_dial_page_0_row_5")
        set { copy(home = home.copy(speedDialRows = 6)) }
        exists("home_dial_page_0_row_5")
    }

    @Test
    fun headerIsTheGreetingNothingAPictureOrThePlayingCover() {
        home(nowPlaying = song(9))
        exists("home_greeting"); gone("home_header_picture")
        set { copy(home = home.copy(header = HomeHeader.NONE)) }
        gone("home_greeting")
        set { copy(home = home.copy(header = HomeHeader.PICTURE)) }
        exists("home_header_picture"); exists("home_greeting")
        set { copy(home = home.copy(header = HomeHeader.NOW_PLAYING)) }
        exists("home_header_now_playing"); gone("home_header_picture")
    }

    @Test
    fun headerHeightSetsThePicturesHeight() {
        home(start = settings { copy(home = home.copy(header = HomeHeader.PICTURE, headerHeight = HomeHeaderHeight.SHORT)) })
        rule.onNodeWithTag("home_header_picture").assertHeightIsEqualTo(200.dp)
        set { copy(home = home.copy(headerHeight = HomeHeaderHeight.TALL)) }
        rule.onNodeWithTag("home_header_picture").assertHeightIsEqualTo(340.dp)
    }

    @Test
    fun recentShowsSongsOrAlbums() {
        val layout = HomeSections.initial + HomeSectionConfig(HomeSections.RECENT, "Recently played")
        home(
            listening = FakeListening(plays = plays(listOf(song(1, album = 1), song(2, album = 2)), 2)),
            start = settings { copy(home = home.copy(layout = layout)) },
        )
        exists("home_recent"); gone("home_recent_albums")
        set { copy(behavior = behavior.copy(recentShows = RecentShows.COLLECTIONS)) }
        exists("home_recent_albums"); exists("home_recent_albums_item_alb2"); gone("home_recent")
    }

    @Test
    fun likedSectionShowsLikesOnceWithMergedVideos() {
        val layout = HomeSections.initial + HomeSectionConfig(HomeSections.LIKED, "Liked songs")
        val track = song(5, title = "Made-up tune")
        val clip = song(6, title = "Made-up tune (Official Video)", video = true)
        home(listening = FakeListening(liked = listOf(clip, track)), start = settings { copy(home = home.copy(layout = layout)) })
        exists("home_liked_item_s5"); gone("home_liked_item_s6")
        set { copy(mergeLikedVideos = false) }
        exists("home_liked_item_s6")
    }
}
