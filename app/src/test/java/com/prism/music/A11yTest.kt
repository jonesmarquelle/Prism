package com.prism.music

import android.content.Context
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.components.PrismChip
import com.prism.music.ui.components.PrismSwitch
import com.prism.music.ui.components.coveredByPlayer
import com.prism.music.ui.components.keepsTouchRoom
import com.prism.music.ui.screens.InfoMark
import com.prism.music.ui.screens.settings.ChoiceRow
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
 * I93 (1.8.9), what Compose's accessibility checks found: the page under the open player was still there for a screen
 * reader, and a few touch areas were under 48 dp (what's drawn after them, or a scaled switch).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class, qualifiers = "w400dp-h800dp-xxhdpi")
class A11yTest {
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

    /** A node's size as a screen reader gets it, in dp (the accessibility node, which leaves out what's drawn over it). */
    private fun touch(node: androidx.compose.ui.test.SemanticsNodeInteraction): Pair<Float, Float> {
        val id = node.fetchSemanticsNode().id
        val info = compose.runOnIdle { view.accessibilityNodeProvider.createAccessibilityNodeInfo(id)!! }
        val bounds = android.graphics.Rect().also { info.getBoundsInScreen(it) }
        return bounds.width() / compose.density.density to bounds.height() / compose.density.density
    }

    @Test fun nothingUnderThePlayerCanBeReadWhileItCovers() {
        var covered by mutableStateOf(false)
        compose.setContent {
            Column(Modifier.coveredByPlayer(covered)) { Text("Under the player") }
        }
        compose.onAllNodesWithText("Under the player").assertCountEquals(1)
        covered = true
        compose.waitForIdle()
        compose.onAllNodesWithText("Under the player").assertCountEquals(0)
        covered = false
        compose.waitForIdle()
        compose.onAllNodesWithText("Under the player").assertCountEquals(1)
    }

    private fun chipTouchHeight(row: Modifier): Float {
        show {
            Column {
                Text("Above", Modifier.height(40.dp))
                Row(row.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp)) {
                    PrismChip(false, {}, "All", Modifier.testTag("chip"))
                }
                Box(Modifier.fillMaxWidth().height(60.dp).clickable {}) { Text("A list's row") }
            }
        }
        // Drawn as before: 36 dp.
        val drawn = compose.onNodeWithTag("chip").getUnclippedBoundsInRoot()
        assertEquals(36f, (drawn.bottom - drawn.top).value, 0.5f)
        assertEquals(44f, drawn.top.value, 0.5f)
        return touch(compose.onNodeWithTag("chip")).second
    }

    @Test fun aChipRowOverAListKeepsItsWholeTouchArea() {
        assertEquals(48f, chipTouchHeight(Modifier.keepsTouchRoom()), 0.5f)
    }

    /** What it fixes: without it the row below takes the last 2 dp. */
    @Test fun withoutItTheRowBelowTakesPartOfIt() {
        assertEquals(46f, chipTouchHeight(Modifier), 0.5f)
    }

    /** The lyrics sources' switches are drawn at 80 %: that mustn't shrink what can be touched (it left 38 dp). */
    @Test fun aSwitchDrawnSmallerKeepsItsTouchArea() {
        show { Box(Modifier.padding(40.dp)) { PrismSwitch(true, {}, Modifier.testTag("switch"), drawnAt = 0.8f) } }
        val (width, height) = touch(compose.onNodeWithTag("switch"))
        assertEquals(48f, width, 0.5f)
        assertEquals(48f, height, 0.5f)
    }

    /** The ⓘ beside a title, with a card's row straight under it: all 48 dp can be touched, and it takes 34 x 28 dp. */
    @Test fun theInfoMarkKeepsItsTouchAreaOverTheContentBelow() {
        show {
            // Padded from the edge as pages are: the 48 dp reaches 4 dp left of the 34 dp it takes.
            Column(Modifier.padding(start = 16.dp, top = 40.dp)) {
                Row(Modifier.testTag("title")) { InfoMark(false, "Theme") {} }
                Box(Modifier.fillMaxWidth().padding(top = 1.dp).height(60.dp).clickable {}) { Text("A card's row") }
            }
        }
        val (width, height) = touch(compose.onNodeWithContentDescription("More about Theme"))
        assertEquals(48f, width, 0.5f)
        assertEquals(48f, height, 0.5f)
        val title = compose.onNodeWithTag("title").getUnclippedBoundsInRoot()
        assertEquals(28f, (title.bottom - title.top).value, 0.5f)
        assertEquals(34f, (title.right - title.left).value, 0.5f)
    }

    /** I93: ChoiceRow's Segmented control keeps a full 48 dp touch target even beneath an ⓘ InfoMark. */
    @Test fun choiceRowSegmentedKeeps48dpTouchAreaUnderInfoMark() {
        show {
            Column(Modifier.padding(16.dp)) {
                ChoiceRow(
                    title = "Theme",
                    options = listOf("Light", "Dark", "System"),
                    selected = "Dark",
                    label = { it },
                    info = "Pick light, dark, or match the phone.",
                    onSelect = {},
                )
            }
        }
        listOf("Light", "Dark", "System").forEach { option ->
            val (_, height) = touch(compose.onAllNodesWithText(option)[0])
            assertTrue("Expected >= 48 dp touch height for $option, got $height", height >= 47.5f)
        }
    }
}
