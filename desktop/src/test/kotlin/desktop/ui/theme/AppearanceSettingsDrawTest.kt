package desktop.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.ColorUtils
import androidx.compose.ui.graphics.toArgb
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ArtworkChange
import com.prism.music.data.prefs.ArtworkSwatch
import com.prism.music.data.prefs.ButtonShape
import com.prism.music.data.prefs.ColorSource
import com.prism.music.data.prefs.ContrastLevel
import com.prism.music.data.prefs.CoverShape
import com.prism.music.data.prefs.Corners
import com.prism.music.data.prefs.GlassKind
import com.prism.music.data.prefs.LightStyle
import com.prism.music.data.prefs.SurfaceTint
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.data.prefs.TypeSpacing
import com.prism.music.data.prefs.TypeWeight
import com.prism.music.ui.theme.GlassSurface
import com.prism.music.ui.theme.LocalHazeState
import com.prism.music.ui.theme.glassSource
import desktop.ui.components.CoverArt
import desktop.ui.components.PrimaryActionButton
import desktop.ui.components.SecondaryActionButton
import dev.chrisbanes.haze.rememberHazeState
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Theme & colors and Text & icons change what the desktop draws: a sample of its parts (page, words, the three cover
 * shapes, Play and Shuffle, a card, the light, glass over stripes) is drawn with each setting changed on its own and
 * compared with Prism's defaults. Through the shared theme (desktop.ui.theme.PrismDesktopTheme and the phone's Theme.kt).
 */
class AppearanceSettingsDrawTest {
    private val shots = File("build/shots/lyricslook").apply { mkdirs() }
    private val green = Color(0xFF2EC27E)
    private val base = AppSettings().copy(themeMode = ThemeMode.LIGHT)

