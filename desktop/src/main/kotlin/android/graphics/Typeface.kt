package android.graphics

import java.io.File

/**
 * Desktop stand-in for the parts of Android's Typeface the shared AppFonts touches when a font file is imported
 * (ui/theme/Tokens.kt). It checks the file the way Android does: Skia must be able to read it as a font.
 */
class Typeface private constructor() {
    class CustomFallbackBuilder(@Suppress("UNUSED_PARAMETER") family: android.graphics.fonts.FontFamily) {
        fun build(): Typeface = Typeface()
    }

    companion object {
        @JvmStatic
        fun createFromFile(file: File): Typeface? =
            runCatching { org.jetbrains.skia.FontMgr.default.makeFromFile(file.absolutePath) }.getOrNull()?.let { Typeface() }
    }
}

/**
 * Desktop stand-in for Android's Paint: the desktop lists no installed fonts yet ([android.graphics.fonts.SystemFonts] is
 * empty), and the shared lyrics' sweep measures its rows' letters with [getTextBounds], which leaves the box empty here, so
 * the rows split at their line bounds (the phone's own fallback for a box it can't measure).
 */
class Paint(val flags: Int = 0) {
    var typeface: Typeface? = null
    /** The fill's shader (the shared cover gradient's), drawn by `com.prism.music.ui.player.drawRect` on Skia's canvas. */
    var shader: androidx.compose.ui.graphics.Shader? = null
    var textSize: Float = 0f
    @Suppress("UNUSED_PARAMETER", "FunctionOnlyReturningConstant")
    fun hasGlyph(text: String): Boolean = false
    @Suppress("UNUSED_PARAMETER")
    fun getTextBounds(text: String, start: Int, end: Int, bounds: Rect) { bounds.setEmpty() }

    companion object {
        const val DITHER_FLAG: Int = 4
    }
}
