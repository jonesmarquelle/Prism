package com.prism.music

import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import com.prism.music.data.HeadphoneEq
import com.prism.music.ui.KeepScreenOnWhile
import com.prism.music.ui.ScreenOnHolds
import com.prism.music.ui.carKeepsScreenOn
import com.prism.music.ui.carToMark
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * #616 (mikadoss, 1.8.8.5): "Keep the screen on in the car", for a car without Android Auto, known by the Bluetooth
 * device the listener marked. The decision in every case, what marking takes, and the window's flag held and let go.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CarScreenOnTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val car = "bt:AA:BB:CC:DD:EE:FF"

    @Test fun theDecisionInEveryCase() {
        for (switchOn in listOf(false, true)) for (marked in listOf("", car)) for (output in listOf(null, car, "bt:11:22:33:44:55:66", "other:2"))
            for (playing in listOf(false, true)) for (projecting in listOf(false, true)) {
                val want = switchOn && marked == car && output == car && playing && !projecting
                assertEquals("switch $switchOn, marked '$marked', output $output, playing $playing, Auto $projecting",
                    want, carKeepsScreenOn(switchOn, marked, output, playing, projecting))
            }
        // The one case that keeps it on.
        assertTrue(carKeepsScreenOn(switchOn = true, markedKey = car, outputKey = car, playing = true, projecting = false))
        // A blank mark never matches a blank or missing output.
        assertFalse(carKeepsScreenOn(true, "", "", true, false))
    }

    @Test fun onlyABluetoothOutputIsMarked() {
        assertEquals(car to "My Car", carToMark(HeadphoneEq.Output(car, "My Car", headphones = true)))
        assertNull("the phone's speaker", carToMark(HeadphoneEq.Output("other:2", "Phone speaker", headphones = false)))
        assertNull("wired", carToMark(HeadphoneEq.Output("wired", "Wired headphones", headphones = true)))
        assertNull("USB", carToMark(HeadphoneEq.Output("usb:DAC", "DAC", headphones = true)))
        assertNull("nothing found", carToMark(null))
    }

    private fun flagOn() = compose.activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON != 0

    @Test fun theWindowIsKeptOnWhileTheInputsSaySo() {
        var keep by mutableStateOf(false)
        compose.setContent { KeepScreenOnWhile(keep, "car") }
        compose.waitForIdle()
        assertFalse(flagOn())
        keep = true
        compose.waitForIdle()
        assertTrue("kept on", flagOn())
        keep = false
        compose.waitForIdle()
        assertFalse("let go as soon as an input stops", flagOn())
    }

    @Test fun theCarAndTheAmbientScreenNeverClearEachOther() {
        val w = compose.activity.window
        compose.runOnUiThread {
            ScreenOnHolds.hold(w, "ambient")
            ScreenOnHolds.hold(w, "car")
            ScreenOnHolds.release(w, "car")
        }
        assertTrue("the ambient screen still holds it", flagOn())
        compose.runOnUiThread { ScreenOnHolds.release(w, "car") }
        assertTrue("letting go twice changes nothing", flagOn())
        compose.runOnUiThread { ScreenOnHolds.release(w, "ambient") }
        assertFalse(flagOn())
    }
}
