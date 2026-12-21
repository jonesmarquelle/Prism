package desktop.ui.chrome

import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.MiniPlayerStyle
import com.prism.music.data.prefs.NavBarFill
import com.prism.music.data.prefs.NavBarSize
import com.prism.music.data.prefs.NavBarStyle
import com.prism.music.data.prefs.NavBarTint
import com.prism.music.data.prefs.NavLabels
import com.prism.music.data.prefs.NavTab
import com.prism.music.data.prefs.ScrubberColor
import com.prism.music.tr
import com.prism.music.ui.theme.ClassicIcons
import com.prism.music.ui.theme.IconPack
import com.prism.music.ui.theme.IconStyle
import desktop.ui.signin.SignInIcons
import desktop.ui.state.Route
import desktop.ui.theme.PrismIcons

/*
 * The phone's "Tabs & mini player" settings as the window draws them (Settings → Sidebar & player bar): the tab bar is
 * the sidebar, the mini player is the player bar. What each value means for a window is worked out here, apart from the
 * drawing (WindowChrome.kt), so it can be checked without drawing.
 */

/** The playlist id of Liked songs (YouTube Music's own "LM"). */
const val LIKED_PLAYLIST_ID = "LM"

/**
 * The page a sidebar item opens, or null for a tab the desktop has no page for yet (Local files, Downloads, Podcasts:
 * kept in the list for the phone, left out of the sidebar). The phone's Search tab is search and browsing together,
 * which on the desktop is Explore (the search box sits at the top of the sidebar).
 */
fun routeOf(tab: NavTab): Route? = when (tab) {
    NavTab.HOME -> Route.Home
    NavTab.SEARCH -> Route.Explore
    NavTab.LIBRARY -> Route.Library
    NavTab.REPLAY -> Route.Replay
    NavTab.SETTINGS -> Route.Settings()
    NavTab.LIKED -> Route.PlaylistPage(LIKED_PLAYLIST_ID, tr(R.string.liked_songs))
    NavTab.PODCASTS -> Route.Podcasts
    NavTab.LOCAL, NavTab.DOWNLOADS -> null
}

/** A tab's name on the desktop when not renamed: the phone's, but Search is the Explore page here. */
fun desktopTabLabel(tab: NavTab): String = if (tab == NavTab.SEARCH) tr(R.string.explore) else tab.label

/** A tab's name as shown: its own name ([AppSettings.tabNames]) or the desktop's. */
fun tabName(s: AppSettings, tab: NavTab): String = s.tabNames[tab]?.takeIf { it.isNotBlank() } ?: desktopTabLabel(tab)

/** The sidebar's items, in the picked order ([AppSettings.navTabs]), those with a desktop page; Home if none has. */
fun sidebarTabs(s: AppSettings): List<NavTab> = s.navTabs.filter { routeOf(it) != null }.ifEmpty { listOf(NavTab.HOME) }

/** The page Prism opens on ([AppSettings.startTab]), as the phone picks it: the start tab if it is one of the items, else the first. */
fun startRoute(s: AppSettings): Route {
    val tabs = sidebarTabs(s)
    val tab = s.startTab.takeIf { it in tabs } ?: tabs.first()
    return routeOf(tab) ?: Route.Home
}

/** Whether [tab]'s item is the current one on [route]: the Explore item also stands for search results. */
fun isTabSelected(tab: NavTab, route: Route): Boolean = when (tab) {
    NavTab.HOME -> route is Route.Home
    NavTab.SEARCH -> route is Route.Explore || route is Route.Search
    NavTab.LIBRARY -> route is Route.Library || route is Route.Uploads || route is Route.Downloads || route is Route.LocalFiles
    NavTab.REPLAY -> route is Route.Replay
    NavTab.SETTINGS -> route is Route.Settings
    NavTab.LIKED -> route is Route.PlaylistPage && route.id == LIKED_PLAYLIST_ID
    NavTab.PODCASTS -> route is Route.Podcasts || route is Route.Podcast
    else -> false
}

/** The test tag of [tab]'s item (the first four as the sidebar always had them). */
fun tabTag(tab: NavTab): String = when (tab) {
    NavTab.SEARCH -> "nav_explore"
    else -> "nav_" + tab.name.lowercase()
}

/**
 * Icons only, a narrow rail: the Minimal style (the phone's small pill of icons), or labels set to Never or Selected
 * (Selected: only the current item's name, under its icon, as the phone's rail shows it).
 */
fun sidebarIsRail(s: AppSettings): Boolean =
    s.navStyle == NavBarStyle.MINIMAL || s.navLabels == NavLabels.NEVER || s.navLabels == NavLabels.SELECTED

/** The sidebar's measures for [size] (the phone's Compact, Standard and Tall bar). */
data class SidebarMetrics(val width: Dp, val railWidth: Dp, val itemPadding: Dp, val icon: Dp, val largeText: Boolean)

