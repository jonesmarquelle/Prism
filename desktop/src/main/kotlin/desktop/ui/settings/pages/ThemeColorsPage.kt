package desktop.ui.settings.pages

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ArtworkChange
import com.prism.music.data.prefs.ArtworkSwatch
import com.prism.music.data.prefs.ColorSource
import com.prism.music.data.prefs.ContrastLevel
import com.prism.music.data.prefs.GlassLook
import com.prism.music.data.prefs.LightStyle
import com.prism.music.data.prefs.SurfaceTint
import com.prism.music.tr
import com.prism.music.trp
import com.prism.music.ui.screens.GlassChoice
import com.prism.music.ui.screens.LookChoices
import com.prism.music.ui.screens.ScreenChange
import com.prism.music.ui.screens.ShowOption
import com.prism.music.ui.screens.settings.ChoiceRow
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.PickCardsRow
import com.prism.music.ui.screens.settings.PickRow
import com.prism.music.ui.screens.settings.ShowChipsRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.theme.ColorMath
import com.prism.music.ui.theme.LocalIsDark
import com.prism.music.ui.theme.SpectrumPresets
import com.prism.music.ui.theme.isNeutralSeed
import desktop.ui.settings.ColorPickDialog
import desktop.ui.settings.ColorRow
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import desktop.ui.settings.SheetOfRows
import desktop.ui.settings.onOff
import kotlin.math.roundToInt

/** The light preset that is the White light ([LightStyle.WHITE]) rather than a split-light preset (the phone's). */
private const val WHITE_LIGHT = "WHITE"
private const val OWN_LIGHT = "CUSTOM"

/** "Glass also on" (the phone's merge): Glass on more of the screen and Frosted pages as chips of one row. */
private enum class GlassAlso { MORE, PAGES;
    val label: String get() = if (this == MORE) tr(R.string.tl_more_of_the_screen) else tr(R.string.tl_artist_and_album_pages)
}

/** The theme's chips and Pure black as one choice (the phone's ThemeChoice). */
private enum class ThemeChoice { SYSTEM, LIGHT, DARK, BLACK;
    val label: String get() = when (this) {
        SYSTEM -> tr(R.string.system); LIGHT -> tr(R.string.light); DARK -> tr(R.string.dark); BLACK -> tr(R.string.black)
    }
}

private fun themeOf(s: AppSettings): ThemeChoice = when (s.themeMode) {
    com.prism.music.data.prefs.ThemeMode.SYSTEM -> ThemeChoice.SYSTEM
    com.prism.music.data.prefs.ThemeMode.LIGHT -> ThemeChoice.LIGHT
    com.prism.music.data.prefs.ThemeMode.DARK -> if (s.pureBlack) ThemeChoice.BLACK else ThemeChoice.DARK
}

private fun sourceLabel(v: ColorSource) = when (v) {
    ColorSource.ARTWORK -> tr(R.string.song_s_cover); ColorSource.DYNAMIC -> tr(R.string.wallpaper); ColorSource.CUSTOM -> tr(R.string.your_pick)
}

private fun tintLabel(v: SurfaceTint) = when (v) {
    SurfaceTint.AUTO -> tr(R.string.automatic_2); SurfaceTint.NEUTRAL -> tr(R.string.plain)
    SurfaceTint.ACCENT -> tr(R.string.accent_tint); SurfaceTint.CUSTOM -> tr(R.string.your_color)
}

private fun whiteName(dark: Boolean) = if (dark) tr(R.string.white) else tr(R.string.black)
private fun lightKey(s: AppSettings) = if (s.lightStyle == LightStyle.WHITE) WHITE_LIGHT else s.spectrumPreset
private fun lightLabel(key: String, dark: Boolean) = if (key == WHITE_LIGHT) whiteName(dark) else SpectrumPresets.label(key)
private fun designedOr(p: String) = if (p == "100%") tr(R.string.as_designed) else p
private fun glassText(v: Float) = designedOr("${(v * 100).roundToInt()}%")
private fun glassSnap(v: Float): Float = if (kotlin.math.abs(v - 1f) < 0.04f) 1f else v
private fun strengthText(v: Float): String {
    val word = when { v < 0.6f -> tr(R.string.faint); v < 1.4f -> tr(R.string.gentle); v < 2.2f -> tr(R.string.strong); else -> tr(R.string.very_strong) }
    return "$word · ${(v * 100).roundToInt()}%"
}

/**
 * Settings → Theme & colors, as on the phone: Theme and motion · The light · Accent · Pages · Glass, in the phone's
 * order and words, with the phone's merged choices (one Theme row for the theme and pure black; one Changing screens
 * row; one Glass pick). Examples are drawn by the shared theme code: the lights in their sheet, the page in dark and
 * light. Screen backgrounds, a screen of its own on the phone, opens in the page's place ([ScreenBackgrounds]).
 */
