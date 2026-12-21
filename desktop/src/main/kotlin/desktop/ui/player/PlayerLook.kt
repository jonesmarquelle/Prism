package desktop.ui.player

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.CoverShape
import com.prism.music.data.prefs.CoverSize
import com.prism.music.data.prefs.DeckPart
import com.prism.music.data.prefs.PanelPlayer
import com.prism.music.data.prefs.PlayerButton
import com.prism.music.data.prefs.PlayerLayout
import com.prism.music.data.prefs.PlayerPart
import com.prism.music.data.prefs.PlayerTimes
import com.prism.music.data.prefs.ScrubberStyle
import com.prism.music.data.prefs.ScrubberThumb
import com.prism.music.data.prefs.rowButtons
import com.prism.music.data.prefs.shows

/**
 * The full player's rules, read from Settings → Player as the phone reads them (NowPlaying.kt, PlayerControls.kt), for a
 * window: which parts show and in what order, how big the cover is, the progress bar's heights and knob, the times. Plain
 * functions, so each rule is tested on its own.
 */
object PlayerLook {
    /** The cover's side in [layout], with Player → Cover size reaching further out (the phone's CoverSize.extra, each side). */
    fun coverSide(layout: PlayerLayout, size: CoverSize, lyricsOpen: Boolean = true): Dp = when (layout) {
        // Cover: big, at least Large (as on the phone).
        PlayerLayout.COVER -> 420.dp + (maxOf(size.extra, CoverSize.LARGE.extra) - CoverSize.LARGE.extra).dp * 2
        // Lyrics: a small cover beside the title while the lyrics are open; closed, the cover comes back full size.
        PlayerLayout.LYRICS -> if (lyricsOpen) 96.dp else 340.dp + size.extra.dp * 2
        PlayerLayout.MINIMAL -> 0.dp
        else -> 340.dp + size.extra.dp * 2
    }

    /** The left column's width: the cover with the column's own margins, never narrower than the controls need. */
    fun columnWidth(layout: PlayerLayout, size: CoverSize, lyricsOpen: Boolean = true): Dp = when (layout) {
        PlayerLayout.LYRICS, PlayerLayout.MINIMAL -> if (layout == PlayerLayout.LYRICS && !lyricsOpen) coverSide(layout, size, false) + 80.dp else 400.dp
        else -> maxOf(420.dp, coverSide(layout, size) + 80.dp)
    }

    /** A Full width cover keeps square corners (the phone's: it meets the screen's sides). */
    fun fullWidthCover(s: AppSettings): Boolean = s.coverSize == CoverSize.FULL && s.shapes.player == CoverShape.ROUNDED &&
        s.player.layout != PlayerLayout.VINYL && s.player.layout != PlayerLayout.CASSETTE

    /** Paused, the cover eases back (Player → Shrink when paused), unless motion is off or the cover is Full width. */
    fun pausedScale(playing: Boolean, shrink: Boolean, reduceMotion: Boolean, fullWidth: Boolean = false): Float =
        if (playing || !shrink || reduceMotion || fullWidth) 1f else 0.86f

    /** The controls hide while the lyrics are open, "Full screen" (the phone's Hidden). */
    fun controlsHidden(s: AppSettings, lyricsOpen: Boolean): Boolean = lyricsOpen && s.view.panelPlayer == PanelPlayer.HIDDEN

    /** Small while the lyrics are open: only the progress bar, the controls and the buttons, closer together. */
    fun smallDeck(s: AppSettings, lyricsOpen: Boolean): Boolean = lyricsOpen && s.view.panelPlayer == PanelPlayer.SMALL

    /**
     * The parts under the title, in the listener's order (Player → Under the title), each only while it's on the player:
     * the current lyric while the lyrics are closed, the progress bar and the buttons unless hidden, the volume as
     * [AppSettings.shows] says (Prism's own volume keeps its slider). Small keeps only the bar, the controls and buttons.
     */
    fun deckParts(s: AppSettings, lyricsOpen: Boolean): List<DeckPart> {
        val small = smallDeck(s, lyricsOpen)
        return s.player.deck.filter { part ->
            when (part) {
                DeckPart.STRIP -> !lyricsOpen && s.shows(PlayerPart.LYRIC_LINE) && !small
                DeckPart.SCRUBBER -> s.shows(PlayerPart.PROGRESS)
                DeckPart.TRANSPORT -> true
                DeckPart.VOLUME -> s.shows(PlayerPart.VOLUME) && !small
                DeckPart.BUTTONS -> s.rowButtons().any { it in DESKTOP_BUTTONS }
            }
        }
    }

