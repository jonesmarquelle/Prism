package com.prism.music

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.BehaviorPrefs
import com.prism.music.data.prefs.CanvasPrefs
import com.prism.music.data.prefs.LockLayout
import com.prism.music.data.prefs.PerformancePart
import com.prism.music.data.prefs.VisualizerStyle
import com.prism.music.ui.lockscreen.LockScreenRules
import com.prism.music.ui.screens.settings.SettingsRootContent
import com.prism.music.ui.theme.PrismTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #614: choose what Performance mode pauses. Every part is paused as before unless the listener keeps it running; the
 * reporter wanted Prism's lock screen player kept.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h2000dp-xhdpi", application = android.app.Application::class)
class PerformanceKeepsTest {
    @get:Rule val compose = createComposeRule()

    private val chosen = AppSettings(
        performanceMode = true,
        visualizer = VisualizerStyle.entries.first { it != VisualizerStyle.OFF },
        frostedGlass = true,
        backdrops = mapOf("HOME" to "CONSTELLATION"),
        backdropMotion = true,
        meshSpeed = 0.8f,
        behavior = BehaviorPrefs(lockScreenLayout = LockLayout.entries.first { it != LockLayout.QUIET }, canvas = CanvasPrefs(enabled = true)),
    )

    private fun lockOf(s: AppSettings) = LockScreenRules.layoutFor(s.behavior.lockScreenLayout, s.performancePauses(PerformancePart.LOCK_SCREEN), hideSong = false)

    @Test fun everythingPausesAsBeforeByDefault() {
        val e = chosen.effective()
        assertFalse(e.behavior.canvas.enabled)
        assertEquals(VisualizerStyle.OFF, e.visualizer)
        assertFalse(e.frostedGlass)
        assertTrue(e.reduceMotion)
        assertEquals(LockLayout.QUIET, lockOf(chosen))
    }

    @Test fun theLockScreenPlayerCanBeKept() {
        val s = chosen.copy(behavior = chosen.behavior.copy(performanceKeeps = setOf(PerformancePart.LOCK_SCREEN)))
        assertEquals(chosen.behavior.lockScreenLayout, lockOf(s))
        // The rest still pauses.
        val e = s.effective()
        assertFalse(e.behavior.canvas.enabled)
        assertEquals(VisualizerStyle.OFF, e.visualizer)
    }

    @Test fun eachPartKeptStaysAsChosen() {
        val s = chosen.copy(behavior = chosen.behavior.copy(performanceKeeps = setOf(PerformancePart.CANVAS, PerformancePart.VISUALIZER, PerformancePart.GLASS)))
        val e = s.effective()
        assertTrue(e.behavior.canvas.enabled)
        assertEquals(chosen.visualizer, e.visualizer)
        assertTrue(e.frostedGlass)
        // Kept motion parts need reduceMotion off so Canvas / Visualizer can actually move; paused parts still stop via their own fields.
        assertFalse(e.reduceMotion)
        assertFalse(e.backdropMotion)
        assertTrue(e.backdrops.isEmpty())
        assertEquals(0f, e.meshSpeed)
        assertEquals(LockLayout.QUIET, lockOf(s))
    }

    @Test fun keepingAnyMotionPartLeavesReduceMotionOffAndOnlyPausedPartsStop() {
        val keepCanvas = chosen.copy(behavior = chosen.behavior.copy(performanceKeeps = setOf(PerformancePart.CANVAS))).effective()
        assertFalse(keepCanvas.reduceMotion)
        assertTrue(keepCanvas.behavior.canvas.enabled)
        assertFalse(keepCanvas.backdropMotion)
        assertTrue(keepCanvas.backdrops.isEmpty())
        assertEquals(0f, keepCanvas.meshSpeed)
        assertEquals(VisualizerStyle.OFF, keepCanvas.visualizer)
        assertFalse(keepCanvas.frostedGlass)

        val keepBg = chosen.copy(behavior = chosen.behavior.copy(performanceKeeps = setOf(PerformancePart.BACKGROUNDS))).effective()
        assertFalse(keepBg.reduceMotion)
        assertTrue(keepBg.backdropMotion)
        assertEquals(chosen.backdrops, keepBg.backdrops)
        assertEquals(chosen.meshSpeed, keepBg.meshSpeed)
        assertFalse(keepBg.behavior.canvas.enabled)
        assertEquals(VisualizerStyle.OFF, keepBg.visualizer)
        assertFalse(keepBg.frostedGlass)

        val keepViz = chosen.copy(behavior = chosen.behavior.copy(performanceKeeps = setOf(PerformancePart.VISUALIZER))).effective()
        assertFalse(keepViz.reduceMotion)
        assertEquals(chosen.visualizer, keepViz.visualizer)
        assertFalse(keepViz.behavior.canvas.enabled)
        assertFalse(keepViz.backdropMotion)
        assertEquals(0f, keepViz.meshSpeed)
        assertFalse(keepViz.frostedGlass)

        // Keeping only non-motion parts still pauses all motion via reduceMotion.
        val keepNonMotion = chosen.copy(behavior = chosen.behavior.copy(performanceKeeps = setOf(PerformancePart.GLASS, PerformancePart.LOCK_SCREEN))).effective()
        assertTrue(keepNonMotion.reduceMotion)
        assertTrue(keepNonMotion.frostedGlass)

        // Listener's own Reduce motion setting is preserved even when motion parts are kept.
        val listenerReduce = chosen.copy(
            reduceMotion = true,
            behavior = chosen.behavior.copy(performanceKeeps = setOf(PerformancePart.CANVAS, PerformancePart.BACKGROUNDS, PerformancePart.VISUALIZER)),
        ).effective()
        assertTrue(listenerReduce.reduceMotion)
    }

    @Test fun theChoiceIsKept() = runBlocking {
        val made = lazy { AppContainer(RuntimeEnvironment.getApplication()) }
        val store = made.value.settings
        store.setPerformanceKeeps(PerformancePart.LOCK_SCREEN, true)
        store.setPerformanceKeeps(PerformancePart.CANVAS, true)
        store.setPerformanceKeeps(PerformancePart.CANVAS, false)
        val kept = withTimeout(5_000) { store.stored.first { it.behavior.performanceKeeps == setOf(PerformancePart.LOCK_SCREEN) } }
        assertEquals(setOf(PerformancePart.LOCK_SCREEN), kept.behavior.performanceKeeps)
        made.closeAfterTest()
    }

    @Test fun theRootOffersTheChoiceWhileItsOn() {
        val changes = ArrayList<Pair<PerformancePart, Boolean>>()
        compose.setContent {
            PrismTheme(AppSettings(), artworkColor = null) {
                SettingsRootContent(
                    0.dp, chosen, dark = true, showBack = false, selected = null, account = {}, onPerformance = {},
                    onOpen = { _, _ -> }, onRoute = {}, onPerformanceKeep = { p, k -> changes += p to k },
                )
            }
        }
        compose.onNodeWithTag("performancePauses").performScrollTo()
        compose.onNodeWithText(tr(R.string.performance_part_lock_screen)).performClick()
        assertEquals(listOf(PerformancePart.LOCK_SCREEN to true), changes)
    }
}
