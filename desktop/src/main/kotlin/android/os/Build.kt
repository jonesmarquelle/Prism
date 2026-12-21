package android.os

/**
 * Desktop stand-in for Android's Build, for the shared theme (ui/theme/Theme.kt, Glass.kt). The desktop draws like a
 * current Android: Skia has real blur, so glass and frosted panels take their full path (checked by GlassProof and
 * ThemeGlassTest), and the "wallpaper" colors are Windows' accent (androidx.compose.material3.dynamicDarkColorScheme).
 */
object Build {
    object VERSION {
        /** Android 16's level: the newest the phone's theme code checks against. */
        @JvmField val SDK_INT: Int = 36
    }
}
