package desktop.ui.homelib

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.HomeHeader
import com.prism.music.data.prefs.HomeHeaderHeight
import com.prism.music.data.prefs.HomeSectionConfig
import com.prism.music.data.prefs.HomeSections
import com.prism.music.data.prefs.LibraryView
import com.prism.music.data.prefs.ListRows
import com.prism.music.data.prefs.SectionStyle
import com.prism.music.data.prefs.ThemeMode
import desktop.data.LibraryData
import desktop.ui.homelib.HomeLibKit.plays
import desktop.ui.homelib.HomeLibKit.song
import desktop.ui.screens.HomeScreen
import desktop.ui.screens.LibraryScreen
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pictures of Home and Library under Home & library's settings, light and dark, into `desktop/build/shots/homelib/`,
 * for judging by eye. Made-up songs; covers are Prism's placeholders (nothing is fetched).
 */
class HomeLibShotsTest {
    private val dir = File("build/shots/homelib").apply { mkdirs() }

    private fun shot(name: String, s: AppSettings, width: Int = 1200, height: Int = 820, content: @Composable () -> Unit): File {
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
            PrismDesktopTheme(settings = s, systemDark = s.themeMode == ThemeMode.DARK) {
                Box(Modifier.fillMaxSize().background(PrismDesktopTheme.colors.material.background)) { content() }
            }
        }
        return try {
            var t = 0L
            repeat(8) { scene.render(t); t += 16_000_000L }
            val bytes = scene.render(t).encodeToData(EncodedImageFormat.PNG)?.bytes ?: error("no PNG for $name")
            File(dir, "$name.png").apply { writeBytes(bytes) }
        } finally {
            scene.close()
        }
    }

    private val mine = (1..12).map { song(it, artist = listOf("Lumen Bay", "Rue Laurel", "Night Static")[it % 3], artistId = "UC$it", album = it % 6, title = listOf("Glass Hours", "Late Drive", "Tidewater", "Paper Moon", "Static Bloom", "Northern Line")[it % 6] + " $it") }
    private val listening = FakeListening(plays = plays(mine, 30), liked = mine.take(8))
    private val quickPicks = Shelf("Quick picks", items = mine.take(8).map(::SongItem))
    private val dial = Shelf("Speed dial", items = (1..14).map { AlbumItem("dial$it", "Made-up dial $it", "Album", null) })
    private val mixed = Shelf("Mixed for you", items = (1..6).map { PlaylistItem("mix$it", "Made-up mix $it", "Playlist", null) })
    private val layout = listOf(
        HomeSectionConfig(HomeSections.GREETING, HomeSections.TILES_TITLE, style = SectionStyle.HERO),
        HomeSectionConfig(HomeSections.SPEED_DIAL, "Speed dial", style = SectionStyle.GRID),
        HomeSectionConfig(HomeSections.QUICK_PICKS, "Quick picks", style = SectionStyle.LIST),
        HomeSectionConfig("yt:shelf:mixed for you", "Mixed for you"),
    )

    private fun home(name: String, s: AppSettings, height: Int = 820) = shot(name, s, height = height) {
        HomeScreen(
            musicSource = FakeSource(shelves = listOf(quickPicks, dial, mixed)), onPlaySongs = { _, _ -> }, onNavigate = {},
            listening = listening, accountName = "Made-up Listener", nowPlaying = mine[2],
        )
    }

    private fun base(dark: Boolean, edit: AppSettings.() -> AppSettings = { this }) =
        AppSettings().let { it.copy(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT, home = it.home.copy(layout = layout)) }.edit()

    private val library = LibraryData(
        playlists = listOf("Road Trip", "Late Night Synth", "Sunday Kitchen", "Rainy Window", "Gym Hour", "Focus").mapIndexed { i, t -> PlaylistItem("pl$i", t, "Playlist · ${10 + i * 3} songs", null) },
        albums = (1..6).map { AlbumItem("alb$it", "Made-up album $it", "Album · 2026", null) },
        artists = listOf(ArtistItem("ar1", "Lumen Bay", "Artist", null)),
        likedSongs = mine.take(10),
    )

    private fun library(name: String, s: AppSettings) = shot(name, s) {
        LibraryScreen(isLoggedIn = true, musicSource = FakeSource(library = library), onPlaySongs = { _, _ -> }, onNavigate = {}, onNewPlaylist = {}, listening = listening)
    }

    @Test
    fun rendersHomeAndLibraryUnderTheirSettings() {
        val files = listOf(
            home("home-greeting-dial3-light", base(false)),
            home("home-greeting-dial3-dark", base(true)),
            home("home-picture-tall-light", base(false) { copy(home = home.copy(header = HomeHeader.PICTURE, headerHeight = HomeHeaderHeight.TALL)) }),
            home("home-nowplaying-dark", base(true) { copy(home = home.copy(header = HomeHeader.NOW_PLAYING)) }),
            home("home-none-dial5-light", base(false) { copy(home = home.copy(header = HomeHeader.NONE, speedDialRows = 5)) }, height = 1100),
            home("home-dial6-dark", base(true) { copy(home = home.copy(header = HomeHeader.NONE, speedDialRows = 6, shortcuts = emptyList(), recentTiles = 0)) }, height = 1100),
            library("library-grid-light", base(false) { copy(library = library.copy(view = LibraryView.GRID)) }),
            library("library-grid-dark", base(true) { copy(library = library.copy(view = LibraryView.GRID)) }),
            library("library-list-light", base(false) { copy(library = library.copy(view = LibraryView.LIST)) }),
            library("library-songs-lines-light", base(false) { copy(view = view.copy(listRows = ListRows.LINES), library = library.copy(startTab = "SONGS")) }),
            library("library-songs-lines-dark", base(true) { copy(view = view.copy(listRows = ListRows.LINES), library = library.copy(startTab = "SONGS")) }),
            library("library-songs-alternating-dark", base(true) { copy(view = view.copy(listRows = ListRows.ALTERNATING), library = library.copy(startTab = "SONGS")) }),
        )
        files.forEach { assertTrue("${it.name} written", it.length() > 10_000) }
    }
}
