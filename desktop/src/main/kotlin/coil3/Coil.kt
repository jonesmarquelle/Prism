package coil3

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult

/**
 * Desktop stand-ins for the few parts of Coil (the phone's picture loader) the shared drawing uses. Pictures come from
 * the desktop's own loader (desktop.ui.components.DesktopImageLoader), which the desktop hands over through [load];
 * files load from disk. With no loader (tests, offline), nothing loads and the shared code draws its fallback.
 */
object DesktopImages {
    /** Loads a web picture; set by the desktop (desktop.ui.shared.SharedDrawing). */
    @Volatile var load: (suspend (String) -> ImageBitmap?)? = null

    /** [data] (a web address, a file, or a request) as a picture, or null. */
    suspend fun of(data: Any?): ImageBitmap? = when (data) {
        null -> null
        is ImageRequest -> of(data.data)
        is java.io.File -> kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { org.jetbrains.skia.Image.makeFromEncoded(data.readBytes()).toComposeImageBitmap() }.getOrNull()
        }
        is String -> if (data.startsWith("http")) load?.invoke(data) else of(java.io.File(data.removePrefix("file:")))
        else -> of(data.toString())
    }
}

/** A loaded picture (Coil's Image). */
class Image(val bitmap: ImageBitmap)

/** The picture as Android's Bitmap (the desktop's), [scaled] to the request's size when one was asked for. */
fun Image.toBitmap(): android.graphics.Bitmap = bitmap.asAndroidBitmap().let { android.graphics.Bitmap.createBitmap(
    IntArray(it.width * it.height).also { px -> it.getPixels(px, 0, it.width, 0, 0, it.width, it.height) }, it.width, it.height,
    android.graphics.Bitmap.Config.ARGB_8888,
) }

/** Coil's shared loader. */
class ImageLoader internal constructor() {
    suspend fun execute(request: ImageRequest): ImageResult {
        val img = runCatching { DesktopImages.of(request.data) }.getOrNull() ?: return ErrorResult(null)
        return SuccessResult(Image(scaled(img, request.sizePx)))
    }

    /** At most [px] on its longer side, as Coil decodes to a request's size. */
    private fun scaled(img: ImageBitmap, px: Int?): ImageBitmap {
        if (px == null || px <= 0 || maxOf(img.width, img.height) <= px) return img
        val k = px.toFloat() / maxOf(img.width, img.height)
        val w = (img.width * k).toInt().coerceAtLeast(1); val h = (img.height * k).toInt().coerceAtLeast(1)
        val out = ImageBitmap(w, h)
        androidx.compose.ui.graphics.Canvas(out).drawImageRect(
            img, androidx.compose.ui.unit.IntOffset.Zero, androidx.compose.ui.unit.IntSize(img.width, img.height),
            androidx.compose.ui.unit.IntOffset.Zero, androidx.compose.ui.unit.IntSize(w, h),
            androidx.compose.ui.graphics.Paint().apply { filterQuality = androidx.compose.ui.graphics.FilterQuality.Medium },
        )
        return out
    }
}

object SingletonImageLoader {
    private val one = ImageLoader()
    @Suppress("UNUSED_PARAMETER")
    fun get(context: android.content.Context): ImageLoader = one
}