    @Composable
    private fun Sample() {
        val colors = PrismDesktopTheme.colors
        val shapes = PrismDesktopTheme.shapes
        val haze = rememberHazeState()
        Box(Modifier.fillMaxSize().background(colors.material.background)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Made-up page title", style = MaterialTheme.typography.headlineSmall, color = colors.material.onBackground)
                Text("A few made-up words to read here", style = MaterialTheme.typography.bodyLarge, color = colors.material.onSurfaceVariant)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    CoverArt(null, "song", shapes.smallArt, Modifier.size(56.dp))
                    CoverArt(null, "album", shapes.art, Modifier.size(56.dp))
                    CoverArt(null, "artist", shapes.artistArt, Modifier.size(56.dp))
                    Box(Modifier.size(90.dp, 56.dp).clip(shapes.card).background(colors.tileSurface))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PrimaryActionButton("Play", desktop.ui.theme.PrismIcons.Play, {}, "play")
                    SecondaryActionButton("Shuffle", desktop.ui.theme.PrismIcons.Shuffle, {}, "shuffle")
                }
                Box(Modifier.size(300.dp, 10.dp).background(PrismDesktopTheme.spectrumBrush(colors)))
                Box(Modifier.size(300.dp, 60.dp)) {
                    Row(Modifier.fillMaxSize().glassSource(haze, true, Color.Black)) {
                        repeat(30) { i -> Box(Modifier.width(10.dp).fillMaxHeight().background(if (i % 2 == 0) Color.White else Color.Black)) }
                    }
                    CompositionLocalProvider(LocalHazeState provides haze) {
                        GlassSurface(Modifier.padding(start = 60.dp, top = 8.dp).size(180.dp, 44.dp), shape = shapes.card, onMedia = false, elevation = 0.dp) {}
                    }
                }
            }
        }
    }

    private fun draw(name: String, settings: AppSettings): IntArray {
        val scene = ImageComposeScene(360, 340, Density(1f)) {
            PrismDesktopTheme(settings = settings, artworkColor = green, systemDark = false) { Sample() }
        }
        try {
            scene.render(0L).close()
            val image = scene.render(1_500_000_000L)
            File(shots, "appearance-$name.png").writeBytes(image.encodeToData(EncodedImageFormat.PNG)!!.bytes)
            val bmp = Bitmap.makeFromImage(image)
            val px = IntArray(image.width * image.height) { bmp.getColor(it % image.width, it / image.width) }
            bmp.close(); image.close()
            return px
        } finally {
            scene.close()
        }
    }

    private fun assertChanges(setting: String, from: AppSettings, to: AppSettings, atLeast: Int = 60) {
        val a = draw("$setting-from", from)
        val b = draw("$setting-to", to)
        val n = a.indices.count { a[it] != b[it] }
        assertTrue("$setting changes the drawing ($n pixels)", n > atLeast)
    }

    @Test fun themeMode() = assertChanges("theme_mode", base, base.copy(themeMode = ThemeMode.DARK), atLeast = 50_000)
    @Test fun colorSource() = assertChanges("color_source", base, base.copy(colorSource = ColorSource.ARTWORK))
    @Test fun glassKind() {
        val liquid = base.copy(liquidGlass = true)
        assertChanges("glass_kind", liquid, liquid.copy(glassKind = GlassKind.CLEAR))
    }
    @Test fun lightStyle() = assertChanges("light_style", base, base.copy(lightStyle = LightStyle.WHITE))
    // Automatic is the accent's hint in Spectrum (what Accent at full strength gives): Neutral takes it away.
    @Test fun surfaceTint() = assertChanges("surface_tint", base, base.copy(surfaceTint = SurfaceTint.NEUTRAL), atLeast = 20_000)
    @Test fun contrastLevel() = assertChanges("contrast_level", base, base.copy(contrast = ContrastLevel.HIGH))
    @Test fun corners() = assertChanges("corners", base, base.copy(corners = Corners.SHARP))
    @Test fun songCoverShape() = assertChanges("cover_shape_songs", base, base.copy(shapes = base.shapes.copy(songs = CoverShape.CIRCLE)))
    @Test fun albumCoverShape() = assertChanges("cover_shape_albums", base, base.copy(shapes = base.shapes.copy(albums = CoverShape.FLOWER)))
    @Test fun artistPictureShape() = assertChanges("cover_shape_artists", base, base.copy(shapes = base.shapes.copy(artists = CoverShape.SQUARE)))
    @Test fun buttonShape() = assertChanges("button_shape", base, base.copy(shapes = base.shapes.copy(button = ButtonShape.SQUARE)))
    @Test fun typeWeight() = assertChanges("type_weight", base, base.copy(type = base.type.copy(weight = TypeWeight.BOLD)))
    @Test fun typeSpacing() = assertChanges("type_spacing", base, base.copy(type = base.type.copy(spacing = TypeSpacing.WIDE)))

    /** A made-up cover: a big field of dull olive and a smaller band of bright magenta. */
    private fun cover(): ImageBitmap {
        val surface = Surface.makeRasterN32Premul(160, 160)
        surface.canvas.drawRect(Rect.makeWH(160f, 160f), Paint().apply { color = org.jetbrains.skia.Color.makeRGB(110, 120, 80) })
        surface.canvas.drawRect(Rect.makeXYWH(0f, 110f, 160f, 50f), Paint().apply { color = org.jetbrains.skia.Color.makeRGB(235, 20, 200) })
        return surface.makeImageSnapshot().toComposeImageBitmap()
    }

    @Test
    fun artworkSwatchPicksADifferentCoverColor() {
        val img = cover()
        val vibrant = ArtworkColors.of(img, ArtworkSwatch.VIBRANT, vivid = false).accent
        val muted = ArtworkColors.of(img, ArtworkSwatch.MUTED, vivid = false).accent
        assertNotEquals("Vibrant and Muted take different colors from one cover", vibrant, muted)
    }

    @Test
    fun artworkChangeSetsHowFastTheAccentMoves() {
        fun hue(c: Color) = FloatArray(3).also { ColorUtils.colorToHSL(c.toArgb(), it) }[0]
        fun primaryAfter(change: ArtworkChange, ms: Long): Color {
            var art by mutableStateOf(Color(0xFFE53935))
            var primary = Color.Unspecified
            val s = base.copy(colorSource = ColorSource.ARTWORK, artworkChange = change)
            val scene = ImageComposeScene(40, 40, Density(1f)) {
                PrismDesktopTheme(settings = s, artworkColor = art, systemDark = false) { primary = MaterialTheme.colorScheme.primary }
            }
            try {
                scene.render(0L).close()
                scene.render(3_000_000_000L).close()
                art = Color(0xFF1E88E5)
                scene.render(3_016_000_000L).close()
                scene.render((3_016L + ms) * 1_000_000L).close()
                return primary
            } finally {
                scene.close()
            }
        }
        // 300 ms after a blue cover follows a red one: "At once" is already blue, "Slow fade" still on its way.
        val instant = hue(primaryAfter(ArtworkChange.INSTANT, 300))
        val slow = hue(primaryAfter(ArtworkChange.SLOW, 300))
        val gap = kotlin.math.abs(((instant - slow + 540f) % 360f) - 180f)
        assertTrue("instant $instant against slow $slow", gap > 10f)
    }
}
