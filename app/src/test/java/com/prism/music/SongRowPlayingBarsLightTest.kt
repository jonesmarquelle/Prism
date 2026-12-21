package com.prism.music

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.prism.music.ui.components.playingBarColors
import com.prism.music.ui.components.songRowBarColor
import com.prism.music.ui.theme.contrastRatio
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I142 (#695): the "now playing" bars on a song row were white whatever the theme, barely visible on a light row. On a
 * light page they take the page's ink, and the spectrum's deeper hues; on a dark page nothing changes.
 */
class SongRowPlayingBarsLightTest {
    /** Light pages as Prism draws them: white, and a light gray with a tint. */
    private val lightPages = listOf(Color.White, Color(0xFFF3F1F6))
    /** A light theme's ink (onSurface). */
    private val ink = Color(0xFF1C1B1F)

    @Test fun onALightPageTheBarsReadClearly() {
        val solid = playingBarColors(songRowBarColor(lightPage = true, onSurface = ink), spectrum = false, deep = true)
        val spectrum = playingBarColors(songRowBarColor(lightPage = true, onSurface = ink), spectrum = true, deep = true)
        for (page in lightPages) for (bar in solid + spectrum) {
            assertTrue("bar $bar on $page: ${contrastRatio(bar, page)}", contrastRatio(bar, page) >= 3f)
        }
    }

    @Test fun theOldColorsDidNotOnALightPage() {
        // What 1.8.8.5 drew on a light page: white bars, and the bright spectrum.
        val old = listOf(Color.White) + playingBarColors(Color.White, spectrum = true, deep = false)
        assertTrue(old.any { contrastRatio(it, Color.White) < 3f })
    }

    @Test fun onADarkPageNothingChanges() {
        assertEquals(Color.White, songRowBarColor(lightPage = false, onSurface = Color(0xFFE6E1E5)))
        assertEquals(
            listOf(Color(0xFFFF6B5E), Color(0xFF3DDC97), Color(0xFF7C8CFF)),
            playingBarColors(Color.White, spectrum = true, deep = false),
        )
        assertTrue(Color(0xFF121212).luminance() < 0.5f)
    }
}
