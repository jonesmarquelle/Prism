package com.prism.music.ui

import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalView
import com.prism.music.data.HeadphoneEq
import com.prism.music.ui.theme.LocalContainer
import java.util.WeakHashMap

/**
 * #616 (1.8.8.5), Settings → Car → "Keep the screen on in the car": whether the screen is kept on now. For a car
 * without Android Auto, which Prism only knows as the Bluetooth output the listener marked ([markedKey], by
 * [HeadphoneEq.keyOf]); no Bluetooth permission is needed for that. On while the switch is on, a car is marked, that
 * device is where the music goes now ([outputKey]), music is playing, and Android Auto isn't projecting (Auto has its
 * own screen; [projecting] is [com.prism.music.playback.CarState]).
 */
internal fun carKeepsScreenOn(switchOn: Boolean, markedKey: String, outputKey: String?, playing: Boolean, projecting: Boolean): Boolean =
    switchOn && markedKey.isNotBlank() && outputKey == markedKey && playing && !projecting

/** What "Use the device playing now as my car" marks: the output's key and name when it is Bluetooth, else nothing. */
internal fun carToMark(output: HeadphoneEq.Output?): Pair<String, String>? =
    output?.takeIf { it.key.startsWith("bt:") }?.let { it.key to it.name }

/**
 * The window's FLAG_KEEP_SCREEN_ON, held by name: set while anyone holds it, cleared when the last lets go, so the
 * ambient screen ([com.prism.music.ui.tv.AmbientHost]) and the car never turn each other's off.
 */
object ScreenOnHolds {
    private val holds = WeakHashMap<Window, MutableSet<String>>()

    fun hold(window: Window, who: String) {
        val set = holds.getOrPut(window) { LinkedHashSet() }
        if (set.isEmpty()) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        set += who
    }

    fun release(window: Window, who: String) {
        val set = holds[window] ?: return
        if (set.remove(who) && set.isEmpty()) window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

/** Holds the activity's screen on as [who] while [keep]; lets go when it stops or leaves the composition. */
@Composable
fun KeepScreenOnWhile(keep: Boolean, who: String) {
    val window = (LocalView.current.context as? android.app.Activity)?.window
    DisposableEffect(keep, window) {
        val w = window
        if (keep && w != null) ScreenOnHolds.hold(w, who)
        onDispose { if (keep && w != null) ScreenOnHolds.release(w, who) }
    }
}

/**
 * The phone activity's part of "Keep the screen on in the car" ([carKeepsScreenOn]). Nothing is watched until the
 * switch is on and a car is marked; then only what Prism already follows: the playing state, the output
 * ([HeadphoneEq.output], from Android's device callbacks) and Android Auto's broadcasts. No polling.
 */
@Composable
fun CarScreenOnEffect(switchOn: Boolean, markedKey: String) {
    if (switchOn && markedKey.isNotBlank()) CarScreenOnWatch(markedKey)
}

@Composable
private fun CarScreenOnWatch(markedKey: String) {
    val c = LocalContainer.current
    val playing by c.player.isPlaying.collectAsState()
    val output by c.headphoneEq.output.collectAsState()
    val projecting = rememberInCar(true)
    KeepScreenOnWhile(carKeepsScreenOn(true, markedKey, output?.key, playing, projecting), "car")
}
