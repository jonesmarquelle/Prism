package desktop.ui.gaps

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.MoodItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeHeader
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.seasonal.HolidayMixes
import com.prism.music.ui.screens.settings.SettingsTags
import com.prism.music.ui.theme.Backdrop
import desktop.data.Played
import desktop.foryou.HomeExtras
import desktop.foryou.NewReleases
import desktop.test.TestSettings
import desktop.ui.homelib.FakeListening
import desktop.ui.homelib.FakeSource
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.screens.HolidaySection
import desktop.ui.screens.HomeScreen
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsScreen
import desktop.ui.settings.pages.HeaderPicturePicker
import desktop.ui.state.Route
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate

/** Home's newer sections drawn and used, and Customize Home's header picture picker. */
@OptIn(ExperimentalTestApi::class)
class HomeGapsUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val day = 86_400_000L
    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private val navigated = mutableListOf<Route>()
    private val played = mutableListOf<List<Song>>()

    private val mine = (1..8).map { song(it, artist = "Made-up Artist $it", artistId = "UC$it") }

    /** Plays this month (twice each) and liked songs, as Home's own lists need. */
    private val listening = object : desktop.data.ListeningData by FakeListening(
        plays = mine.flatMap { s -> listOf(Played(s, System.currentTimeMillis() - day, 1), Played(s, System.currentTimeMillis() - 2 * day, 1)) },
        liked = mine, genres = mine.associate { it.id to if (it.id.last().digitToInt() % 2 == 0) "Made-up Pop" else "Made-up Jazz" },
    ) {
        override suspend fun likedSince(since: Long): List<Song> = mine.take(5)
    }

    private fun settings(vararg sections: HomeSectionConfig) = AppSettings().let { s ->
        s.copy(home = s.home.copy(layout = sections.toList(), customizeButton = false), autoAddSections = false)
    }

    private fun home(s: AppSettings, source: FakeSource = FakeSource(), extras: HomeExtras = HomeExtras.None) {
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = false) {
                HomeScreen(
                    musicSource = source, onPlaySongs = { l, _ -> played += l }, onNavigate = { navigated += it },
                    listening = listening, extras = extras,
                )
            }
        }
        rule.waitForIdle()
    }

    @Test fun onRepeatGenresAndTheLikedRule() {
        home(settings(
            HomeSectionConfig(HomeSections.ON_REPEAT, "On repeat"),
            HomeSectionConfig(HomeSections.GENRES, "Your top genres"),
            HomeSectionConfig(HomeSections.LIKED_MONTH, "Liked this month"),
        ))
        rule.waitUntil(5_000) { exists("home_on_repeat") && exists("home_genres") && exists("home_own_${HomeSections.LIKED_MONTH}") }
        rule.onNodeWithText("Your most played this month".uppercase()).assertExistsSomewhere()
        assertTrue(exists("home_genre_Made-up Pop"))
        rule.onNodeWithTag("home_genre_Made-up Pop", useUnmergedTree = true).performClick()
        assertTrue(navigated.last() is Route.PlaylistPage)
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertExistsSomewhere() = assertExists()

    @Test fun moodsAndAPinnedAlbumAndAPinnedTile() {
        val albumSongs = listOf(song(30), song(31))
        val source = FakeSource(
            moods = listOf(Shelf("Moods", items = listOf(MoodItem("FEmood1", "Made-up Calm", "p1", 0xFF336699)))),
            onAlbum = { id -> CollectionPage(id, CollectionKind.ALBUM, "Made-up album", "", thumbnail = null, songs = albumSongs) },
            onPlaylist = { id -> CollectionPage(id, CollectionKind.PLAYLIST, "Made-up list", "", thumbnail = null, songs = listOf(song(40), song(41))) },
        )
        home(settings(
            HomeSectionConfig(HomeSections.MOODS, "Moods & genres"),
            HomeSectionConfig(HomeSections.pinKey("album", "MPREb_9"), "Made-up pinned album"),
            HomeSectionConfig(HomeSections.pinKey("playlist", "PL9"), "Made-up pinned list", tile = true),
        ), source)
        rule.waitUntil(5_000) { exists("home_moods") && exists("home_own_pin:album:MPREb_9") && exists("home_own_pin:playlist:PL9") }
        rule.onNodeWithText("Made-up Calm").performClick()
        assertEquals(Route.Mood("FEmood1", "p1", "Made-up Calm"), navigated.last())
        // The pinned album's title opens its page.
        rule.onNodeWithTag("home_own_pin:album:MPREb_9_title", useUnmergedTree = true).performClick()
        assertEquals(Route.Album("MPREb_9", "Made-up pinned album"), navigated.last())
        // The tile plays the list; the tile itself opens it.
        rule.onNodeWithTag("home_own_pin:playlist:PL9_play", useUnmergedTree = true).performClick()
        rule.waitUntil(3_000) { played.isNotEmpty() }
        assertEquals(listOf("s40", "s41"), played.last().map { it.id })
        rule.onNodeWithTag("home_own_pin:playlist:PL9", useUnmergedTree = true).performClick()
        assertEquals(Route.PlaylistPage("PL9", "Made-up pinned list"), navigated.last())
    }

    @Test fun newFromYourArtists() {
        var clock = System.currentTimeMillis() - 4 * day
        var page = ArtistPage("UC1", "Made-up Artist 1", null, null, null, listOf(Shelf("Albums", items = listOf(AlbumItem("old", "Made-up old", "Album • 2019", null)))), null, null)
        val releases = NewReleases(File(tmp.root, "radar.json"), { page }, pageGapMs = 0, now = { clock })
        val artists = listOf(NewReleases.Artist("UC1", "Made-up Artist 1"))
        runBlocking {
            releases.refresh(artists)
            clock += 4 * day
            page = page.copy(shelves = listOf(Shelf("Singles", items = listOf(AlbumItem("new", "Made-up new single", "Single • 2026", null), AlbumItem("old", "Made-up old", "Album • 2019", null)))))
            releases.refresh(artists)
        }
        home(settings(HomeSectionConfig(HomeSections.NEW_RELEASES, "New from your artists")), extras = HomeExtras(newReleases = releases))
        rule.waitUntil(3_000) { exists("home_new_releases") }
        rule.onNodeWithText("Made-up new single").performClick()
        assertEquals(Route.Album("new", "Made-up new single"), navigated.last())
    }

    @Test fun theHolidayCardsOpenTheirMixes() {
        val december = LocalDate.of(2026, 12, 12)
        rule.setContent {
            PrismDesktopTheme { HolidaySection("Holiday music", HomeExtras.None, { navigated += it }, today = december) }
        }
        rule.waitForIdle()
        val mix = HolidayMixes.on(december).first()
        assertTrue(exists("home_holiday"))
        rule.onNodeWithTag("home_holiday_${mix.key}", useUnmergedTree = true).performClick()
        assertEquals(mix.id, (navigated.last() as Route.Mix).id)
    }

    // ------------------------------------------------------------------ Customize Home → Picture

    private fun SettingsRepository.readsBack(ok: (AppSettings) -> Boolean) = runBlocking { withTimeout(5_000) { flow.first(ok) } }

    private fun customizeHome(repo: SettingsRepository) {
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = false) { SettingsScreen(repo, SettingsPage.HOME_LIBRARY, {}) }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Customize Home").performScrollTo().performClick()
        rule.waitForIdle()
    }

    private fun pickOption(label: String) {
        rule.onNode(hasTestTag(SettingsTags.SHEET_OPTION) and hasText(label)).performClick()
        rule.waitForIdle()
    }

    @Test fun aDesignForTheHeader() {
        val repo = TestSettings.fresh()
        repo.setHomeHeader(HomeHeader.PICTURE)
        repo.readsBack { it.home.header == HomeHeader.PICTURE }
        customizeHome(repo)
        rule.onNodeWithTag("home_header_picture_row", useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
        val design = Backdrop.entries.first { (it.group == com.prism.music.ui.theme.BackdropGroup.COLOR || it.group == com.prism.music.ui.theme.BackdropGroup.DESIGNS) && it.offeredOn(com.prism.music.data.looks.Seasons.today()) && it.name != repo.current.home.headerPicture }
        pickOption(design.label)
        assertEquals(design.name, repo.readsBack { it.home.headerPicture == design.name }.home.headerPicture)
    }

    @Test fun aPhotoForTheHeaderIsKeptScaledInTheDataFolder() {
        val big = File(tmp.root, "made-up-photo.png").apply {
            val surface = Surface.makeRasterN32Premul(3200, 2000)
            surface.canvas.clear(0xFF3366AA.toInt())
            writeBytes(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)!!.bytes)
        }
        val keptIn = tmp.newFolder("backdrops")
        val before = HeaderPicturePicker.pick to HeaderPicturePicker.dir
        HeaderPicturePicker.pick = { big }
        HeaderPicturePicker.dir = { keptIn }
        try {
            val repo = TestSettings.fresh()
            repo.setHomeHeader(HomeHeader.PICTURE)
            repo.readsBack { it.home.header == HomeHeader.PICTURE }
            customizeHome(repo)
            rule.onNodeWithTag("home_header_picture_row", useUnmergedTree = true).performScrollTo().performClick()
            rule.waitForIdle()
            pickOption("Your photo")
            val stored = repo.readsBack { Backdrop.parse(it.home.headerPicture).first == Backdrop.PHOTO }.home.headerPicture
            val file = File(Backdrop.parse(stored).second!!)
            assertEquals(keptIn, file.parentFile)
            assertTrue(file.name.startsWith(HeaderPicturePicker.NAME + "-"))
            val image = org.jetbrains.skia.Image.makeFromEncoded(file.readBytes())
            assertEquals("scaled to 1600 on its longer side", 1600, image.width)
        } finally {
            HeaderPicturePicker.pick = before.first
            HeaderPicturePicker.dir = before.second
        }
    }
}
