package com.prism.music

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.CanvasPrefs
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.ui.player.canvasEdgeBanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** I336 part 2 (1.9.0, #831): Canvas in the edge-to-edge banner with "Reaches the screen's edges" off; off by default. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CanvasEdgeCoverTest {
    private val repo by lazy { SettingsRepository(RuntimeEnvironment.getApplication(), CoroutineScope(SupervisorJob() + Dispatchers.Default)) }

    @Before fun fresh() = runBlocking { repo.editNow { it.clear() } }
    @After fun tidy() = runBlocking { repo.editNow { it.clear() } }

    private fun read(cond: (AppSettings) -> Boolean): AppSettings = runBlocking { withTimeout(5_000) { repo.stored.first(cond) } }

    @Test fun offByDefaultSoTodaysPlayerStaysTheDefault() {
        assertFalse(CanvasPrefs().edgeCover)
        assertFalse(read { true }.behavior.canvas.edgeCover)
        // Whatever the loop and Full screen are, nothing gets the banner until it is asked for.
        for (fills in listOf(false, true)) for (loop in listOf(false, true)) assertFalse(canvasEdgeBanner(false, fills, loop))
    }

    @Test fun theBannerNeedsTheChoiceALoopAndNotFullScreen() {
        assertTrue(canvasEdgeBanner(edgeCover = true, fills = false, hasLoop = true))
        // Full screen has its own look; with no loop the cover stays the square it was.
        assertFalse(canvasEdgeBanner(edgeCover = true, fills = true, hasLoop = true))
        assertFalse(canvasEdgeBanner(edgeCover = true, fills = false, hasLoop = false))
    }

    @Test fun storedAndReadBackBothWaysWithTheRestOfCanvasUntouched() {
        repo.setCanvasEdgeCover(true)
        assertEquals(CanvasPrefs(edgeCover = true), read { it.behavior.canvas.edgeCover }.behavior.canvas)
        repo.setCanvasEdgeCover(false)
        assertEquals(CanvasPrefs(), read { !it.behavior.canvas.edgeCover }.behavior.canvas)
    }

    @Test fun isStoredAndKeptOutOfLooks() {
        assertTrue("canvas_edge_cover" in repo.allKeyNames)
        assertTrue("canvas_edge_cover" in repo.notLookNames)
        assertFalse("canvas_edge_cover" in repo.lookKinds)
    }
}
