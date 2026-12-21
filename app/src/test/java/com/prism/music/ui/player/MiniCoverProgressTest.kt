package com.prism.music.ui.player

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #623: the mini player's progress in the cover's color was black on a dark cover with the dark/black theme. On a dark
 * background a too-deep cover color is now lifted to at least 4.5:1 against the darkest ground it sits on; on a light
 * background, and for a color already bright enough, it stays as it was.
 */
class MiniCoverProgressTest {
    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance(); val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    // The darkest grounds the mini player's glass can be: the Black theme and Material's dark surface.
    private val grounds = listOf(Color.Black, Color(0xFF121212), Color(0xFF1C1B1F))

    @Test fun blackCoverOnDarkIsLiftedToReadable() {
        for (cover in listOf(Color.Black, Color(0xFF0A0A12), Color(0xFF1A0505), Color(0xFF05103A))) {
            val out = miniCoverProgress(cover, darkBackground = true)
            for (g in grounds) assertTrue("$cover on $g gave $out", contrast(out, g) >= 4.5f)
        }
    }

    @Test fun deepColorKeepsItsHue() {
        val out = miniCoverProgress(Color(0xFF05103A), darkBackground = true)
        // Still bluer than it is red or green.
        assertTrue("$out", out.blue > out.red && out.blue > out.green)
    }

    @Test fun lightBackgroundLeavesItAsItIs() {
        for (cover in listOf(Color.Black, Color(0xFF05103A), Color(0xFFFFD54F))) {
            assertEquals(cover, miniCoverProgress(cover, darkBackground = false))
        }
    }

    @Test fun brightColorOnDarkIsUnchanged() {
        for (cover in listOf(Color(0xFFFFD54F), Color(0xFF4FC3F7), Color(0xFFFF8A65), Color.White)) {
            assertEquals(cover, miniCoverProgress(cover, darkBackground = true))
        }
    }
}
