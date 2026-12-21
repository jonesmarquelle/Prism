package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.components.ChipRow
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * C12: selecting a chip near or past the edge of a [ChipRow] (such as Search's "Community playlists" or
 * "On this phone") scrolls the row so the selected chip is fully visible instead of clipped at the viewport edge.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = android.app.Application::class)
class ChipRowScrollTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectingEdgeChipScrollsItFullyIntoView() {
        val chips = listOf(
            "Top", "Songs", "Videos", "Albums", "Artists",
            "Featured playlists", "Community playlists", "On this phone",
        )
        var selected by mutableStateOf("Top")

        compose.setContent {
            PrismTheme(AppSettings(), null) {
                Box(Modifier.width(240.dp).testTag("chipRowHost")) {
                    ChipRow(chips, { it == selected }, { it }) { selected = it }
                }
            }
        }

        compose.waitForIdle()
        val host = compose.onNodeWithTag("chipRowHost").getBoundsInRoot()

        // Selecting a chip past the right edge brings it completely inside the row's viewport.
        compose.runOnUiThread { selected = "Community playlists" }
        compose.waitForIdle()

        val node = compose.onNodeWithText("Community playlists")
        node.assertIsDisplayed()
        val chip = node.getBoundsInRoot()
        assertTrue("Selected chip left (${chip.left}) should be >= host left (${host.left})", chip.left >= host.left - 1.dp)
        assertTrue("Selected chip right (${chip.right}) should be <= host right (${host.right})", chip.right <= host.right + 1.dp)
    }
}
