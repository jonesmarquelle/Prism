package com.prism.music.ui.screens.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.NavLabels
import com.prism.music.data.prefs.PlayedTap
import com.prism.music.ui.screens.QueueEnd

/**
 * 1.9.0 (B1): example cards for four choices that were plain lists. Each is a small drawing of what the choice does, in
 * the style of the queue cards on Playback ([AddToQueueSample]): bars for songs, the accent for what the choice adds.
 */

/** Controls over videos: a video frame with its controls (progress and play, below) and its buttons (two, top right). */
@Composable
internal fun VideoControlsSample(choice: VideoControls) {
    val frame = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    val solid = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    val faint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    val accent = MaterialTheme.colorScheme.primary
    val controlsShown = !choice.controlsHide
    val buttonsShown = !choice.buttonsHide
    val buttonsWaiting = choice == VideoControls.BUTTONS_WAIT
    Canvas(Modifier.fillMaxWidth().height(56.dp).testTag("videoControlsSample")) {
        drawRoundRect(frame, Offset.Zero, size, CornerRadius(6.dp.toPx()))
        val pad = 6.dp.toPx()
        val r = 3.dp.toPx()
        // The video's own buttons, top right: shown, or waiting for a tap (faint), or gone.
        if (buttonsShown || buttonsWaiting) {
            val c = if (buttonsWaiting) faint else solid
            drawCircle(c, r, Offset(size.width - pad - r, pad + r))
            drawCircle(c, r, Offset(size.width - pad - r * 3.5f, pad + r))
        }
        // Prism's controls, bottom: the progress line and a play dot.
        if (controlsShown) {
            val y = size.height - pad - r
            drawCircle(accent, r * 1.4f, Offset(pad + r * 1.4f, y))
            drawRoundRect(solid, Offset(pad + r * 4f, y - 1.dp.toPx()), Size((size.width - pad * 2 - r * 4f) * 0.6f, 2.dp.toPx()), CornerRadius(1.dp.toPx()))
            drawRoundRect(faint, Offset(pad + r * 4f + (size.width - pad * 2 - r * 4f) * 0.6f, y - 1.dp.toPx()), Size((size.width - pad * 2 - r * 4f) * 0.4f, 2.dp.toPx()), CornerRadius(1.dp.toPx()))
        }
    }
}

/** Labels: a tab bar of four icons; the words under them always, under the one you're on, never, or without the icons. */
@Composable
internal fun NavLabelsSample(choice: NavLabels) {
    val icon = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
    val on = MaterialTheme.colorScheme.primary
    val word = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
    Canvas(Modifier.fillMaxWidth().height(40.dp).testTag("navLabelsSample")) {
        val cell = size.width / 4f
        val r = 5.dp.toPx()
        repeat(4) { i ->
            val cx = cell * (i + 0.5f)
            val selected = i == 0
            val hasWord = when (choice) {
                NavLabels.ALWAYS, NavLabels.WORDS -> true
                NavLabels.SELECTED -> selected
                NavLabels.NEVER -> false
            }
            val hasIcon = choice != NavLabels.WORDS
            val iconY = if (hasWord) size.height * 0.32f else size.height * 0.5f
            if (hasIcon) drawCircle(if (selected) on else icon, r, Offset(cx, iconY))
            if (hasWord) {
                val y = if (hasIcon) size.height * 0.74f else size.height * 0.5f
                val w = cell * 0.5f
                drawRoundRect(if (selected) on else word, Offset(cx - w / 2, y - 1.5.dp.toPx()), Size(w, 3.dp.toPx()), CornerRadius(1.5.dp.toPx()))
            }
        }
    }
}

/** When the queue ends: the queue as bars, then what comes after it (your songs, new ones, both, or nothing). */
@Composable
internal fun QueueEndSample(choice: QueueEnd) {
    val queue = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    val yours = MaterialTheme.colorScheme.primary
    val fresh = MaterialTheme.colorScheme.tertiary
    Canvas(Modifier.fillMaxWidth().height(44.dp).testTag("queueEndSample")) {
        val rows = 6
        val gap = 2.dp.toPx()
        val h = (size.height - gap * (rows - 1)) / rows
        repeat(rows) { i ->
            val after = i - 2
            val color: Color? = when {
                after < 0 -> queue
                choice == QueueEnd.STOP -> null
                choice == QueueEnd.YOURS -> yours
                choice == QueueEnd.YOUTUBE -> fresh
                else -> if (after % 2 == 0) yours else fresh
            }
            val w = size.width * (if (i % 2 == 0) 0.8f else 0.68f)
            val y = i * (h + gap)
            if (color != null) drawRoundRect(color, Offset(0f, y), Size(w, h), CornerRadius(h / 2))
            else if (after == 0) drawRoundRect(queue.copy(alpha = 0.3f), Offset(0f, y), Size(size.width * 0.12f, h), CornerRadius(h / 2))
        }
    }
}

/** Tapping a played song while shuffled: a new shuffle from it (it leads, a fresh order follows), or the order carries on. */
@Composable
internal fun PlayedTapSample(choice: PlayedTap) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
    val tapped = MaterialTheme.colorScheme.primary
    val next = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
    val fresh = MaterialTheme.colorScheme.tertiary
    Canvas(Modifier.fillMaxWidth().height(44.dp).testTag("playedTapSample")) {
        val rows = 6
        val gap = 2.dp.toPx()
        val h = (size.height - gap * (rows - 1)) / rows
        repeat(rows) { i ->
            val (color, w) = when (choice) {
                // The tapped song moves to the top and everything after it is a fresh order.
                PlayedTap.NEW_SHUFFLE -> if (i == 0) tapped to 0.7f else fresh to listOf(0.5f, 0.85f, 0.6f, 0.78f, 0.55f)[i - 1]
                // The list stays as it was: what was played above, the tapped song, the rest as shuffled before.
                PlayedTap.KEEP_ORDER -> when {
                    i < 2 -> dim to (if (i % 2 == 0) 0.8f else 0.68f)
                    i == 2 -> tapped to 0.8f
                    else -> next to (if (i % 2 == 0) 0.8f else 0.68f)
                }
            }
            drawRoundRect(color, Offset(0f, i * (h + gap)), Size(size.width * w, h), CornerRadius(h / 2))
        }
    }
}
