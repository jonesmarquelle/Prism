package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.ui.player.ART_BOX_BOTTOM_PAD
import com.prism.music.ui.player.CurrentLyricStripBox
import com.prism.music.ui.player.STRIP_ROW_PAD
import com.prism.music.ui.player.StripRow
import com.prism.music.ui.player.coverBox
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs

/**
 * #651 (I67, first part): the player's current lyric line preview is centred vertically in its box with balanced,
 * trimmed top/bottom padding (no downward 6 dp shift or bottom-aligned two-line gap), and trimming the box's padding
 * leaves more height for the cover at 360×800 dp.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-xxhdpi", application = android.app.Application::class)
class PlayerLyricStripLayoutTest {
    @get:Rule val compose = createComposeRule()

    private fun renderStrip(centered: Boolean, twoLines: Boolean, text: String = "Every color finds its way") {
        val settings = AppSettings(themeMode = ThemeMode.DARK)
        compose.setContent {
            CompositionLocalProvider(LocalAppSettings provides settings) {
                PrismTheme(settings, artworkColor = null) {
                    Column(Modifier.width(360.dp)) {
                        Box(Modifier.fillMaxWidth().testTag("stripSlot")) {
                            val style = MaterialTheme.typography.titleMedium.let {
                                if (centered) it.copy(textAlign = TextAlign.Center) else it
                            }
                            CurrentLyricStripBox(centered = centered, twoLines = twoLines, baseStyle = style) {
                                StripRow(onClick = {}, note = false, centered = centered) {
                                    Text(text, style = style, color = Color.White, maxLines = if (twoLines) 2 else 1)
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun twoLineBoxCentresSingleLineVerticallyWithBalancedPadding() {
        renderStrip(centered = true, twoLines = true)
        val slot = compose.onNodeWithTag("stripSlot").getUnclippedBoundsInRoot()
        val box = compose.onNodeWithTag("currentLyricStrip").getUnclippedBoundsInRoot()
        val row = compose.onNodeWithTag("currentLyricRow").getUnclippedBoundsInRoot()

        // No downward offset: box top matches its slot top.
        assertEquals("strip box must not be shifted downward", slot.top.value, box.top.value, 0.5f)
        val topSpace = row.top - box.top
        val bottomSpace = box.bottom - row.bottom
        assertTrue(
            "single line in 2-line box should be vertically centred (top=$topSpace, bottom=$bottomSpace)",
            abs((topSpace - bottomSpace).value) <= 1f,
        )
    }

    @Test
    fun oneLineBoxHasEvenTrimmedTopAndBottomPaddingWithoutOffset() {
        renderStrip(centered = false, twoLines = false)
        val slot = compose.onNodeWithTag("stripSlot").getUnclippedBoundsInRoot()
        val box = compose.onNodeWithTag("currentLyricStrip").getUnclippedBoundsInRoot()
        val row = compose.onNodeWithTag("currentLyricRow").getUnclippedBoundsInRoot()

        assertEquals("strip box top matches slot top", slot.top.value, box.top.value, 0.5f)
        assertEquals("strip box bottom matches slot bottom", slot.bottom.value, box.bottom.value, 0.5f)
        val topSpace = row.top - box.top
        val bottomSpace = box.bottom - row.bottom
        assertEquals("top and bottom padding inside box match", topSpace.value, bottomSpace.value, 0.5f)
        assertTrue("row vertical padding is trimmed (<= 2 dp)", STRIP_ROW_PAD <= 2.dp)
    }

    @Test
    fun trimmedArtBoxPaddingGivesTallerCoverAt360x800() {
        // On a 360x800 dp phone where the cover box is height-constrained, trimming ART_BOX_BOTTOM_PAD from 18 dp to 10 dp
        // directly increases the cover's height.
        val maxWidth = 300.dp // 360 - 2 * PLAYER_GUTTER (30 dp)
        val oldArtBoxHeight = 360.dp - 8.dp - 18.dp
        val newArtBoxHeight = 360.dp - 8.dp - ART_BOX_BOTTOM_PAD
        val (_, oldCoverHeight) = coverBox(maxWidth, oldArtBoxHeight, extra = 0.dp, full = false)
        val (_, newCoverHeight) = coverBox(maxWidth, newArtBoxHeight, extra = 0.dp, full = false)
        assertTrue(
            "trimmed bottom padding should make cover taller ($oldCoverHeight -> $newCoverHeight)",
            newCoverHeight > oldCoverHeight,
        )
    }
}
