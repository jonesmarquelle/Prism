package desktop.ui.gaps

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.unit.Density
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.MoodItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeHeader
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.SectionStyle
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.components.SHEET_DIALOG_TAG
import com.prism.music.ui.theme.Backdrop
import desktop.data.Played
import desktop.data.RecentSearches
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.foryou.HomeExtras
import desktop.foryou.NewReleases
import desktop.player.PlayerState
import desktop.test.TestSettings
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.homelib.FakeListening
import desktop.ui.homelib.FakeSource
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.player.PlayerTestKit
import desktop.ui.player.SleepTimerActions
import desktop.ui.player.SleepTimerDialog
import desktop.ui.screens.HomeScreen
import desktop.ui.screens.SearchScreen
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsScreen
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import javax.imageio.ImageIO

/**
 * Pictures of what desktop/gaps-ui added, light and dark, into `desktop/build/shots/gaps-ui/` for judging by eye: the
 * sleep timer (its dialog, the player bar's and the full player's time left), Search's recent searches, Home's newer
 * sections and the header picture. Made-up songs; covers are Prism's placeholders (nothing is fetched).
 */
class GapsUiShotsTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()

    private val dir = File(System.getProperty("prism.shots") ?: "build/shots/gaps-ui").apply { mkdirs() }
    private val day = 86_400_000L

    private fun base(dark: Boolean) = AppSettings().copy(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)
    private fun mode(dark: Boolean) = if (dark) "dark" else "light"

    private fun shot(name: String, s: AppSettings, width: Int = 1400, height: Int = 860, content: @Composable () -> Unit): File {
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
            CompositionLocalProvider(LocalDesktopImageLoader provides PlayerTestKit.imageLoader()) {
                PrismDesktopTheme(settings = s, systemDark = s.themeMode == ThemeMode.DARK) {
                    Box(Modifier.fillMaxSize().background(PrismDesktopTheme.colors.material.background)) { content() }
                }
            }
        }
        return try {
            var t = 0L
            var img = scene.render(0)
            while (t < 1_500) { Thread.sleep(10); t += 50; img.close(); img = scene.render(t * 1_000_000L) }
            val file = File(dir, "$name.png")
            file.writeBytes(img.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            img.close()
            assertTrue(file.length() > 5_000)
            file
        } finally {
            scene.close()
        }
    }

    // ------------------------------------------------------------------ the sleep timer

    private val now = System.currentTimeMillis()
    private val songs = listOf(PlayerTestKit.songA, PlayerTestKit.songB)

    private fun playing(sleep: PlayerState.() -> PlayerState) = FakePlayer().apply {
        clock = { now }
        playQueue(songs, 0)
        setVolume(0f)
    }.also { p -> sleep(p.state.value).let { if (it.sleepEndOfSong) p.setSleepEndOfSong(true) else if (it.sleepAtMs > 0) p.setSleepTimer(((it.sleepAtMs - now) / 60_000).toInt()) } }

    @Test fun theSleepTimer() {
        listOf(false, true).forEach { dark ->
            val m = mode(dark)
            val off = FakePlayer().apply { clock = { now }; playQueue(songs, 0) }
            shot("sleep-dialog-$m", base(dark), width = 900, height = 760) {
                SleepTimerDialog(off.state.value, SleepTimerActions.of(off), onDismiss = {})
            }
            val running = playing { copy(sleepAtMs = now + 25 * 60_000L) }
            shot("sleep-dialog-running-$m", base(dark), width = 900, height = 760) {
                SleepTimerDialog(running.state.value, SleepTimerActions.of(running), onDismiss = {})
            }
            shot("sleep-player-bar-$m", base(dark)) {
                PrismDesktopShell(player = running, searchSource = SearchSource { SearchSections() })
            }
            val songEnd = playing { copy(sleepEndOfSong = true) }
            shot("sleep-full-player-song-end-$m", base(dark)) {
                PrismDesktopShell(player = songEnd, searchSource = SearchSource { SearchSections() }, initialFullPlayerOpen = true)
            }
        }
    }

    // ------------------------------------------------------------------ recent searches

    @Test fun recentSearches() {
        val r = RecentSearches.inMemory().apply {
            listOf("made-up synth", "quiet lantern", "paper harbor live", "lumen bay", "made-up jazz trio", "late drive acoustic", "northern line").forEach(::add)
        }
        val source = SearchSource { SearchSections() }
        listOf(false, true).forEach { dark ->
            shot("search-recent-${mode(dark)}", base(dark)) {
                SearchScreen(query = "", searchSource = source, onPlaySongs = { _, _ -> }, recentSearches = r)
            }
        }
    }

    // ------------------------------------------------------------------ Home's newer sections

    private val mine = (1..10).map {
        song(it, artist = listOf("Lumen Bay", "Rue Laurel", "Night Static")[it % 3], artistId = "UC${it % 3}", album = it % 5,
            title = listOf("Glass Hours", "Late Drive", "Tidewater", "Paper Moon", "Static Bloom")[it % 5] + " $it")
    }
    private val listening = object : desktop.data.ListeningData by FakeListening(
        plays = mine.flatMap { s -> (1..(3 + s.id.last().digitToInt() % 4)).map { k -> Played(s, now - k * day, 1) } } +
            mine.take(4).map { Played(it, now - 365 * day, 1) },
        liked = mine, genres = mine.associate { it.id to listOf("Made-up Pop", "Made-up Jazz", "Made-up Folk")[it.id.last().digitToInt() % 3] },
    ) {
        override suspend fun likedSince(since: Long): List<Song> = mine.take(6)
    }

    private fun releases(): NewReleases {
        var clock = now - 4 * day
        var page = ArtistPage("UC1", "Lumen Bay", null, null, null, listOf(Shelf("Albums", items = listOf(AlbumItem("old", "Made-up old", "Album • 2019", null)))), null, null)
        val r = NewReleases(File(tmp.root, "radar.json"), { page }, pageGapMs = 0, now = { clock })
        val artists = listOf(NewReleases.Artist("UC1", "Lumen Bay"))
        runBlocking {
            r.refresh(artists)
            clock += 4 * day
            page = page.copy(shelves = listOf(Shelf("Singles", items = listOf(
                AlbumItem("new1", "Made-up Glow", "Single • 2026", null),
                AlbumItem("new2", "Harbor Lights", "Album • 2026", null),
                AlbumItem("new3", "Made-up Tides EP", "EP • 2026", null),
                AlbumItem("old", "Made-up old", "Album • 2019", null),
            ))))
            r.refresh(artists)
        }
        return r
    }

    private val source = FakeSource(
        moods = listOf(Shelf("Moods", items = listOf(
            MoodItem("FEm1", "Made-up Calm", "p1", 0xFF336699), MoodItem("FEm2", "Made-up Focus", "p2", 0xFF884466),
            MoodItem("FEm3", "Made-up Party", "p3", 0xFFAA7722), MoodItem("FEm4", "Made-up Sleep", "p4", 0xFF446655),
        ))),
        onAlbum = { id -> CollectionPage(id, CollectionKind.ALBUM, "Made-up album", "", thumbnail = null, songs = mine.take(6)) },
        onPlaylist = { id -> CollectionPage(id, CollectionKind.PLAYLIST, "Made-up list", "", thumbnail = null, songs = mine.drop(3)) },
    )

    private fun homeSettings(dark: Boolean, vararg sections: HomeSectionConfig, edit: AppSettings.() -> AppSettings = { this }) = base(dark).let { s ->
        s.copy(home = s.home.copy(layout = sections.toList(), customizeButton = false), autoAddSections = false).edit()
    }

    private fun home(name: String, s: AppSettings, extras: HomeExtras = HomeExtras.None, height: Int = 1100) = shot(name, s, height = height) {
        HomeScreen(musicSource = source, onPlaySongs = { _, _ -> }, onNavigate = {}, listening = listening, extras = extras, nowPlaying = mine[2])
    }

    @Test fun homeSections() {
        val extras = HomeExtras(newReleases = releases())
        listOf(false, true).forEach { dark ->
            val m = mode(dark)
            home("home-yours-$m", homeSettings(dark,
                HomeSectionConfig(HomeSections.ON_REPEAT, "On repeat"),
                HomeSectionConfig(HomeSections.NEW_RELEASES, "New from your artists"),
                HomeSectionConfig(HomeSections.SEASONAL, "Holiday music"),
                HomeSectionConfig(HomeSections.GENRES, "Your top genres"),
            ), extras)
            home("home-more-$m", homeSettings(dark,
                HomeSectionConfig(HomeSections.ON_THIS_DAY, "On this day"),
                HomeSectionConfig(HomeSections.MOODS, "Moods & genres"),
                HomeSectionConfig(HomeSections.LIKED_MONTH, "Liked this month"),
                HomeSectionConfig(HomeSections.pinKey("album", "MPREb_9"), "Made-up pinned album"),
                HomeSectionConfig(HomeSections.pinKey("playlist", "PL9"), "Made-up pinned list", tile = true),
            ))
            home("home-header-design-$m", homeSettings(dark,
                HomeSectionConfig(HomeSections.GREETING, HomeSections.TILES_TITLE, style = SectionStyle.HERO),
                HomeSectionConfig(HomeSections.ON_REPEAT, "On repeat"),
            ) { copy(home = home.copy(header = HomeHeader.PICTURE, headerPicture = Backdrop.entries.first { it.group == com.prism.music.ui.theme.BackdropGroup.DESIGNS }.name)) }, height = 820)
        }
    }

    // ------------------------------------------------------------------ Customize Home → Picture

    @Test fun theHeaderPicturePicker() {
        val repo = TestSettings.fresh()
        repo.setHomeHeader(HomeHeader.PICTURE)
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s, systemDark = false) { SettingsScreen(repo, SettingsPage.HOME_LIBRARY, {}) }
        }
        rule.waitForIdle()
        rule.onNodeWithText("Customize Home").performScrollTo().performClick()
        rule.waitForIdle()
        rule.onNodeWithTag(SHEET_DIALOG_TAG).captureToImage().toAwtImage().let { ImageIO.write(it, "png", File(dir, "customize-home-picture-row-light.png")) }
        rule.onNodeWithTag("home_header_picture_row", useUnmergedTree = true).performScrollTo().performClick()
        rule.waitForIdle()
        val sheets = rule.onAllNodes(hasTestTag(SHEET_DIALOG_TAG)).fetchSemanticsNodes().size
        rule.onAllNodes(hasTestTag(SHEET_DIALOG_TAG))[sheets - 1].captureToImage().toAwtImage()
            .let { ImageIO.write(it, "png", File(dir, "customize-home-picture-choices-light.png")) }
        assertTrue(File(dir, "customize-home-picture-choices-light.png").length() > 5_000)
    }
}
