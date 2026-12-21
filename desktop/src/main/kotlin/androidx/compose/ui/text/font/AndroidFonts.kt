package androidx.compose.ui.text.font

import com.prism.music.FONT_FILES
import java.io.File

// Desktop stand-ins for the Font functions Android's Compose has and the shared AppFonts / ArtistTypography call
// (ui/theme/Tokens.kt, ArtistType.kt): a font from the app's resources by R.font id, and from a file. On the desktop the
// phone's fonts are packed as resources `fonts/<name>.ttf|otf` (build.gradle.kts), and R.font's ids index FONT_FILES.
// Each overload has no defaults, so a call picks it over Compose's own Font(resId, …, loadingStrategy).

private const val FONT_ID_BASE = 0x7f120000

private fun resourceOf(resId: Int): String =
    "fonts/" + (FONT_FILES.getOrNull(resId - FONT_ID_BASE) ?: error("No font with id 0x${resId.toString(16)}"))

fun Font(resId: Int, weight: FontWeight): Font =
    androidx.compose.ui.text.platform.Font(resourceOf(resId), weight, FontStyle.Normal)

fun Font(resId: Int, weight: FontWeight, style: FontStyle = FontStyle.Normal, variationSettings: FontVariation.Settings): Font =
    androidx.compose.ui.text.platform.Font(resourceOf(resId), weight, style, variationSettings)

fun Font(file: File): Font = androidx.compose.ui.text.platform.Font(file)

fun Font(file: File, weight: FontWeight, style: FontStyle): Font =
    androidx.compose.ui.text.platform.Font(file, weight, style)

fun Font(file: File, weight: FontWeight, style: FontStyle, variationSettings: FontVariation.Settings): Font =
    androidx.compose.ui.text.platform.Font(file, weight, style, variationSettings)

/** Android's resolver takes a Context; the desktop's needs none. */
fun createFontFamilyResolver(@Suppress("UNUSED_PARAMETER") context: android.content.Context): FontFamily.Resolver =
    createFontFamilyResolver()
