package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import com.prism.music.ui.Routes
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.NavLabels
import com.prism.music.data.prefs.TabTint
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.PrismTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * I12 (1.8.8.5, Reddit u/vbnmu): "Accents don't work on selected tabs" with some tab bar choices. "The tab you're on"
 * set to the accent painted only the tab's icon: with "Words only" (no icon) and the Minimal bar (an ink pill) the tab
 * you're on showed no accent at all. Each kind of tab is drawn with a red accent, and the red is looked for.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h800dp-xhdpi")
class TabAccentTest {
    @get:Rule val compose = createComposeRule()
    private val c get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<PrismApp>().container
    private val red = Color(0xFFFF0000)
    private val tab = Tab(Routes.HOME, "Home", PrismIcons.Home, PrismIcons.Home)

    /** What's drawn: a tint and a tab (one setContent a test, so each drawing swaps this). */
    private var shown by androidx.compose.runtime.mutableStateOf<Pair<TabTint, @Composable () -> Unit>?>(null)
    private var started = false

    private fun redPixels(tint: TabTint, content: @Composable () -> Unit): Int {
        shown = tint to content
        if (!started) {
            started = true
            compose.setContent {
                val (t, draw) = shown ?: return@setContent
                val base = AppSettings()
                val s = base.copy(shapes = base.shapes.copy(tabTint = t))
                CompositionLocalProvider(LocalContainer provides c) {
                    PrismTheme(s, artworkColor = null) {
                        MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(primary = red, onPrimary = Color.White)) {
                            CompositionLocalProvider(LocalAppSettings provides s) { Box(Modifier.size(96.dp, 64.dp).testTag("tab")) { draw() } }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val map = compose.onNodeWithTag("tab").captureToImage().toPixelMap()
        var n = 0
        for (x in 0 until map.width) for (y in 0 until map.height) {
            val p = map[x, y]
            if (p.red > 0.8f && p.green < 0.25f && p.blue < 0.25f && p.alpha > 0.5f) n++
        }
        return n
    }

    @Test fun wordsOnlyTakesTheAccent() {
        assertTrue("the selected name is red", redPixels(TabTint.ACCENT) { TabItem(tab, true, NavLabels.WORDS, 0f, Modifier.size(96.dp, 64.dp)) {} } > 20)
        assertEquals("ink stays ink", 0, redPixels(TabTint.INK) { TabItem(tab, true, NavLabels.WORDS, 0f, Modifier.size(96.dp, 64.dp)) {} })
    }

    @Test fun theMinimalBarTakesTheAccent() {
        assertTrue("the selected pill is red", redPixels(TabTint.ACCENT) { MinimalTab(tab, true) {} } > 20)
        assertEquals("ink stays ink", 0, redPixels(TabTint.INK) { MinimalTab(tab, true) {} })
    }

    @Test fun theIconStylesStillTakeIt() {
        for (labels in listOf(NavLabels.ALWAYS, NavLabels.SELECTED, NavLabels.NEVER)) {
            assertTrue("$labels", redPixels(TabTint.ACCENT) { TabItem(tab, true, labels, 0f, Modifier.size(96.dp, 64.dp)) {} } > 20)
        }
    }
}
