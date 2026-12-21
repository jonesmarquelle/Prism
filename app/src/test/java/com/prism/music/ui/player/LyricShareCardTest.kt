package com.prism.music.ui.player

import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.lyrics.LyricLine
import com.prism.music.data.lyrics.LyricWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** L4: the lyric share card. Every line here is made-up placeholder text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LyricShareCardTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val three = listOf("First test line", "Second test line", "Third test line")
    private val hebrew = "\u05E9\u05D5\u05E8\u05D4 \u05E8\u05D0\u05E9\u05D5\u05E0\u05D4 \u05DC\u05D1\u05D3\u05D9\u05E7\u05D4"

    private fun cover(): Bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).also { b ->
        for (x in 0 until 64) for (y in 0 until 64) b.setPixel(x, y, Color.rgb(x * 4, 60, 255 - y * 4))
    }

    private fun save(name: String, b: Bitmap) {
        val dir = File("build/lyric-share-previews").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("wrote ${File(dir, "$name.png").absolutePath}")
    }

    @Test
    fun rendersBothShapesAndBothGrounds() {
        for (shape in LyricCardShape.entries) for (ground in LyricCardGround.entries) {
            val bmp = LyricShare.render(ctx, three, "Test Song", "Test Artist", cover(), shape, ground)
            assertEquals(shape.width, bmp.width)
            assertEquals(shape.height, bmp.height)
            // The card isn't blank: the words (white) are drawn on a darker ground.
            var bright = 0
            for (x in 0 until bmp.width step 4) for (y in 0 until bmp.height step 4) {
                val p = bmp.getPixel(x, y)
                if (Color.red(p) > 235 && Color.green(p) > 235 && Color.blue(p) > 235) bright++
            }
            assertTrue("no words drawn for $shape/$ground", bright > 200)
            save("${shape.name.lowercase()}-${ground.name.lowercase()}", bmp)
        }
    }

    @Test
    fun noCoverStillRenders() {
        val bmp = LyricShare.render(ctx, three, "Test Song", "Test Artist", null, LyricCardShape.SQUARE, LyricCardGround.BLUR)
        assertEquals(1080, bmp.width)
        save("no-cover", bmp)
    }

    @Test
    fun fiveLongLinesStillFit() {
        val long = List(5) { "A rather long made up test line number ${it + 1} that has to wrap over several rows of the card" }
        val bmp = LyricShare.render(ctx, long, "Test Song", "Test Artist", cover(), LyricCardShape.SQUARE, LyricCardGround.COLORS)
        save("five-long-square", bmp)
        assertEquals(1080, bmp.height)
    }

    @Test
    fun rightToLeftLineIsLaidOutFromTheRight() {
        val p = android.text.TextPaint().apply { textSize = 60f }
        val rtl = LyricShare.layoutOf(hebrew, p, 800)
        val ltr = LyricShare.layoutOf("First test line", p, 800)
        assertEquals(android.text.Layout.DIR_RIGHT_TO_LEFT, rtl.getParagraphDirection(0))
        assertEquals(android.text.Layout.DIR_LEFT_TO_RIGHT, ltr.getParagraphDirection(0))
        // Right to left: the line's left edge is well in from the left of the box, its right edge touches the right.
        assertTrue(rtl.getLineLeft(0) > 100f)
        assertEquals(0f, ltr.getLineLeft(0), 0.5f)
        val bmp = LyricShare.render(ctx, listOf(hebrew, "Second test line"), "Test Song", "Test Artist", cover(), LyricCardShape.STORY, LyricCardGround.COLORS)
        save("rtl-story", bmp)
    }

    @Test
    fun sixthLineIsRefused() {
        var picked = emptyList<Int>()
        for (i in 0 until 5) picked = LyricShare.toggle(picked, i)!!
        assertEquals(5, picked.size)
        assertNull(LyricShare.toggle(picked, 7))
        // Taking one out works, and then another can be added; order stays the song's.
        picked = LyricShare.toggle(picked, 2)!!
        assertEquals(listOf(0, 1, 3, 4), picked)
        assertEquals(listOf(0, 1, 3, 4, 7), LyricShare.toggle(picked, 7))
    }

    private val lineSynced = listOf(LyricLine(1000, "First test line"), LyricLine(2000, "Second test line"), LyricLine(3000, "", isGap = true), LyricLine(4000, "Third test line"))
    private val wordSynced = listOf(
        LyricLine(1000, "First test line", 2000, listOf(LyricWord(1000, 1300, "First "), LyricWord(1300, 1600, "test "), LyricWord(1600, 2000, "line"))),
        LyricLine(2000, "Second test line", 3000, listOf(LyricWord(2000, 3000, "Second test line"))),
    )
    private val plain = listOf(LyricLine(0, "[Test Section]"), LyricLine(0, "First test line"), LyricLine(0, "  "), LyricLine(0, "Second test line"))

    @Test
    fun lineSyncedWordSyncedAndPlainLyricsAllWork() {
        assertFalse(LyricShare.canPick(lineSynced[2], true))
        assertTrue(LyricShare.canPick(lineSynced[0], true))
        assertEquals(listOf("First test line", "Third test line"), LyricShare.texts(lineSynced, listOf(3, 0)))
        assertTrue(LyricShare.canPick(wordSynced[0], true))
        assertEquals(listOf("First test line", "Second test line"), LyricShare.texts(wordSynced, listOf(0, 1)))
        assertFalse(LyricShare.canPick(plain[0], false))
        assertFalse(LyricShare.canPick(plain[2], false))
        assertTrue(LyricShare.canPick(plain[1], false))
        assertEquals(listOf("First test line", "Second test line"), LyricShare.texts(plain, listOf(1, 3)))
        // A bracketed line in synced lyrics is a real line.
        assertTrue(LyricShare.canPick(LyricLine(1, "[Test Section]"), true))
    }

    @Test
    fun usesPrismsOwnFont() {
        // Outfit itself loads (the card's typeface isn't the system fallback), whatever font the app is set to.
        assertNotNull(androidx.core.content.res.ResourcesCompat.getFont(ctx, com.prism.music.R.font.outfit))
        assertTrue(LyricShare.typeface(ctx, 700) != android.graphics.Typeface.DEFAULT)
    }

    @Test
    fun whiteWordsReadOnALightCoversColors() {
        for (c in listOf(Color.WHITE, Color.YELLOW, Color.rgb(255, 230, 240), Color.rgb(20, 40, 160))) {
            val bg = LyricShare.readable(c)
            assertTrue("white text reads on ${Integer.toHexString(c)} -> ${Integer.toHexString(bg)}", androidx.core.graphics.ColorUtils.calculateLuminance(bg) <= 0.18)
        }
        // A dark color is left as it is.
        assertEquals(Color.rgb(20, 40, 160), LyricShare.readable(Color.rgb(20, 40, 160)))
    }
}
