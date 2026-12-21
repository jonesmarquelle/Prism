package desktop.ui.settings.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import dev.chrisbanes.haze.hazeSource
import com.prism.music.ui.theme.LocalArtworkColor
import com.prism.music.ui.theme.ThemeColors
import com.prism.music.ui.theme.dynamicSchemes
import com.prism.music.ui.theme.seedFor
import com.prism.music.ui.theme.themeColors

/*
 * The settings pages' examples: small Prism pages drawn in the colors and shapes a choice would give, worked out by the
 * same code as the app's theme (the phone's themeColors, shared), so what a card shows is what picking it does.
 */

/** What [s] looks like on a [dark] (or light) page: the phone's rememberColors (ColorSamples.kt). */
@Composable
fun rememberColors(s: AppSettings, dark: Boolean): ThemeColors {
    val context = LocalContext.current
    val seed = seedFor(s, dark, LocalArtworkColor.current)
    return remember(s, dark, seed) { themeColors(s, dark, seed, dynamicSchemes(s, context)) }
}

/** A light in a pick sheet: its ring and strip on the page's own background. */
@Composable
fun LightSwatch(c: ThemeColors) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxWidth().height(64.dp).clip(shape).background(c.scheme.background).border(1.dp, c.line, shape)) {
        Row(Modifier.fillMaxSize().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(CircleShape).border(4.dp, Brush.sweepGradient(c.ring), CircleShape))
            Spacer(Modifier.width(12.dp))
            Box(Modifier.weight(1f).height(12.dp).clip(CircleShape).background(Brush.horizontalGradient(*c.run.toTypedArray())))
        }
    }
}

/** The light alone, as the phone's LightStrip: a progress line and a ring. */
@Composable
fun LightStrip(c: ThemeColors) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().height(40.dp).clip(shape).background(c.scheme.background).border(1.dp, c.line, shape).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.weight(1f).height(6.dp).clip(CircleShape).background(Brush.horizontalGradient(*c.run.toTypedArray())))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.size(18.dp).clip(CircleShape).border(2.dp, Brush.sweepGradient(c.ring), CircleShape))
    }
}

/**
 * A small Prism page in [c]'s colors: the page, a title and two lines of text, a card, an accent word, the light's
 * progress line and the play button. The Theme & colors page shows one dark and one light side by side.
 */
@Composable
fun PageSample(c: ThemeColors, modifier: Modifier = Modifier, label: String? = null) {
    val shape = RoundedCornerShape(14.dp)
    val sc = c.scheme
    Column(
        modifier.clip(shape).background(sc.background).border(1.dp, c.line, shape).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (label != null) Text(label, style = MaterialTheme.typography.labelMedium, color = c.ink2)
        Box(Modifier.fillMaxWidth(0.55f).height(9.dp).clip(CircleShape).background(sc.onBackground))
        Box(Modifier.fillMaxWidth(0.8f).height(6.dp).clip(CircleShape).background(c.ink3))
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(sc.surfaceContainerHigh).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(30.dp).clip(RoundedCornerShape(7.dp)).background(Brush.linearGradient(c.ring)))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.fillMaxWidth(0.7f).height(6.dp).clip(CircleShape).background(sc.onSurface))
                Box(Modifier.fillMaxWidth(0.45f).height(5.dp).clip(CircleShape).background(sc.primary))
            }
            Box(Modifier.size(24.dp).clip(CircleShape).border(2.dp, Brush.sweepGradient(c.ring), CircleShape))
        }
        Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(Brush.horizontalGradient(*c.run.toTypedArray())))
    }
}

/** An example that is a few words in a framed box (a choice whose result is words: a size, a weight). */
@Composable
fun WordSample(text: String, style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.titleMedium) {
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.fillMaxWidth().height(56.dp).clip(shape).background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, shape).padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = style, textAlign = TextAlign.Center, maxLines = 2) }
}

/** A shape's example: a cover-sized tile drawn in [shape]. */
@Composable
fun ShapeSample(shape: androidx.compose.ui.graphics.Shape, wide: Boolean = false) {
    Box(Modifier.fillMaxWidth().height(64.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(if (wide) 96.dp else 52.dp, 52.dp).clip(shape)
                .background(Brush.linearGradient(listOf(Color(0xFF8A6BFF), Color(0xFFFF7A59)))),
        )
    }
}

/** A row of bars standing for lines of a page at a spacing (density, card size). */
@Composable
fun BarsSample(rows: Int, gap: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp = 8.dp) {
    Column(Modifier.fillMaxWidth().height(64.dp), verticalArrangement = Arrangement.spacedBy(gap, Alignment.CenterVertically)) {
        repeat(rows) { i ->
            Box(Modifier.fillMaxWidth(if (i % 2 == 0) 0.9f else 0.6f).height(height).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)))
        }
    }
}

/** Fills the space it's given in [color] (a thumbnail of a color). */
@Composable
fun Swatch(color: Color) = Box(Modifier.fillMaxSize().background(color))

/** A thin strip of the light, for a thumbnail. */
@Composable
fun LightThumb(c: ThemeColors) = Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(*c.run.toTypedArray())))

/** Two pages side by side, filling the height they're given. */
@Composable
fun DarkAndLight(s: AppSettings, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        PageSample(rememberColors(s, true), Modifier.weight(1f).fillMaxHeight(), com.prism.music.tr(com.prism.music.R.string.dark))
        PageSample(rememberColors(s, false), Modifier.weight(1f).fillMaxHeight(), com.prism.music.tr(com.prism.music.R.string.light))
    }
}

/**
 * One of the Glass choices on a small page, as the phone's GlassSample: a picture and some lines, with a real piece of
 * that glass over them, drawn by the same GlassSurface (Glass.kt, shared) as Prism's bars, so it answers the sliders.
 */
@Composable
fun GlassSample(choice: com.prism.music.ui.screens.GlassChoice, modifier: Modifier = Modifier) {
    val s = com.prism.music.ui.theme.LocalAppSettings.current
    val v = com.prism.music.ui.screens.LookChoices.glassValues(choice)
    val shown = s.copy(liquidGlass = v.liquid, frostedGlass = v.frosted ?: false, glassKind = v.kind ?: s.glassKind)
    val page = dev.chrisbanes.haze.rememberHazeState()
    val scheme = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(10.dp))) {
        Box(Modifier.fillMaxSize().hazeSource(page).background(scheme.background)) {
            Row(Modifier.fillMaxSize()) {
                Box(Modifier.weight(1f).fillMaxHeight().background(Brush.linearGradient(listOf(Color(0xFF8A6BFF), Color(0xFFFF7A59)))))
                Column(Modifier.weight(1f).fillMaxHeight().padding(8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    listOf(0.9f, 0.6f, 0.8f, 0.5f, 0.9f, 0.7f).forEach { w ->
                        Box(Modifier.fillMaxWidth(w).height(5.dp).clip(CircleShape).background(scheme.onSurface.copy(alpha = 0.85f)))
                    }
                }
            }
        }
        androidx.compose.runtime.CompositionLocalProvider(
            com.prism.music.ui.theme.LocalHazeState provides page, com.prism.music.ui.theme.LocalAppSettings provides shown,
        ) {
            com.prism.music.ui.theme.GlassSurface(
                Modifier.align(Alignment.BottomCenter).padding(horizontal = 8.dp, vertical = 8.dp).fillMaxWidth().height(44.dp),
                shape = RoundedCornerShape(22.dp), elevation = 3.dp,
            ) {
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    repeat(3) { Box(Modifier.size(12.dp).clip(CircleShape).background(scheme.onSurface)) }
                }
            }
        }
    }
}
