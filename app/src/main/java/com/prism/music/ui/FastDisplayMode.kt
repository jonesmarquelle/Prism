package com.prism.music.ui

import android.app.Activity
import android.os.Build
import android.view.Display
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import com.prism.music.data.prefs.ScreenSpeed
import com.prism.music.ui.player.rememberPhoneStrain

/** One display mode of the screen, as [Display.Mode] gives it (plain values, so the choice can be tested). */
data class DisplayModeInfo(val id: Int, val width: Int, val height: Int, val refreshRate: Float)

/**
 * I139 (#691, #688, 1.8.9.5), "Screen speed": the display mode to ask the window for
 * ([android.view.WindowManager.LayoutParams.preferredDisplayModeId]).
 *
 * - [ScreenSpeed.PHONE]: 0 ("the phone decides", same as the old "Smoother scrolling" off).
 * - [ScreenSpeed.FASTEST]: the mode with the highest refresh rate at the current resolution, when the screen has modes
 *   at least 1 Hz apart.
 * - [ScreenSpeed.HZ60]: the mode nearest 60 Hz (55..65 Hz, else the slowest) at the current resolution, when the screen
 *   has modes at least 1 Hz apart.
 *
 * A mode of another resolution is never taken.
 */
internal fun preferredModeId(modes: List<DisplayModeInfo>, currentId: Int, speed: ScreenSpeed): Int {
    if (speed == ScreenSpeed.PHONE) return 0
    val current = modes.firstOrNull { it.id == currentId } ?: return 0
    val same = modes.filter { it.width == current.width && it.height == current.height }
    val fastest = same.maxByOrNull { it.refreshRate } ?: return 0
    val slowest = same.minOf { it.refreshRate }
    // Rates differ by fractions (59.94 / 60.0): under 1 Hz apart is the same speed.
    if (fastest.refreshRate - slowest < 1f) return 0
    return when (speed) {
        ScreenSpeed.PHONE -> 0
        ScreenSpeed.FASTEST -> fastest.id
        ScreenSpeed.HZ60 -> same.filter { it.refreshRate in 55f..65f }.minByOrNull { kotlin.math.abs(it.refreshRate - 60f) }?.id
            ?: same.minByOrNull { it.refreshRate }?.id ?: 0
    }
}

/** #336 (1.8.7) compatibility wrapper: [ScreenSpeed.FASTEST] when [wanted], else [ScreenSpeed.PHONE]. */
internal fun fastestModeId(modes: List<DisplayModeInfo>, currentId: Int, wanted: Boolean): Int =
    preferredModeId(modes, currentId, if (wanted) ScreenSpeed.FASTEST else ScreenSpeed.PHONE)

/** The screen has a faster mode than its slowest at the current resolution (90 or 120 Hz): the pick can do something. */
internal fun hasFasterMode(modes: List<DisplayModeInfo>, currentId: Int): Boolean = fastestModeId(modes, currentId, wanted = true) != 0

/** The modes of [display] and the id of the one it is in now. */
internal fun displayModes(display: Display?): Pair<List<DisplayModeInfo>, Int> {
    if (display == null) return emptyList<DisplayModeInfo>() to 0
    // Some virtual or odd displays throw here: then the phone decides.
    return runCatching {
        display.supportedModes.map { DisplayModeInfo(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) } to display.mode.modeId
    }.getOrElse { emptyList<DisplayModeInfo>() to 0 }
}

/** The display [activity]'s window is on. */
@Suppress("DEPRECATION")
internal fun displayOf(activity: Activity): Display? =
    (if (Build.VERSION.SDK_INT >= 30) runCatching { activity.display }.getOrNull() else null)
        ?: runCatching { activity.windowManager.defaultDisplay }.getOrNull()

/**
 * I139 (#691, #688, 1.8.9.5): the phone activity's window asks for [speed] (Fastest or 60 Hz; 0 for Phone decides).
 * Battery saver pauses Fastest (falls back to 0) while leaving 60 Hz alone. Not used on the TV.
 */
@Composable
fun ScreenSpeedEffect(speed: ScreenSpeed) {
    val view = LocalView.current
    val powerSave by rememberPhoneStrain()
    // A new resolution or a move to another screen comes with a new configuration: choose again.
    val config = LocalConfiguration.current
    LaunchedEffect(speed, powerSave.powerSave, config) {
        val activity = view.context as? Activity ?: return@LaunchedEffect
        val window = activity.window ?: return@LaunchedEffect
        val effective = if (speed == ScreenSpeed.FASTEST && powerSave.powerSave) ScreenSpeed.PHONE else speed
        val id = if (effective == ScreenSpeed.PHONE) 0 else displayModes(displayOf(activity)).let { (modes, current) -> preferredModeId(modes, current, effective) }
        val attrs = window.attributes
        if (attrs.preferredDisplayModeId != id) {
            attrs.preferredDisplayModeId = id
            window.attributes = attrs
        }
    }
    // Leaving (the TV look, the screen torn down): back to the phone's own choice.
    DisposableEffect(view) {
        onDispose {
            val window = (view.context as? Activity)?.window ?: return@onDispose
            val attrs = window.attributes
            if (attrs.preferredDisplayModeId != 0) { attrs.preferredDisplayModeId = 0; window.attributes = attrs }
        }
    }
}

/** Legacy wrapper kept for tests: delegates to [ScreenSpeedEffect]. */
@Composable
fun SmoothScrollingEffect(on: Boolean) = ScreenSpeedEffect(if (on) ScreenSpeed.FASTEST else ScreenSpeed.PHONE)
