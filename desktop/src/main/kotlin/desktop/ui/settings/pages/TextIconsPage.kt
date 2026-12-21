package desktop.ui.settings.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ButtonShape
import com.prism.music.data.prefs.Corners
import com.prism.music.data.prefs.CoverShape
import com.prism.music.data.prefs.FontChoice
import com.prism.music.data.prefs.TypeLook
import com.prism.music.data.prefs.TypeSpacing
import com.prism.music.data.prefs.TypeWeight
import com.prism.music.tr
import com.prism.music.ui.components.PrismSlider
import com.prism.music.ui.components.PrismSwitch
import com.prism.music.ui.screens.settings.PickCardsRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.theme.AppFonts
import com.prism.music.ui.theme.CoverShapes
import com.prism.music.ui.theme.IconPack
import com.prism.music.ui.theme.LocalUi
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.PrismTokens
import com.prism.music.ui.theme.appTypography
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import desktop.ui.settings.percent
import kotlin.math.abs
import kotlin.math.roundToInt

private fun cornerText(v: Float): String =
    Corners.entries.minByOrNull { abs(it.scale - v) }!!.let { if (abs(it.scale - v) < 0.08f) it.label else "${(v * 100).roundToInt()}%" }

private fun typeName(classic: Boolean) = if (classic) tr(R.string.classic) else tr(R.string.prism_s_own)
private fun playName(outlined: Boolean) = if (outlined) tr(R.string.outlined) else tr(R.string.filled)
private fun titleFontName(f: FontChoice?) = f?.label ?: tr(R.string.same_as_the_text)

/**
 * Settings → Text & icons, as on the phone: Text · Shapes · Buttons, each pick drawn in its own sheet (the phone's
 * samples), and the icon pack. A font file of your own and the icons' fill, weight, likes as stars and app icon wait for
 * those on the desktop.
 */
object TextIconsPage : PageSpec {
    override val keys = listOf(
        "font_choice", "text_scale", "type_classic", "type_weight", "type_spacing", "title_font",
        "corners", "corner_scale", "cover_shape_songs", "cover_shape_albums", "cover_shape_artists", "square_video_covers",
        "button_shape", "play_outlined", "controls_classic",
    )

