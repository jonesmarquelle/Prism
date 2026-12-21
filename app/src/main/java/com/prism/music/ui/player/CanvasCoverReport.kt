package com.prism.music.ui.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow

/**
 * Tells the player how much of a Canvas loop shows ([onCoverChanged]), so the still cover over it can go as the loop
 * comes up (`coverOverCanvas`). Held (a sheet over the player), the loop counts as not shown.
 *
 * 1.8.8.1 (#610, #612): the value is followed for as long as it changes: the loop's own fade-in, a blend's share, the
 * hero and the player's collapse. Read only when the fade-in changed, a loop that finished fading in mid-blend left the
 * still cover at the blend's share over it for the whole song.
 */
@Composable
internal fun ReportCanvasCover(
    alpha: () -> Float,
    hold: Boolean,
    presentationAlpha: () -> Float,
    onCoverChanged: (Float) -> Unit,
) {
    val cover by rememberUpdatedState(onCoverChanged)
    val loop by rememberUpdatedState(alpha)
    val shown by rememberUpdatedState(presentationAlpha)
    LaunchedEffect(hold) {
        if (hold) cover(0f) else snapshotFlow { loop() * shown() }.collect { cover(it) }
    }
}
