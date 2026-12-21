package com.prism.music

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import com.prism.music.data.db.SongPlays
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.screens.ReplaySongRow
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I136 (#692, a Galaxy S22 with a long Replay list): ranks of three and four digits wrapped onto two lines ("34 / 2"),
 * the rank's room being sized for two. Now it stays on one line, and the title still shows.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w360dp-h800dp-xxhdpi")
class ReplayRankTest {
    @get:Rule val compose = createComposeRule()

    private fun layout(text: String): TextLayoutResult {
        val out = ArrayList<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult].action!!.invoke(out)
        return out.single()
    }

    private fun show(rank: Int, fontScale: Float) {
        val song = SongPlays("s", 12, 3_600_000L, "A song title", "An artist", null, null, 200, null, "An artist")
        compose.setContent {
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                PrismTheme(AppSettings(themeMode = ThemeMode.DARK, reduceMotion = true), artworkColor = null) {
                    ReplaySongRow(rank - 1, song) {}
                }
            }
        }
    }

    @Test fun aFourDigitRankStaysOnOneLineAtTheLargestFont() {
        show(1532, fontScale = 2f)
        val rank = layout("1532")
        assertEquals("the rank wrapped", 1, rank.lineCount)
        val drawn = rank.getLineRight(0) - rank.getLineLeft(0)
        assertFalse("the rank is cut off ($drawn px drawn in ${rank.size.width})", drawn > rank.size.width + 1f || rank.isLineEllipsized(0))
        val title = layout("A song title")
        assertEquals(1, title.lineCount)
        assertFalse("the title has no room left (${title.size.width} px)", title.size.width < 120)
    }

    @Test fun aThreeDigitRankStaysOnOneLine() {
        show(345, fontScale = 1.3f)
        assertEquals("the rank wrapped", 1, layout("345").lineCount)
    }
}
