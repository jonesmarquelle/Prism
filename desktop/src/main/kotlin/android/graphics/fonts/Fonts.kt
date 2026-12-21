package android.graphics.fonts

import java.io.File

// Desktop stand-ins for Android's font classes the shared AppFonts touches (ui/theme/Tokens.kt). The desktop doesn't
// list the PC's installed fonts yet (a settings-page task), so SystemFonts is empty; Font.Builder checks a file the way
// Android does, through Skia.

object SystemFonts {
    @JvmStatic fun getAvailableFonts(): Set<Font> = emptySet()
}

class FontStyle(val weight: Int = 400, val slant: Int = FONT_SLANT_UPRIGHT) {
    companion object {
        const val FONT_SLANT_UPRIGHT = 0
        const val FONT_SLANT_ITALIC = 1
    }
}

class Font private constructor(val file: File?, val style: FontStyle) {
    class Builder(private val file: File) {
        /** Throws, as Android's does, when the file isn't a font Skia can read. */
        fun build(): Font {
            org.jetbrains.skia.FontMgr.default.makeFromFile(file.absolutePath) ?: error("Not a font: ${file.name}")
            return Font(file, FontStyle())
        }
    }
}

class FontFamily private constructor() {
    class Builder(@Suppress("UNUSED_PARAMETER") font: Font) {
        fun build(): FontFamily = FontFamily()
    }
}
