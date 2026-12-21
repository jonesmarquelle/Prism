package com.prism.music

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.NavBarStyle
import com.prism.music.data.prefs.NavLabels
import com.prism.music.ui.Routes
import com.prism.music.ui.screens.settings.TabsMiniPlayerPage
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import com.prism.music.ui.theme.PrismIcons
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * u/BigCat211221 (1.8.8.5): "hide the tab indicator", the line of light on the tab you're on (docked bar: along its
 * top). Tabs & mini player → "Hide the tab's line", off as Prism comes.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h2000dp-xhdpi")
class TabLineTest {
    @get:Rule val compose = createComposeRule()
    private val c get() = androidx.test.core.app.ApplicationProvider.getApplicationContext<PrismApp>().container
    private val tab = Tab(Routes.HOME, "Home", PrismIcons.Home, PrismIcons.Home)

    private var hidden by androidx.compose.runtime.mutableStateOf<Boolean?>(null)
    private var started = false

    /** Drawn pixels along the docked tab's top, where its line is (the icon starts well below). */
    private fun topPixels(hide: Boolean, content: @Composable () -> Unit): Int {
        hidden = hide
        if (!started) {
            started = true
            compose.setContent {
                val h = hidden ?: return@setContent
                val base = AppSettings()
                val s = base.copy(shapes = base.shapes.copy(tabLineHidden = h))
                CompositionLocalProvider(LocalContainer provides c) {
                    PrismTheme(s, artworkColor = null) {
                        CompositionLocalProvider(LocalAppSettings provides s) { Box(Modifier.size(96.dp, 64.dp).testTag("tab")) { content() } }
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        val map = compose.onNodeWithTag("tab").captureToImage().toPixelMap()
        // The page's own color, at the tab's corner (the line is in the middle).
        val ground = map[0, 3]
        var n = 0
        for (x in 0 until map.width) for (y in 0 until 6) {
            val p = map[x, y]
            if (kotlin.math.abs(p.red - ground.red) + kotlin.math.abs(p.green - ground.green) + kotlin.math.abs(p.blue - ground.blue) > 0.15f) n++
        }
        return n
    }

    @Test fun theLineGoesWhenHidden() {
        val docked: @Composable () -> Unit = { TabItem(tab, true, NavLabels.ALWAYS, 0f, Modifier.size(96.dp, 64.dp), line = true) {} }
        assertTrue("drawn as Prism comes", topPixels(false, docked) > 10)
        assertEquals("hidden", 0, topPixels(true, docked))
    }

    @Test fun theSwitchIsOnThePageAndKept() = runBlocking {
        val store = c.settings
        compose.setContent {
            val s = AppSettings().copy(navStyle = NavBarStyle.entries.first { it != NavBarStyle.MINIMAL }, navLabels = NavLabels.ALWAYS)
            CompositionLocalProvider(LocalContainer provides c) {
                PrismTheme(s, artworkColor = null) { CompositionLocalProvider(LocalAppSettings provides s) { TabsMiniPlayerPage(0.dp, showBack = false) } }
            }
        }
        // The row's own tap (a click at its middle can land on the ⓘ after a short title).
        compose.onNode(androidx.compose.ui.test.hasText(tr(R.string.hide_the_tab_line)) and androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsActions.OnClick))
            .performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        val kept = withTimeout(5_000) { store.stored.first { it.shapes.tabLineHidden } }
        assertTrue(kept.shapes.tabLineHidden)
    }
}
