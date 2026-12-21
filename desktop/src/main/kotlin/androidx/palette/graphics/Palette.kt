package androidx.palette.graphics

import androidx.compose.ui.graphics.ImageBitmap
import androidx.core.graphics.ColorUtils
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The desktop's copy of AndroidX Palette (androidx.palette:palette 1.0.0, Apache-2.0), the library the phone takes a
 * cover's colors with (MainActivity's rememberArtworkColor, then ui/theme/Theme.kt's pickSwatch). Same algorithm and
 * constants: the picture is shrunk to about 112 × 112 pixels, colors are cut to 5 bits a channel, a median cut
 * (ColorCutQuantizer) finds up to 16 colors, the default filter drops near-black, near-white and skin tones, and the six
 * targets (light / normal / dark × vibrant / muted) are scored on saturation, lightness and population. So the same
 * cover gives the same accent on the phone and on the computer. The only change is the input: pixels from Skia
 * ([from] an ImageBitmap) instead of an android.graphics.Bitmap.
 */
class Palette private constructor(val swatches: List<Swatch>, private val targets: List<Target>) {
    private val selected = HashMap<Target, Swatch?>()
    private val usedColors = HashSet<Int>()

    /** The most common of [swatches]. */
    val dominantSwatch: Swatch? = swatches.maxByOrNull { it.population }

    val lightVibrantSwatch: Swatch? get() = getSwatchForTarget(Target.LIGHT_VIBRANT)
    val vibrantSwatch: Swatch? get() = getSwatchForTarget(Target.VIBRANT)
    val darkVibrantSwatch: Swatch? get() = getSwatchForTarget(Target.DARK_VIBRANT)
    val lightMutedSwatch: Swatch? get() = getSwatchForTarget(Target.LIGHT_MUTED)
    val mutedSwatch: Swatch? get() = getSwatchForTarget(Target.MUTED)
    val darkMutedSwatch: Swatch? get() = getSwatchForTarget(Target.DARK_MUTED)

    fun getSwatchForTarget(target: Target): Swatch? = selected[target]

    private fun generate() {
        for (target in targets) {
            target.normalizeWeights()
            val swatch = generateScoredTarget(target)
            selected[target] = swatch
            if (swatch != null && target.isExclusive) usedColors.add(swatch.rgb)
        }
    }

    private fun generateScoredTarget(target: Target): Swatch? {
        var maxScore = 0f
        var maxScoreSwatch: Swatch? = null
        for (swatch in swatches) {
            if (shouldBeScoredForTarget(swatch, target)) {
                val score = generateScore(swatch, target)
                if (maxScoreSwatch == null || score > maxScore) {
                    maxScoreSwatch = swatch
                    maxScore = score
                }
            }
        }
        return maxScoreSwatch
    }

    private fun shouldBeScoredForTarget(swatch: Swatch, target: Target): Boolean {
        val hsl = swatch.hsl
        return hsl[1] >= target.minimumSaturation && hsl[1] <= target.maximumSaturation &&
            hsl[2] >= target.minimumLightness && hsl[2] <= target.maximumLightness &&
            swatch.rgb !in usedColors
    }

    private fun generateScore(swatch: Swatch, target: Target): Float {
        val hsl = swatch.hsl
        var saturationScore = 0f
        var luminanceScore = 0f
        var populationScore = 0f
        val maxPopulation = dominantSwatch?.population ?: 1
        if (target.saturationWeight > 0) saturationScore = target.saturationWeight * (1f - abs(hsl[1] - target.targetSaturation))
        if (target.lightnessWeight > 0) luminanceScore = target.lightnessWeight * (1f - abs(hsl[2] - target.targetLightness))
        if (target.populationWeight > 0) populationScore = target.populationWeight * (swatch.population / maxPopulation.toFloat())
        return saturationScore + luminanceScore + populationScore
    }

