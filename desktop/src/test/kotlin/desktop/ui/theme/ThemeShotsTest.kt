package desktop.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.unit.Density
import com.prism.music.data.looks.BuiltInLooks
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.data.prefs.ThemeMode
import desktop.data.EmptyMusicSource
import desktop.data.MusicSource
import desktop.test.TestSettings
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Home and the full player drawn in Prism's default look, in dark mode, and in two of the phone's built-in Looks (Paper,
 * Neon), applied through the real settings. PNGs go to `desktop/build/shots/themes/` for a look by eye.
 */
class ThemeShotsTest {
    private val dir = File("build/shots/themes").apply { mkdirs() }

    private val home = object : MusicSource by EmptyMusicSource {
        override suspend fun home(forceRefresh: Boolean) = listOf(
            Shelf("Quick picks", items = FakePlayer.DemoSongs.take(4).map { SongItem(it) }),
            Shelf(
                "Albums for you",
                items = listOf(
                    AlbumItem("a1", "Glass Hours", "Album · Lumen Bay · 2026", null),
                    AlbumItem("a2", "Late Drive", "Album · Rue Laurel · 2025", null),
                    AlbumItem("a3", "Tidewater", "EP · Ivory Coastline · 2026", null),
                    AlbumItem("a4", "Paper Moons", "Album · Rue Laurel · 2024", null),
                ),
            ),
        )
    }

    /** The settings a built-in Look gives, put in place the way a pasted Look is (SettingsRepository.applyLook). */
    private fun settingsOf(lookId: String): AppSettings {
        val look = BuiltInLooks.of(lookId)!!
        val repo = TestSettings.fresh()
        runBlocking { repo.applyLook(look.values) }
        val mode = ThemeMode.valueOf(look.values.getValue("theme_mode").removePrefix("s:"))
        return runBlocking { withTimeout(5_000) { repo.flow.first { it.themeMode == mode } } }
    }

    private fun render(name: String, content: @Composable () -> Unit): Bitmap {
        val scene = ImageComposeScene(width = 1200, height = 760, density = Density(1f), content = content)
        try {
            scene.render(0L)
            // Long enough for the accent's fade (900 ms) and Home's shelves to settle.
            scene.render(500_000_000L)
            val image = scene.render(2_000_000_000L)
            File(dir, "$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            return Bitmap.makeFromImage(image)
        } finally {
            scene.close()
        }
    }

    @Test
    fun homeAndTheFullPlayerInFourLooks() {
        val looks = linkedMapOf(
            "default" to AppSettings().copy(themeMode = ThemeMode.LIGHT),
            "dark" to AppSettings().copy(themeMode = ThemeMode.DARK),
            "paper" to settingsOf("paper"),
            "neon" to settingsOf("neon"),
        )
        val search = SearchSource { SearchSections() }
        val homes = looks.mapValues { (name, s) ->
            val player = FakePlayer.withDemoQueue().apply { play() }
            render("home-$name") {
                PrismDesktopTheme(settings = s, systemDark = false) {
                    PrismDesktopShell(player = player, searchSource = search, musicSource = home, darkTheme = isDesktopDark(s, false))
                }
            }
        }
        // The full player draws the phone's player background: by default it comes from the cover, the same in every
        // Look (as on the phone), so these pictures use its "Theme" background, the one that follows the Look.
        val players = looks.mapValues { (name, look) ->
            val player = FakePlayer.withDemoQueue().apply { play() }
            val s = look.copy(player = look.player.copy(background = PlayerBackground.THEME))
            render("player-$name") {
                PrismDesktopTheme(settings = s, systemDark = false) {
                    PrismDesktopShell(player = player, searchSource = search, initialFullPlayerOpen = true, darkTheme = isDesktopDark(s, false))
                }
            }
        }
        // Each Look draws differently: the page (top right of the window) and the play button differ between all four.
        val page = homes.mapValues { it.value.getColor(1100, 200) }
        assertEquals("four different pages: $page", 4, page.values.toSet().size)
        val play = homes.mapValues { it.value.getColor(600, 706) }
        assertEquals("four different play buttons: $play", 4, play.values.toSet().size)
        assertNotEquals(players.getValue("default").getColor(600, 40), players.getValue("neon").getColor(600, 40))
        (homes.keys.map { "home-$it" } + players.keys.map { "player-$it" }).forEach {
            assertTrue("$it.png written", File(dir, "$it.png").length() > 1000)
        }
    }
}
