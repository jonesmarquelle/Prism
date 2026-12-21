package com.prism.music

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.KeepScreenOnWhile
import com.prism.music.ui.ScreenOnHolds
import com.prism.music.ui.player.PLAYER_SCREEN_ON_HOLD
import com.prism.music.ui.player.playerKeepsScreenOn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #484 (1.8.8.5): "Keep the screen on in the player". The rule in every case, off by default, and the player's hold on
 * the window's flag taken and let go by name, leaving the car's and the ambient screen's holds and the player's own view
 * flag (lyrics, videos) alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlayerScreenOnTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun theRuleInEveryCase() {
        for (switchOn in listOf(false, true)) for (open in listOf(false, true)) for (playing in listOf(false, true))
            assertEquals("switch $switchOn, open $open, playing $playing", switchOn && open && playing, playerKeepsScreenOn(switchOn, open, playing))
        assertFalse("off as Prism comes", AppSettings().behavior.playerScreenOn)
    }

    private fun flagOn() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    @Test fun thePlayersHoldComesAndGoesWithTheMusic() {
        var playing by mutableStateOf(false)
        compose.setContent { KeepScreenOnWhile(playerKeepsScreenOn(true, true, playing), PLAYER_SCREEN_ON_HOLD) }
        compose.waitForIdle()
        assertFalse("paused: the screen may sleep", flagOn())
        playing = true
        compose.waitForIdle()
        assertTrue(flagOn())
        playing = false
        compose.waitForIdle()
        assertFalse(flagOn())
    }

    @Test fun lettingGoLeavesTheOtherHoldsAlone() {
        val w = compose.activity.window
        val view = w.decorView
        compose.runOnUiThread {
            view.keepScreenOn = true // the player's own flag for lyrics and videos
            ScreenOnHolds.hold(w, "car")
            ScreenOnHolds.hold(w, PLAYER_SCREEN_ON_HOLD)
            ScreenOnHolds.release(w, PLAYER_SCREEN_ON_HOLD)
        }
        assertTrue("the car still holds it", flagOn())
        assertTrue("the lyrics' and videos' flag is untouched", view.keepScreenOn)
        compose.runOnUiThread { ScreenOnHolds.hold(w, PLAYER_SCREEN_ON_HOLD); ScreenOnHolds.release(w, "car") }
        assertTrue("the player still holds it", flagOn())
        compose.runOnUiThread { ScreenOnHolds.release(w, PLAYER_SCREEN_ON_HOLD); view.keepScreenOn = false }
        assertFalse(flagOn())
    }
}
