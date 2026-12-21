package desktop.ui.settings.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.components.PrismChip
import com.prism.music.ui.components.frostFill
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.theme.Backdrop
import com.prism.music.ui.theme.BackdropGroup
import com.prism.music.ui.theme.BackdropLayer
import com.prism.music.ui.theme.BackdropScreen
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.PrismTokens
import com.prism.music.ui.theme.SolidInk
import com.prism.music.ui.theme.screensOnly
import desktop.ui.settings.ColorPickDialog
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.StateLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Tags for tests. */
object ScreenBackgroundsTags {
    const val PAGE = "screen_backgrounds"
    const val LINK = "screen_backgrounds_link"
    const val BACK = "screen_backgrounds_back"
    const val EVERYWHERE = "screen_backgrounds_everywhere"
    const val MOTION = "screen_backgrounds_motion"
    const val FADE = "backdropFade"
    const val RESET = "screen_backgrounds_reset"
    fun tile(style: Backdrop) = "bg:${style.name}"
    fun screen(screen: BackdropScreen) = "bg_screen:${screen.name}"
}

/** What Screen backgrounds writes: the phone's four settings, each through its own setter. */
class BackdropWrites(
    val backdrops: (Map<String, String>) -> Unit,
    val dim: (Float) -> Unit,
    val motion: (Boolean) -> Unit,
    val fade: (Boolean) -> Unit,
)

/** Screen backgrounds' state on Theme & colors (the phone's backgroundsText): the designs picked and on how many screens. */
internal fun backgroundsText(s: AppSettings): String {
    val screens = s.backdrops.screensOnly
    return if (screens.isEmpty()) tr(R.string.designs_or_your_own_photo)
    else screens.values.map { Backdrop.parse(it).first.label }.distinct().joinToString(" · ") + " " + trp(R.plurals.on_n_screens, screens.size).trim()
}

/** Whether Screen backgrounds differ from how Prism comes (its row's changed dot). */
internal fun backgroundsChanged(s: AppSettings, d: AppSettings): Boolean =
    s.backdrops.screensOnly.isNotEmpty() || s.backdropDim != d.backdropDim || s.backdropMotion != d.backdropMotion || s.view.backdropFade != d.view.backdropFade

/**
 * Settings → Theme & colors → Screen backgrounds, the phone's BackgroundsScreen in a window: a background for each of
 * the five screens (Home, Search, Library, Replay, Settings) or the same on all, ready-made, your photo or one color,
 * with Softness, Gentle motion and the Now playing fade. Shows what's stored (Performance mode draws plain pages but
 * keeps the picks, and says so). [writes] are Theme & colors' own setters; [pickPhoto] is Windows' file dialog and
 * [photoDir] where a picked photo is kept (tests give their own).
 */
