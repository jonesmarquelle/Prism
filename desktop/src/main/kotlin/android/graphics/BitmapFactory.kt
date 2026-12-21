package android.graphics

import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo

/**
 * Desktop stand-in for Android's BitmapFactory, for the shared code that reads a picture's bytes (Canvas's storyboard
 * sheets, JPEG or WebP): Skia decodes them. Null when the bytes are not a picture Skia reads, as on Android.
 */
object BitmapFactory {
    @JvmStatic
    fun decodeByteArray(data: ByteArray, offset: Int, length: Int): Bitmap? = runCatching {
        val bytes = if (offset == 0 && length == data.size) data else data.copyOfRange(offset, offset + length)
        // Skia's picture and pixels are native memory: both closed once the pixels are copied out.
        Image.makeFromEncoded(bytes).use { image ->
            val w = image.width
            val h = image.height
            org.jetbrains.skia.Bitmap().use { b ->
                b.allocPixels(ImageInfo(w, h, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL))
                if (!image.readPixels(b, 0, 0)) return null
                val raw = b.readPixels(b.imageInfo, w * 4, 0, 0) ?: return null
                // BGRA bytes, little-endian: one ARGB int per pixel.
                val px = IntArray(w * h)
                java.nio.ByteBuffer.wrap(raw).order(java.nio.ByteOrder.LITTLE_ENDIAN).asIntBuffer().get(px)
                Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            }
        }
    }.getOrNull()
}
