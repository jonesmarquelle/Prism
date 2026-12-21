package coil3.compose

import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import coil3.DesktopImages

/**
 * Desktop stand-in for Coil's AsyncImage, as the shared player and backgrounds use it: loads [model] (a web address, a
 * file, or a request) through [DesktopImages] and draws it, nothing until it's in.
 */
@Composable
fun AsyncImage(
    model: Any?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit,
    alignment: Alignment = Alignment.Center,
    alpha: Float = 1f,
    onState: ((AsyncImagePainter.State) -> Unit)? = null,
) {
    var picture by remember(model) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(model) {
        picture = runCatching { DesktopImages.of(model) }.getOrNull()
        picture?.let { onState?.invoke(AsyncImagePainter.State.Success(BitmapPainter(it))) }
            ?: onState?.invoke(AsyncImagePainter.State.Error)
    }
    val shown = picture
    if (shown != null) {
        val painter = remember(shown) { BitmapPainter(shown) }
        Image(painter, contentDescription, modifier, alignment = alignment, contentScale = contentScale, alpha = alpha)
    } else androidx.compose.foundation.layout.Box(modifier)
}

/** Coil's painter states, as far as the shared code asks (a picture that has loaded). */
object AsyncImagePainter {
    sealed interface State {
        class Success(val painter: Painter) : State
        data object Error : State
        data object Loading : State
    }
}

/** Coil's rememberAsyncImagePainter, as the shared Replay card asks for a cover: empty until the picture is in. */
@Composable
fun rememberAsyncImagePainter(model: Any?): Painter {
    var picture by remember(model) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(model) { picture = runCatching { DesktopImages.of(model) }.getOrNull() }
    val shown = picture
    return remember(shown) { shown?.let { BitmapPainter(it) } ?: androidx.compose.ui.graphics.painter.ColorPainter(androidx.compose.ui.graphics.Color.Transparent) }
}
