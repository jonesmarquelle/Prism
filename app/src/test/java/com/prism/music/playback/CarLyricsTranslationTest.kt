package com.prism.music.playback

import android.graphics.Bitmap
import android.graphics.Color
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.prefs.CarLyricsLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * L3 (1.8.9.5, #700): translated line on Android Auto.
 * [CarLyricsCard.render] draws both the original and translated lines when a translation is given, and only the
 * original when off; [carLyricText] puts the translation on the second line unless the song's title is kept.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class CarLyricsTranslationTest {
    private val lines = listOf(
        LyricLine(1_000L, "Hola mundo"),
        LyricLine(4_000L, "Siguiente linea"),
    )

    private fun darkBackground(): Bitmap = Bitmap.createBitmap(CarLyricsCard.SIZE, CarLyricsCard.SIZE, Bitmap.Config.ARGB_8888).apply {
        eraseColor(Color.BLACK)
    }

    /** Count pixels visibly brighter than the black background (drawn lyric text). */
    private fun brightPixels(bmp: Bitmap): Int {
        val pixels = IntArray(bmp.width * bmp.height)
        bmp.getPixels(pixels, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return pixels.count { p -> Color.red(p) > 40 || Color.green(p) > 40 || Color.blue(p) > 40 }
    }

    @Test
    fun cardRenderWithTranslationShowsBothLinesAndOffShowsOne() {
        val bg = darkBackground()
        val oneLine = CarLyricsCard.render(bg, lines, index = 0, sung = -1, translation = null)
        val twoLines = CarLyricsCard.render(bg, lines, index = 0, sung = -1, translation = "Hello world")

        val inkOne = brightPixels(oneLine)
        val inkTwo = brightPixels(twoLines)
        assertTrue("Expected original line to render pixels (got $inkOne)", inkOne > 1_000)
        assertTrue("Expected translation to draw additional text pixels (one=$inkOne, two=$inkTwo)", inkTwo > inkOne + 800)

        // Blank or identical translation renders the same as off.
        val sameAsOriginal = CarLyricsCard.render(bg, lines, index = 0, sung = -1, translation = "Hola mundo")
        val blankTranslation = CarLyricsCard.render(bg, lines, index = 0, sung = -1, translation = "   ")
        assertEquals(inkOne, brightPixels(sameAsOriginal))
        assertEquals(inkOne, brightPixels(blankTranslation))
    }

    @Test
    fun carLyricTextUsesTranslationOnSecondLineUnlessTitleKept() {
        val withTrans = carLyricText(
            line = "Hola mundo",
            songTitle = "Cancion",
            songArtist = "Artista",
            keepTitle = false,
            lines = CarLyricsLines.ONE_LINE,
            translation = "Hello world",
        )
        assertEquals("Hola mundo", withTrans.title)
        assertEquals("Hello world", withTrans.artist)
        assertEquals("Hello world", withTrans.subtitle)

        val kept = carLyricText(
            line = "Hola mundo",
            songTitle = "Cancion",
            songArtist = "Artista",
            keepTitle = true,
            lines = CarLyricsLines.ONE_LINE,
            translation = "Hello world",
        )
        assertEquals("Cancion", kept.title)
        assertEquals("Artista", kept.artist)
        assertEquals(null, kept.subtitle)

        val off = carLyricText(
            line = "Hola mundo",
            songTitle = "Cancion",
            songArtist = "Artista",
            keepTitle = false,
            lines = CarLyricsLines.ONE_LINE,
            translation = null,
        )
        assertEquals("Hola mundo", off.title)
        assertEquals("Cancion · Artista", off.artist)
        assertEquals(null, off.subtitle)
    }
}
