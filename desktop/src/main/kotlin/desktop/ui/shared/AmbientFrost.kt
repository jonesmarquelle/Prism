package desktop.ui.shared

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import com.prism.music.data.prefs.LightStyle
import com.prism.music.data.prefs.SurfaceTint
import com.prism.music.ui.components.AmbientFrostHeight
import com.prism.music.ui.components.ambientTintTone
import com.prism.music.ui.components.drawFrostedBackdrop
import com.prism.music.ui.components.rememberArtPalette
import com.prism.music.ui.components.rememberFrost
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.LocalIsDark
import kotlin.random.Random

/**
 * The phone's Ambient background (its AmbientFrost, ui/components/Frosted.kt) on the desktop: the cover of what's playing
 * (or what played last), frosted, behind the app's own pages, by the phone's drawing (drawFrostedBackdrop) with its page
 * tint, White light and Plain rules. One difference: the phone's grain is one pixel per dot, made for a phone's dense
 * screen; at a computer's pixel size those dots read as a pattern rather than frost, so it is laid on lighter there
 * ([desktopGrainAlpha]). Shown where the phone shows it ([com.prism.music.ui.theme.ambientFrostShown]); the caller checks.
 */
@Composable
fun DesktopAmbientFrost(modifier: Modifier = Modifier) {
    val c = LocalContainer.current
    val current by c.player.currentSong.collectAsState()
    val recent by c.library.recent.collectAsState()
    val url = current?.thumbnail ?: recent.firstOrNull()?.thumbnail
    val frost = rememberFrost(url)
    val palette = rememberArtPalette(url)
    val dark = LocalIsDark.current
    val settings = LocalAppSettings.current
    val bg = MaterialTheme.colorScheme.background
    val shown by animateFloatAsState(if (frost != null) 1f else 0f, tween(500), label = "frost")
    val pageTint = when (settings.surfaceTint) {
        SurfaceTint.ACCENT -> MaterialTheme.colorScheme.primary
        SurfaceTint.CUSTOM -> Color(settings.surfaceColor)
        else -> null
    }
    val mono = settings.lightStyle == LightStyle.WHITE || settings.surfaceTint == SurfaceTint.NEUTRAL
    val tintFilter = remember(pageTint, settings.surfaceTintStrength, dark) { pageTint?.let { ambientTintTone(dark, it, settings.surfaceTintStrength) } }
    val grain = remember { ShaderBrush(ImageShader(desktopGrain, TileMode.Repeated, TileMode.Repeated)) }
    Canvas(modifier.fillMaxSize()) {
        drawFrostedBackdrop(
            frost?.image, shown, if (tintFilter != null) null else palette, bg, AmbientFrostHeight.toPx(), 0f, 0f, dark, settings.pureBlack,
            false, mono, true, tintFilter,
        )
        drawRect(grain, alpha = desktopGrainAlpha(dark, density))
    }
}

/** The phone's density its grain was made for (a typical phone's ~420 dpi, 2.6 to 3 pixels a dp). */
private const val PHONE_DENSITY = 2.75f

/**
 * How strongly the grain is laid on at [density] pixels a dp: the phone's strength (0.5 dark, 0.35 light) at a phone's
 * density, less in step with a screen's bigger pixels, never under a third of it so the frost keeps some texture.
 */
fun desktopGrainAlpha(dark: Boolean, density: Float): Float =
    (if (dark) 0.5f else 0.35f) * (density / PHONE_DENSITY).coerceIn(0.34f, 1f)

/** The phone's grain, made the same way (a private value there). */
private val desktopGrain: ImageBitmap by lazy {
    val n = 96
    val rnd = Random(7)
    val px = IntArray(n * n) { if (rnd.nextBoolean()) 0x22FFFFFF else 0x22000000 }
    Bitmap.createBitmap(px, n, n, Bitmap.Config.ARGB_8888).asImageBitmap()
}
