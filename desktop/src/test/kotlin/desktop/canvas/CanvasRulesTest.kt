package desktop.canvas

import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.data.canvas.VideoClip
import com.prism.music.data.prefs.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** B29: Canvas's rules on a computer, which picture fills the window and when a loop moves. */
class CanvasRulesTest {
    private fun settings(fills: Boolean = true, enabled: Boolean = true) = AppSettings().let {
        it.copy(behavior = it.behavior.copy(canvas = it.behavior.canvas.copy(fillsBackground = fills, enabled = enabled)))
    }
    private val cover = CanvasArtwork(url = "https://example.invalid/cover.m3u8")
    private val clip = CanvasArtwork(url = "clip:a", clip = VideoClip(videoId = "v", startMs = 1000, endMs = 9000, height = 720))
    private val spotify = CanvasArtwork(url = "https://example.invalid/spotify.mp4", spotify = true)

    @Test
    fun anAnimatedCoverNeverFillsTheWindow() {
        assertFalse(canvasFillsWindow(settings(), cover))
        assertTrue(canvasFillsWindow(settings(), clip))
        assertTrue(canvasFillsWindow(settings(), spotify))
        assertFalse("Full screen not picked", canvasFillsWindow(settings(fills = false), clip))
        assertFalse(canvasFillsWindow(settings(), null))
    }

    @Test
    fun itMovesOnlyWhenSeenAndNothingHoldsIt() {
        assertTrue(canvasMoves(shown = true, hold = false, reduceMotion = false, pausedLong = false))
        assertFalse("minimized or in the tray", canvasMoves(shown = false, hold = false, reduceMotion = false, pausedLong = false))
        assertFalse("a sheet over it", canvasMoves(shown = true, hold = true, reduceMotion = false, pausedLong = false))
        assertFalse("Reduce motion", canvasMoves(shown = true, hold = false, reduceMotion = true, pausedLong = false))
        assertFalse("paused 30 s", canvasMoves(shown = true, hold = false, reduceMotion = false, pausedLong = true))
    }

    @Test
    fun squareAndUprightPicturesShowWholeInAWideWindow() {
        val wide = 16f / 9f
        assertTrue("square", narrowInWindow(1f, wide))
        assertTrue("upright", narrowInWindow(9f / 16f, wide))
        assertFalse("as wide as the window", narrowInWindow(16f / 9f, wide))
        assertFalse("a square window takes a square picture", narrowInWindow(1f, 1f))
    }

    @Test
    fun theWashIsDarkerWithTheControlsUpAndLighterWithBrightness() {
        val up = canvasScrim(1f)
        val away = canvasScrim(0f)
        for (i in 0..2) assertTrue(up[i] >= away[i])
        val bright = canvasScrim(1f, brightness = 1.5f)
        for (i in 0..2) assertTrue(bright[i] <= up[i])
        // The bottom always keeps enough for the controls' words.
        assertTrue(away[2] >= 0.55f)
    }

    @Test
    fun theCoverSwitchShowsAsOnThePhone() {
        assertTrue(coverSwitchShown(canvasOn = true, covers = true, hasCover = true, switchedOff = false))
        assertTrue("switched off for the song: shown to switch it back", coverSwitchShown(true, true, hasCover = false, switchedOff = true))
        assertFalse(coverSwitchShown(true, true, hasCover = false, switchedOff = false))
        assertFalse(coverSwitchShown(canvasOn = false, covers = true, hasCover = true, switchedOff = false))
        assertFalse(coverSwitchShown(canvasOn = true, covers = false, hasCover = true, switchedOff = false))
    }

    @Test
    fun theFadeAndLoopClockConstantsMatchThePhone() {
        assertEquals(30_000L, PAUSED_HOLD_MS)
    }
}