object ThemeColorsPage : PageSpec {
    override val keys = listOf(
        "theme_mode", "pure_black", "page_slide", "screen_fades", "reduce_motion",
        "light_style", "spectrum_preset", "spectrum_stops", "spectrum_bands",
        "color_source", "accent", "accent_exact", "accent_light", "artwork_swatch", "artwork_vivid", "artwork_change",
        "surface_tint", "surface_color", "surface_tint_strength", "contrast_level", "page_picture_accent", "playing_page_color",
        "liquid_glass", "glass_kind", "frosted_glass", "glass_blur", "glass_frost", "glass_more", "frosted_pages",
        "backdrops", "backdrop_dim", "backdrop_motion", "backdrop_fade",
    )

    override fun value(s: AppSettings): String = listOf(themeOf(s).label, sourceLabel(s.colorSource)).joinToString(" · ")

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        val prefs = ctx.prefs
        val dark = LocalIsDark.current
        val white = s.lightStyle == LightStyle.WHITE
        // Screen backgrounds, in this page's place (the phone's own screen, opened from the Pages group).
        var backgrounds by remember { mutableStateOf(false) }
        if (backgrounds) {
            ScreenBackgrounds(
                ctx, BackdropWrites(prefs::setBackdrops, prefs::setBackdropDim, prefs::setBackdropMotion, prefs::setBackdropFade),
                onBack = { backgrounds = false },
            )
            return
        }
        SettingsPageFrame(SettingsPage.THEME_COLORS, ctx, keys) {
            // The pinned preview: Prism as it is now, dark and light.
            DarkAndLight(s, Modifier.fillMaxWidth().height(150.dp))

            Group(tr(R.string.tl_theme_and_motion)) {
                ChoiceRow(
                    tr(R.string.theme), ThemeChoice.entries, themeOf(s), { it.label }, info = tr(R.string.d_override_theme_info),
                    changed = s.themeMode != d.themeMode || s.pureBlack != d.pureBlack,
                ) { picked ->
                    when (picked) {
                        ThemeChoice.SYSTEM -> prefs.setThemeMode(com.prism.music.data.prefs.ThemeMode.SYSTEM)
                        ThemeChoice.LIGHT -> prefs.setThemeMode(com.prism.music.data.prefs.ThemeMode.LIGHT)
                        ThemeChoice.DARK -> { prefs.setThemeMode(com.prism.music.data.prefs.ThemeMode.DARK); prefs.setPureBlack(false) }
                        ThemeChoice.BLACK -> { prefs.setThemeMode(com.prism.music.data.prefs.ThemeMode.DARK); prefs.setPureBlack(true) }
                    }
                }
                val change = LookChoices.screenChange(s)
                ChoiceRow(
                    tr(R.string.changing_screens), ScreenChange.entries, change, { it.label }, info = tr(R.string.changing_screens_info),
                    changed = change != LookChoices.screenChange(d),
                ) { LookChoices.setScreenChange(prefs, it) }
                SwitchRow(
                    tr(R.string.reduce_motion), s.reduceMotion, value = tr(R.string.calmer_quicker_animations),
                    info = tr(R.string.no_drifting_backgrounds_no_artwork_bounce), changed = s.reduceMotion != d.reduceMotion,
                ) { prefs.setReduceMotion(it) }
            }

            Group(tr(R.string.the_light), info = tr(R.string.tl_colors_intro)) {
                val now = lightKey(s)
                val today = remember { com.prism.music.data.looks.Seasons.today() }
                val presets = remember(today, now) {
                    (SpectrumPresets.all.filter { p -> p.season?.contains(today) ?: true || p.key == now }.map { it.key } +
                        SpectrumPresets.COVER + WHITE_LIGHT + OWN_LIGHT + now).distinct()
                }
                fun with(key: String) = if (key == WHITE_LIGHT) s.copy(lightStyle = LightStyle.WHITE) else s.copy(spectrumPreset = key, lightStyle = LightStyle.SPECTRUM)
                PickCardsRow(
                    tr(R.string.tl_preset), presets, now, { lightLabel(it, dark) },
                    changed = now != lightKey(d) || s.spectrumStops != d.spectrumStops, exampleScale = 1f, columns = 3,
                    thumbnail = { key -> LightThumb(rememberColors(with(key), dark)) },
                    onPick = { key ->
                        when (key) {
                            WHITE_LIGHT -> prefs.setLightStyle(LightStyle.WHITE)
                            OWN_LIGHT -> {
                                val from = s.spectrumStops.takeIf { it.size >= 2 } ?: SpectrumPresets.colorsFor(s.spectrumPreset, emptyList()).map { it.toArgb() }
                                prefs.setSpectrumStops(from)
                                prefs.setLightStyle(LightStyle.SPECTRUM)
                            }
                            else -> { prefs.setSpectrumPreset(key); prefs.setLightStyle(LightStyle.SPECTRUM) }
                        }
                    },
                ) { key -> LightSwatch(rememberColors(with(key), dark)) }
                if (!white && s.spectrumPreset == OWN_LIGHT) OwnLightRow(ctx)
                if (!white) PickCardsRow(
                    tr(R.string.smooth_or_bands), listOf(false, true), s.spectrumBands, { if (it) tr(R.string.bands) else tr(R.string.smooth) },
                    changed = s.spectrumBands != d.spectrumBands, onPick = { prefs.setSpectrumBands(it) },
                ) { LightStrip(rememberColors(s.copy(spectrumBands = it), dark)) }
            }

            Group(tr(R.string.accent)) {
                ChoiceRow(tr(R.string.accent_from), ColorSource.entries, s.colorSource, ::sourceLabel, changed = s.colorSource != d.colorSource) { prefs.setColorSource(it) }
                when (s.colorSource) {
                    ColorSource.CUSTOM -> {
                        ColorRow(tr(R.string.accent_color), s.accent, changed = s.accent != d.accent) { prefs.setAccent(it) }
                        if (!isNeutralSeed(s.accent)) ChoiceRow(
                            tr(R.string.how_it_s_used), listOf(false, true), s.accentExact, { if (it) tr(R.string.exactly_as_picked) else tr(R.string.softened) },
                            info = tr(R.string.prism_can_soften_it_to_suit), changed = s.accentExact != d.accentExact,
                        ) { prefs.setAccentExact(it) }
                        ColorRow(
                            tr(R.string.light_mode_accent), if (s.accentLight == 0) s.accent else s.accentLight,
                            changed = s.accentLight != d.accentLight, info = tr(R.string.light_pages_get_an_accent_of),
                            value = if (s.accentLight == 0) tr(R.string.same_as_your_accent) else ColorMath.toHex(s.accentLight),
                            reset = if (s.accentLight != 0) tr(R.string.use_the_same) to { prefs.setAccentLight(0) } else null,
                        ) { prefs.setAccentLight(it) }
                    }
                    ColorSource.ARTWORK -> {
                        ChoiceRow(
                            tr(R.string.which_of_its_colors), ArtworkSwatch.entries, s.artworkSwatch, { it.label },
                            info = tr(R.string.which_of_the_cover_s_colors), changed = s.artworkSwatch != d.artworkSwatch,
                        ) { prefs.setArtworkSwatch(it) }
                        SwitchRow(
                            tr(R.string.always_colorful), s.artworkVivid, value = tr(R.string.grey_or_black_and_white_covers),
                            changed = s.artworkVivid != d.artworkVivid,
                        ) { prefs.setArtworkVivid(it) }
                        ChoiceRow(
                            tr(R.string.between_songs), ArtworkChange.entries, s.artworkChange, { it.label },
                            changed = s.artworkChange != d.artworkChange,
                        ) { prefs.setArtworkChange(it) }
                    }
                    ColorSource.DYNAMIC -> {}
                }
            }

            Group(tr(R.string.pages)) {
                val tints = SurfaceTint.entries.filter { !(white && it == SurfaceTint.NEUTRAL && s.surfaceTint != SurfaceTint.NEUTRAL) }
                ChoiceRow(tr(R.string.page_background), tints, s.surfaceTint, ::tintLabel, changed = s.surfaceTint != d.surfaceTint) { prefs.setSurfaceTint(it) }
                if (s.surfaceTint == SurfaceTint.CUSTOM) ColorRow(tr(R.string.background_color), s.surfaceColor, changed = s.surfaceColor != d.surfaceColor) { prefs.setSurfaceColor(it) }
                if (s.surfaceTint == SurfaceTint.ACCENT || s.surfaceTint == SurfaceTint.CUSTOM) SliderRow(
                    tr(R.string.tint_strength), s.surfaceTintStrength, 0.2f..3f, ::strengthText,
                    changed = s.surfaceTintStrength != d.surfaceTintStrength,
                ) { prefs.setSurfaceTintStrength(it) }
                ChoiceRow(
                    tr(R.string.text_contrast), ContrastLevel.entries, s.contrast, { it.label },
                    changed = s.contrast != d.contrast,
                ) { prefs.setContrast(it) }
                ChoiceRow(
                    tr(R.string.tl_page_colors), listOf(false, true), s.pageColors, { if (it) tr(R.string.picture_s_color) else tr(R.string.your_accent) },
                    info = tr(R.string.an_artist_s_page_can_also), changed = s.pageColors != d.pageColors,
                ) { prefs.setPageColors(it) }
                SwitchRow(
                    tr(R.string.playing_song_in_the_page_s_color), s.view.playingInPageColor, value = tr(R.string.its_bars_and_title_take_the_album_s_color),
                    info = tr(R.string.on_album_playlist_and_artist_pages_the_playing_song), changed = s.view.playingInPageColor != d.view.playingInPageColor,
                ) { prefs.setPlayingInPageColor(it) }
                LinkRow(
                    tr(R.string.screen_backgrounds), Modifier.testTag(ScreenBackgroundsTags.LINK), value = backgroundsText(s),
                    icon = com.prism.music.ui.theme.PrismIcons.named("Photo"), changed = backgroundsChanged(s, d),
                ) { backgrounds = true }
            }

            Group(tr(R.string.glass)) {
                val choice = LookChoices.glass(s)
                val look = s.view.glass
                PickCardsRow(
                    tr(R.string.glass), GlassChoice.entries, choice, { it.label }, info = tr(R.string.d_override_glass_kinds_info),
                    changed = choice != LookChoices.glass(d), exampleScale = 1f,
                    onPick = { LookChoices.setGlass(prefs, it) },
                ) { GlassSample(it) }
                if (choice != GlassChoice.OFF) {
                    if (choice != GlassChoice.LIQUID_CLEAR) SliderRow(
                        tr(R.string.glass_blur), look.blur, GlassLook.BLUR_RANGE, ::glassText, info = tr(R.string.d_override_glass_blur_info),
                        changed = look.blur != d.view.glass.blur,
                    ) { prefs.setGlassBlur(glassSnap(it)) }
                    SliderRow(
                        tr(R.string.glass_frost), look.frost, GlassLook.FROST_RANGE, ::glassText, info = tr(R.string.glass_frost_info),
                        changed = look.frost != d.view.glass.frost,
                    ) { prefs.setGlassFrost(glassSnap(it)) }
                }
                val also = setOfNotNull(GlassAlso.MORE.takeIf { look.more }, GlassAlso.PAGES.takeIf { s.frostedPages })
                ShowChipsRow(
                    tr(R.string.tl_glass_also_on),
                    GlassAlso.entries.map { part ->
                        ShowOption(part.label, part in also) { on ->
                            if (part == GlassAlso.MORE) prefs.setGlassMore(on) else prefs.setFrostedPages(on)
                        }
                    },
                    info = GlassAlso.MORE.label + ": " + tr(R.string.d_override_glass_more_detail) + "\n\n" + GlassAlso.PAGES.label + ": " + tr(R.string.artist_album_and_playlist_pages_sit),
                    changed = look.more != d.view.glass.more || s.frostedPages != d.frostedPages,
                )
            }
        }
    }
}

