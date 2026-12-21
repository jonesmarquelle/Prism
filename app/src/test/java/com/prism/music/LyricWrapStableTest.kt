package com.prism.music

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.prism.music.ui.player.restBreaks
import com.prism.music.ui.player.weightSpacing
import com.prism.music.ui.theme.AppFonts
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A word-sung line wraps where it does at rest however far its words have grown. Compares the old way (spacing from
 * pixel-rounded widths, the line left to wrap on its own) with the new (exact widths, breaks fixed from the rest layout)
 * over every box width near the line's own, and every point of the sweep.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class LyricWrapStableTest {
    private val density = 2.625f
    private val measurer = TextMeasurer(createFontFamilyResolver(RuntimeEnvironment.getApplication()), Density(density), LayoutDirection.Ltr)
    private val style = TextStyle(fontFamily = AppFonts.prismAxis, fontSize = 34.sp, lineHeight = 41.sp, fontWeight = FontWeight(300))
    private val fontPx = 34f * density
    private val words = "Bye-bye it's over it's over oh yeah".split(" ").mapIndexed { i, w -> if (i < 6) "$w " else w }

    /** The old spacing: widths rounded to whole pixels. */
    private fun oldSpacing(word: String): FloatArray {
        fun w(weight: Int) = measurer.measure(word, style.copy(fontWeight = FontWeight(weight), letterSpacing = 0.em)).size.width
        val base = w(300)
        return FloatArray(11) { k -> if (k == 0) 0f else (base - w(300 + k * 20)).toFloat() / word.length / fontPx }
    }

    private fun lineStarts(text: AnnotatedString, maxPx: Int): List<Int> {
        val r = measurer.measure(text, style, constraints = Constraints(maxWidth = maxPx))
        return (0 until r.lineCount).map { r.getLineStart(it) }
    }

    /** The line with word [sung] at [step] (words before it fully grown), as the composable builds it. */
    private fun build(step: Int, sung: Int, spacing: (String) -> FloatArray, breaks: Set<Int>) = buildAnnotatedString {
        words.forEachIndexed { i, w ->
            val s = when { i < sung -> 10; i == sung -> step; else -> 0 }
            val core = w.trimEnd()
            val at = length
            pushStyle(SpanStyle(fontWeight = FontWeight(300 + s * 20), letterSpacing = spacing(core)[s].em))
            append(core); pop()
            w.substring(core.length).forEachIndexed { j, c -> append(if (at + core.length + j in breaks) '\n' else c) }
        }
    }

    @Test
    fun wrapDoesNotMoveWhileSung() {
        val rest = words.joinToString("")
        val natural = measurer.measure(rest, style).size.width
        var oldBad = 0; var newBad = 0; var cases = 0
        for (maxPx in (natural / 2)..(natural + 20)) {
            val restStarts = lineStarts(AnnotatedString(rest), maxPx)
            val breaks = restBreaks(measurer, words, style, maxPx)
            for (sung in words.indices) for (step in 0..10) {
                cases++
                val old = lineStarts(build(step, sung, ::oldSpacing, emptySet()), maxPx)
                // Forced newlines shift nothing: the same character indexes.
                val new = lineStarts(build(step, sung, { weightSpacing(measurer, it, style, fontPx) }, breaks), maxPx)
                    .filter { it == 0 || rest[it - 1].isWhitespace() }
                if (old != restStarts) oldBad++
                if (new != restStarts) newBad++
            }
        }
        println("WRAP-COMPARE: $cases cases; old way moved the wrap in $oldBad, new way in $newBad")
        assertEquals("the new way moved the wrap", 0, newBad)
    }
}
