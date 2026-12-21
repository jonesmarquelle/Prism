package desktop.ui.player

import androidx.compose.ui.unit.dp
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.CoverSize
import com.prism.music.data.prefs.DeckPart
import com.prism.music.data.prefs.GesturePrefs
import com.prism.music.data.prefs.MenuAction
import com.prism.music.data.prefs.PanelPlayer
import com.prism.music.data.prefs.PlayerButton
import com.prism.music.data.prefs.PlayerGesture
import com.prism.music.data.prefs.PlayerLayout
import com.prism.music.data.prefs.PlayerPart
import com.prism.music.data.prefs.PlayerTimes
import com.prism.music.data.prefs.ScrubberStyle
import com.prism.music.data.prefs.ScrubberThumb
import com.prism.music.data.prefs.VolumeControl
import desktop.os.ScreenAwake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The full player's rules from Settings → Player and Keys & mouse, each on its own (desktop.ui.player). */
class PlayerRulesTest {
    private val s = AppSettings()

    @Test fun coverSizeReachesOut() {
        val std = PlayerLook.coverSide(PlayerLayout.STANDARD, CoverSize.STANDARD)
        val large = PlayerLook.coverSide(PlayerLayout.STANDARD, CoverSize.LARGE)
        val full = PlayerLook.coverSide(PlayerLayout.STANDARD, CoverSize.FULL)
        assertTrue(std < large && large < full)
        assertEquals(96.dp, PlayerLook.coverSide(PlayerLayout.LYRICS, CoverSize.STANDARD, lyricsOpen = true))
        assertEquals(std, PlayerLook.coverSide(PlayerLayout.LYRICS, CoverSize.STANDARD, lyricsOpen = false))
        assertEquals(0.dp, PlayerLook.coverSide(PlayerLayout.MINIMAL, CoverSize.FULL))
    }

    @Test fun pausedCoverShrinksUnlessOff() {
        assertEquals(0.86f, PlayerLook.pausedScale(playing = false, shrink = true, reduceMotion = false))
        assertEquals(1f, PlayerLook.pausedScale(playing = true, shrink = true, reduceMotion = false))
        assertEquals(1f, PlayerLook.pausedScale(playing = false, shrink = false, reduceMotion = false))
        assertEquals(1f, PlayerLook.pausedScale(playing = false, shrink = true, reduceMotion = true))
        assertEquals(1f, PlayerLook.pausedScale(playing = false, shrink = true, reduceMotion = false, fullWidth = true))
    }

    @Test fun deckFollowsOrderAndWhatShows() {
        val order = listOf(DeckPart.BUTTONS, DeckPart.TRANSPORT, DeckPart.SCRUBBER, DeckPart.VOLUME, DeckPart.STRIP)
        val shown = s.copy(hideVolumeBar = false, player = s.player.copy(deck = order))
        assertEquals(order - DeckPart.STRIP, PlayerLook.deckParts(shown, lyricsOpen = true))
        // The current lyric only while the lyrics are closed.
        assertEquals(order, PlayerLook.deckParts(shown, lyricsOpen = false))
        // Hidden volume (the default) is left out; Prism's own volume keeps its slider.
        assertFalse(DeckPart.VOLUME in PlayerLook.deckParts(s, false))
        assertTrue(DeckPart.VOLUME in PlayerLook.deckParts(s.copy(volumeControl = VolumeControl.PRISM), false))
        val noBar = s.copy(view = s.view.copy(parts = s.view.parts.copy(hidden = setOf(PlayerPart.PROGRESS, PlayerPart.BUTTONS))))
        assertEquals(listOf(DeckPart.STRIP, DeckPart.TRANSPORT), PlayerLook.deckParts(noBar, false))
        // Small: the bar, the controls and the buttons only.
        val small = shown.copy(view = shown.view.copy(panelPlayer = PanelPlayer.SMALL))
        assertEquals(listOf(DeckPart.BUTTONS, DeckPart.TRANSPORT, DeckPart.SCRUBBER), PlayerLook.deckParts(small, lyricsOpen = true))
        assertTrue(PlayerLook.controlsHidden(s.copy(view = s.view.copy(panelPlayer = PanelPlayer.HIDDEN)), lyricsOpen = true))
        assertFalse(PlayerLook.controlsHidden(s.copy(view = s.view.copy(panelPlayer = PanelPlayer.HIDDEN)), lyricsOpen = false))
    }

    @Test fun buttonsKeepTheirOrderAndOnlyWhatTheDesktopDoes() {
        val picked = s.copy(player = s.player.copy(buttons = listOf(PlayerButton.SHARE, PlayerButton.VIDEO, PlayerButton.LIKE, PlayerButton.SING, PlayerButton.QUEUE)))
        assertEquals(listOf(PlayerButton.SHARE, PlayerButton.LIKE, PlayerButton.SING, PlayerButton.QUEUE), PlayerLook.buttons(picked))
    }

    @Test fun barHeightsKnobAndTimes() {
        val (idle, held) = PlayerLook.barHeights(ScrubberStyle.HAIRLINE, 2f)
        assertEquals(10.dp, idle); assertEquals(20.dp, held)
        assertEquals(ScrubberThumb.DOT, PlayerLook.knob(s.copy(scrubberStyle = ScrubberStyle.THUMB)))
        assertEquals(ScrubberThumb.NONE, PlayerLook.knob(s.copy(scrubberStyle = ScrubberStyle.BOLD)))
        assertEquals(ScrubberThumb.RING, PlayerLook.knob(s.copy(scrubberThumb = ScrubberThumb.RING)))
        assertEquals(true to false, PlayerLook.times(PlayerTimes.ELAPSED))
        assertEquals(false to true, PlayerLook.times(PlayerTimes.LEFT))
        assertEquals(false to false, PlayerLook.times(PlayerTimes.NONE))
        assertEquals("3:20", PlayerLook.rightTime(20_000, 200_000, showLength = true))
        assertEquals("−3:00", PlayerLook.rightTime(20_000, 200_000, showLength = false))
        assertEquals("1:01:01", PlayerLook.formatTime(3_661_000))
    }

