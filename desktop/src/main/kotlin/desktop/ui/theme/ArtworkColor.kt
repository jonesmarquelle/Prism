package desktop.ui.theme

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.palette.graphics.Palette
import com.prism.music.data.model.Song
import com.prism.music.data.model.hiRes
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ArtworkChange
import com.prism.music.data.prefs.ArtworkSwatch
import com.prism.music.ui.theme.SpectrumPresets
import com.prism.music.ui.theme.pickSwatch
import desktop.ui.components.DesktopImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * A cover's colors, the phone's way (MainActivity's rememberArtworkColor): AndroidX Palette's swatches (the desktop's
 * copy, androidx.palette.graphics), the accent picked from them by the shared [pickSwatch] (Vibrant, Muted or Dominant,
 * "Always colorful"), and the light "From the cover" from the swatches that cover at least 2% of the picture.
 */
object ArtworkColors {
    class Result(val accent: Color?, val coverStops: List<Int>)

    fun of(image: ImageBitmap, swatch: ArtworkSwatch, vivid: Boolean): Result = of(Palette.from(image).generate(), swatch, vivid)

    fun of(palette: Palette, swatch: ArtworkSwatch, vivid: Boolean): Result {
        val p = palette
        // A tint on a speck of the picture isn't the cover's color (#236): swatches under 2% of it are left out.
        val total = p.swatches.sumOf { it.population }.coerceAtLeast(1)
        val stops = SpectrumPresets.fromCover(
            listOfNotNull(p.vibrantSwatch, p.lightVibrantSwatch, p.darkVibrantSwatch, p.mutedSwatch, p.lightMutedSwatch, p.dominantSwatch)
                .filter { it.population * 50 >= total }.map { it.rgb or (0xFF shl 24) },
        )
        return Result(pickSwatch(p, swatch, vivid)?.let { Color(it) }, stops)
    }
}

/**
 * The playing [song]'s cover color for the theme (the accent when it follows the artwork), loaded through [loader] at
 * the phone's size (160 px); null until a cover has given one. Also moves the light "From the cover" to the new cover's
 * colors, fading at the accent's pace unless motion is reduced (the phone's #254).
 */
@Composable
fun rememberArtworkColor(song: Song?, settings: AppSettings, loader: DesktopImageLoader?): Color? {
    var color by remember { mutableStateOf<Color?>(null) }
    val swatch = settings.artworkSwatch
    val vivid = settings.artworkVivid
    val art = song?.thumbnail
    // "New albums only": songs from the same album keep the color; otherwise every cover is looked at.
    val key = if (settings.artworkChange == ArtworkChange.ALBUM) (song?.album?.id ?: song?.album?.title ?: art) else art
    LaunchedEffect(key, swatch, vivid, loader) {
        val url = art ?: return@LaunchedEffect
        val l = loader ?: return@LaunchedEffect
        val image = runCatching { l.load(hiRes(url, 160) ?: url) }.getOrNull() ?: return@LaunchedEffect
        val made = withContext(Dispatchers.Default) { runCatching { ArtworkColors.of(image, swatch, vivid) }.getOrNull() }
            ?: return@LaunchedEffect
        made.accent?.let { color = it }
        val old = SpectrumPresets.coverStops
        val ms = if (settings.reduceMotion) 0 else settings.artworkChange.ms
        if (ms <= 0 || old.size < 2 || settings.spectrumPreset != SpectrumPresets.COVER) {
            SpectrumPresets.coverStops = made.coverStops
            return@LaunchedEffect
        }
        val start = withFrameMillis { it }
        while (true) {
            val t = ((withFrameMillis { it } - start) / ms.toFloat()).coerceIn(0f, 1f)
            SpectrumPresets.coverStops = SpectrumPresets.fadeStops(old, made.coverStops, FastOutSlowInEasing.transform(t))
            if (t >= 1f) break
            delay(40)
        }
        SpectrumPresets.coverStops = made.coverStops
    }
    return color
}

/**
 * The color of a page's picture ([art]: an album's or playlist's cover), made readable on the page's background (the
 * phone's LocalPageColor, ui/components/Frosted.kt): the cover's swatch as Theme & colors picks it. Null until it has
 * loaded, and with no picture loader (tests and previews without one).
 */
@Composable
fun rememberPageColor(art: String?): Color? {
    val loader = desktop.ui.components.LocalDesktopImageLoader.current
    val settings = PrismDesktopTheme.settings
    val background = PrismDesktopTheme.colors.material.background
    var color by remember(art) { mutableStateOf<Color?>(null) }
    LaunchedEffect(art, loader, settings.artworkSwatch, settings.artworkVivid) {
        val url = art?.takeIf { it.startsWith("http") } ?: return@LaunchedEffect
        val l = loader ?: return@LaunchedEffect
        val image = runCatching { l.load(hiRes(url, 160) ?: url) }.getOrNull() ?: return@LaunchedEffect
        color = withContext(Dispatchers.Default) { runCatching { ArtworkColors.of(image, settings.artworkSwatch, settings.artworkVivid).accent }.getOrNull() }
    }
    return color?.let { com.prism.music.ui.theme.readableOn(it, background) }
}
