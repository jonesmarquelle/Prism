package desktop.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import desktop.ui.debug.FakePlayer
import desktop.ui.mini.MINI_PLAYER_HEIGHT_DP
import desktop.ui.mini.MINI_PLAYER_WIDTH_DP
import desktop.ui.mini.MiniPlayerContent
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Renders the desktop shell views to PNGs under `desktop/build/shots/` for visual verification. */
class DesktopShotsTest {
    private val shotsDir = File("build/shots").apply { mkdirs() }

    private fun renderPng(
        fileName: String,
        width: Int,
        height: Int,
        content: @Composable () -> Unit,
    ): File {
        val scene = ImageComposeScene(width = width, height = height, density = Density(1f), content = content)
        return try {
            // Render two frames so LaunchedEffects settle
            scene.render(0L)
            val image = scene.render(16_000_000L)
            val bytes = image.encodeToData(EncodedImageFormat.PNG)?.bytes
                ?: error("Failed to encode PNG for $fileName")
            File(shotsDir, fileName).apply { writeBytes(bytes) }
        } finally {
            scene.close()
        }
    }

    @Test
    fun capturesDesktopShellScreenshots() {
        val player = FakePlayer.withDemoQueue().apply { play() }
        val sampleSearch = SearchSource {
            SearchSections(
                songs = FakePlayer.DemoSongs,
                albums = listOf(
                    AlbumItem("a1", "Glass Hours", "Album · Lumen Bay · 2026", null),
                    AlbumItem("a2", "Late Drive", "Album · Rue Laurel · 2025", null),
                    AlbumItem("a3", "Tidewater", "EP · Ivory Coastline · 2026", null),
                ),
                artists = listOf(
                    ArtistItem("ar1", "Lumen Bay", "Artist", null),
                    ArtistItem("ar2", "Rue Laurel", "Artist", null),
                    ArtistItem("ar3", "Night Static", "Artist", null),
                ),
                playlists = listOf(
                    PlaylistItem("p1", "Late Night Synth", "Playlist · Prism", null),
                    PlaylistItem("p2", "Sunday Kitchen", "Playlist · Prism", null),
                ),
            )
        }

        val homeLight = renderPng("home-light.png", 1200, 760) {
            PrismDesktopTheme(darkTheme = false) {
                PrismDesktopShell(player = player, searchSource = sampleSearch)
            }
        }
        val homeDark = renderPng("home-dark.png", 1200, 760) {
            PrismDesktopTheme(darkTheme = true) {
                PrismDesktopShell(player = player, searchSource = sampleSearch, darkTheme = true)
            }
        }
        val searchShot = renderPng("search.png", 1200, 760) {
            PrismDesktopTheme(darkTheme = false) {
                PrismDesktopShell(
                    player = player,
                    searchSource = sampleSearch,
                    navigator = DesktopNavigator(Route.Search("Neon Harbor")),
                )
            }
        }
        val fullPlayer = renderPng("full-player.png", 1200, 760) {
            PrismDesktopTheme(darkTheme = false) {
                PrismDesktopShell(
                    player = player,
                    searchSource = sampleSearch,
                    initialFullPlayerOpen = true,
                )
            }
        }
        val miniPlayer = renderPng("mini-player.png", MINI_PLAYER_WIDTH_DP, MINI_PLAYER_HEIGHT_DP) {
            PrismDesktopTheme(darkTheme = false) {
                MiniPlayerContent(
                    state = player.state.value,
                    liked = true,
                    onPrevious = {},
                    onTogglePlay = {},
                    onNext = {},
                    onToggleLike = {},
                    onClose = {},
                )
            }
        }

        val about = renderPng("about.png", 1200, 900) {
            PrismDesktopTheme(darkTheme = false) {
                PrismDesktopShell(player = player, searchSource = sampleSearch, navigator = DesktopNavigator(Route.About))
            }
        }

        listOf(homeLight, homeDark, searchShot, fullPlayer, miniPlayer, about).forEach { file ->
            assertTrue("Expected non-empty screenshot ${file.path}", file.isFile && file.length() > 1000)
        }
    }
}