@Composable
fun ScreenBackgrounds(
    ctx: PageContext,
    writes: BackdropWrites,
    onBack: () -> Unit,
    pickPhoto: () -> File? = ::pickImageFile,
    photoDir: () -> File = { File(desktop.data.DesktopPaths.dataDir, "backdrops") },
) {
    val s by ctx.prefs.stored.collectAsState()
    val scope = rememberCoroutineScope()
    var screen by remember { mutableStateOf(BackdropScreen.HOME) }
    var everywhere by remember { mutableStateOf(s.backdrops.screensOnly.values.toSet().size <= 1) }
    var pickingColor by remember { mutableStateOf(false) }
    val current = s.backdrops[screen.name]
    val (currentStyle, currentPhoto) = Backdrop.parse(current)
    val today = remember { com.prism.music.data.looks.Seasons.today() }
    val accent = MaterialTheme.colorScheme.primary
    val solidNow: Int = (Backdrop.solidColor(currentPhoto.takeIf { currentStyle == Backdrop.COLOR })
        ?: s.backdrops.values.firstNotNullOfOrNull { v -> Backdrop.parse(v).takeIf { it.first == Backdrop.COLOR }?.let { Backdrop.solidColor(it.second) } }
        ?: accent).toArgb()
    val ui = LocalUi.current

    fun apply(value: String?) {
        val map = s.backdrops.toMutableMap()
        val targets = if (everywhere) BackdropScreen.entries else listOf(screen)
        targets.forEach { t -> if (value == null) map.remove(t.name) else map[t.name] = value }
        writes.backdrops(map)
    }

    fun choosePhoto() {
        val picked = pickPhoto() ?: return
        val name = if (everywhere) "all" else screen.name.lowercase()
        scope.launch {
            val file = withContext(Dispatchers.IO) { saveBackdropPhoto(picked, photoDir(), name) }
            if (file != null) apply(Backdrop.photoValue(file.absolutePath))
        }
    }

    Column(Modifier.fillMaxSize().testTag(ScreenBackgroundsTags.PAGE)) {
        Row(
            Modifier.fillMaxWidth().widthIn(max = 820.dp).padding(start = 20.dp, end = 24.dp, top = 16.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag(ScreenBackgroundsTags.BACK)) {
                Icon(PrismIcons.ArrowBack, tr(R.string.back), Modifier.size(20.dp))
            }
            Column(Modifier.weight(1f).padding(start = 4.dp)) {
                Text(tr(R.string.screen_backgrounds), style = MaterialTheme.typography.headlineSmall)
                Text(tr(R.string.color_from_what_s_playing_ready), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                // Performance mode draws every screen plain: said here, where a background still looks picked.
                if (s.performanceMode) Group(null) {
                    StateLine(tr(R.string.performance_mode_is_on) + ". " + tr(R.string.some_of_these_effects_are_paused))
                    TextButton(onClick = { ctx.prefs.setPerformanceMode(false) }, modifier = Modifier.padding(start = 8.dp, bottom = 6.dp)) { Text(tr(R.string.turn_off)) }
                }
                Group(null) {
                    SwitchRow(
                        tr(R.string.same_on_every_screen), everywhere, Modifier.testTag(ScreenBackgroundsTags.EVERYWHERE),
                        value = tr(R.string.home_search_library_replay_and_settings),
                    ) { everywhere = it }
                    if (!everywhere) Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        BackdropScreen.entries.forEach { sc ->
                            val (st, _) = Backdrop.parse(s.backdrops[sc.name])
                            Box(Modifier.testTag(ScreenBackgroundsTags.screen(sc))) {
                                PrismChip(sc == screen, { screen = sc }, if (st == Backdrop.DEFAULT) sc.label else "${sc.label} · ${st.label}")
                            }
                        }
                    }
                }
                Text(
                    if (everywhere) tr(R.string.choose_a_background) else tr(R.string.background_for, screen.label),
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(start = 8.dp),
                )
                BackdropGroup.entries.forEach { group ->
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (group != BackdropGroup.YOURS) Column(Modifier.padding(start = 8.dp)) {
                            Text(group.label, style = MaterialTheme.typography.titleLarge)
                            Text(
                                when (group) {
                                    BackdropGroup.COLOR -> tr(R.string.glowing_in_dark_mode_soft_pastels)
                                    BackdropGroup.DESIGNS -> tr(R.string.detailed_scenes_that_fade_away_behind)
                                    else -> tr(R.string.quiet_patterns_in_your_accent_color)
                                },
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        // A seasonal background only in its month (still shown when it's the one picked).
                        Backdrop.entries.filter { it.group == group && (it.offeredOn(today) || it == currentStyle) }.chunked(TILES_PER_ROW).forEach { row ->
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                row.forEach { style ->
                                    Tile(
                                        style, selected = style == currentStyle, s = s, solidNow = solidNow,
                                        photo = if (style == Backdrop.PHOTO) currentPhoto.takeIf { currentStyle == Backdrop.PHOTO }
                                            ?: s.backdrops.values.firstNotNullOfOrNull { v -> Backdrop.parse(v).takeIf { it.first == Backdrop.PHOTO }?.second } else null,
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        when (style) {
                                            Backdrop.DEFAULT -> apply(null)
                                            Backdrop.PHOTO -> choosePhoto()
                                            // The color picker; nothing changes until a color is used there.
                                            Backdrop.COLOR -> pickingColor = true
                                            else -> apply(style.name)
                                        }
                                    }
                                }
                                repeat(TILES_PER_ROW - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    }
                }
                Group(null) {
                    SliderRow(
                        tr(R.string.softness), s.backdropDim, 0f..0.8f, { "${kotlin.math.round(it / 0.8f * 100).toInt()}%" },
                        info = tr(R.string.how_much_the_theme_color_washes), changed = s.backdropDim != ctx.d.backdropDim,
                    ) { writes.dim(it) }
                    SwitchRow(
                        tr(R.string.gentle_motion), s.backdropMotion, Modifier.testTag(ScreenBackgroundsTags.MOTION),
                        value = tr(R.string.color_fields_drift_waves_roll_and), changed = s.backdropMotion != ctx.d.backdropMotion,
                    ) { writes.motion(it) }
                    // #283 (1.8.1): while a screen uses "Now playing", its cover can fade into the next song's.
                    if (s.backdrops.values.any { Backdrop.parse(it).first == Backdrop.ARTWORK }) SwitchRow(
                        tr(R.string.now_playing_background_fades), s.view.backdropFade, Modifier.testTag(ScreenBackgroundsTags.FADE),
                        value = tr(R.string.now_playing_background_fades_detail), changed = s.view.backdropFade != ctx.d.view.backdropFade,
                    ) { writes.fade(it) }
                    if (s.backdrops.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(end = 8.dp, bottom = 4.dp), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { writes.backdrops(emptyMap()) }, modifier = Modifier.testTag(ScreenBackgroundsTags.RESET)) { Text(tr(R.string.reset_all_to_ambient)) }
                    }
                }
            }
        }
    }

    if (pickingColor) ColorPickDialog(tr(R.string.solid_color), solidNow, { pickingColor = false }) { picked -> apply(Backdrop.colorValue(picked)) }
}

private const val TILES_PER_ROW = 4

/** One background to pick: drawn as it would be, with a hint of a page over it (a title and glass panels). */
@Composable
private fun Tile(style: Backdrop, selected: Boolean, s: AppSettings, solidNow: Int, photo: String?, modifier: Modifier, onClick: () -> Unit) {
    val card = LocalUi.current.card
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.3f).clip(card)
                .then(
                    if (selected) Modifier.border(2.5.dp, PrismTokens.spectrum, card)
                    else Modifier.border(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f), card)
                )
                .clickable(onClick = onClick)
                .testTag(ScreenBackgroundsTags.tile(style)),
            contentAlignment = Alignment.Center,
        ) {
            val hint: @Composable () -> Unit = {
                // The solid color's tile is its swatch: the color as it is (the screens draw it without the wash).
                if (style == Backdrop.COLOR) BackdropLayer(style, Backdrop.colorValue(solidNow).substringAfter('|'), 0f, motion = false, modifier = Modifier.fillMaxSize())
                // Ambient is the window's own light on the desktop (desktop.ui.shared.DesktopScreenBackdrop).
                else if (style == Backdrop.DEFAULT) WindowLight()
                else BackdropLayer(style, photo, s.backdropDim, motion = false, modifier = Modifier.fillMaxSize())
                Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.fillMaxWidth(0.5f).height(8.dp).clip(CircleShape).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)))
                    repeat(2) { Box(Modifier.fillMaxWidth().height(18.dp).clip(RoundedCornerShape(7.dp)).background(frostFill(1.2f))) }
                }
            }
            if (style == Backdrop.COLOR) SolidInk(Color(solidNow)) { hint() } else hint()
            if (style == Backdrop.PHOTO && photo == null) Icon(PrismIcons.named("Photo"), null, Modifier.size(30.dp), tint = MaterialTheme.colorScheme.onSurface)
            if (selected) Box(
                Modifier.align(Alignment.TopEnd).padding(6.dp).size(22.dp).clip(CircleShape).background(PrismTokens.spectrumRing()),
                contentAlignment = Alignment.Center,
            ) { Icon(PrismIcons.Check, null, Modifier.size(15.dp), tint = Color.White) }
        }
        Spacer(Modifier.height(6.dp))
        Text(style.label, style = MaterialTheme.typography.labelLarge)
    }
}

