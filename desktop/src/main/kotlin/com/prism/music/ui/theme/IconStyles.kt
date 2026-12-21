package com.prism.music.ui.theme

import com.prism.music.R
import com.prism.music.tr

// Desktop stand-in for the icon style names in the phone's ui/theme/PrismIcons.kt (the icons themselves are drawn by
// the desktop), and the phone's IconStyle (what's saved; the shared LookStore keeps a Look's icons with it). A Look carries them by name (Looks.kt checks them); the entries, order and labels are the phone's.

/** Which icon set Prism draws with. */
enum class IconPack(val label: String, val detail: String) {
    PRISM(tr(R.string.prism_s_own), tr(R.string.prism_s_own_icons)),
    CUPERTINO(tr(R.string.cupertino), tr(R.string.in_the_style_of_apple_s)),
    FACET(tr(R.string.facet), tr(R.string.straight_lines_and_sharp_corners_every)),
    DOTS(tr(R.string.dots), tr(R.string.drawn_in_dots_like_a_dot)),
    CLASSIC(tr(R.string.classic), tr(R.string.prism_1_6_s_icons_a)),
}

/** How Prism's icons are filled (1.7.7): lines, a light second tone inside, or solid. */
enum class IconFill(val label: String, val detail: String) {
    OUTLINE(tr(R.string.outline), tr(R.string.lines_filled_in_when_picked)),
    DUOTONE(tr(R.string.duotone), tr(R.string.lines_with_a_light_tone_inside)),
    FILLED(tr(R.string.filled), tr(R.string.solid_shapes)),
}

/** How heavy Prism's line icons are drawn (#19). */
enum class IconWeight(val label: String, val scale: Float) { THIN(tr(R.string.thin), 0.64f), REGULAR(tr(R.string.regular), 1f), BOLD(tr(R.string.bold), 1.45f) }

/**
 * The icon style picked on the phone (Settings → Text & icons → Icons), as the phone's IconStyle keeps it: in the
 * `icon_style` prefs, read at start. The desktop draws its icons as they're asked for, so a pack picked (or brought by a
 * Look) shows at once, without the phone's restart: [pack] is Compose state.
 */
object IconStyle {
    private const val PREFS = "icon_style"
    @Volatile var weight = IconWeight.REGULAR
        private set
    @Volatile var rounded = true
        private set
    private val packState = androidx.compose.runtime.mutableStateOf(IconPack.PRISM)
    var pack: IconPack
        get() = packState.value
        private set(v) { packState.value = v }
    @Volatile var likeStar = false
        private set
    @Volatile var fill = IconFill.OUTLINE
        private set

    fun load(context: android.content.Context) {
        val (w, r) = saved(context)
        weight = w; rounded = r
        pack = savedPack(context)
        likeStar = savedLikeStar(context)
        fill = savedFill(context)
    }

    private fun prefs(context: android.content.Context) = context.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    fun savedFill(context: android.content.Context): IconFill =
        prefs(context).getString("fill", null)?.let { n -> IconFill.entries.firstOrNull { it.name == n } } ?: IconFill.OUTLINE

    fun saveFill(context: android.content.Context, f: IconFill) { prefs(context).edit().putString("fill", f.name).apply() }

    fun savedLikeStar(context: android.content.Context): Boolean = prefs(context).getBoolean("like_star", false)

    fun saveLikeStar(context: android.content.Context, on: Boolean) { prefs(context).edit().putBoolean("like_star", on).apply() }

    fun savedPack(context: android.content.Context): IconPack =
        IconPack.entries.firstOrNull { it.name == prefs(context).getString("pack", null) } ?: IconPack.PRISM

    fun savePack(context: android.content.Context, pack: IconPack) {
        prefs(context).edit().putString("pack", pack.name).apply()
        this.pack = pack
    }

    fun saved(context: android.content.Context): Pair<IconWeight, Boolean> {
        val p = prefs(context)
        val w = IconWeight.entries.firstOrNull { it.name == p.getString("weight", null) } ?: IconWeight.REGULAR
        return w to p.getBoolean("rounded", true)
    }

    fun save(context: android.content.Context, weight: IconWeight, rounded: Boolean) {
        prefs(context).edit().putString("weight", weight.name).putBoolean("rounded", rounded).apply()
    }
}
