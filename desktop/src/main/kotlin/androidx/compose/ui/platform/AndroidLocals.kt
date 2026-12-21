package androidx.compose.ui.platform

import androidx.compose.runtime.staticCompositionLocalOf

// Desktop stand-ins for two of Android's composition locals the shared theme reads (ui/theme/Theme.kt, Glass.kt).
// desktop.ui.theme.PrismDesktopTheme provides real values; these defaults keep previews and tests working without it.

/** The app's Context; the shared theme only passes it on (to the "wallpaper" colors, which are Windows' accent here). */
val LocalContext = staticCompositionLocalOf { android.content.Context() }

/** Whether the system (Windows) is in dark mode, as Android's Configuration.uiMode says it. */
val LocalConfiguration = staticCompositionLocalOf { android.content.res.Configuration() }

/** The view the shared code draws in (the lyric clock's frame-rate ask, the status bar's icons): a quiet stand-in. */
val LocalView = staticCompositionLocalOf { android.view.View() }