    /** One of the picture's colors and how many of its (shrunk) pixels have it. */
    class Swatch(rgb: Int, val population: Int) {
        val rgb: Int = rgb or (0xFF shl 24)
        val hsl: FloatArray by lazy { FloatArray(3).also { ColorUtils.colorToHSL(this.rgb, it) } }
        override fun toString() = "Swatch(#${Integer.toHexString(rgb)}, population=$population)"
    }

    /** Whether a color can be a swatch (the default drops near-black, near-white and skin tones). */
    fun interface Filter {
        fun isAllowed(rgb: Int, hsl: FloatArray): Boolean
    }

    class Builder internal constructor(private val pixels: IntArray, private val width: Int, private val height: Int) {
        private var maxColors = DEFAULT_CALCULATE_NUMBER_COLORS
        private var resizeArea = DEFAULT_RESIZE_BITMAP_AREA
        private val filters = mutableListOf(DEFAULT_FILTER)
        private val targets = mutableListOf(
            Target.LIGHT_VIBRANT, Target.VIBRANT, Target.DARK_VIBRANT,
            Target.LIGHT_MUTED, Target.MUTED, Target.DARK_MUTED,
        )

        fun maximumColorCount(colors: Int) = apply { maxColors = colors }
        fun resizeBitmapArea(area: Int) = apply { resizeArea = area }
        fun clearFilters() = apply { filters.clear() }
        fun addFilter(filter: Filter) = apply { filters.add(filter) }

        fun generate(): Palette {
            val scaled = scaledDown()
            val quantizer = ColorCutQuantizer(scaled, maxColors, filters.toList())
            return Palette(quantizer.quantizedColors, targets.toList()).also { it.generate() }
        }

        /** Shrunk to [resizeArea] pixels at most, by nearest pixel (Android's createScaledBitmap without filtering). */
        private fun scaledDown(): IntArray {
            val area = width.toLong() * height
            if (resizeArea <= 0 || area <= resizeArea) return pixels.copyOf()
            val ratio = sqrt(resizeArea / area.toDouble())
            val w = ceil(width * ratio).toInt().coerceAtLeast(1)
            val h = ceil(height * ratio).toInt().coerceAtLeast(1)
            val out = IntArray(w * h)
            for (y in 0 until h) {
                val sy = ((y + 0.5) * height / h).toInt().coerceIn(0, height - 1)
                for (x in 0 until w) {
                    val sx = ((x + 0.5) * width / w).toInt().coerceIn(0, width - 1)
                    out[y * w + x] = pixels[sy * width + sx]
                }
            }
            return out
        }
    }

    companion object {
        const val DEFAULT_RESIZE_BITMAP_AREA = 112 * 112
        const val DEFAULT_CALCULATE_NUMBER_COLORS = 16

        /** ARGB [pixels], [width] × [height], row by row. */
        fun from(pixels: IntArray, width: Int, height: Int): Builder {
            require(pixels.size >= width * height && width > 0 && height > 0) { "Not a picture" }
            return Builder(pixels, width, height)
        }

        /** A decoded picture (Compose's, on Skia). */
        fun from(image: ImageBitmap): Builder {
            val px = IntArray(image.width * image.height)
            image.readPixels(px)
            return from(px, image.width, image.height)
        }

        /** Android's Bitmap (the desktop's), as the shared frost and cover colors pass it. */
        fun from(bitmap: android.graphics.Bitmap): Builder {
            val px = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return from(px, bitmap.width, bitmap.height)
        }

        private const val BLACK_MAX_LIGHTNESS = 0.05f
        private const val WHITE_MIN_LIGHTNESS = 0.95f

        val DEFAULT_FILTER = Filter { _, hsl ->
            val isBlack = hsl[2] <= BLACK_MAX_LIGHTNESS
            val isWhite = hsl[2] >= WHITE_MIN_LIGHTNESS
            // The red side of the I line, where skin tones sit.
            val isNearRedILine = hsl[0] >= 10f && hsl[0] <= 37f && hsl[1] <= 0.82f
            !isWhite && !isBlack && !isNearRedILine
        }
    }
}

