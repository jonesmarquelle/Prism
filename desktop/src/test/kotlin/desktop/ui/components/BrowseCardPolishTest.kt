package desktop.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.prism.music.data.looks.BuiltInLooks
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import desktop.test.TestSettings
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowseCardPolishTest {
    private fun settingsOf(lookId: String): AppSettings {
        val look = BuiltInLooks.of(lookId)!!
        val repo = TestSettings.fresh()
        runBlocking { repo.applyLook(look.values) }
        val mode = ThemeMode.valueOf(look.values.getValue("theme_mode").removePrefix("s:"))
        return runBlocking { withTimeout(5_000) { repo.flow.first { it.themeMode == mode } } }
    }

    /**
     * Regression for clipped first letters on Home cards: the outer Column previously applied `.clip(shapes.tile)`
     * (16.dp rounded corners), which sliced the bottom-left corner right through the first letter of the subtitle.
     */
    @Test
    fun browseCardDoesNotClipFirstLetterOfSubtitle() {
        val item = AlbumItem("a1", "Halcyon Days", "Ivory Coastline", null)
        val pad = 16
        val scene = ImageComposeScene(width = 220, height = 260, density = Density(1f)) {
            PrismDesktopTheme(settings = AppSettings().copy(themeMode = ThemeMode.LIGHT), systemDark = false) {
                Box(Modifier.background(Color.White).padding(pad.dp)) {
                    BrowseCard(item = item, onClick = {})
                }
            }
        }
        try {
            val bitmap = Bitmap.makeFromImage(scene.render(0L))
            // Subtitle sits below the 158px cover + 8px spacer + ~20px title + 2px spacer (~y = pad + 188..215).
            val yStart = pad + 188
            val yEnd = pad + 215
            fun luminance(px: Int): Int {
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                return (r + g + b) / 3
            }
            // Find the vertical stem of 'I' in the top half of the subtitle (above the bottom-left clip).
            var stemX = -1
            var darkest = 255
            for (y in yStart..(yStart + 9)) {
                for (x in pad..(pad + 4)) {
                    val l = luminance(bitmap.getColor(x, y))
                    if (l < darkest) {
                        darkest = l
                        stemX = x
                    }
                }
            }
            assertTrue("Expected dark ink for top of 'I' (darkest=$darkest)", darkest < 200 && stemX >= pad)
            fun bottomMostInkY(xRange: IntRange): Int {
                var maxY = -1
                for (y in yStart..yEnd) {
                    for (x in xRange) {
                        if (luminance(bitmap.getColor(x, y)) < 200) {
                            if (y > maxY) maxY = y
                        }
                    }
                }
                return maxY
            }
            // The vertical stem of 'I' at stemX must reach the same baseline as "Coastline" without being clipped.
            val firstLetterBottom = bottomMostInkY(stemX..stemX)
            val bodyBottom = bottomMostInkY((pad + 30)..(pad + 80))
            assertTrue("Expected subtitle ink in body (got $bodyBottom)", bodyBottom > yStart)
            assertTrue(
                "First letter 'I' stem at x=$stemX ended at y=$firstLetterBottom, clipped above baseline $bodyBottom",
                firstLetterBottom >= bodyBottom - 1,
            )
        } finally {
            scene.close()
        }
    }

    /**
     * Regression for Neon Look (monospace font) cutting off the second line of album card subtitles on Home:
     * BrowseCard subtitles ellipsize cleanly on one line so card height stays uniform and fits without clipping.
     */
    @Test
    fun neonLookAlbumCardSubtitleFitsOnOneLineWithoutClipping() {
        val neon = settingsOf("neon")
        var shortHeight = 0
        var longHeight = 0
        val scene = ImageComposeScene(width = 400, height = 600, density = Density(1f)) {
            PrismDesktopTheme(settings = neon, systemDark = false) {
                Column {
                    BrowseCard(
                        item = AlbumItem("short", "Glass Hours", "Lumen Bay", null),
                        onClick = {},
                        modifier = Modifier.onGloballyPositioned { shortHeight = it.size.height },
                    )
                    BrowseCard(
                        item = AlbumItem("long", "Glass Hours", "Album · Lumen Bay · 2026", null),
                        onClick = {},
                        modifier = Modifier.onGloballyPositioned { longHeight = it.size.height },
                    )
                }
            }
        }
        try {
            scene.render(0L)
            assertTrue("Expected cards to be measured", shortHeight > 0 && longHeight > 0)
            assertEquals(
                "Album card subtitle in Neon Look should stay on one line (short=$shortHeight, long=$longHeight)",
                shortHeight,
                longHeight,
            )
        } finally {
            scene.close()
        }
    }
}
