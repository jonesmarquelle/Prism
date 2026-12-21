package desktop.ui.shared

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.ui.components.LocalFrosted
import com.prism.music.ui.components.LocalPageBackdrop
import com.prism.music.ui.components.PageBackdrop
import com.prism.music.ui.theme.Backdrop
import com.prism.music.ui.theme.BackdropLayer
import com.prism.music.ui.theme.BackdropScreen
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalHazeState
import com.prism.music.ui.theme.LocalIsDark
import com.prism.music.ui.theme.ambientFrostShown
import com.prism.music.ui.theme.glassSamplesThePage
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import com.prism.music.ui.theme.ThemeColors
import com.prism.music.ui.theme.drawSolid
import com.prism.music.ui.theme.solidIsDark
import com.prism.music.ui.theme.solidScheme
import desktop.ui.state.Route
import desktop.ui.theme.LocalPrismDesktopColors
import desktop.ui.theme.LocalPrismIsDark
import desktop.ui.theme.desktopColorsOf

/**
 * Which of the phone's screens a desktop page is, for its background (the phone's MainActivity wraps each route in
 * `ScreenBackdrop(BackdropScreen.X)`): Home and its mixes' list; Search, Explore and moods; Library; Replay; Settings
 * and the pages it opens. Album, artist, playlist and mix pages draw their own page colors there, so none here.
 */
fun backdropScreenOf(route: Route): BackdropScreen? = when (route) {
    Route.Home -> BackdropScreen.HOME
    is Route.Search, Route.Explore, is Route.Mood -> BackdropScreen.SEARCH
    Route.Library, Route.Uploads, Route.Podcasts, is Route.Podcast, is Route.SmartPlaylist, is Route.TagPage, Route.Blend, is Route.BlendDetail,
    Route.Downloads, Route.LocalFiles -> BackdropScreen.LIBRARY
    Route.Replay -> BackdropScreen.REPLAY
    is Route.Settings, Route.About, Route.SignIn, Route.Guide -> BackdropScreen.SETTINGS
    else -> null
}

/** The theme a window is drawn in (its colors and the accent's seed): a solid page's colors are made from it. */
class DesktopThemeParts(val theme: ThemeColors, val seed: Color)

/** Provided by desktop.ui.theme.PrismDesktopTheme. */
val LocalDesktopThemeParts = staticCompositionLocalOf<DesktopThemeParts?> { null }

/** Tags for tests: the layer a page's background is drawn in, by what it is. */
object PageBackgroundTags {
    fun of(screen: BackdropScreen, style: Backdrop) = "page_background_${screen.name.lowercase()}_${style.name.lowercase()}"
    /** The Ambient frost (the default background, Frosted pages on). */
    fun ambient(screen: BackdropScreen) = "page_background_${screen.name.lowercase()}_ambient_frost"
}

/**
 * [screen]'s background (Settings → Theme & colors → Screen backgrounds) behind [content], drawn by the phone's own code
 * (ui/theme/Backdrops.kt: BackdropLayer and the solid fill) by the phone's rules (ScreenBackdrop):
 * - a design or a photo, under the wash its Softness sets ([com.prism.music.data.prefs.AppSettings.backdropDim]), moving
 *   only with Gentle motion on and Reduce motion off; Performance mode's settings (the shared flow's `effective()`) keep
 *   only photos and solid colors and stop the motion;
 * - a solid color: that color flat, the page's text, lines and accent made to read on it whatever the theme;
 * - the default (Ambient): the frost from what's playing ([DesktopAmbientFrost]) where the phone shows it (Frosted pages
 *   on, and not Pure black in dark mode: [ambientFrostShown]); otherwise nothing is drawn and the window's own light shows.
 * Over a background the page's panels go see-through ([LocalFrosted]), and the drawn layer is what glass copies
 * ([LocalHazeState]): the floating sidebar and the player bar frost it as the phone's bars frost its page. A moving background holds still while the window
 * is minimized ([com.prism.music.ui.components.LocalHiddenByPlayer], provided by desktop.app.Main); hidden to the tray, the
 * window isn't drawn at all. The tree is the same whatever is picked, so a page keeps its place when its background
 * changes. Needs the shared drawing's container ([SharedDrawing]).
 */