    /** The bottom row's buttons the desktop can do (the rest need what the desktop doesn't have yet: video, DJ…). */
    val DESKTOP_BUTTONS = setOf(
        PlayerButton.LYRICS, PlayerButton.QUEUE, PlayerButton.LIKE, PlayerButton.ADD_TO_PLAYLIST, PlayerButton.SHARE, PlayerButton.RADIO,
        // desktop/sing (B44).
        PlayerButton.SING,
    )

    /** The row's buttons as they show here, in the listener's order. */
    fun buttons(s: AppSettings): List<PlayerButton> = s.rowButtons().filter { it in DESKTOP_BUTTONS }

    /** The gap after each part when another follows (the phone's DECK_GAP_AFTER), halved for Small. */
    fun gapAfter(part: DeckPart, small: Boolean): Dp {
        val gap = when (part) {
            DeckPart.STRIP -> 2.dp
            DeckPart.SCRUBBER -> 8.dp
            DeckPart.TRANSPORT -> 12.dp
            DeckPart.VOLUME -> 6.dp
            DeckPart.BUTTONS -> 10.dp
        }
        return if (small) gap / 2 else gap
    }

    /** The progress bar's line at rest and while held or under the mouse (the phone's barHeights), scaled by Thickness. */
    fun barHeights(style: ScrubberStyle, thick: Float): Pair<Dp, Dp> = when (style) {
        ScrubberStyle.HAIRLINE -> 5.dp to 10.dp
        ScrubberStyle.BOLD, ScrubberStyle.WAVE -> 9.dp to 14.dp
        ScrubberStyle.THUMB -> 4.dp to 6.dp
        ScrubberStyle.RIBBONS -> 6.dp to 9.dp
    }.let { (idle, held) -> idle * thick to held * thick }

    /** The knob at the playhead: as picked, or with the style ([ScrubberThumb.AUTO]: a dot for Thumb and Ribbons). */
    fun knob(s: AppSettings): ScrubberThumb = when (s.scrubberThumb) {
        ScrubberThumb.AUTO -> if (s.scrubberStyle == ScrubberStyle.THUMB || s.scrubberStyle == ScrubberStyle.RIBBONS) ScrubberThumb.DOT else ScrubberThumb.NONE
        else -> s.scrubberThumb
    }

    /** Whether the elapsed (left) and the right-hand time show (Player → Times). */
    fun times(t: PlayerTimes): Pair<Boolean, Boolean> =
        (t == PlayerTimes.BOTH || t == PlayerTimes.ELAPSED) to (t == PlayerTimes.BOTH || t == PlayerTimes.LEFT)

    /** The right-hand time: the song's length, or the time left (with a minus), as "Right-hand time" picks. */
    fun rightTime(positionMs: Long, durationMs: Long, showLength: Boolean): String =
        if (showLength) formatTime(durationMs) else "−" + formatTime((durationMs - positionMs).coerceAtLeast(0))

    /** m:ss, or h:mm:ss past an hour (the phone's formatTime). */
    fun formatTime(ms: Long): String {
        val s = ms.coerceAtLeast(0) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    /**
     * The stream's quality in a few words, from what the player says it plays ("itag 251 opus 160 kbps 48 kHz"):
     * "Opus · 160 kbps", as the phone's label reads. Null when it says nothing.
     */
    fun qualityText(format: String?): String? {
        if (format.isNullOrBlank()) return null
        val words = format.lowercase().split(' ', '·', ',').filter { it.isNotBlank() }
        val codec = when {
            "opus" in words -> "Opus"
            "aac" in words || "mp4a" in words || words.any { it.startsWith("mp4a") } -> "AAC"
            "flac" in words -> "FLAC"
            "mp3" in words -> "MP3"
            else -> null
        }
        val kbps = Regex("""(\d+)\s*kbps""").find(format.lowercase())?.groupValues?.get(1)
        return listOfNotNull(codec, kbps?.let { "$it kbps" }).joinToString(" · ").ifBlank { null }
    }
}