/** The window's own light (the shell's), as Ambient draws on the desktop. */
@Composable
private fun WindowLight() {
    val c = desktop.ui.theme.PrismDesktopTheme.colors
    Box(Modifier.fillMaxSize().drawBehind {
        drawRect(Brush.radialGradient(
            listOf(c.windowGradientStart, c.windowGradientMid, c.windowGradientEnd),
            center = Offset(size.width * 0.75f, -size.height * 0.1f), radius = size.maxDimension * 1.1f,
        ))
    })
}

/** Windows' own file dialog for a picture. Null when the listener cancels. */
fun pickImageFile(): File? = runCatching {
    val dialog = java.awt.FileDialog(null as java.awt.Frame?, tr(R.string.choose_a_photo), java.awt.FileDialog.LOAD)
    dialog.file = "*.jpg;*.jpeg;*.png;*.webp;*.bmp"
    dialog.isVisible = true
    val name = dialog.file ?: return null
    File(dialog.directory, name)
}.getOrNull()

/**
 * Keeps a picked photo in Prism's own folder (the phone's savePhoto), so it survives the original being moved: scaled
 * to at most [MAX_PHOTO_PX] on its longer side, as a JPEG, under a fresh name each time (an old picture of the same
 * [name] is removed). Null when [src] isn't a picture.
 */
fun saveBackdropPhoto(src: File, dir: File, name: String): File? = runCatching {
    val image = org.jetbrains.skia.Image.makeFromEncoded(src.readBytes())
    val k = (MAX_PHOTO_PX.toFloat() / maxOf(image.width, image.height)).coerceAtMost(1f)
    val w = (image.width * k).toInt().coerceAtLeast(1)
    val h = (image.height * k).toInt().coerceAtLeast(1)
    val surface = org.jetbrains.skia.Surface.makeRasterN32Premul(w, h)
    surface.canvas.drawImageRect(
        image, org.jetbrains.skia.Rect.makeWH(image.width.toFloat(), image.height.toFloat()), org.jetbrains.skia.Rect.makeWH(w.toFloat(), h.toFloat()),
        org.jetbrains.skia.SamplingMode.MITCHELL, null, true,
    )
    val bytes = surface.makeImageSnapshot().encodeToData(org.jetbrains.skia.EncodedImageFormat.JPEG, 90)?.bytes ?: return null
    dir.mkdirs()
    dir.listFiles { f -> f.name.startsWith("$name-") }?.forEach { it.delete() }
    File(dir, "$name-${System.currentTimeMillis()}.jpg").also { it.writeBytes(bytes) }
}.getOrNull()

private const val MAX_PHOTO_PX = 1600
