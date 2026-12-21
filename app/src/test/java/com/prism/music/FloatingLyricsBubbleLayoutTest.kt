package com.prism.music

import android.app.Application
import android.view.View
import android.widget.TextView
import com.prism.music.ui.floating.FloatingLyricsBubble
import com.prism.music.ui.floating.FloatingLyricsRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The floating bubble's sung line is never cut, whatever the next line's length (1.8.9.5 release check: with a next line
 * under it, the bold line was squeezed to the dimmer line's width at one line's height, so "Line 10" showed as "Line").
 * The bubble is measured the way its WRAP_CONTENT window measures it, line after line as a song plays.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FloatingLyricsBubbleLayoutTest {
    private val app: Application = RuntimeEnvironment.getApplication()
    private val screenW = 1_080
    private val screenH = 2_340

    private fun bubble() = FloatingLyricsBubble(app, onMoved = { _, _ -> }, onMovedEnd = {}, onOpen = {}, onClose = {})

    /** As a WRAP_CONTENT window does: at most the screen, the bubble's own size, laid out at that size. */
    private fun windowPass(b: FloatingLyricsBubble) {
        b.measure(
            View.MeasureSpec.makeMeasureSpec(screenW, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenH, View.MeasureSpec.AT_MOST),
        )
        b.layout(0, 0, b.measuredWidth, b.measuredHeight)
    }

    private fun lineView(b: FloatingLyricsBubble) = b.getChildAt(0) as TextView

    /** Every character of the sung line is drawn inside the view: no ellipsis, no line below the view's bottom. */
    private fun assertWhole(b: FloatingLyricsBubble, text: String) {
        val tv = lineView(b)
        assertEquals(text, tv.text.toString())
        val layout = tv.layout
        val room = tv.height - tv.compoundPaddingTop - tv.compoundPaddingBottom
        val last = layout.lineCount - 1
        assertTrue("'$text' fits in 2 lines (it has ${layout.lineCount})", layout.lineCount <= 2)
        assertEquals("'$text' isn't ellipsized", 0, layout.getEllipsisCount(last))
        assertTrue(
            "'$text': all ${layout.lineCount} lines (${layout.getLineBottom(last)} px) fit the line's height ($room px)",
            layout.getLineBottom(last) <= room,
        )
        assertTrue("'$text' fits the bubble", tv.right <= b.width - b.paddingRight)
    }

    @Test fun theSungLineIsNeverCutByTheNextLinesWidth() {
        val b = bubble()
        val steps = listOf(
            // The bold line a little wider than the dimmer one under it: it used to break as "Line" / "10", one line high.
            FloatingLyricsRules.Shown("Line 10", "Line 11"),
            // A short line over a long one.
            FloatingLyricsRules.Shown("Line 10", "Line 11 of my made-up song"),
            // A short line over a shorter one: the bubble used to shrink to "Line 6"'s width and cut the line in two.
            FloatingLyricsRules.Shown("Line 5 of my made-up song", "Line 6"),
            // A line long enough to wrap, over a short one: both its lines show.
            FloatingLyricsRules.Shown("Line 7 of my made-up song, a longer one that has to take two lines", "Line 8"),
            // The last line, nothing under it.
            FloatingLyricsRules.Shown("Line 12 of my made-up song", null),
        )
        for (s in steps) {
            b.show(s)
            windowPass(b)
            assertWhole(b, s.line)
        }
    }

    @Test fun aShortLineStaysOneLineWithALongNextLine() {
        val b = bubble()
        b.show(FloatingLyricsRules.Shown("Line 10", "Line 11 of my made-up song"))
        windowPass(b)
        assertEquals(1, lineView(b).lineCount)
    }
}