/** What a swatch is chosen for: a range and a target in saturation and lightness, and how much each counts. */
class Target private constructor(
    val minimumSaturation: Float, val targetSaturation: Float, val maximumSaturation: Float,
    val minimumLightness: Float, val targetLightness: Float, val maximumLightness: Float,
) {
    var saturationWeight = WEIGHT_SATURATION; private set
    var lightnessWeight = WEIGHT_LUMA; private set
    var populationWeight = WEIGHT_POPULATION; private set
    val isExclusive = true

    internal fun normalizeWeights() {
        val sum = saturationWeight + lightnessWeight + populationWeight
        if (sum != 0f) {
            saturationWeight /= sum
            lightnessWeight /= sum
            populationWeight /= sum
        }
    }

    companion object {
        private const val TARGET_DARK_LUMA = 0.26f
        private const val MAX_DARK_LUMA = 0.45f
        private const val MIN_LIGHT_LUMA = 0.55f
        private const val TARGET_LIGHT_LUMA = 0.74f
        private const val MIN_NORMAL_LUMA = 0.3f
        private const val TARGET_NORMAL_LUMA = 0.5f
        private const val MAX_NORMAL_LUMA = 0.7f
        private const val TARGET_MUTED_SATURATION = 0.3f
        private const val MAX_MUTED_SATURATION = 0.4f
        private const val TARGET_VIBRANT_SATURATION = 1f
        private const val MIN_VIBRANT_SATURATION = 0.35f
        private const val WEIGHT_SATURATION = 0.24f
        private const val WEIGHT_LUMA = 0.52f
        private const val WEIGHT_POPULATION = 0.24f

        private fun vibrant(minL: Float, l: Float, maxL: Float) = Target(MIN_VIBRANT_SATURATION, TARGET_VIBRANT_SATURATION, 1f, minL, l, maxL)
        private fun muted(minL: Float, l: Float, maxL: Float) = Target(0f, TARGET_MUTED_SATURATION, MAX_MUTED_SATURATION, minL, l, maxL)

        val LIGHT_VIBRANT = vibrant(MIN_LIGHT_LUMA, TARGET_LIGHT_LUMA, 1f)
        val VIBRANT = vibrant(MIN_NORMAL_LUMA, TARGET_NORMAL_LUMA, MAX_NORMAL_LUMA)
        val DARK_VIBRANT = vibrant(0f, TARGET_DARK_LUMA, MAX_DARK_LUMA)
        val LIGHT_MUTED = muted(MIN_LIGHT_LUMA, TARGET_LIGHT_LUMA, 1f)
        val MUTED = muted(MIN_NORMAL_LUMA, TARGET_NORMAL_LUMA, MAX_NORMAL_LUMA)
        val DARK_MUTED = muted(0f, TARGET_DARK_LUMA, MAX_DARK_LUMA)
    }
}

/** AndroidX Palette's median-cut quantizer, on 5-bit-a-channel colors. */
internal class ColorCutQuantizer(pixels: IntArray, maxColors: Int, private val filters: List<Palette.Filter>) {
    private val tempHsl = FloatArray(3)
    private val histogram = IntArray(1 shl (QUANTIZE_WORD_WIDTH * 3))
    private val colors: IntArray
    val quantizedColors: List<Palette.Swatch>

    init {
        for (i in pixels.indices) {
            val quantized = quantizeFromRgb888(pixels[i])
            pixels[i] = quantized
            histogram[quantized]++
        }
        var distinct = 0
        for (color in histogram.indices) {
            if (histogram[color] > 0 && shouldIgnoreColor(color)) histogram[color] = 0
            if (histogram[color] > 0) distinct++
        }
        colors = IntArray(distinct)
        var at = 0
        for (color in histogram.indices) if (histogram[color] > 0) colors[at++] = color
        quantizedColors = if (distinct <= maxColors) {
            colors.map { Palette.Swatch(approximateToRgb888(it), histogram[it]) }
        } else {
            quantizePixels(maxColors)
        }
    }