fun sidebarMetrics(size: NavBarSize): SidebarMetrics = when (size) {
    NavBarSize.COMPACT -> SidebarMetrics(width = 204.dp, railWidth = 64.dp, itemPadding = 6.dp, icon = 16.dp, largeText = false)
    NavBarSize.STANDARD -> SidebarMetrics(width = 232.dp, railWidth = 72.dp, itemPadding = 9.dp, icon = 18.dp, largeText = false)
    NavBarSize.TALL -> SidebarMetrics(width = 264.dp, railWidth = 84.dp, itemPadding = 12.dp, icon = 21.dp, largeText = true)
}

/** The sidebar's width as drawn: the rail's or the full sidebar's. */
fun sidebarWidth(s: AppSettings): Dp = sidebarMetrics(s.navBarSize).let { if (sidebarIsRail(s)) it.railWidth else it.width }

/**
 * The phone's tab bar fill (MainActivity.navBarFillColor, I184): [fill] Glass is unspecified (the glass as it is),
 * See-through a light wash, Solid the surface; [tint] Accent mixes the accent in.
 */
fun chromeFillColor(fill: NavBarFill, tint: NavBarTint, surface: Color, accent: Color, dark: Boolean): Color {
    if (tint == NavBarTint.USUAL) {
        return when (fill) {
            NavBarFill.GLASS -> Color.Unspecified
            NavBarFill.LIGHT -> surface.copy(alpha = if (dark) 0.28f else 0.34f)
            NavBarFill.SOLID -> surface
        }
    }
    val base = lerp(surface, accent, if (dark) 0.38f else 0.22f)
    return when (fill) {
        NavBarFill.GLASS -> base.copy(alpha = if (dark) 0.62f else 0.68f)
        NavBarFill.LIGHT -> base.copy(alpha = if (dark) 0.36f else 0.42f)
        NavBarFill.SOLID -> base
    }
}

/**
 * The sidebar and player bar as one piece (the phone's "Joined to the tab bar"). The phone joins them only on its
 * floating bar; a window joins them in every style (the sidebar runs down into the bar, no seam between them).
 */
fun chromeJoined(s: AppSettings): Boolean = s.miniPlayerJoined

/** The player bar's cover (the phone's miniArtSize, a little larger for a window): Card can take a larger one. */
fun barCoverSize(style: MiniPlayerStyle, largeCover: Boolean): Dp = when (style) {
    MiniPlayerStyle.CARD -> if (largeCover) 64.dp else 52.dp
    MiniPlayerStyle.SLIM -> 40.dp
    MiniPlayerStyle.PILL -> 44.dp
}

/** The player bar's height: Card the full bar, Slim and Pill a lower floating piece (their margins added by the bar). */
fun barHeight(style: MiniPlayerStyle, cardHeight: Dp): Dp = when (style) {
    MiniPlayerStyle.CARD -> cardHeight
    MiniPlayerStyle.SLIM -> 60.dp
    MiniPlayerStyle.PILL -> 60.dp
}

/** The bar's progress in [color] (the phone's miniProgressBrush, #231); [spectrum] is the split light, [cover] the playing cover's color. */
fun barProgressBrush(color: ScrubberColor, spectrum: List<Color>, ink: Color, accent: Color, cover: Color?, dark: Boolean): Brush = when (color) {
    ScrubberColor.SPECTRUM -> Brush.horizontalGradient(spectrum.ifEmpty { listOf(accent, accent) }.let { if (it.size < 2) it + it else it })
    ScrubberColor.WHITE -> SolidColor(ink)
    ScrubberColor.ACCENT -> SolidColor(accent)
    ScrubberColor.COVER -> SolidColor(cover?.let { coverOnBar(it, dark) } ?: accent)
}

/** A cover color too deep to see on a dark bar is lifted toward white, keeping its hue (the phone's miniCoverProgress). */
fun coverOnBar(c: Color, dark: Boolean): Color = if (dark && c.luminance() < 0.18f) lerp(c, Color.White, 0.45f) else c

/** The alpha of the bar's tint layers (Fill progress, the cover's color): the phone's Fill strength, a little less on light. */
fun barTintAlpha(strength: Float, dark: Boolean): Float = strength * (if (dark) 1f else 0.82f)

/**
 * The icons of the sidebar and the player bar in the icon pack picked (Settings → Text & icons → Pack, as on the phone;
 * kept with a Look): Classic is Prism 1.6's drawings (the phone's ClassicIcons, shared); Cupertino, Facet and Dots are
 * the phone's drawings in that pack (com.prism.music.ui.theme.PrismIcons draws them); Prism's own are the desktop's.
 */
object ChromeIcons {
    /** The pack drawn with; tests set it. */
    @Volatile var packOverride: IconPack? = null
    val pack: IconPack get() = packOverride ?: IconStyle.pack
    val classic: Boolean get() = pack == IconPack.CLASSIC