    @Test fun qualityInAFewWords() {
        assertEquals("Opus · 160 kbps", PlayerLook.qualityText("itag 251 opus 160 kbps 48 kHz"))
        assertEquals("AAC · 128 kbps", PlayerLook.qualityText("itag 140 mp4a.40.2 aac 128 kbps"))
        assertNull(PlayerLook.qualityText(null))
    }

    @Test fun coverActionsMapToTheirKeys() {
        val g = GesturePrefs(coverTap = PlayerGesture.LIKE, coverLongPress = PlayerGesture.MENU, coverSwipeUp = PlayerGesture.LYRICS)
        assertEquals(PlayerGesture.LIKE, g.gestureFor(CoverMouseAction.CLICK))
        assertEquals(PlayerGesture.MENU, g.gestureFor(CoverMouseAction.RIGHT_CLICK))
        assertEquals(PlayerGesture.LYRICS, g.gestureFor(CoverMouseAction.SCROLL))
        assertEquals(PlayerGesture.NEXT, g.gestureFor(CoverMouseAction.SCROLL_LEFT))
        assertEquals(PlayerGesture.SEEK_SIDES, g.gestureFor(CoverMouseAction.DOUBLE_CLICK))
    }

    @Test fun gesturesDoWhatTheySay() {
        val log = mutableListOf<String>()
        val a = PlayerGestureActions(
            next = { log += "next" }, previous = { log += "prev" }, seekBy = { log += "seek $it" }, togglePlay = { log += "play" },
            like = { log += "like" }, queue = { log += "queue" }, lyrics = { log += "lyrics" }, fullBleed = { log += "bleed" },
            immersive = { log += "full" }, menu = { log += "menu" },
        )
        runPlayerGesture(PlayerGesture.SEEK_SIDES, a, sideFraction = 0.2f, sideSeconds = 5)
        runPlayerGesture(PlayerGesture.SEEK_SIDES, a, sideFraction = 0.8f, sideSeconds = 15)
        runPlayerGesture(PlayerGesture.SEEK_SIDES, a, sideFraction = 0.8f, sideSeconds = 0)
        runPlayerGesture(PlayerGesture.SEEK_AHEAD, a)
        listOf(PlayerGesture.NEXT, PlayerGesture.PREVIOUS, PlayerGesture.PLAY_PAUSE, PlayerGesture.LIKE, PlayerGesture.QUEUE, PlayerGesture.LYRICS,
            PlayerGesture.FULL_BLEED, PlayerGesture.IMMERSIVE, PlayerGesture.MENU, PlayerGesture.NONE, PlayerGesture.SLEEP).forEach { runPlayerGesture(it, a) }
        assertEquals(listOf("seek -5000", "seek 15000", "seek 10000", "next", "prev", "play", "like", "queue", "lyrics", "bleed", "full", "menu"), log)
    }

    @Test fun queueSectionsDropsAndSummary() {
        val q = QueueSections.of(5, 2)
        assertEquals(listOf(0, 1), q.played); assertEquals(2, q.now); assertEquals(listOf(3, 4), q.upcoming)
        // Played songs move only among themselves; the rest stay after the song playing.
        assertEquals(1, queueDropTarget(0, 4, 5, 2))
        assertEquals(3, queueDropTarget(4, 0, 5, 2))
        assertEquals(4, queueDropTarget(3, 9, 5, 2))
        val songs = listOf(Song("a", "A", durationSec = 400), Song("b", "B", durationSec = 380))
        assertTrue(queueSummary(songs)!!.endsWith("13 min"))
        assertNull(queueSummary(emptyList()))
    }

    @Test fun menuFollowsTilesAndHiddenItems() {
        val can = setOf(MenuAction.ADD_TO_PLAYLIST, MenuAction.RADIO, MenuAction.ALBUM, MenuAction.ARTIST, MenuAction.OPEN_QUEUE, MenuAction.IMMERSIVE)
        val picked = s.copy(view = s.view.copy(parts = s.view.parts.copy(menuTiles = listOf(MenuAction.ALBUM, MenuAction.RADIO), menuHidden = setOf(MenuAction.ARTIST))))
        val layout = playerMenuLayout(picked, can)
        assertEquals(listOf(MenuAction.ALBUM, MenuAction.RADIO), layout.tiles)
        assertEquals(listOf(MenuAction.ARTIST), layout.more)
        // Up next only while the row has no queue button (it does by default).
        assertFalse(layout.groups.flatMap { it.second }.contains(MenuAction.OPEN_QUEUE))
        val noQueue = picked.copy(player = picked.player.copy(buttons = listOf(PlayerButton.LYRICS, PlayerButton.LIKE, PlayerButton.SHARE)))
        assertTrue(playerMenuLayout(noQueue, can).groups.flatMap { it.second }.contains(MenuAction.OPEN_QUEUE))
    }

    @Test fun screenAwakeHoldsOnceAndLetsGo() {
        val calls = mutableListOf<Int>()
        val before = ScreenAwake.call
        ScreenAwake.call = { calls += it }
        try {
            ScreenAwake.hold(); ScreenAwake.hold(); ScreenAwake.release(); ScreenAwake.release()
            assertEquals(listOf(ScreenAwake.HOLD_FLAGS, ScreenAwake.RELEASE_FLAGS), calls)
        } finally { ScreenAwake.call = before }
    }
}
