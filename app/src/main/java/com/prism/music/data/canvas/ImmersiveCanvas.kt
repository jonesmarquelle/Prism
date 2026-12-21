package com.prism.music.data.canvas

import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.ImmersiveCanvasSource

/**
 * #596 (1.8.8.5): Immersive mode's own "Canvas source". [ImmersiveCanvasSource.SAME] (as Prism comes) shows the player's
 * canvas, as before. Another choice shows that kind for the song where it has one and it may play, else the player's.
 */
fun canvasKind(art: CanvasArtwork): ImmersiveCanvasSource = when {
    art.spotify -> ImmersiveCanvasSource.SPOTIFY
    art.clip != null -> ImmersiveCanvasSource.VIDEO
    else -> ImmersiveCanvasSource.COVER
}

/** Whether Immersive mode has to look for its own canvas: a choice other than the player's, which the player's isn't. */
fun immersiveLooksUp(choice: ImmersiveCanvasSource, player: CanvasArtwork?): Boolean =
    choice != ImmersiveCanvasSource.SAME && (player == null || canvasKind(player) != choice)

/**
 * What Immersive mode shows: the player's canvas ([player]) for "Same as the player" or when it is already the chosen
 * kind; else the chosen kind found for the song ([chosen]), falling back to the player's when the song has none.
 */
fun immersiveCanvas(choice: ImmersiveCanvasSource, player: CanvasArtwork?, chosen: CanvasArtwork?): CanvasArtwork? =
    if (!immersiveLooksUp(choice, player)) player else chosen ?: player

/**
 * Whether the chosen kind may be looked up at all: its own switch is on (Spotify's canvas first, Animated covers, or
 * Canvas's loops from music videos), so Immersive mode never fetches a kind the listener turned off. [spotifyAsked] is
 * [CanvasRepository.spotifyAsked].
 */
fun immersiveKindOn(choice: ImmersiveCanvasSource, settings: AppSettings, spotifyAsked: Boolean): Boolean = when (choice) {
    ImmersiveCanvasSource.SAME -> false
    ImmersiveCanvasSource.SPOTIFY -> spotifyAsked
    ImmersiveCanvasSource.COVER -> prismCoversOn(settings)
    ImmersiveCanvasSource.VIDEO -> settings.behavior.canvas.enabled && settings.behavior.canvas.useVideos
}
