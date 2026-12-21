package desktop.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import androidx.palette.graphics.Palette
import com.prism.music.data.prefs.ArtworkSwatch
import com.prism.music.ui.theme.isNeutralSeed
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * A cover's colors without Android: the desktop's copy of AndroidX Palette and the phone's own pickSwatch, on made-up
 * pictures (no real covers in tests).
 */
class ArtworkColorsTest {
    /** A [w] × [h] picture: [paint] gives each pixel's ARGB. */
    private fun picture(w: Int = 160, h: Int = 160, paint: (x: Int, y: Int) -> Int): Triple<IntArray, Int, Int> =
        Triple(IntArray(w * h) { i -> paint(i % w, i / w) }, w, h)

    private fun accentOf(p: Triple<IntArray, Int, Int>, swatch: ArtworkSwatch = ArtworkSwatch.VIBRANT, vivid: Boolean = false): Color? =
        ArtworkColors.of(Palette.from(p.first, p.second, p.third).generate(), swatch, vivid).accent

    private fun hsl(c: Color) = FloatArray(3).also { ColorUtils.colorToHSL(c.toArgb(), it) }
    private fun hueGap(a: Float, b: Float): Float = kotlin.math.abs(((a - b + 540f) % 360f) - 180f)

    /** [base] with a little noise, as a photo or a JPEG has. */
    private fun noisy(base: Int, rnd: Random, amount: Int = 10): Int {
        fun ch(shift: Int) = (((base shr shift) and 0xFF) + rnd.nextInt(-amount, amount + 1)).coerceIn(0, 255)
        return (0xFF shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    @Test
    fun aMostlyRedCoverGivesARedAccent() {
        val rnd = Random(1)
        // Red, with a dark band at the bottom and a white title block.
        val cover = picture { x, y ->
            when {
                y > 130 -> noisy(0xFF201010.toInt(), rnd)
                x in 20..60 && y in 20..40 -> 0xFFFFFFFF.toInt()
                else -> noisy(0xFFD0202A.toInt(), rnd)
            }
        }
        val accent = accentOf(cover)!!
        assertTrue("red, was ${hsl(accent).toList()}", hueGap(hsl(accent)[0], 358f) < 15f)
        assertTrue("a color, not grey", hsl(accent)[1] > 0.5f)
    }

    @Test
    fun aMostlyBlueCoverGivesABlueAccent() {
        val rnd = Random(2)
        val cover = picture { _, y -> if (y < 30) noisy(0xFF8FB8F0.toInt(), rnd) else noisy(0xFF1E5AD2.toInt(), rnd) }
        val accent = accentOf(cover)!!
        assertTrue("blue, was ${hsl(accent).toList()}", hueGap(hsl(accent)[0], 220f) < 15f)
    }

    @Test
    fun aSpeckOfColorIsntTheCoversColor() {
        // Reddit 2026-10 ("a deep blue night gave a pink accent from two tail lights"): a pink speck on deep blue.
        val rnd = Random(3)
        val cover = picture { x, y -> if (x in 70..72 && y in 100..102) 0xFFFF3399.toInt() else noisy(0xFF142A6E.toInt(), rnd, 6) }
        val accent = accentOf(cover)!!
        assertTrue("blue, not pink: ${hsl(accent).toList()}", hueGap(hsl(accent)[0], 225f) < 20f)
    }

    @Test
    fun aGreyCoverGivesAGreyAccentUnlessAlwaysColorful() {
        val rnd = Random(4)
        val cover = picture { _, y -> if (y < 80) noisy(0xFF8A8A8C.toInt(), rnd, 4) else noisy(0xFF3C3C3E.toInt(), rnd, 4) }
        val grey = accentOf(cover, ArtworkSwatch.DOMINANT)!!
        assertTrue("grey, so the theme goes neutral", isNeutralSeed(grey.toArgb()))
        val lifted = accentOf(cover, ArtworkSwatch.DOMINANT, vivid = true)!!
        assertTrue("Always colorful lifts it: ${hsl(lifted).toList()}", hsl(lifted)[1] >= 0.5f)
    }

    @Test
    fun theCoverLightTakesTheCoversColors() {
        val rnd = Random(5)
        // Half orange-red, half teal: a light of at least two colors, from the cover.
        val cover = picture { x, _ -> if (x < 80) noisy(0xFFE8452C.toInt(), rnd) else noisy(0xFF1FA6A0.toInt(), rnd) }
        val stops = ArtworkColors.of(Palette.from(cover.first, cover.second, cover.third).generate(), ArtworkSwatch.VIBRANT, false).coverStops
        assertTrue("two or more stops, was ${stops.size}", stops.size >= 2)
        val hues = stops.map { hsl(Color(it))[0] }
        assertTrue(hues.any { hueGap(it, 8f) < 20f } && hues.any { hueGap(it, 177f) < 20f })
    }

    @Test
    fun aSkiaPictureGivesTheSameAsItsPixels() {
        val bitmap = org.jetbrains.skia.Bitmap().apply { allocN32Pixels(64, 64); erase(0xFF2EC27E.toInt()) }
        val image = bitmap.asComposeImageBitmap()
        val fromImage = ArtworkColors.of(image, ArtworkSwatch.VIBRANT, false).accent!!
        val fromPixels = accentOf(picture(64, 64) { _, _ -> 0xFF2EC27E.toInt() })!!
        assertEquals(fromPixels, fromImage)
        assertTrue(hueGap(hsl(fromImage)[0], hsl(Color(0xFF2EC27E))[0]) < 6f)
    }

    @Test
    fun aFewColorsComeBackAsTheyAreWithTheirCounts() {
        // Channels that are multiples of 8 survive the 5-bit cut exactly.
        val cover = picture(10, 10) { x, _ -> if (x < 5) 0xFF2050C8.toInt() else if (x < 8) 0xFF48A830.toInt() else 0xFFC83860.toInt() }
        val swatches = Palette.from(cover.first, 10, 10).generate().swatches.associate { it.rgb to it.population }
        assertEquals(mapOf(0xFF2050C8.toInt() to 50, 0xFF48A830.toInt() to 30, 0xFFC83860.toInt() to 20), swatches)
    }

    @Test
    fun colorUtilsMatchesAndroidsHsl() {
        val out = FloatArray(3)
        ColorUtils.colorToHSL(0xFF3A86FF.toInt(), out)
        assertEquals(216.8f, out[0], 0.2f)
        assertEquals(1f, out[1], 0.001f)
        assertEquals(0.6137f, out[2], 0.001f)
        // HSL and back lands on the same color (±1 per channel), across the wheel.
        val rnd = Random(6)
        repeat(500) {
            val c = (0xFF shl 24) or rnd.nextInt(0x1000000)
            ColorUtils.colorToHSL(c, out)
            val back = ColorUtils.HSLToColor(out)
            for (shift in listOf(0, 8, 16)) assertTrue(kotlin.math.abs(((c shr shift) and 0xFF) - ((back shr shift) and 0xFF)) <= 1)
        }
    }
}
