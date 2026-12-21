package desktop.video

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.onSizeChanged
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.FilterMipmap
import org.jetbrains.skia.FilterMode
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.MipmapMode
import org.jetbrains.skia.Rect

/** How a picture fills its box: [CROP] fills it (the edges cut), [FIT] shows it whole (bars where it doesn't fill). */
enum class VideoFit { CROP, FIT }

/**
 * Where a picture of [srcW]×[srcH] is drawn in a box of [boxW]×[boxH] (pure; [VideoSurface] draws with it): the part of
 * the picture to take and where it lands. [focusX]/[focusY] (0..1) say which part a crop keeps (0.5: the middle).
 */
fun videoRects(
    srcW: Int, srcH: Int, boxW: Float, boxH: Float, fit: VideoFit, focusX: Float = 0.5f, focusY: Float = 0.5f,
    /**
     * B30: black bars baked into the frame, as shares of its width and height (left, top, right, bottom): only the
     * picture inside them is shown. Bars leaving less than a tenth are ignored, as on the phone (cropTransform).
     */
    bars: FloatArray? = null,
): Pair<Rect, Rect> {
    if (srcW <= 0 || srcH <= 0 || boxW <= 0f || boxH <= 0f) return Rect.makeWH(0f, 0f) to Rect.makeWH(0f, 0f)
    val across = bars?.let { 1f - it[0] - it[2] }?.takeIf { it > 0.1f } ?: 1f
    val down = bars?.let { 1f - it[1] - it[3] }?.takeIf { it > 0.1f } ?: 1f
    val x0 = if (across == 1f) 0f else bars!![0] * srcW
    val y0 = if (down == 1f) 0f else bars!![1] * srcH
    val pw = srcW * across
    val ph = srcH * down
    val src = pw / ph
    val box = boxW / boxH
    return when (fit) {
        VideoFit.CROP -> {
            // Take the largest part of the picture with the box's shape.
            val (w, h) = if (src > box) ph * box to ph else pw to pw / box
            val x = x0 + (pw - w) * focusX.coerceIn(0f, 1f)
            val y = y0 + (ph - h) * focusY.coerceIn(0f, 1f)
            Rect.makeXYWH(x, y, w, h) to Rect.makeWH(boxW, boxH)
        }
        VideoFit.FIT -> {
            val (w, h) = if (src > box) boxW to boxW / src else boxH * src to boxH
            Rect.makeXYWH(x0, y0, pw, ph) to Rect.makeXYWH((boxW - w) / 2, (boxH - h) / 2, w, h)
        }
    }
}

/** The frame on screen for one [VideoStream] (from [rememberVideoPicture]); [VideoImage] draws it, as often as wanted. */
class VideoPicture internal constructor(val stream: VideoStream) {
    internal var image by mutableStateOf<Image?>(null)
    internal var version by mutableIntStateOf(0)
    /** The time of the frame shown (its stream's), read with [version]. */
    var shownMs: Long = 0; internal set

    /** A frame has been shown (the picture is ready: the cover under it can go). */
    val ready: Boolean get() = image != null

    /** The frame's width over its height (1 until the first frame). */
    val aspect: Float get() = image?.let { it.width.toFloat() / it.height } ?: stream.info?.aspect ?: 1f
}

/**
 * A [VideoStream]'s pictures, picked as [clock] says (F2). The clock is the player's position (a music video: picture
 * only, the sound is the player's) or a loop's own ([LoopClock]: Canvas). [running]: the clock moves, so the next frame
 * is looked for every screen frame; otherwise only now and then (a paused song, a seek while paused) and the decoder
 * rests with a few frames ready. Nothing here sets the time. [onFrame] hears each frame shown (before its memory goes
 * back to the decoder: read its time and size, not its pixels).
 */
@Composable
fun rememberVideoPicture(stream: VideoStream, clock: () -> Long, running: Boolean, onFrame: ((VideoFrame) -> Unit)? = null): VideoPicture {
    val picture = remember(stream) { VideoPicture(stream) }
    val clockNow by rememberUpdatedState(clock)
    val frameHeard by rememberUpdatedState(onFrame)
    DisposableEffect(stream) { onDispose { picture.image?.close(); picture.image = null } }
    LaunchedEffect(stream, running) {
        while (isActive) {
            if (running) withFrameNanos { } else delay(IDLE_CHECK_MS)
            // The frame on screen is the picture's (it outlives this loop, which starts again when the song pauses or
            // plays): a paused song moved while nothing is decoded still finds the picture's frame and seeks.
            val shownMs = picture.shownMs.takeIf { picture.ready }
            val pick = FramePicker.pick(stream.queuedTimes(), clockNow(), shownMs, stream.seeking, stream.ended)
            pick.seekTo?.let { stream.seek(it) }
            if (!pick.show) continue
            val f = stream.take(pick.drop) ?: continue
            val next = Image.makeRaster(ImageInfo(f.width, f.height, ColorType.BGRA_8888, ColorAlphaType.OPAQUE), f.pixels, f.width * 4)
            frameHeard?.invoke(f)
            stream.recycle(f)
            picture.image?.close()
            picture.image = next
            picture.shownMs = f.timeMs
            picture.version++
        }
    }
    return picture
}

/**
 * Draws [picture]'s frame in this box, cropped or whole ([fit], [focusX]/[focusY] for which part a crop keeps).
 * [sizesStream]: this view tells the decoder how big a frame is worth (the largest view of a picture does; a blurred
 * copy behind it doesn't need to).
 */
@Composable
fun VideoImage(
    picture: VideoPicture,
    modifier: Modifier = Modifier,
    fit: VideoFit = VideoFit.CROP,
    focusX: Float = 0.5f,
    focusY: Float = 0.5f,
    sizesStream: Boolean = true,
    /** Black bars in the frame to leave out ([videoRects]). */
    bars: FloatArray? = null,
    /** Where a crop sits across, by the shown frame's time (a loop's scenes each have their own); else [focusX]. */
    focusAt: ((Long) -> Float)? = null,
) {
    Canvas(if (sizesStream) modifier.onSizeChanged { picture.stream.setMaxSize(it.width, it.height) } else modifier) {
        picture.version // a new frame redraws
        val img = picture.image ?: return@Canvas
        val fx = focusAt?.invoke(picture.shownMs) ?: focusX
        val (src, dst) = videoRects(img.width, img.height, size.width, size.height, fit, fx, focusY, bars)
        drawIntoCanvas { it.nativeCanvas.drawImageRect(img, src, dst, FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE), null, true) }
    }
}

/** A [VideoStream] drawn in one box: [rememberVideoPicture] and [VideoImage] together. */
@Composable
fun VideoSurface(
    stream: VideoStream,
    clock: () -> Long,
    running: Boolean,
    modifier: Modifier = Modifier,
    fit: VideoFit = VideoFit.CROP,
    focusX: Float = 0.5f,
    focusY: Float = 0.5f,
    onFrame: ((VideoFrame) -> Unit)? = null,
) = VideoImage(rememberVideoPicture(stream, clock, running, onFrame), modifier, fit, focusX, focusY)

/** How often a resting picture (a paused song) looks at the clock, in ms. */
private const val IDLE_CHECK_MS = 120L
