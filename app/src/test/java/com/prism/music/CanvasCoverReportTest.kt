package com.prism.music

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import com.prism.music.ui.player.ReportCanvasCover
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.8.8.1 (plan-1.8.8.5 Q0, #610, #612): after a skip-blend or a crossfade the new song's still cover stayed at about 60%
 * over its Canvas loop for the whole song, until a sheet opened over the player. How much of the loop shows was told to
 * the player only when the loop's own fade-in changed, so the blend's share (0.4 when the loop finished fading in) was
 * never read again. It now follows everything the value is made of, to the blend's end.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CanvasCoverReportTest {
    @get:Rule val compose = createComposeRule()

    private var loop by mutableFloatStateOf(0f)     // the loop's own fade-in (0 until its first frame)
    private var blend by mutableFloatStateOf(0f)    // the blend's share for the song blended into
    private var hold by mutableStateOf(false)
    private var last = -1f

    private fun show() = compose.setContent {
        ReportCanvasCover(alpha = { loop }, hold = hold, presentationAlpha = { blend }, onCoverChanged = { last = it })
    }

    @Test fun theLoopFadesInMidBlendThenTheBlendEnds() {
        show()
        blend = 0.4f; loop = 1f
        compose.waitForIdle()
        assertEquals(0.4f, last, 0.001f)
        blend = 1f // the blend reaches its end: the loop shows whole, so the cover over it must go
        compose.waitForIdle()
        assertEquals(1f, last, 0.001f)
    }

    @Test fun aCrossfadeMovesInSteps() {
        show()
        loop = 1f
        for (step in 1..10) { blend = step / 10f; compose.waitForIdle() }
        assertEquals(1f, last, 0.001f)
    }

    @Test fun aSongWithNoBlendShowsItsLoopWhole() {
        blend = 1f
        show()
        loop = 1f
        compose.waitForIdle()
        assertEquals(1f, last, 0.001f)
    }

    @Test fun aSheetHoldsItThenLetsGo() {
        loop = 1f; blend = 1f
        show()
        compose.waitForIdle()
        hold = true
        compose.waitForIdle()
        assertEquals(0f, last, 0.001f)
        blend = 0.5f // something moves while held: not shown until let go
        compose.waitForIdle()
        assertEquals(0f, last, 0.001f)
        hold = false
        compose.waitForIdle()
        assertEquals(0.5f, last, 0.001f)
    }
}
