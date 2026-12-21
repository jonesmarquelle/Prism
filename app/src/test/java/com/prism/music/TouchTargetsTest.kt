package com.prism.music

import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.components.PrismChip
import com.prism.music.ui.components.keepsTouchRoom
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.player.CircleGlyph
import com.prism.music.ui.player.LyricCardGround
import com.prism.music.ui.player.LyricCardShape
import com.prism.music.ui.player.LyricShareBar
import com.prism.music.ui.player.VIDEO_CHIP_GAP
import com.prism.music.ui.player.VideoChip
import com.prism.music.ui.player.collapsedHeaderModifier
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * 1.8.9.6 §4 (C47): accessibility touch targets that were under 48 dp in the 1.8.9.5 A16 sweep:
 * - LyricShareBar Story/Square/Colors/Blur chips (Story was 44 dp tall)
 * - Music video overlay VideoChip row (Fit/Full-bleed/PiP were 44x48 dp)
 * - Collapsed player header ♥, ⋯, and cover thumbnail over a scrolled lyrics panel (♥ was 48x33 dp, cover 54x36 dp)
 *
 * Each control keeps its original drawn size and layout while exposing at least a 48x48 dp accessibility touch target.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h800dp-xxhdpi")
class TouchTargetsTest {
    @get:Rule val compose = createComposeRule()
    private lateinit var view: View

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        shadowOf(context.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        compose.setContent {
            view = LocalView.current
            PrismTheme(AppSettings(), artworkColor = null) { content() }
        }
    }

    /** Accessibility bounds as TalkBack / uiautomator sees them, in dp (subtracts overlapping later siblings). */
    private fun touchDp(node: SemanticsNodeInteraction): Pair<Float, Float> {
        val id = node.fetchSemanticsNode().id
        val info = compose.runOnIdle { view.accessibilityNodeProvider.createAccessibilityNodeInfo(id)!! }
        val bounds = android.graphics.Rect().also { info.getBoundsInScreen(it) }
        return bounds.width() / compose.density.density to bounds.height() / compose.density.density
    }

    private fun drawnDp(node: SemanticsNodeInteraction): Pair<Float, Float> {
        val b = node.getUnclippedBoundsInRoot()
        return (b.right - b.left).value to (b.bottom - b.top).value
    }

    @Test fun lyricShareBarChipsReach48dpWithoutGrowingDrawnSize() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val story = ctx.getString(R.string.lyric_share_story)
        val square = ctx.getString(R.string.lyric_share_square)
        val colors = ctx.getString(R.string.lyric_share_colors)
        val blur = ctx.getString(R.string.lyric_share_blur)
        val cancel = ctx.getString(R.string.lyric_share_cancel)
        val share = ctx.getString(R.string.lyric_share_button)

        show {
            Box(Modifier.fillMaxWidth().padding(top = 80.dp)) {
                LyricShareBar(
                    count = 2,
                    shape = LyricCardShape.STORY,
                    onShape = {},
                    ground = LyricCardGround.COLORS,
                    onGround = {},
                    onShare = {},
                    onCancel = {},
                    modifier = Modifier.testTag("shareBar"),
                )
            }
        }

        // Layout row heights and drawn pill heights stay compact and identical (~36 dp, not inflated to 48 dp).
        val (_, shapeRowH) = drawnDp(compose.onNodeWithTag("lyricShareShapeRow"))
        val (_, groundRowH) = drawnDp(compose.onNodeWithTag("lyricShareGroundRow"))
        assertEquals("Shape row layout height must match Ground row", groundRowH, shapeRowH, 0.5f)
        assertTrue("Shape row height should stay <= 37 dp, got $shapeRowH", shapeRowH <= 37f)
        for (label in listOf(story, square, colors, blur)) {
            val (_, drawnH) = drawnDp(compose.onNodeWithText(label, useUnmergedTree = true))
            assertTrue("$label drawn height should stay <= 37 dp, got $drawnH", drawnH <= 37f)
        }