    override fun value(s: AppSettings): String = listOf(s.fontChoice.label, percent(s.textScale)).joinToString(" · ")

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        val prefs = ctx.prefs
        SettingsPageFrame(SettingsPage.TEXT_ICONS, ctx, keys) {
            Group(tr(R.string.text)) {
                PickCardsRow(
                    tr(R.string.font), FontChoice.entries.filter { it != FontChoice.CUSTOM }, s.fontChoice, { it.label },
                    changed = s.fontChoice != d.fontChoice, columns = 3, onPick = { prefs.setFontChoice(it) },
                ) { f ->
                    Text(
                        tr(R.string.aa), Modifier.fillMaxWidth().padding(vertical = 10.dp),
                        style = TextStyle(fontFamily = AppFonts.family(f), fontWeight = FontWeight.Medium, fontSize = 22.sp),
                        color = MaterialTheme.colorScheme.onSurface, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
                SliderRow(
                    tr(R.string.app_text_size), s.textScale, 0.85f..1.25f, ::percent, steps = 7,
                    info = tr(R.string.d_override_text_size_info), changed = s.textScale != d.textScale,
                ) { prefs.setTextScale(it) }
                PickCardsRow(
                    tr(R.string.type), listOf(false, true), s.type.classic, ::typeName, info = tr(R.string.prism_1_7_writes_big_titles),
                    changed = s.type.classic != d.type.classic, onPick = { prefs.setTypeClassic(it) },
                ) { TypeSample(s, s.type.copy(classic = it)) }
                PickCardsRow(
                    tr(R.string.weight), TypeWeight.entries, s.type.weight, { it.label }, info = tr(R.string.how_heavy_all_of_prism_s),
                    changed = s.type.weight != d.type.weight, columns = 3, onPick = { prefs.setTypeWeight(it) },
                ) { TypeSample(s, s.type.copy(weight = it)) }
                PickCardsRow(
                    tr(R.string.letter_spacing), TypeSpacing.entries, s.type.spacing, { it.label },
                    changed = s.type.spacing != d.type.spacing, columns = 3, onPick = { prefs.setTypeSpacing(it) },
                ) { TypeSample(s, s.type.copy(spacing = it)) }
                val titleFonts: List<FontChoice?> = listOf(null) + FontChoice.entries.filter { it != FontChoice.CUSTOM && it != s.fontChoice }
                PickCardsRow(
                    tr(R.string.titles), titleFonts, s.type.titleFont, ::titleFontName, info = tr(R.string.page_section_and_album_titles_can),
                    changed = s.type.titleFont != d.type.titleFont, onPick = { prefs.setTitleFont(it) },
                ) { TypeSample(s, s.type.copy(titleFont = it)) }
            }
            // The icon pack (the phone's Icons → Pack): saved with the icon style, drawn at once (no restart here).
            ctx.actions.iconPrefs?.let { iconPrefs ->
                Group(tr(R.string.icons)) {
                    val pack = com.prism.music.ui.theme.IconStyle.pack
                    PickCardsRow(
                        tr(R.string.pack), IconPack.entries, pack, { it.label }, changed = pack != IconPack.PRISM,
                        onPick = { com.prism.music.ui.theme.IconStyle.savePack(iconPrefs, it) },
                    ) { IconPackSample(it) }
                }
            }
            Group(tr(R.string.text_icons_shapes)) {
                val corner = s.shapes.cornerScale ?: s.corners.scale
                SliderRow(
                    tr(R.string.card_and_cover_corners), corner, 0f..2f, ::cornerText, info = tr(R.string.card_and_cover_corners_info),
                    changed = cornerText(corner) != cornerText(d.corners.scale),
                ) { v -> Corners.entries.firstOrNull { abs(it.scale - v) < 0.06f }?.let { prefs.setCorners(it) } ?: prefs.setCornerScale(v) }
                CoverShapeRow(ctx, tr(R.string.songs_covers), "songs", s.shapes.songs, d.shapes.songs, tr(R.string.songs_covers_shape_info))
                CoverShapeRow(ctx, tr(R.string.albums_covers), "albums", s.shapes.albums, d.shapes.albums, tr(R.string.albums_covers_shape_info))
                CoverShapeRow(ctx, tr(R.string.artists_pictures), "artists", s.shapes.artists, d.shapes.artists, tr(R.string.artists_pictures_shape_info))
                SwitchRow(
                    tr(R.string.square_video_covers), s.squareVideoCovers, info = tr(R.string.d_override_video_crop_info),
                    changed = s.squareVideoCovers != d.squareVideoCovers,
                ) { prefs.setSquareVideoCovers(it) }
            }
            Group(tr(R.string.buttons)) {
                PickCardsRow(
                    tr(R.string.shape), ButtonShape.entries, s.shapes.button, { it.label }, changed = s.shapes.button != d.shapes.button, columns = 3,
                    onPick = { prefs.setButtonShape(it) },
                ) { ButtonShapeSample(it) }
                PickCardsRow(
                    tr(R.string.play_on_album_and_playlist_pages), listOf(false, true), s.shapes.playOutlined, ::playName,
                    changed = s.shapes.playOutlined != d.shapes.playOutlined, onPick = { prefs.setPlayOutlined(it) },
                ) { PlayButtonSample(it) }
                PickCardsRow(
                    tr(R.string.switches_sliders_and_buttons), listOf(false, true), s.shapes.classicControls, ::typeName,
                    info = tr(R.string.d_override_controls_style_info), changed = s.shapes.classicControls != d.shapes.classicControls,
                    onPick = { prefs.setControlsClassic(it) },
                ) { ControlsSample(it) }
            }
        }
    }
}

/** One kind of cover's shape: its sheet draws each shape as that kind of cover (the phone's CoverShapeRow). */
@Composable
internal fun CoverShapeRow(ctx: PageContext, title: String, which: String, now: CoverShape, default: CoverShape, info: String? = null) {
    PickCardsRow(
        title, CoverShape.entries, now, { it.label }, info = info, changed = now != default, columns = 3,
        onPick = { ctx.prefs.setCoverShape(which, it) },
    ) { CoverShapeExample(it, round = which == "artists") }
}

/** A page title and a line of text in [t] (the phone's TypeSample). */
@Composable
private fun TypeSample(s: AppSettings, t: TypeLook) {
    val scheme = MaterialTheme.colorScheme
    val type = remember(s.fontChoice, s.fontStamp, t) { appTypography(s.copy(type = t)) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(tr(R.string.songs), style = type.headlineSmall, color = scheme.onSurface, maxLines = 1)
        Text(tr(R.string.played_today), style = type.bodySmall, color = scheme.onSurfaceVariant, maxLines = 1)
    }
}

/** [shape] drawn as a cover would be ([round]: as an artist's picture). */
@Composable
internal fun CoverShapeExample(shape: CoverShape, round: Boolean) {
    val ui = LocalUi.current
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxWidth(0.82f).aspectRatio(1f).clip(CoverShapes.of(shape, ui.r(14.dp)))
                .background(Brush.linearGradient(listOf(scheme.primary, PrismTokens.spectrumAt(if (round) 0.75f else 0.3f)))),
            contentAlignment = Alignment.Center,
        ) { Icon(PrismIcons.named(if (round) "Person" else "Song"), null, tint = Color.White.copy(alpha = 0.85f)) }
    }
}

