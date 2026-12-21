package androidx.core.view

/** Desktop stand-in: the status bar's icons (the shared backgrounds ask for light or dark ones); none on a computer. */
object WindowCompat {
    class InsetsController { var isAppearanceLightStatusBars: Boolean = false }
    @Suppress("UNUSED_PARAMETER")
    @JvmStatic fun getInsetsController(window: android.view.Window, view: android.view.View): InsetsController = InsetsController()
}