        // Accessibility touch target for every interactive control in the bar is >= 48 dp.
        for (label in listOf(story, square, colors, blur, cancel, share)) {
            val (tw, th) = touchDp(compose.onNodeWithText(label))
            assertTrue("$label touch width expected >= 48 dp, got $tw", tw >= 47.5f)
            assertTrue("$label touch height expected >= 48 dp, got $th", th >= 47.5f)
        }
    }

    @Test fun videoChipsKeep36dpDrawnSizeAnd48dpTouchTarget() {
        val labels = listOf("Fit", "Full bleed", "Picture in picture", "Full screen")
        show {
            Box(Modifier.fillMaxWidth().height(260.dp)) {
                Row(
                    Modifier.align(Alignment.BottomEnd).padding(10.dp).testTag("videoChips"),
                    horizontalArrangement = Arrangement.spacedBy(VIDEO_CHIP_GAP),
                ) {
                    VideoChip(PrismIcons.AspectRatio, labels[0]) {}
                    VideoChip(PrismIcons.FillIn, labels[1]) {}
                    VideoChip(PrismIcons.PictureInPicture, labels[2]) {}
                    VideoChip(PrismIcons.Fullscreen, labels[3]) {}
                }
            }
        }

        // Row height stays 36 dp (same visual size).
        val (_, rowH) = drawnDp(compose.onNodeWithTag("videoChips"))
        assertEquals(36f, rowH, 0.5f)

        for (label in labels) {
            val node = compose.onNodeWithContentDescription(label)
            val (dw, dh) = drawnDp(node)
            assertEquals("$label drawn width", 36f, dw, 0.5f)
            assertEquals("$label drawn height", 36f, dh, 0.5f)

            val (tw, th) = touchDp(node)
            assertTrue("$label touch width expected >= 48 dp, got $tw", tw >= 47.5f)
            assertTrue("$label touch height expected >= 48 dp, got $th", th >= 47.5f)
        }
    }

    @Test fun collapsedPlayerHeaderButtonsKeep48dpOverScrolledLyrics() {
        show {
            // Reproduces NowPlaying's collapsed header box (padding top 80 dp like status + dismiss strip)
            // with a scrolled lyric line drawn after the header reaching up to y = 33 dp inside the box.
            Box(Modifier.fillMaxSize().padding(top = 80.dp, start = 24.dp, end = 24.dp)) {
                Box(
                    Modifier
                        .then(collapsedHeaderModifier(collapsed = true))
                        .size(54.dp)
                        .testTag("headerCover")
                        .semantics { contentDescription = "Cover" }
                        .clickable {},
                )
                Row(
                    Modifier
                        .then(collapsedHeaderModifier(collapsed = true))
                        .fillMaxWidth()
                        .height(60.dp)
                        .padding(start = 66.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Spacer(Modifier.weight(1f))
                    CircleGlyph(PrismIcons.Heart, "Like", active = false, modifier = Modifier.testTag("headerLike")) {}
                    Spacer(Modifier.width(8.dp))
                    CircleGlyph(PrismIcons.More, "More", active = false, modifier = Modifier.testTag("headerMore")) {}
                }
                // Scrolled lyric line drawn after the header, extending into the bottom half of the 60 dp header.
                Box(
                    Modifier
                        .fillMaxWidth()
                        .offset(y = 33.dp)
                        .height(54.dp)
                        .clickable {},
                ) { Text("Scrolled lyric line") }
            }
        }

        // Drawn sizes unchanged: 40x40 dp glyphs, 54x54 dp cover.
        for (tag in listOf("headerLike", "headerMore")) {
            val (dw, dh) = drawnDp(compose.onNodeWithTag(tag))
            assertEquals("$tag drawn width", 40f, dw, 0.5f)
            assertEquals("$tag drawn height", 40f, dh, 0.5f)

            val (tw, th) = touchDp(compose.onNodeWithTag(tag))
            assertTrue("$tag touch width expected >= 48 dp, got $tw", tw >= 47.5f)
            assertTrue("$tag touch height expected >= 48 dp, got $th", th >= 47.5f)
        }
        val (cw, ch) = drawnDp(compose.onNodeWithTag("headerCover"))
        assertEquals(54f, cw, 0.5f)
        assertEquals(54f, ch, 0.5f)
        val (ctw, cth) = touchDp(compose.onNodeWithTag("headerCover"))
        assertTrue("headerCover touch width expected >= 48 dp, got $ctw", ctw >= 47.5f)
        assertTrue("headerCover touch height expected >= 48 dp, got $cth", cth >= 47.5f)
    }

    @Test fun prismChipKeeps36dpDrawnSizeAnd48dpTouchHeight() {
        show {
            Row(Modifier.keepsTouchRoom().padding(horizontal = 12.dp, vertical = 12.dp)) {
                PrismChip(selected = false, onClick = {}, label = "Playlists", modifier = Modifier.testTag("chip"))
            }
        }
        val (_, drawnH) = drawnDp(compose.onNodeWithTag("chip"))
        assertEquals(36f, drawnH, 0.5f)
        val (_, touchH) = touchDp(compose.onNodeWithTag("chip"))
        assertTrue("PrismChip touch height expected >= 48 dp, got $touchH", touchH >= 47.5f)
    }
}
