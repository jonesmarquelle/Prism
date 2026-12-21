package desktop.ui.theme

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import com.prism.music.data.prefs.AppSettings
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Main.kt draws the theme at the app level, above the windows, where nothing window-only exists yet. A theme that
 * reads the window's size there stops the packaged app at start ("Failed to launch JVM"), which UI tests miss because
 * they always draw inside a window-like surface. These compose it the app's way.
 */
class ThemeAboveWindowsTest {

    /** A tree with nothing in it, like `application { }`'s own composition (no window owner). */
    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    @Test
    fun theThemeDrawsAboveTheWindowsWithNoWindowToMeasure() = runBlocking {
        val clock = BroadcastFrameClock()
        withContext(clock) {
            val recomposer = Recomposer(coroutineContext)
            val job = launch { recomposer.runRecomposeAndApplyChanges() }
            var reached = false
            val composition = Composition(NoNodes(), recomposer)
            composition.setContent {
                PrismDesktopTheme(settings = AppSettings(), systemDark = true, inWindow = false) { reached = true }
            }
            composition.dispose()
            recomposer.cancel()
            job.cancel()
            assertTrue("the app-level theme should draw its content", reached)
        }
    }

    @Test
    fun eachWindowGetsPrismsTextSizeAndItsOwnSize() {
        val settings = AppSettings().copy(textScale = 1.3f)
        var fontScale = 0f
        var widthDp = 0
        var night = 0
        val scene = ImageComposeScene(width = 900, height = 600, density = Density(1f)) {
            PrismDesktopTheme(settings = settings, systemDark = true, inWindow = false) {
                // A window puts its own density back (Windows' scaling, no Prism text size), as Window() does.
                CompositionLocalProvider(LocalDensity provides Density(1.5f, 1f)) {
                    PrismWindowLocals {
                        fontScale = LocalDensity.current.fontScale
                        widthDp = LocalConfiguration.current.screenWidthDp
                        night = LocalConfiguration.current.uiMode
                    }
                }
            }
        }
        try {
            scene.render()
        } finally {
            scene.close()
        }
        assertEquals(1.3f, fontScale, 0.001f)
        assertEquals(600, widthDp) // 900 px at 1.5x
        assertEquals(android.content.res.Configuration.UI_MODE_NIGHT_YES, night)
    }
}
