package com.prism.music.ui.player

/**
 * #484 (1.8.8.5), Settings → Player → "Keep the screen on in the player": whether the full player keeps the screen on
 * now. Only while the switch is on, the full player is open ([playerOpen]) and music plays; paused, the screen may sleep.
 * Held by name ([com.prism.music.ui.ScreenOnHolds], as [PLAYER_SCREEN_ON_HOLD]), so letting go never clears the car's or the ambient
 * screen's hold, nor the player's own view flag for lyrics and videos.
 */
internal fun playerKeepsScreenOn(switchOn: Boolean, playerOpen: Boolean, playing: Boolean): Boolean = switchOn && playerOpen && playing

/** #484: the name the player's hold goes by in [com.prism.music.ui.ScreenOnHolds]. */
internal const val PLAYER_SCREEN_ON_HOLD = "player"
