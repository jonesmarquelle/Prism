package androidx.core.graphics

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Desktop stand-in for the parts of AndroidX Core's ColorUtils the shared theme uses (ui/theme/Theme.kt), with the
 * same formulas (AndroidX Core, Apache-2.0), so a color's HSL and the schemes built from it match the phone's exactly.
 */
object ColorUtils {
    /** [color]'s relative luminance, 0..1 (AndroidX's: the Y of its XYZ, from sRGB made linear). */
    @JvmStatic
    fun calculateLuminance(color: Int): Double {
        fun lin(c: Int): Double = (c / 255.0).let { if (it < 0.04045) it / 12.92 else Math.pow((it + 0.055) / 1.055, 2.4) }
        return 0.2126 * lin((color shr 16) and 0xFF) + 0.7152 * lin((color shr 8) and 0xFF) + 0.0722 * lin(color and 0xFF)
    }

    /** [color] (ARGB) as hue 0..360, saturation 0..1, lightness 0..1 in [outHsl]. */
    @JvmStatic
    fun colorToHSL(color: Int, outHsl: FloatArray) = RGBToHSL((color shr 16) and 0xFF, (color shr 8) and 0xFF, color and 0xFF, outHsl)

    @JvmStatic
    fun RGBToHSL(r: Int, g: Int, b: Int, outHsl: FloatArray) {
        val rf = r / 255f
        val gf = g / 255f
        val bf = b / 255f
        val mx = max(rf, max(gf, bf))
        val mn = min(rf, min(gf, bf))
        val deltaMaxMin = mx - mn
        var h: Float
        val s: Float
        val l = (mx + mn) / 2f
        if (mx == mn) {
            h = 0f
            s = 0f
        } else {
            h = when (mx) {
                rf -> ((gf - bf) / deltaMaxMin) % 6f
                gf -> ((bf - rf) / deltaMaxMin) + 2f
                else -> ((rf - gf) / deltaMaxMin) + 4f
            }
            s = deltaMaxMin / (1f - abs(2f * l - 1f))
        }
        h = (h * 60f) % 360f
        if (h < 0) h += 360f
        outHsl[0] = h.coerceIn(0f, 360f)
        outHsl[1] = s.coerceIn(0f, 1f)
        outHsl[2] = l.coerceIn(0f, 1f)
    }

    /** Hue 0..360, saturation 0..1, lightness 0..1 as an opaque ARGB color. */
    @JvmStatic
    fun HSLToColor(hsl: FloatArray): Int {
        val h = hsl[0]
        val s = hsl[1]
        val l = hsl[2]
        val c = (1f - abs(2 * l - 1f)) * s
        val m = l - 0.5f * c
        val x = c * (1f - abs((h / 60f % 2f) - 1f))
        val hueSegment = h.toInt() / 60
        var r = 0
        var g = 0
        var b = 0
        when (hueSegment) {
            0 -> { r = (255 * (c + m)).roundToInt(); g = (255 * (x + m)).roundToInt(); b = (255 * m).roundToInt() }
            1 -> { r = (255 * (x + m)).roundToInt(); g = (255 * (c + m)).roundToInt(); b = (255 * m).roundToInt() }
            2 -> { r = (255 * m).roundToInt(); g = (255 * (c + m)).roundToInt(); b = (255 * (x + m)).roundToInt() }
            3 -> { r = (255 * m).roundToInt(); g = (255 * (x + m)).roundToInt(); b = (255 * (c + m)).roundToInt() }
            4 -> { r = (255 * (x + m)).roundToInt(); g = (255 * m).roundToInt(); b = (255 * (c + m)).roundToInt() }
            5, 6 -> { r = (255 * (c + m)).roundToInt(); g = (255 * m).roundToInt(); b = (255 * (x + m)).roundToInt() }
        }
        r = r.coerceIn(0, 255)
        g = g.coerceIn(0, 255)
        b = b.coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    /** [foreground] over [background] (AndroidX's own arithmetic, alpha included). */
    @JvmStatic
    fun compositeColors(foreground: Int, background: Int): Int {
        val bgA = (background ushr 24) and 0xFF
        val fgA = (foreground ushr 24) and 0xFF
        val a = 0xFF - (((0xFF - bgA) * (0xFF - fgA)) / 0xFF)
        fun comp(sh: Int): Int {
            if (a == 0) return 0
            val f = (foreground shr sh) and 0xFF
            val b = (background shr sh) and 0xFF
            return ((0xFF * f * fgA) + (b * bgA * (0xFF - fgA))) / (a * 0xFF)
        }
        return (a shl 24) or (comp(16) shl 16) or (comp(8) shl 8) or comp(0)
    }

    /** The contrast ratio of [foreground] (laid over [background] when see-through) against [background], 1..21. */
    @JvmStatic
    fun calculateContrast(foreground: Int, background: Int): Double {
        require((background ushr 24) == 0xFF) { "background can not be translucent" }
        val fg = if ((foreground ushr 24) < 0xFF) compositeColors(foreground, background) else foreground
        val l1 = calculateLuminance(fg) + 0.05
        val l2 = calculateLuminance(background) + 0.05
        return max(l1, l2) / min(l1, l2)
    }

    /** [color1] and [color2] mixed, [ratio] of the way to [color2] (AndroidX's, channels truncated as there). */
    @JvmStatic
    fun blendARGB(color1: Int, color2: Int, ratio: Float): Int {
        val inv = 1 - ratio
        fun ch(sh: Int) = (((color1 ushr sh) and 0xFF) * inv + ((color2 ushr sh) and 0xFF) * ratio).toInt()
        return (ch(24) shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }
}