@Composable
private fun ButtonShapeSample(b: ButtonShape) {
    val scheme = MaterialTheme.colorScheme
    val shape = LocalUi.current.copy(buttonShape = b).button
    Box(Modifier.fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(30.dp).clip(shape).background(scheme.onSurface), contentAlignment = Alignment.Center) {
            Text(tr(R.string.widget_play), style = MaterialTheme.typography.labelMedium, color = scheme.surface)
        }
    }
}

@Composable
private fun PlayButtonSample(outlined: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val shape = LocalUi.current.button
    Box(Modifier.fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) {
        Row(
            Modifier.fillMaxWidth().height(34.dp).clip(shape)
                .then(if (outlined) Modifier.border(1.5.dp, scheme.onSurface, shape) else Modifier.background(scheme.onSurface)),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(PrismIcons.named("Play"), null, Modifier.size(16.dp), tint = if (outlined) scheme.onSurface else scheme.surface)
            Spacer(Modifier.width(4.dp))
            Text(tr(R.string.widget_play), style = MaterialTheme.typography.labelMedium, color = if (outlined) scheme.onSurface else scheme.surface)
        }
    }
}

/** A slider and a switch drawn Prism's way or Prism 1.6's (a picture: taps go to the card). */
@Composable
private fun ControlsSample(classic: Boolean) {
    CompositionLocalProvider(LocalUi provides LocalUi.current.copy(classicControls = classic)) {
        Box {
            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                PrismSlider(0.6f, {}, Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                PrismSwitch(true, null)
            }
            Box(Modifier.matchParentSize().pointerInput(Unit) {})
        }
    }
}

/** Four of Prism's icons in [pack], as the phone's pack cards show them (the drawings' names, never words on the screen). */
@Composable
internal fun IconPackSample(pack: IconPack) {
    Row(Modifier.fillMaxWidth().padding(10.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
        listOf("Home", "Search", "Heart", "Play").forEach {
            Icon(PrismIcons.named(it, false, pack), null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}
