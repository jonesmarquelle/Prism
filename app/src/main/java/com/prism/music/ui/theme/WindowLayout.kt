package com.prism.music.ui.theme

import android.content.res.Configuration
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration

/** Width classes as Material's window size classes define them (600 / 840 dp). */
enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

/**
 * The shape of the window Prism is drawn in, so screens can lay themselves out for phones, landscape, tablets and
 * foldables. Provided at the root as [LocalWindowLayout].
 */
@Immutable
data class WindowLayout(
    val widthDp: Int,
    val heightDp: Int,
    val landscape: Boolean,
    /** A foldable half-open like a laptop: the screen's top half stands up, the bottom half lies flat. */
    val tabletop: Boolean = false,
    /** The fold or hinge, in window pixels (null on flat screens or when it isn't separating anything). */
    val hinge: Rect? = null,
) {
    val width: WidthClass = when {
        widthDp >= 840 -> WidthClass.EXPANDED
        widthDp >= 600 -> WidthClass.MEDIUM
        else -> WidthClass.COMPACT
    }

    /**
     * Short and wide: a real phone on its side, not a small near-square cover screen (I178 #719). By the window's shape,
     * not the orientation flag (I324: a 480 to 840 dp wide window the system reported as upright got the phone's column in
     * under 480 dp, the title squeezed to nothing and drawn over the artist).
     */
    val shortLandscape: Boolean get() = heightDp < 480 && widthDp >= 480 && widthDp * 3 >= heightDp * 4

    /**
     * A small window the player's normal column doesn't fit: a Razr's 400 × 400 dp cover screen, an app made smaller to
     * clear the cameras, a short cover screen (I291, #809). Not about orientation: 1.8.9.5's [shortLandscape] leaves
     * these upright near-square screens alone.
     */
    val compact: Boolean get() = heightDp < 420 && widthDp < 480

    /** [compact] and so short that the optional lines (the current lyric, the lyrics' buttons) go too. */
    val compactTight: Boolean get() = compact && heightDp < 340

    /** Tabs down the side (a navigation rail) instead of along the bottom. */
    val rail: Boolean get() = width != WidthClass.COMPACT

    /** The player shows the cover and controls beside lyrics / up next, instead of one above the other. */
    val twoPanePlayer: Boolean get() = !tabletop && ((landscape && width != WidthClass.COMPACT) || width == WidthClass.EXPANDED)

    /** Whether Now Playing uses its wide two-pane layout (matches NowPlaying.kt). */
    val widePlayer: Boolean get() = twoPanePlayer || shortLandscape || tabletop

    /** A list and the page it opens fit side by side (Settings' hub and a page). */
    val listDetail: Boolean get() = width == WidthClass.EXPANDED

    companion object {
        val PHONE = WindowLayout(widthDp = 400, heightDp = 860, landscape = false)
    }
}

val LocalWindowLayout = staticCompositionLocalOf { WindowLayout.PHONE }

/**
 * Room the app's chrome takes along the start edge (the navigation rail on wide windows). Page backgrounds still
 * reach under it; [ScreenBackdrop] and the pages that draw their own keep their content clear of it.
 */
val LocalChromeStart = compositionLocalOf { 0.dp }

@Composable
fun rememberWindowLayout(): WindowLayout {
    val config = LocalConfiguration.current
    val info = currentWindowAdaptiveInfo()
    val posture = info.windowPosture
    // A separating fold only: the hinge of a book-style foldable lying flat doesn't split the content.
    val hinge = posture.hingeList.firstOrNull { it.isSeparating }?.bounds
    return WindowLayout(
        widthDp = config.screenWidthDp,
        heightDp = config.screenHeightDp,
        landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE,
        tabletop = posture.isTabletop,
        hinge = hinge,
    )
}