    private fun quantizePixels(maxColors: Int): List<Palette.Swatch> {
        val queue = PriorityQueue<Vbox>(maxColors) { a, b -> b.volume - a.volume }
        queue.offer(Vbox(0, colors.size - 1))
        while (queue.size < maxColors) {
            val box = queue.poll()
            if (box != null && box.canSplit()) {
                queue.offer(box.splitBox())
                queue.offer(box)
            } else {
                break
            }
        }
        return queue.map { it.averageColor() }.filterNot { shouldIgnoreColor(it.rgb, it.hsl) }
    }

    private inner class Vbox(private val lowerIndex: Int, private var upperIndex: Int) {
        private var population = 0
        private var minRed = 0; private var maxRed = 0
        private var minGreen = 0; private var maxGreen = 0
        private var minBlue = 0; private var maxBlue = 0

        init { fitBox() }

        val volume: Int get() = (maxRed - minRed + 1) * (maxGreen - minGreen + 1) * (maxBlue - minBlue + 1)
        fun canSplit() = upperIndex + 1 - lowerIndex > 1

        fun fitBox() {
            minRed = Int.MAX_VALUE; minGreen = Int.MAX_VALUE; minBlue = Int.MAX_VALUE
            maxRed = Int.MIN_VALUE; maxGreen = Int.MIN_VALUE; maxBlue = Int.MIN_VALUE
            var count = 0
            for (i in lowerIndex..upperIndex) {
                val color = colors[i]
                count += histogram[color]
                val r = quantizedRed(color); val g = quantizedGreen(color); val b = quantizedBlue(color)
                if (r > maxRed) maxRed = r
                if (r < minRed) minRed = r
                if (g > maxGreen) maxGreen = g
                if (g < minGreen) minGreen = g
                if (b > maxBlue) maxBlue = b
                if (b < minBlue) minBlue = b
            }
            population = count
        }

        fun splitBox(): Vbox {
            check(canSplit()) { "Can not split a box with only 1 color" }
            val splitPoint = findSplitPoint()
            val newBox = Vbox(splitPoint + 1, upperIndex)
            upperIndex = splitPoint
            fitBox()
            return newBox
        }

        private fun longestColorDimension(): Int {
            val redLength = maxRed - minRed
            val greenLength = maxGreen - minGreen
            val blueLength = maxBlue - minBlue
            return when {
                redLength >= greenLength && redLength >= blueLength -> COMPONENT_RED
                greenLength >= redLength && greenLength >= blueLength -> COMPONENT_GREEN
                else -> COMPONENT_BLUE
            }
        }

        private fun findSplitPoint(): Int {
            val longest = longestColorDimension()
            modifySignificantOctet(colors, longest, lowerIndex, upperIndex)
            java.util.Arrays.sort(colors, lowerIndex, upperIndex + 1)
            modifySignificantOctet(colors, longest, lowerIndex, upperIndex)
            val midPoint = population / 2
            var count = 0
            for (i in lowerIndex..upperIndex) {
                count += histogram[colors[i]]
                if (count >= midPoint) return minOf(upperIndex - 1, i)
            }
            return lowerIndex
        }

        fun averageColor(): Palette.Swatch {
            var redSum = 0; var greenSum = 0; var blueSum = 0; var totalPopulation = 0
            for (i in lowerIndex..upperIndex) {
                val color = colors[i]
                val pop = histogram[color]
                totalPopulation += pop
                redSum += pop * quantizedRed(color)
                greenSum += pop * quantizedGreen(color)
                blueSum += pop * quantizedBlue(color)
            }
            val redMean = (redSum / totalPopulation.toFloat()).roundToInt()
            val greenMean = (greenSum / totalPopulation.toFloat()).roundToInt()
            val blueMean = (blueSum / totalPopulation.toFloat()).roundToInt()
            return Palette.Swatch(approximateToRgb888(redMean, greenMean, blueMean), totalPopulation)
        }
    }

