package android.graphics

import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo

/**
 * Desktop stand-in for the parts of Android's Bitmap the shared drawing uses (the player's backgrounds, the ambient
 * frost, the cover's colors): plain ARGB pixels. One made from a Compose picture ([androidx.compose.ui.graphics.asAndroidBitmap])
 * reads and writes that picture's own pixels, as on Android, so a blur done in place shows where the picture is drawn.
 */
class Bitmap private constructor(
    val width: Int,
    val height: Int,
    private var px: IntArray?,
    /** The Skia bitmap under a Compose picture, when this is that picture's pixels. */
    internal val skia: org.jetbrains.skia.Bitmap?,
) {
    enum class Config { ARGB_8888, RGB_565, HARDWARE }
    enum class CompressFormat { JPEG, PNG, WEBP }

    /** Writes these pixels to [out] as [format] (the shared holiday covers keep a picture of theirs this way). */
    fun compress(format: CompressFormat, quality: Int, out: java.io.OutputStream): Boolean = runCatching {
        val b = org.jetbrains.skia.Bitmap()
        b.allocPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL))
        writeSkia(b, pixels())
        val kind = when (format) {
            CompressFormat.JPEG -> org.jetbrains.skia.EncodedImageFormat.JPEG
            CompressFormat.PNG -> org.jetbrains.skia.EncodedImageFormat.PNG
            CompressFormat.WEBP -> org.jetbrains.skia.EncodedImageFormat.WEBP
        }
        val data = org.jetbrains.skia.Image.makeFromBitmap(b).encodeToData(kind, quality) ?: return false
        out.write(data.bytes)
        true
    }.getOrDefault(false)

    val isMutable: Boolean get() = true
    val config: Config get() = Config.ARGB_8888

    private fun pixels(): IntArray = px ?: readSkia(skia!!).also { if (skia == null) px = it }

    fun getPixel(x: Int, y: Int): Int = pixels()[y * width + x]

    fun getPixels(out: IntArray, offset: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) {
        val all = pixels()
        for (row in 0 until h) System.arraycopy(all, (y + row) * width + x, out, offset + row * stride, w)
    }

    fun setPixels(src: IntArray, offset: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) {
        val all = if (skia != null) readSkia(skia) else pixels()
        for (row in 0 until h) System.arraycopy(src, offset + row * stride, all, (y + row) * width + x, w)
        if (skia != null) writeSkia(skia, all) else px = all
    }

    fun copy(@Suppress("UNUSED_PARAMETER") config: Config, @Suppress("UNUSED_PARAMETER") mutable: Boolean): Bitmap =
        Bitmap(width, height, pixels().copyOf(), null)

    fun prepareToDraw() {}
    fun recycle() {}

    /** These pixels as a Compose picture. */
    fun toImageBitmap(): androidx.compose.ui.graphics.ImageBitmap {
        if (skia != null) return androidx.compose.ui.graphics.asComposeImageBitmap(skia)
        val b = org.jetbrains.skia.Bitmap()
        b.allocPixels(ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL))
        writeSkia(b, pixels())
        return androidx.compose.ui.graphics.asComposeImageBitmap(b)
    }

    companion object {
        @JvmStatic fun createBitmap(px: IntArray, w: Int, h: Int, @Suppress("UNUSED_PARAMETER") config: Config): Bitmap =
            Bitmap(w, h, px.copyOf(w * h), null)

        @JvmStatic fun createBitmap(w: Int, h: Int, @Suppress("UNUSED_PARAMETER") config: Config): Bitmap = Bitmap(w, h, IntArray(w * h), null)

        /** A smaller (or larger) copy, sampled at each new pixel's middle. */
        @JvmStatic fun createScaledBitmap(src: Bitmap, w: Int, h: Int, @Suppress("UNUSED_PARAMETER") filter: Boolean): Bitmap {
            if (w == src.width && h == src.height) return src
            val from = src.pixels()
            val out = IntArray(w * h)
            for (y in 0 until h) {
                val sy = ((y + 0.5f) * src.height / h).toInt().coerceIn(0, src.height - 1)
                for (x in 0 until w) out[y * w + x] = from[sy * src.width + ((x + 0.5f) * src.width / w).toInt().coerceIn(0, src.width - 1)]
            }
            return Bitmap(w, h, out, null)
        }

        /** The pixels of a Compose picture's Skia bitmap, live. */
        internal fun over(skia: org.jetbrains.skia.Bitmap): Bitmap = Bitmap(skia.width, skia.height, null, skia)

        private fun info(w: Int, h: Int) = ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)

        private fun readSkia(b: org.jetbrains.skia.Bitmap): IntArray {
            val w = b.width; val h = b.height
            val bytes: ByteArray = b.readPixels(info(w, h), w * 4, 0, 0) ?: return IntArray(w * h)
            return IntArray(w * h) { i ->
                val o = i * 4
                ((bytes[o + 3].toInt() and 0xFF) shl 24) or ((bytes[o + 2].toInt() and 0xFF) shl 16) or
                    ((bytes[o + 1].toInt() and 0xFF) shl 8) or (bytes[o].toInt() and 0xFF)
            }
        }

        private fun writeSkia(b: org.jetbrains.skia.Bitmap, px: IntArray) {
            val bytes = ByteArray(px.size * 4)
            for (i in px.indices) {
                val p = px[i]; val o = i * 4
                bytes[o] = p.toByte(); bytes[o + 1] = (p shr 8).toByte(); bytes[o + 2] = (p shr 16).toByte(); bytes[o + 3] = (p ushr 24).toByte()
            }
            // The picture's Skia bitmap takes the new pixels; Compose draws it from them (desktop pictures aren't cached
            // on the graphics chip, so the next draw shows the change, as on Android).
            b.installPixels(info(b.width, b.height), bytes, b.width * 4)
            b.notifyPixelsChanged()
        }
    }
}
