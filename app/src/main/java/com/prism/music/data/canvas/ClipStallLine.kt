package com.prism.music.data.canvas

// Diagnostics stay English (a bug report reads the same from every phone), so this line lives outside ui/player,
// where I18nGuardTest asks for every text to be in strings.xml.

/**
 * C13 (1.8.9.6): one line about a clip with no frame yet: its file (the address's last part only), the player's state,
 * the video track it chose, how much is loaded, its error if any, and whether it was set over another clip still loaded
 * ([liveSwitch]) or on a fresh player. Waiting to load, loaded but not decoding, and failed then read differently.
 */
fun clipStallLine(
    url: String, afterMs: Long, state: Int, playWhenReady: Boolean, video: String?, bufferedMs: Long, error: String?, liveSwitch: Boolean,
): String {
    val stateName = when (state) {
        androidx.media3.common.Player.STATE_IDLE -> "idle"
        androidx.media3.common.Player.STATE_BUFFERING -> "buffering"
        androidx.media3.common.Player.STATE_READY -> "ready"
        androidx.media3.common.Player.STATE_ENDED -> "ended"
        else -> "state $state"
    }
    val file = url.substringBefore('?').substringBefore('#').substringAfterLast('/')
    return "no frame ${afterMs} ms after $file: $stateName" + (if (playWhenReady) "" else " (held)") +
        ", video ${video ?: "none chosen"}, loaded ${bufferedMs} ms" + (error?.let { ", error $it" } ?: "") +
        (if (liveSwitch) ", set over another clip" else ", fresh player")
}
