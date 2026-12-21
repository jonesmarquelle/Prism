package desktop.canvas

import com.prism.music.data.canvas.CanvasArtwork
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.MenuAction

/**
 * The player's ⋯ menu entries for Canvas (B29), as the phone shows them: "Animated cover" switches the song's
 * animated cover off or back on while Canvas and Animated covers are on and the song has one (or had one switched off).
 * "Prism Canvas" does the same for the song's loop from its music video, and "Not this video" sets that video aside (B30).
 */
fun canvasMenuActions(canvas: DesktopCanvas?, song: Song?, shown: CanvasArtwork?, s: AppSettings): Map<MenuAction, () -> Unit> {
    if (canvas == null || song == null || !isSong(song)) return emptyMap()
    val c = s.behavior.canvas
    val hasCover = (shown != null && shown.clip == null && !shown.spotify) || canvas.repo.cached(song, spotifyOk = false) != null
    val switchedOff = canvas.coverHidden(song)
    val out = LinkedHashMap<MenuAction, () -> Unit>()
    if (coverSwitchShown(c.enabled, c.covers, hasCover, switchedOff)) out[MenuAction.ANIMATED_COVER] = { canvas.setCoverHidden(song, !switchedOff) }
    // B30: the song's loop from its music video, on or off; and "Not this video" while it shows.
    val loopOff = canvas.loopHidden(song)
    if (canvas.clips != null && loopSwitchShown(c.enabled, c.useVideos, hasVideo = shown?.clip != null, switchedOff = loopOff)) {
        out[MenuAction.CANVAS] = { canvas.setLoopHidden(song, !loopOff) }
    }
    if (canvas.clips != null && shown?.clip != null && !loopOff) out[MenuAction.CANVAS_NOT_THIS_VIDEO] = { canvas.notThisVideo(song) }
    return out
}

/** The phone's canvasCoverSwitchShown: Canvas and Animated covers on, and the song has a cover or had it switched off. */
fun coverSwitchShown(canvasOn: Boolean, covers: Boolean, hasCover: Boolean, switchedOff: Boolean): Boolean =
    canvasOn && covers && (hasCover || switchedOff)

/** The phone's canvasLoopSwitchShown, for a song: Canvas and its loops on, and the song has a loop or had it switched off. */
fun loopSwitchShown(canvasOn: Boolean, useVideos: Boolean, hasVideo: Boolean, switchedOff: Boolean): Boolean =
    canvasOn && useVideos && (hasVideo || switchedOff)
