package desktop.ui.components

import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Image

/**
 * Square covers for videos (the phone's data/VideoCovers.kt, GitHub #92), Settings → Text & icons → "Square covers for
 * videos": YouTube's video thumbnails (i.ytimg.com/vi/…) are 4:3 frames with black bars above and below a 16:9 picture,
 * so a video played as a song showed those bars in its square cover. With the setting on, the bars are trimmed (every
 * cover slot then crops the middle of the picture). The rule is the phone's `Letterbox`, as it is.
 */
object VideoCovers {
    /** A video thumbnail's address (the only pictures trimmed). */
    fun isVideoFrame(url: String): Boolean = url.contains("ytimg.com/vi")

    /** [image] without its letterbox bars; the same image when it has none. */
    fun trimmed(image: Image): Image {
        val w = image.width
        val h = image.height
        if (w < 8 || h < 8) return image
        val bitmap = Bitmap.makeFromImage(image)
        try {
            val pixels = IntArray(w * h)
            for (y in 0 until h) for (x in 0 until w) pixels[y * w + x] = bitmap.getColor(x, y)
            val (l, t, r, b) = content(pixels, w, h)
            if (l == 0 && t == 0 && r == w && b == h) return image
            val surface = Surface.makeRasterN32Premul(r - l, b - t)
            surface.canvas.drawImageRect(image, Rect.makeLTRB(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat()), Rect.makeWH((r - l).toFloat(), (b - t).toFloat()))
            return surface.makeImageSnapshot().also { surface.close() }
        } finally {
            bitmap.close()
        }
    }

    /** Below this in every channel a pixel counts as black (JPEG leaves bars a little above 0). */
    private const val DARK = 30

    /**
     * The picture inside [w]×[h] ARGB [pixels]: left, top, right, bottom (right and bottom exclusive). Bars are taken off
     * evenly (a letterbox is), each side by the smaller of what's black at either edge, so a dark sky at the top of a
     * picture isn't mistaken for a bar; at most a third of the frame each way.
     */
    fun content(pixels: IntArray, w: Int, h: Int): IntArray {
        fun dark(p: Int) = (p shr 16 and 255) < DARK && (p shr 8 and 255) < DARK && (p and 255) < DARK
        // A line is a bar when nearly all of it (98%) is black.
        fun rowDark(y: Int): Boolean {
            var lit = 0
            for (x in 0 until w) if (!dark(pixels[y * w + x])) lit++
            return lit <= w / 50
        }
        fun colDark(x: Int, top: Int, bottom: Int): Boolean {
            var lit = 0
            for (y in top until bottom) if (!dark(pixels[y * w + x])) lit++
            return lit <= (bottom - top) / 50
        }
        var top = 0
        while (top < h / 3 && rowDark(top)) top++
        var bottom = 0
        while (bottom < h / 3 && rowDark(h - 1 - bottom)) bottom++
        val bar = minOf(top, bottom)
        val t = bar
        val b = h - bar
        var left = 0
        while (left < w / 3 && colDark(left, t, b)) left++
        var right = 0
        while (right < w / 3 && colDark(w - 1 - right, t, b)) right++
        val side = minOf(left, right)
        return intArrayOf(side, t, w - side, b)
    }
}