@Composable
fun DesktopScreenBackdrop(screen: BackdropScreen?, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    val s = LocalAppSettings.current
    val (style, photo) = Backdrop.parse(screen?.let { s.backdrops[it.name] })
    val solid = if (style == Backdrop.COLOR) Backdrop.solidColor(photo) else null
    val motion = s.backdropMotion && !s.reduceMotion
    val frost = screen != null && style == Backdrop.DEFAULT && ambientFrostShown(s, LocalIsDark.current)
    val drawn = screen != null && (style != Backdrop.DEFAULT || frost)
    val density = LocalDensity.current
    var height by remember { mutableStateOf(0.dp) }
    val draw: @Composable (Modifier) -> Unit = { m ->
        when {
            solid != null -> Box(m.fillMaxSize().drawBehind { drawSolid(solid) })
            style != Backdrop.DEFAULT -> BackdropLayer(style, photo, s.backdropDim, motion, m)
            frost -> DesktopAmbientFrost(m)
        }
    }
    val page = remember(style, photo, drawn, height, s.backdropDim, motion) { if (drawn) PageBackdrop(height, draw) else null }
    // Glass copies the background layer only (never the page over it, so a bar can't read the rows through it), and only
    // where glass is on: with it off (Performance mode) nothing is copied.
    val haze = remember { HazeState() }
    val glass = drawn && glassSamplesThePage(android.os.Build.VERSION.SDK_INT, s.liquidGlass, s.frostedGlass)
    Box(modifier.fillMaxSize().onSizeChanged { height = with(density) { it.height.toDp() } }) {
        if (drawn && screen != null) {
            val tag = Modifier.fillMaxSize().testTag(if (frost) PageBackgroundTags.ambient(screen) else PageBackgroundTags.of(screen, style))
            // The frost only changes with the song: kept as a layer, as the phone keeps it (#355).
            val layer = if (frost) tag.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen } else tag
            draw(if (glass) layer.hazeSource(haze) else layer)
        }
        CompositionLocalProvider(LocalFrosted provides drawn, LocalPageBackdrop provides page, LocalHazeState provides haze.takeIf { glass }) {
            SolidPageInk(solid, content)
        }
    }
}

/**
 * [content] as drawn on a page of one flat [solid] color (null: as it is): the phone's [solidScheme] for the shared
 * drawing, and the desktop's own colors made from it, so the desktop's pages read on that color too (the phone's
 * SolidInk, which only reaches MaterialTheme). The same tree either way.
 */
@Composable
private fun SolidPageInk(solid: Color?, content: @Composable () -> Unit) {
    val parts = LocalDesktopThemeParts.current
    val base = MaterialTheme.colorScheme
    val baseColors = LocalPrismDesktopColors.current
    val minRatio = LocalAppSettings.current.contrast.minRatio
    val onSolid = remember(solid, parts, base, minRatio) {
        if (solid == null) null else {
            val scheme = solidScheme(base, solid, minRatio)
            val dark = solidIsDark(solid)
            val colors = parts?.let { p ->
                val t = p.theme
                desktopColorsOf(ThemeColors(scheme, t.whiteAccent, t.light, t.white, dark, t.contrast, null), p.seed)
            } ?: baseColors.copy(material = scheme)
            colors to dark
        }
    }
    val colors = onSolid?.first ?: baseColors
    val dark = onSolid?.second ?: LocalIsDark.current
    val prismDark = onSolid?.second ?: LocalPrismIsDark.current
    MaterialTheme(colorScheme = colors.material) {
        CompositionLocalProvider(
            LocalPrismDesktopColors provides colors,
            LocalIsDark provides dark,
            LocalPrismIsDark provides prismDark,
            LocalContentColor provides if (onSolid != null) colors.material.onBackground else LocalContentColor.current,
            content = content,
        )
    }
}