/** Your own light's colors: a row that says how many, and a sheet to change, add, remove or turn them round. */
@Composable
private fun OwnLightRow(ctx: PageContext) {
    val s = ctx.s
    val prefs = ctx.prefs
    val dark = LocalIsDark.current
    var open by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Int?>(null) }
    PickRow(
        tr(R.string.tl_your_own_colors), trp(R.plurals.tl_n_colors, s.spectrumStops.size), changed = s.spectrumStops != ctx.d.spectrumStops,
        thumbnail = { LightThumb(rememberColors(s, dark)) },
    ) { open = true }
    if (open) SheetOfRows(tr(R.string.tl_your_own_colors), { open = false }) {
        s.spectrumStops.forEachIndexed { i, c ->
            PickRow(tr(R.string.light_color, i + 1), ColorMath.toHex(c), thumbnail = { Swatch(Color(c)) }) { editing = i }
        }
        LinkRow(tr(R.string.add_a_color), action = true) { editing = s.spectrumStops.size }
        if (s.spectrumStops.size >= 2) LinkRow(tr(R.string.reverse_order), action = true) { prefs.setSpectrumStops(s.spectrumStops.reversed()) }
    }
    editing?.let { i ->
        val start = s.spectrumStops.getOrNull(i) ?: s.spectrumStops.lastOrNull() ?: s.accent
        ColorPickDialog(
            tr(R.string.light_color, i + 1), start, { editing = null },
            reset = if (i < s.spectrumStops.size && s.spectrumStops.size > 2) tr(R.string.remove_this_color) to {
                prefs.setSpectrumStops(s.spectrumStops.filterIndexed { j, _ -> j != i })
            } else null,
        ) { c ->
            prefs.setSpectrumStops(if (i >= s.spectrumStops.size) s.spectrumStops + c else s.spectrumStops.mapIndexed { j, old -> if (j == i) c else old })
        }
    }
}
