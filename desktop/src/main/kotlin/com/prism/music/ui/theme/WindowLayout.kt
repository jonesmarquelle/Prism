package com.prism.music.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

// Desktop stand-in for the phone's ui/theme/WindowLayout.kt: the same WindowLayout, values and rules (copied as they
// are), filled from the desktop window's size (android.content.res.Configuration, set by desktop.ui.theme.PrismDesktopTheme)
// instead of Android's adaptive window info (folds and hinges don't exist here). For `:core-ui`: move the data class
// and its locals to a file of their own; only rememberWindowLayout is Android's.

enum class WidthClass { COMPACT, MEDIUM, EXPANDED }

@Immutable
data class WindowLayout(
    val widthDp: Int,
    val heightDp: Int,
    val landscape: Boolean,
    val tabletop: Boolean = false,
    val hinge: Rect? = null,
) {
    val width: WidthClass = when {
        widthDp >= 840 -> WidthClass.EXPANDED
        widthDp >= 600 -> WidthClass.MEDIUM
        else -> WidthClass.COMPACT
    }
    val shortLandscape: Boolean get() = landscape && heightDp < 480 && widthDp >= 480 && widthDp * 3 >= heightDp * 4
    val rail: Boolean get() = width != WidthClass.COMPACT
    val twoPanePlayer: Boolean get() = !tabletop && ((landscape && width != WidthClass.COMPACT) || width == WidthClass.EXPANDED)
    val widePlayer: Boolean get() = twoPanePlayer || shortLandscape || tabletop
    val listDetail: Boolean get() = width == WidthClass.EXPANDED

    companion object {
        val PHONE = WindowLayout(widthDp = 400, heightDp = 860, landscape = false)
    }
}

val LocalWindowLayout = staticCompositionLocalOf { WindowLayout.PHONE }

val LocalChromeStart = compositionLocalOf { 0.dp }

/** The desktop window's shape (its size in dp, from the window). */
@Composable
fun rememberWindowLayout(): WindowLayout {
    val config = LocalConfiguration.current
    return WindowLayout(
        widthDp = config.screenWidthDp,
        heightDp = config.screenHeightDp,
        landscape = config.screenWidthDp >= config.screenHeightDp,
    )
}