    /** The phone's drawing [name] in a pack the desktop draws from the drawings (Cupertino, Facet, Dots), else null. */
    private fun drawn(name: String, filled: Boolean = false): ImageVector? = pack.let { p ->
        if (p == IconPack.CUPERTINO || p == IconPack.FACET || p == IconPack.DOTS) com.prism.music.ui.theme.PrismIcons.named(name, filled, p) else null
    }

    fun tab(tab: NavTab, selected: Boolean): ImageVector = if (classic) when (tab) {
        NavTab.HOME -> if (selected) ClassicIcons.HomeFilled else ClassicIcons.Home
        NavTab.SEARCH -> if (selected) ClassicIcons.SearchBold else ClassicIcons.Search
        NavTab.LIBRARY -> if (selected) ClassicIcons.LibraryFilled else ClassicIcons.Library
        NavTab.REPLAY -> if (selected) ClassicIcons.ReplayFilled else ClassicIcons.Replay
        NavTab.SETTINGS -> if (selected) ClassicIcons.SettingsFilled else ClassicIcons.Settings
        NavTab.LIKED -> if (selected) ClassicIcons.HeartFilled else ClassicIcons.Heart
        NavTab.LOCAL -> ClassicIcons.Phone
        NavTab.DOWNLOADS -> ClassicIcons.Download
        NavTab.PODCASTS -> ClassicIcons.Podcasts
    } else drawn(
        when (tab) {
            NavTab.HOME -> "Home"
            NavTab.SEARCH -> "Search"
            NavTab.LIBRARY -> "Library"
            NavTab.REPLAY -> "Replay"
            NavTab.SETTINGS -> "Settings"
            NavTab.LIKED -> "Heart"
            NavTab.LOCAL -> "Phone"
            NavTab.DOWNLOADS -> "Download"
            NavTab.PODCASTS -> "Podcasts"
        },
        // The phone's tabs: a selected tab is its drawing's twin (Search has none; Downloads and the phone's songs neither).
        filled = selected && tab != NavTab.SEARCH && tab != NavTab.LOCAL && tab != NavTab.DOWNLOADS && tab != NavTab.PODCASTS,
    ) ?: when (tab) {
        NavTab.HOME -> PrismIcons.Home
        NavTab.SEARCH -> PrismIcons.Explore
        NavTab.LIBRARY -> PrismIcons.Library
        NavTab.REPLAY -> PrismIcons.Replay
        NavTab.SETTINGS -> com.prism.music.ui.theme.PrismIcons.Settings
        NavTab.LIKED -> if (selected) PrismIcons.HeartFilled else PrismIcons.HeartOutline
        else -> PrismIcons.Library
    }

    val Search: ImageVector get() = if (classic) ClassicIcons.Search else drawn("Search") ?: PrismIcons.Search
    val Settings: ImageVector get() = if (classic) ClassicIcons.Settings else drawn("Settings") ?: com.prism.music.ui.theme.PrismIcons.named("Settings", false, IconPack.PRISM)
    val Info: ImageVector get() = if (classic) ClassicIcons.Info else drawn("Info") ?: PrismIcons.Info
    val Person: ImageVector get() = if (classic) ClassicIcons.Person else drawn("Person") ?: SignInIcons.Person
    val Play: ImageVector get() = if (classic) ClassicIcons.Play else drawn("Play") ?: PrismIcons.Play
    val Pause: ImageVector get() = if (classic) ClassicIcons.Pause else drawn("Pause") ?: PrismIcons.Pause
    val Previous: ImageVector get() = if (classic) ClassicIcons.Previous else drawn("Previous") ?: PrismIcons.SkipPrevious
    val Next: ImageVector get() = if (classic) ClassicIcons.Next else drawn("Next") ?: PrismIcons.SkipNext
    val Shuffle: ImageVector get() = if (classic) ClassicIcons.Shuffle else drawn("Shuffle") ?: PrismIcons.Shuffle
    val Repeat: ImageVector get() = if (classic) ClassicIcons.Repeat else drawn("Repeat") ?: PrismIcons.Repeat
    val Heart: ImageVector get() = if (classic) ClassicIcons.Heart else drawn("Heart") ?: PrismIcons.HeartOutline
    val HeartFilled: ImageVector get() = if (classic) ClassicIcons.HeartFilled else drawn("Heart", filled = true) ?: PrismIcons.HeartFilled
    val VolumeUp: ImageVector get() = if (classic) ClassicIcons.VolumeUp else drawn("VolumeUp") ?: PrismIcons.VolumeUp
    val VolumeOff: ImageVector get() = if (classic) ClassicIcons.VolumeOff else drawn("VolumeOff") ?: PrismIcons.VolumeOff
}

