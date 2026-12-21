package desktop.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.theme.GlassSurface
import com.prism.music.ui.theme.LocalHazeState
import com.prism.music.ui.theme.glassSource
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.sqrt

/**
 * The phone's glass (ui/theme/Glass.kt, shared) on Skia: over sharp black and white stripes, Frosted and Liquid Glass
 * blur what's behind them, and with glass off the panel is the phone's no-blur fill (stripes show, unblurred). Measured
 * by how much the brightness varies inside the panel against outside it. Pictures in `build/shots/themes/`.
 */
class ThemeGlassTest {
    private val dir = File("build/shots/themes").apply { mkdirs() }

    private fun render(name: String, settings: AppSettings): Bitmap {
        val scene = ImageComposeScene(width = 400, height = 220, density = Density(1f)) {
            PrismDesktopTheme(settings = settings, systemDark = false) {
                val haze = rememberHazeState()
                Box(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxSize().glassSource(haze, true, Color.Black)) {
                        repeat(40) { i -> Box(Modifier.width(10.dp).fillMaxHeight().background(if (i % 2 == 0) Color.White else Color.Black)) }
                    }
                    CompositionLocalProvider(LocalHazeState provides haze) {
                        GlassSurface(
                            modifier = Modifier.offset(100.dp, 50.dp).size(200.dp, 120.dp),
                            shape = RoundedCornerShape(16.dp), onMedia = true, elevation = 0.dp,
                        ) {}
                    }
                }
            }
        }
        try {
            scene.render(0L)
            val image = scene.render(100_000_000L)
            File(dir, "glass-$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            return Bitmap.makeFromImage(image)
        } finally {
            scene.close()
        }
    }

    /** How much brightness varies (standard deviation, 0..255) across the box, on one row through its middle. */
    private fun Bitmap.spread(x0: Int, x1: Int, y: Int): Double {
        val v = (x0 until x1).map { x -> getColor(x, y).let { c -> (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3.0 } }
        val mean = v.average()
        return sqrt(v.sumOf { (it - mean) * (it - mean) } / v.size)
    }

    /** The biggest brightness jump between neighboring pixels on the row: a sharp edge jumps, a blurred one doesn't. */
    private fun Bitmap.sharpest(x0: Int, x1: Int, y: Int): Int {
        fun lum(x: Int) = getColor(x, y).let { c -> (((c shr 16) and 0xFF) + ((c shr 8) and 0xFF) + (c and 0xFF)) / 3 }
        return (x0 until x1 - 1).maxOf { x -> kotlin.math.abs(lum(x + 1) - lum(x)) }
    }

    private val base = AppSettings().copy(themeMode = ThemeMode.DARK)

    @Test
    fun frostedAndLiquidGlassBlurOnSkiaAndNoGlassDoesNot() {
        val frostedShot = render("frosted", base.copy(frostedGlass = true, liquidGlass = false))
        val liquidShot = render("liquid", base.copy(liquidGlass = true, frostedGlass = false))
        val noneShot = render("none", base.copy(liquidGlass = false, frostedGlass = false))
        // Inside the panel, away from its rim (where Liquid Glass bends the stripes on purpose).
        val outside = frostedShot.spread(10, 90, 110)
        val frosted = frostedShot.spread(150, 250, 110)
        val none = noneShot.spread(150, 250, 110)
        val edges = "outside ${frostedShot.sharpest(10, 90, 110)}, liquid ${liquidShot.sharpest(150, 250, 110)}, none ${noneShot.sharpest(150, 250, 110)}"
        val report = "spread outside $outside, frosted $frosted, none $none; sharpest step $edges"
        assertTrue("sharp stripes outside: $report", outside > 100)
        // Frosted: the stripes melt into one veil.
        assertTrue("frosted blurs them: $report", frosted < outside * 0.2)
        // Liquid over media keeps Haze's own lens (a share of the picture stays, as on the phone), but its edges soften.
        assertTrue("liquid softens them: $report", liquidShot.sharpest(150, 250, 110) < noneShot.sharpest(150, 250, 110) / 2)
        // No glass: the phone's fill over media, stripes unblurred behind it.
        assertTrue("no glass, no blur: $report", none > outside * 0.5 && noneShot.sharpest(150, 250, 110) > 100)
    }
}
