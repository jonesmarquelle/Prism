package desktop.ui.chrome

import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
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
import com.prism.music.data.prefs.TabTint
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.theme.IconPack
import desktop.ui.PrismDesktopShell
import desktop.ui.debug.FakePlayer
import desktop.ui.state.DesktopNavigator
import desktop.ui.state.Route
import desktop.ui.state.SearchSections
import desktop.ui.state.SearchSource
import desktop.ui.theme.PrismDesktopTheme
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Pictures of the window with Sidebar & player bar's settings, to judge by eye: build/proofs/sidebar/<what it shows>.png
 * (the defaults in light and dark, each style, and some combinations).
 */
class SidebarProofsTest {
    private val dir = File("build/proofs/sidebar").apply { mkdirs() }
    private val light = AppSettings().copy(themeMode = ThemeMode.LIGHT)
    private val dark = AppSettings().copy(themeMode = ThemeMode.DARK)

    private fun shot(name: String, s: AppSettings, route: Route = Route.Home, artwork: Color? = null, pack: IconPack? = null) {
        ChromeIcons.packOverride = pack
        val player = FakePlayer.withDemoQueue().apply { play() }
        val scene = ImageComposeScene(width = 1200, height = 760, density = Density(1f)) {
            PrismDesktopTheme(settings = s, artworkColor = artwork, systemDark = s.themeMode == ThemeMode.DARK) {
                PrismDesktopShell(
                    player = player, searchSource = SearchSource { SearchSections() },
                    navigator = remember { DesktopNavigator(route) }, darkTheme = s.themeMode == ThemeMode.DARK,
                )
            }
        }
        try {
            scene.render(0L)
            val bytes = scene.render(16_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes
            File(dir, "$name.png").writeBytes(bytes)
        } finally {
            scene.close()
            ChromeIcons.packOverride = null
        }
    }

    @Test
    fun rendersSidebarAndPlayerBarPictures() {
        // Defaults (a new install: none of these is among the new-install defaults).
        shot("defaults-light", light)
        shot("defaults-dark", dark)
        // Sidebar styles.
        shot("sidebar-docked-light", light.copy(navStyle = NavBarStyle.DOCKED))
        shot("sidebar-docked-dark", dark.copy(navStyle = NavBarStyle.DOCKED))
        shot("sidebar-minimal-light", light.copy(navStyle = NavBarStyle.MINIMAL))
        shot("sidebar-minimal-dark-accent-icon", dark.copy(navStyle = NavBarStyle.MINIMAL, shapes = dark.shapes.copy(tabTint = TabTint.ACCENT)))
        // Labels.
        shot("labels-never-rail", light.copy(navLabels = NavLabels.NEVER), route = Route.Library)
        shot("labels-selected-rail-dark", dark.copy(navLabels = NavLabels.SELECTED), route = Route.Library)
        shot("labels-words-only", light.copy(navLabels = NavLabels.WORDS))
        // Size.
        shot("size-compact", light.copy(navBarSize = NavBarSize.COMPACT))
        shot("size-tall-docked", light.copy(navBarSize = NavBarSize.TALL, navStyle = NavBarStyle.DOCKED))
        // Fill and tint, icon color, mark.
        shot("fill-solid-accent-tint-dark", dark.copy(navBarFill = NavBarFill.SOLID, view = dark.view.copy(navBarTint = NavBarTint.ACCENT)))
        shot("fill-see-through-docked-light", light.copy(navBarFill = NavBarFill.LIGHT, navStyle = NavBarStyle.DOCKED))
        shot("icon-color-light-spectrum", light.copy(shapes = light.shapes.copy(tabTint = TabTint.LIGHT)))
        shot("icon-color-accent-mark-hidden-dark", dark.copy(shapes = dark.shapes.copy(tabTint = TabTint.ACCENT, tabLineHidden = true)))
        // Items, order, names, start page.
        shot(
            "items-reordered-renamed-liked-settings",
            light.copy(
                navTabs = listOf(NavTab.LIBRARY, NavTab.LIKED, NavTab.HOME, NavTab.SETTINGS),
                tabNames = mapOf(NavTab.LIBRARY to "My music", NavTab.HOME to "Start"),
            ),
            route = Route.Library,
        )
        // Player bar styles and parts.
        shot("bar-slim-light", light.copy(miniPlayerStyle = MiniPlayerStyle.SLIM))
        shot("bar-slim-dark", dark.copy(miniPlayerStyle = MiniPlayerStyle.SLIM))
        shot("bar-pill-light", light.copy(miniPlayerStyle = MiniPlayerStyle.PILL))
        shot("bar-pill-dark", dark.copy(miniPlayerStyle = MiniPlayerStyle.PILL))
        shot("bar-fill-progress-accent", light.copy(miniProgress = MiniProgress.FILL, view = light.view.copy(miniProgressColor = ScrubberColor.ACCENT)))
        shot("bar-fill-progress-spectrum-dark", dark.copy(miniProgress = MiniProgress.FILL, view = dark.view.copy(miniFillStrength = 0.4f)))
        shot("bar-no-progress-large-cover", light.copy(miniProgress = MiniProgress.NONE, view = light.view.copy(miniLargeCover = true)))
        shot(
            "bar-cover-tint-cover-progress-dark",
            dark.copy(view = dark.view.copy(miniCoverColor = true, miniProgressColor = ScrubberColor.COVER, miniFillStrength = 0.3f)),
            artwork = Color(0xFF2E6FD8),
        )
        shot("bar-prev-on-play-off-plain-progress", light.copy(miniPrevButton = true, view = light.view.copy(miniPlayButton = false, miniProgressColor = ScrubberColor.WHITE)))
        // Joined.
        shot("joined-light", light.copy(miniPlayerJoined = true))
        shot("joined-dark-accent-tint", dark.copy(miniPlayerJoined = true, view = dark.view.copy(navBarTint = NavBarTint.ACCENT)))
        shot("joined-minimal-pill-dark", dark.copy(miniPlayerJoined = true, navStyle = NavBarStyle.MINIMAL, miniPlayerStyle = MiniPlayerStyle.PILL))
        // Icon pack.
        shot("icons-classic-light", light.copy(miniPrevButton = true), pack = IconPack.CLASSIC)
        shot("icons-classic-dark-docked", dark.copy(navStyle = NavBarStyle.DOCKED), pack = IconPack.CLASSIC)

        assertTrue((dir.listFiles()?.size ?: 0) >= 30)
    }
}