    private fun shouldIgnoreColor(color565: Int): Boolean {
        val rgb = approximateToRgb888(color565)
        ColorUtils.colorToHSL(rgb, tempHsl)
        return shouldIgnoreColor(rgb, tempHsl)
    }

    private fun shouldIgnoreColor(rgb: Int, hsl: FloatArray): Boolean = filters.any { !it.isAllowed(rgb, hsl) }

    private companion object {
        const val COMPONENT_RED = -3
        const val COMPONENT_GREEN = -2
        const val COMPONENT_BLUE = -1
        const val QUANTIZE_WORD_WIDTH = 5
        const val QUANTIZE_WORD_MASK = (1 shl QUANTIZE_WORD_WIDTH) - 1

        /** Puts [dimension] in the color's top bits so a plain sort orders by it (done twice, it undoes itself). */
        fun modifySignificantOctet(a: IntArray, dimension: Int, lower: Int, upper: Int) {
            when (dimension) {
                COMPONENT_GREEN -> for (i in lower..upper) {
                    val color = a[i]
                    a[i] = (quantizedGreen(color) shl (QUANTIZE_WORD_WIDTH + QUANTIZE_WORD_WIDTH)) or
                        (quantizedRed(color) shl QUANTIZE_WORD_WIDTH) or quantizedBlue(color)
                }
                COMPONENT_BLUE -> for (i in lower..upper) {
                    val color = a[i]
                    a[i] = (quantizedBlue(color) shl (QUANTIZE_WORD_WIDTH + QUANTIZE_WORD_WIDTH)) or
                        (quantizedGreen(color) shl QUANTIZE_WORD_WIDTH) or quantizedRed(color)
                }
            }
        }

        fun quantizeFromRgb888(color: Int): Int {
            val r = modifyWordWidth((color shr 16) and 0xFF, 8, QUANTIZE_WORD_WIDTH)
            val g = modifyWordWidth((color shr 8) and 0xFF, 8, QUANTIZE_WORD_WIDTH)
            val b = modifyWordWidth(color and 0xFF, 8, QUANTIZE_WORD_WIDTH)
            return (r shl (QUANTIZE_WORD_WIDTH + QUANTIZE_WORD_WIDTH)) or (g shl QUANTIZE_WORD_WIDTH) or b
        }

        fun approximateToRgb888(r: Int, g: Int, b: Int): Int =
            (0xFF shl 24) or (modifyWordWidth(r, QUANTIZE_WORD_WIDTH, 8) shl 16) or
                (modifyWordWidth(g, QUANTIZE_WORD_WIDTH, 8) shl 8) or modifyWordWidth(b, QUANTIZE_WORD_WIDTH, 8)

        fun approximateToRgb888(color: Int): Int = approximateToRgb888(quantizedRed(color), quantizedGreen(color), quantizedBlue(color))

        fun quantizedRed(color: Int) = (color shr (QUANTIZE_WORD_WIDTH + QUANTIZE_WORD_WIDTH)) and QUANTIZE_WORD_MASK
        fun quantizedGreen(color: Int) = (color shr QUANTIZE_WORD_WIDTH) and QUANTIZE_WORD_MASK
        fun quantizedBlue(color: Int) = color and QUANTIZE_WORD_MASK

        fun modifyWordWidth(value: Int, currentWidth: Int, targetWidth: Int): Int {
            val newValue = if (targetWidth > currentWidth) value shl (targetWidth - currentWidth) else value shr (currentWidth - targetWidth)
            return newValue and ((1 shl targetWidth) - 1)
        }
    }
}
