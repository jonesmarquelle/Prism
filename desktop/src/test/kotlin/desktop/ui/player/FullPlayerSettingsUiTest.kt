package desktop.ui.player

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ScrollWheel
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.unit.dp
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.BleedFit
import com.prism.music.data.prefs.CoverSize
import com.prism.music.data.prefs.DeckPart
import com.prism.music.data.prefs.ImmersiveArt
import com.prism.music.data.prefs.ImmersiveLyrics
import com.prism.music.data.prefs.LyricsBackground
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.prefs.MenuAction
import com.prism.music.data.prefs.PanelPlayer
import com.prism.music.data.prefs.PlayerButton
import com.prism.music.data.prefs.PlayerGesture
import com.prism.music.data.prefs.PlayerLayout
import com.prism.music.data.prefs.PlayerPart
import com.prism.music.data.prefs.PlayerTimes
import com.prism.music.data.prefs.PlayerTitleAlign
import com.prism.music.data.prefs.PlayerTitleSize
import com.prism.music.data.prefs.ScrubberStyle
import com.prism.music.data.prefs.ThemeMode
import com.prism.music.data.prefs.TransportStyle
import com.prism.music.data.prefs.VolumeControl
import desktop.os.ScreenAwake
import desktop.player.PlayerState
import desktop.ui.components.LocalDesktopImageLoader
import desktop.ui.lyrics.LyricsLoader
import desktop.ui.screens.FullPlayerView
import desktop.ui.screens.PlayerPageMemory
import desktop.ui.state.FullPlayerTab
import desktop.ui.theme.PrismDesktopTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** The full player acting on Settings → Player and Keys & mouse, one setting's effect at a time (offline, made-up songs). */
@OptIn(ExperimentalTestApi::class)
class FullPlayerSettingsUiTest {
    @get:Rule val rule = createComposeRule()

    private val base = AppSettings().copy(themeMode = ThemeMode.DARK)
    private val songA = PlayerTestKit.songA.copy(album = AlbumRef("Made-up Album", "MPREb_album"), artists = listOf(ArtistRef("One Made-up", "UC1"), ArtistRef("Two Made-up", "UC2")))
    private val songB = PlayerTestKit.songB.copy(durationSec = 180)
    private val songC = Song("kit-c", "Quiet Lantern", listOf(ArtistRef("Third Made-up")), durationSec = 240)

    /** What the player asked of the app. */
    private class Calls {
        val log = mutableListOf<String>()
        var seek = -1L
    }

    private fun state(playing: Boolean = false, at: Long = 0, index: Int = 0, format: String? = null) = PlayerState(
        queue = listOf(songA, songB, songC), index = index, playing = playing, positionMs = at, durationMs = 200_000L, format = format, volume = 0f,
    )

    private fun show(
        s: AppSettings,
        st: PlayerState = state(),
        calls: Calls = Calls(),
        lyrics: LyricsLoader = LyricsLoader.None,
        outputDevice: (() -> String?)? = null,
        tab: FullPlayerTab = FullPlayerTab.UP_NEXT,
    ): Calls {
        rule.setContent {
            CompositionLocalProvider(LocalDesktopImageLoader provides PlayerTestKit.imageLoader()) {
                PrismDesktopTheme(settings = s, systemDark = true) {
                    FullPlayerView(
                        state = st, liked = false, activeTab = tab, onSelectTab = { calls.log += "tab $it" }, onClose = {},
                        onToggleLike = { calls.log += "like" }, onToggleShuffle = { calls.log += "shuffle" }, onPrevious = { calls.log += "previous" },
                        onTogglePlay = { calls.log += "play" }, onNext = { calls.log += "next" }, onSeek = { calls.seek = it; calls.log += "seek" },
                        onSkipTo = {}, onRemoveAt = {}, onMove = { _, _ -> }, lyricsLoader = lyrics,
                        onCycleRepeat = { calls.log += "repeat" }, onVolumeChange = { calls.log += "volume" },
                        onOpenAlbum = { id, _ -> calls.log += "album $id" }, onOpenArtist = { calls.log += "artist ${it.id}" },
                        onAddToPlaylist = { calls.log += "add" }, onStartRadio = { calls.log += "radio" }, outputDevice = outputDevice,
                    )
                }
            }
        }
        return calls
    }

    private fun exists(tag: String) = rule.onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
    private fun node(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true)

    // ---- Shown or hidden (player_shuffle_repeat, hide_volume_bar, show_playing_from, show_quality, show_output_device, parts)

    @Test fun shuffleAndRepeatBesideTheControls() {
        val calls = show(base.copy(player = base.player.copy(shuffleRepeat = true)))
        node("full_player_repeat").performClick()
        node("full_player_shuffle").performClick()
        assertEquals(listOf("repeat", "shuffle"), calls.log)
    }

    @Test fun noShuffleAndRepeatByDefault() {
        show(base)
        assertTrue(!exists("full_player_shuffle") && !exists("full_player_repeat"))
    }

    @Test fun volumeSliderShowsUnlessHidden() {
        show(base.copy(hideVolumeBar = false))
        node("full_player_volume").assertIsDisplayed()
    }

    @Test fun volumeHiddenByDefaultButPrismsOwnVolumeKeepsIt() {
        var s by mutableStateOf(base)
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = true) {
                FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> })
            }
        }
        assertTrue(!exists("full_player_volume"))
        s = base.copy(volumeControl = VolumeControl.PRISM)
        rule.waitForIdle()
        assertTrue(exists("full_player_volume"))
    }

    @Test fun volumeSliderSetsPrismsVolume() {
        val calls = show(base.copy(hideVolumeBar = false))
        node("full_player_volume_plain").performClick()
        assertTrue("volume" in calls.log)
    }

    @Test fun volumeLikeTheProgressBar() {
        show(base.copy(hideVolumeBar = false, volumeMatchesProgress = true))
        assertTrue(exists("full_player_volume_like_progress"))
    }

    @Test fun fromTheAlbumOpensIt() {
        val calls = show(base)
        node("full_player_from_album").performClick()
        assertEquals(listOf("album MPREb_album"), calls.log)
    }

    @Test fun fromTheAlbumHidden() {
        show(base.copy(showPlayingFrom = false))
        assertTrue(!exists("full_player_from_album"))
    }

    @Test fun streamQualityUnderTheBar() {
        show(base, st = state(format = "itag 251 opus 160 kbps 48 kHz"))
        node("full_player_quality").assertTextEquals("Opus · 160 kbps")
    }

    @Test fun streamQualityHidden() {
        show(base.copy(showQuality = false), st = state(format = "itag 251 opus 160 kbps 48 kHz"))
        assertTrue(!exists("full_player_quality"))
    }

    @Test fun outputDeviceName() {
        rule.mainClock.autoAdvance = false
        show(base, outputDevice = { "Made-up Speakers" })
        rule.mainClock.advanceTimeBy(500)
        rule.waitUntil(5_000) { rule.mainClock.advanceTimeByFrame(); exists("full_player_output") }
    }

    @Test fun outputDeviceHidden() {
        show(base.copy(showOutputDevice = false), outputDevice = { "Made-up Speakers" })
        assertTrue(!exists("full_player_output"))
    }

    @Test fun hiddenPartsLeaveThePlayer() {
        val hidden = setOf(PlayerPart.COVER, PlayerPart.TITLE, PlayerPart.LIKE, PlayerPart.PROGRESS, PlayerPart.PREV_NEXT, PlayerPart.BUTTONS)
        show(base.copy(view = base.view.copy(parts = base.view.parts.copy(hidden = hidden))))
        listOf("full_player_cover_standard", "full_player_title", "full_player_like", "full_player_progress", "full_player_previous", "full_player_next", "full_player_buttons_pill")
            .forEach { assertTrue("$it hidden", !exists(it)) }
        node("full_player_play_pause").assertIsDisplayed()
    }

    // ---- Best part, times (best_part_button, show_track_length, player_times)

    private val chorusLyrics = Lyrics(
        source = LyricsSource.LYRICSPLUS, synced = true,
        lines = listOf(
            PlayerTestKit.line(20_000, 24_000, "Morning paper on the stair"),
            PlayerTestKit.line(24_000, 28_000, "Kettle singing somewhere near"),
            PlayerTestKit.line(40_000, 44_000, "Lanterns rise again tonight"),
            PlayerTestKit.line(44_000, 48_000, "Harbor glowing soft and bright"),
            PlayerTestKit.line(60_000, 64_000, "Footsteps fading down the pier"),
            PlayerTestKit.line(80_000, 84_000, "Lanterns rise again tonight"),
            PlayerTestKit.line(84_000, 88_000, "Harbor glowing soft and bright"),
            PlayerTestKit.line(120_000, 124_000, "Lanterns rise again tonight"),
        ),
    )

    @Test fun bestPartSkipsToTheChorus() {
        val calls = show(base, lyrics = { chorusLyrics })
        rule.waitUntil(5_000) { exists("full_player_best_part") }
        node("full_player_best_part").performClick()
        assertTrue("seeks near the chorus (${calls.seek})", calls.seek in 35_000L..41_000L)
    }

    @Test fun bestPartOff() {
        show(base.copy(bestPartButton = false), lyrics = { chorusLyrics })
        rule.waitForIdle()
        assertTrue(!exists("full_player_best_part"))
    }

    @Test fun rightHandTimeLengthOrLeft() {
        show(base.copy(showTrackLength = true), st = state(at = 20_000))
        node("full_player_time_right").assertTextEquals("3:20")
    }

    @Test fun rightHandTimeLeftByDefault() {
        show(base, st = state(at = 20_000))
        node("full_player_time_right").assertTextEquals("−3:00")
    }

    @Test fun clickingTheRightTimeSwitchesIt() {
        val dir = kotlin.io.path.createTempDirectory("prism-prefs").toFile()
        val repo = desktop.data.DesktopSettings.open(dir)
        rule.setContent {
            val s by repo.flow.collectAsState()
            PrismDesktopTheme(settings = s.copy(themeMode = ThemeMode.DARK), systemDark = true) {
                FullPlayerView(state(at = 20_000), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, prefs = repo)
            }
        }
        node("full_player_time_right").performClick()
        rule.waitUntil(5_000) { repo.current.showTrackLength }
        rule.waitUntil(5_000) { runCatching { node("full_player_time_right").assertTextEquals("3:20") }.isSuccess }
        dir.deleteRecursively()
    }

    @Test fun timesOnlyElapsed() {
        show(base.copy(player = base.player.copy(times = PlayerTimes.ELAPSED)))
        assertTrue(exists("full_player_time_elapsed") && !exists("full_player_time_right"))
    }

    // ---- Controls (transport_style, play_ring, hold_seek_seconds, player_buttons, player_buttons_pill)

    @Test fun controlsStyleFollowsTheSetting() {
        var s by mutableStateOf(base.copy(transportStyle = TransportStyle.GLYPHS))
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        TransportStyle.entries.forEach { style ->
            s = base.copy(transportStyle = style)
            rule.waitForIdle()
            assertTrue(style.name, exists("full_player_transport_${style.name.lowercase()}"))
        }
    }

    @Test fun ringOnThePlayButton() {
        show(base.copy(transportStyle = TransportStyle.BUTTON))
        assertTrue(exists("full_player_play_ring"))
    }

    @Test fun noRingOnThePlayButton() {
        show(base.copy(transportStyle = TransportStyle.BUTTON, view = base.view.copy(playRing = false)))
        assertTrue(!exists("full_player_play_ring"))
    }

    @Test fun holdingNextSeeksAhead() {
        val calls = show(base.copy(holdSeekSeconds = 10), st = state(at = 50_000))
        node("full_player_next").performTouchInput { down(center) }
        rule.mainClock.advanceTimeBy(600)
        node("full_player_next").performTouchInput { up() }
        assertTrue(calls.log.toString(), "seek" in calls.log && "next" !in calls.log)
        assertEquals(60_000L, calls.seek)
    }

    @Test fun clickingNextChangesSongs() {
        val calls = show(base.copy(holdSeekSeconds = 10))
        node("full_player_next").performClick()
        assertEquals(listOf("next"), calls.log)
    }

    @Test fun buttonsInTheRowInTheirOrder() {
        val calls = show(base.copy(player = base.player.copy(buttons = listOf(PlayerButton.RADIO, PlayerButton.LIKE, PlayerButton.ADD_TO_PLAYLIST))))
        assertTrue(!exists("full_player_button_lyrics") && !exists("full_player_button_queue"))
        val radio = node("full_player_button_radio").getUnclippedBoundsInRoot()
        val add = node("full_player_button_add_to_playlist").getUnclippedBoundsInRoot()
        assertTrue(radio.left < add.left)
        node("full_player_button_add_to_playlist").performClick()
        assertEquals(listOf("add"), calls.log)
    }

    @Test fun buttonsInACapsuleOrApart() {
        var s by mutableStateOf(base)
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        assertTrue(exists("full_player_buttons_pill"))
        s = base.copy(view = base.view.copy(buttonsPill = false))
        rule.waitForIdle()
        assertTrue(exists("full_player_buttons_apart") && !exists("full_player_buttons_pill"))
    }

    // ---- Progress bar (scrubber_style, scrubber_thickness, scrubber_color, scrubber_thumb)

    @Test fun progressStyleAndThickness() {
        var s by mutableStateOf(base.copy(scrubberStyle = ScrubberStyle.HAIRLINE))
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        val thin = node("full_player_progress_bar_hairline").getUnclippedBoundsInRoot().let { it.bottom - it.top }
        s = base.copy(scrubberStyle = ScrubberStyle.HAIRLINE, scrubberThickness = 2f)
        rule.waitForIdle()
        val thick = node("full_player_progress_bar_hairline").getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertTrue("thicker ($thin → $thick)", thick > thin)
        ScrubberStyle.entries.filter { it != ScrubberStyle.RIBBONS }.forEach { st ->
            s = base.copy(scrubberStyle = st)
            rule.waitForIdle()
            assertTrue(st.name, exists("full_player_progress_bar_${st.name.lowercase()}"))
        }
    }

    @Test fun progressClickSeeks() {
        val calls = show(base)
        node("full_player_progress_bar_hairline").performClick()
        assertTrue(calls.seek in 90_000L..110_000L)
    }

    // ---- Title (player_title_align, player_title_size, player_title_scroll, player_artist_links)

    @Test fun titleSizeAndAlignment() {
        var s by mutableStateOf(base.copy(player = base.player.copy(titleSize = PlayerTitleSize.SMALL)))
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        val small = node("full_player_title").getUnclippedBoundsInRoot().let { it.bottom - it.top }
        s = base.copy(player = base.player.copy(titleSize = PlayerTitleSize.LARGE, titleAlign = PlayerTitleAlign.CENTER))
        rule.waitForIdle()
        val large = node("full_player_title").getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertTrue("larger ($small → $large)", large > small)
    }

    @Test fun longTitlesScrollWhilePlaying() {
        rule.mainClock.autoAdvance = false
        show(base, st = state(playing = true))
        rule.mainClock.advanceTimeByFrame()
        assertTrue(exists("full_player_title_scrolling"))
    }

    @Test fun titlesDontScrollWhenOff() {
        rule.mainClock.autoAdvance = false
        show(base.copy(player = base.player.copy(titleScroll = false)), st = state(playing = true))
        rule.mainClock.advanceTimeByFrame()
        assertTrue(!exists("full_player_title_scrolling"))
    }

    @Test fun eachArtistItsOwnLink() {
        val calls = show(base.copy(view = base.view.copy(artistLinks = true)))
        node("full_player_artist_1").performClick()
        assertEquals(listOf("artist UC2"), calls.log)
    }

    @Test fun oneClickAsksWhichArtist() {
        show(base)
        node("full_player_artist").performClick()
        rule.waitForIdle()
        assertTrue(exists("full_player_which_artist"))
    }

    // ---- Cover (cover_size, cover_shape_player, full_bleed_artwork, bleed_fit, bleed_roomy, art_shrink_on_pause)

    @Test fun coverSizeGrows() {
        var s by mutableStateOf(base)
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        val std = node("full_player_cover_standard").getUnclippedBoundsInRoot().let { it.right - it.left }
        s = base.copy(coverSize = CoverSize.FULL)
        rule.waitForIdle()
        val full = node("full_player_cover_standard").getUnclippedBoundsInRoot().let { it.right - it.left }
        assertTrue(full > std)
    }

    @Test fun edgeToEdgeCover() {
        var s by mutableStateOf(base.copy(fullBleedArtwork = true))
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        assertTrue(exists("full_player_bleed_fill") && !exists("full_player_cover_standard"))
        val bleed = node("full_player_bleed_fill").getUnclippedBoundsInRoot()
        assertEquals(0f, bleed.left.value, 0.5f)
        s = base.copy(fullBleedArtwork = true, view = base.view.copy(bleedFit = BleedFit.FIT))
        rule.waitForIdle()
        assertTrue(exists("full_player_bleed_fit"))
        // Not for the record or the tape.
        s = base.copy(fullBleedArtwork = true, player = base.player.copy(layout = PlayerLayout.VINYL))
        rule.waitForIdle()
        assertTrue(!exists("full_player_bleed_fill") && exists("full_player_cover_vinyl"))
    }

    @Test fun moreRoomForThePictureMakesTheControlsSmaller() {
        var s by mutableStateOf(base.copy(fullBleedArtwork = true))
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        val normal = node("full_player_play_pause").getUnclippedBoundsInRoot().let { it.right - it.left }
        s = base.copy(fullBleedArtwork = true, view = base.view.copy(bleedRoomy = true))
        rule.waitForIdle()
        val roomy = node("full_player_play_pause").getUnclippedBoundsInRoot().let { it.right - it.left }
        assertTrue(roomy < normal)
    }

    @Test fun coverShrinksWhilePaused() {
        // The cover's size in the layout stays; it eases back by scale. Paused and shrink on vs off draw differently.
        rule.mainClock.autoAdvance = false
        var s by mutableStateOf(base)
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(playing = false), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        rule.mainClock.advanceTimeBy(1_000)
        assertEquals(0.86f, PlayerLook.pausedScale(false, s.artShrinkOnPause, s.reduceMotion), 0f)
        node("full_player_cover_standard").assertIsDisplayed()
    }

    // ---- Deck (player_deck, lyrics_on_player, panel_player)

    @Test fun rowsFollowTheirOrder() {
        show(base.copy(player = base.player.copy(deck = listOf(DeckPart.BUTTONS, DeckPart.TRANSPORT, DeckPart.SCRUBBER, DeckPart.STRIP, DeckPart.VOLUME))))
        val buttons = node("full_player_buttons_pill").getUnclippedBoundsInRoot().top
        val transport = node("full_player_transport_button").getUnclippedBoundsInRoot().top
        val bar = node("full_player_progress").getUnclippedBoundsInRoot().top
        assertTrue(buttons < transport && transport < bar)
    }

    @Test fun lyricLineUnderTheCoverWithTheLyricsClosed() {
        show(base, lyrics = { PlayerTestKit.lyrics }, st = state(at = 6_000))
        rule.waitUntil(5_000) { exists("lyrics_synced") }
        assertTrue(!exists("full_player_lyric_line"))
        node("full_player_button_lyrics").performClick()
        rule.waitForIdle()
        assertTrue(exists("full_player_lyric_line") && !exists("lyrics_synced"))
    }

    @Test fun noLyricLineWhenOff() {
        show(base.copy(lyrics = base.lyrics.copy(onPlayer = false)), lyrics = { PlayerTestKit.lyrics })
        node("full_player_button_lyrics").performClick()
        rule.waitForIdle()
        assertTrue(!exists("full_player_lyric_line"))
    }

    @Test fun controlsHiddenWithLyricsFullScreen() {
        show(base.copy(view = base.view.copy(panelPlayer = PanelPlayer.HIDDEN)))
        assertTrue(!exists("full_player_deck"))
        node("full_player_title").assertIsDisplayed()
    }

    @Test fun smallControlsWithLyrics() {
        var s by mutableStateOf(base)
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        val normal = node("full_player_play_pause").getUnclippedBoundsInRoot().let { it.right - it.left }
        s = base.copy(view = base.view.copy(panelPlayer = PanelPlayer.SMALL))
        rule.waitForIdle()
        assertTrue(node("full_player_play_pause").getUnclippedBoundsInRoot().let { it.right - it.left } < normal)
    }

    // ---- Up next (queue_headings, queue_lengths, queue_played_moves, queue_tidy)

    @Test fun queueHeadings() {
        show(base, st = state(index = 1))
        assertTrue(exists("queue_heading_played") && exists("queue_heading_now") && exists("queue_heading_next"))
    }

    @Test fun noQueueHeadings() {
        show(base.copy(view = base.view.copy(queueHeadings = false)), st = state(index = 1))
        assertTrue(!exists("queue_heading_played") && !exists("queue_heading_next"))
    }

    @Test fun queueLengths() {
        show(base.copy(view = base.view.copy(queueLengths = true)), st = state(index = 0))
        node("queue_length_1").assertTextEquals("3:00")
        assertTrue(exists("queue_summary"))
    }

    @Test fun noQueueLengthsByDefault() {
        show(base)
        assertTrue(!exists("queue_length_1") && !exists("queue_summary"))
    }

    @Test fun playedSongsMoveWithTheOption() {
        var s by mutableStateOf(base)
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(index = 2), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        assertTrue(exists("queue_nodrag_0"))
        s = base.copy(view = base.view.copy(queuePlayedMoves = true))
        rule.waitForIdle()
        assertTrue(exists("queue_drag_0"))
    }

    @Test fun tidierQueueHidesTheRemoveButtons() {
        var s by mutableStateOf(base)
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }) } }
        assertTrue(exists("queue_remove_1"))
        s = base.copy(view = base.view.copy(queueTidy = true))
        rule.waitForIdle()
        assertTrue(!exists("queue_remove_1"))
    }

    // ---- Full window view (immersive_player, immersive_art, immersive_lyrics, immersive_controls, immersive_background)

    @Test fun fullWindowView() {
        var s by mutableStateOf(base.copy(immersivePlayer = true))
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, lyricsLoader = { PlayerTestKit.lyrics }) } }
        assertTrue(exists("full_window_view") && !exists("full_player_panel"))
        ImmersiveArt.entries.forEach { art ->
            s = base.copy(immersivePlayer = true, immersiveArt = art)
            rule.waitForIdle()
            assertTrue(art.name, exists("full_window_cover_${art.name.lowercase()}"))
        }
        ImmersiveLyrics.entries.forEach { place ->
            s = base.copy(immersivePlayer = true, immersiveLyrics = place)
            rule.waitForIdle()
            assertTrue(place.name, exists("full_window_lyrics_${place.name.lowercase()}"))
        }
        s = base.copy(immersivePlayer = true, lyricsLook = base.lyricsLook.copy(immersiveBackground = LyricsBackground.DARK))
        rule.waitForIdle()
        assertTrue(exists("full_window_ground_dark") && !exists("full_window_cover_zoomed"))
    }

    @Test fun fullWindowControlsHideUnlessKept() {
        show(base.copy(immersivePlayer = true))
        assertTrue(exists("full_window_controls"))
        rule.mainClock.advanceTimeBy(4_000)
        rule.waitForIdle()
        assertTrue(!exists("full_window_controls"))
    }

    @Test fun fullWindowControlsKept() {
        show(base.copy(immersivePlayer = true, immersiveControls = true))
        rule.mainClock.advanceTimeBy(4_000)
        rule.waitForIdle()
        assertTrue(exists("full_window_controls"))
    }

    // ---- Cover flight, reopening, the screen, the menu (cover_flight, player_remembers_page, player_screen_on, player_menu_*)

    @Test fun coverFliesInFromThePlayerBar() {
        rule.mainClock.autoAdvance = false
        show(base.copy(view = base.view.copy(coverFlight = true)))
        rule.mainClock.advanceTimeByFrame()
        assertTrue(exists("full_player_cover_flying"))
        rule.mainClock.advanceTimeBy(800)
        rule.mainClock.advanceTimeByFrame()
        assertTrue(!exists("full_player_cover_flying"))
    }

    @Test fun noFlightWithReduceMotion() {
        rule.mainClock.autoAdvance = false
        show(base.copy(reduceMotion = true, view = base.view.copy(coverFlight = true)))
        rule.mainClock.advanceTimeByFrame()
        assertTrue(!exists("full_player_cover_flying"))
    }

    @Test fun coverFliesBackWhenLeaving() {
        rule.mainClock.autoAdvance = false
        var leaving by mutableStateOf(false)
        val s = base.copy(view = base.view.copy(coverFlight = true, coverFlightBack = true))
        rule.setContent { PrismDesktopTheme(settings = s, systemDark = true) { FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> }, leaving = leaving) } }
        rule.mainClock.advanceTimeBy(800); rule.mainClock.advanceTimeByFrame()
        assertTrue(!exists("full_player_cover_flying"))
        leaving = true
        rule.mainClock.advanceTimeBy(100); rule.mainClock.advanceTimeByFrame()
        assertTrue(exists("full_player_cover_flying"))
    }

    @Test fun reopensWithTheLyricsAsLeft() {
        PlayerPageMemory.lyricsOpen = false
        try {
            show(base.copy(behavior = base.behavior.copy(playerRemembersPage = true)))
            assertTrue(!exists("lyrics_empty") && !exists("lyrics_loading"))
        } finally { PlayerPageMemory.lyricsOpen = true }
    }

    @Test fun reopensOnTheLyricsWithoutTheOption() {
        PlayerPageMemory.lyricsOpen = false
        try {
            show(base)
            assertTrue(exists("lyrics_empty") || exists("lyrics_loading"))
            // The side panel's tab is remembered as it changes; the shell reopens on it only with the option.
            PlayerPageMemory.tab = FullPlayerTab.ABOUT
            assertEquals(FullPlayerTab.UP_NEXT, PlayerPageMemory.tabFor(base))
            assertEquals(FullPlayerTab.ABOUT, PlayerPageMemory.tabFor(base.copy(behavior = base.behavior.copy(playerRemembersPage = true))))
        } finally { PlayerPageMemory.lyricsOpen = true; PlayerPageMemory.tab = FullPlayerTab.UP_NEXT }
    }

    @Test fun keepsTheScreenAwakeWhileShown() {
        val calls = mutableListOf<Int>()
        val before = ScreenAwake.call
        ScreenAwake.call = { calls += it }
        try {
            var open by mutableStateOf(true)
            val s = base.copy(behavior = base.behavior.copy(playerScreenOn = true))
            rule.setContent {
                PrismDesktopTheme(settings = s, systemDark = true) {
                    if (open) FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, {}, {}, {}, {}, {}, {}, {}, {}, { _, _ -> })
                }
            }
            assertEquals(listOf(ScreenAwake.HOLD_FLAGS), calls)
            open = false
            rule.waitForIdle()
            assertEquals(listOf(ScreenAwake.HOLD_FLAGS, ScreenAwake.RELEASE_FLAGS), calls)
        } finally { ScreenAwake.call = before }
    }

    @Test fun screenNotHeldByDefault() {
        val calls = mutableListOf<Int>()
        val before = ScreenAwake.call
        ScreenAwake.call = { calls += it }
        try { show(base); assertTrue(calls.isEmpty()) } finally { ScreenAwake.call = before }
    }

    @Test fun menuShowsTilesAndFoldsHiddenItems() {
        val s = base.copy(view = base.view.copy(parts = base.view.parts.copy(menuTiles = listOf(MenuAction.ALBUM), menuHidden = setOf(MenuAction.RADIO))))
        val calls = show(s)
        node("full_player_menu").performClick()
        rule.waitForIdle()
        assertTrue(exists("player_menu_tile_album") && !exists("player_menu_radio") && exists("player_menu_more"))
        node("player_menu_more").performClick()
        rule.waitForIdle()
        node("player_menu_radio").performClick()
        assertEquals(listOf("radio"), calls.log)
    }

    // ---- Mouse on the cover (cover_tap, cover_double_tap + double_tap_seek_seconds, cover_long_press, swipes, gestures everywhere, lyrics_cover_plays)

    private fun gestures(f: com.prism.music.data.prefs.GesturePrefs.() -> com.prism.music.data.prefs.GesturePrefs) = base.copy(gestures = base.gestures.f())

    @Test fun clickOnTheCover() {
        val calls = show(gestures { copy(coverTap = PlayerGesture.PLAY_PAUSE) })
        node("full_player_cover_standard").performMouseInput { click(center) }
        rule.mainClock.advanceTimeBy(600)
        rule.waitForIdle()
        assertEquals(listOf("play"), calls.log)
    }

    @Test fun doubleClickSeeksBySide() {
        val calls = show(base.copy(doubleTapSeekSeconds = 5), st = state(at = 50_000))
        node("full_player_cover_standard").performMouseInput { doubleClick(Offset(10f, height / 2f)) }
        rule.waitForIdle()
        assertEquals(45_000L, calls.seek)
        node("full_player_cover_standard").performMouseInput { doubleClick(Offset(width - 10f, height / 2f)) }
        rule.waitForIdle()
        assertEquals(55_000L, calls.seek)
    }

    @Test fun rightClickOnTheCover() {
        val calls = show(gestures { copy(coverLongPress = PlayerGesture.LIKE) })
        node("full_player_cover_standard").performMouseInput { moveTo(center); rightClick(center) }
        rule.waitForIdle()
        assertEquals(listOf("like"), calls.log)
    }

    @Test fun scrollSidewaysAndUpOnTheCover() {
        val calls = show(base)
        node("full_player_cover_standard").performMouseInput { moveTo(center); scroll(-3f, ScrollWheel.Horizontal) }
        rule.waitForIdle()
        assertEquals(listOf("next"), calls.log)
        rule.mainClock.advanceTimeBy(1_000)
        Thread.sleep(500)
        node("full_player_cover_standard").performMouseInput { moveTo(center); scroll(3f, ScrollWheel.Vertical) }
        rule.waitForIdle()
        assertEquals(listOf("next", "tab UP_NEXT"), calls.log)
    }

    @Test fun dragOnTheCoverSwipes() {
        val calls = show(base)
        node("full_player_cover_standard").performMouseInput { moveTo(center); press(); moveBy(Offset(220f, 0f)); release() }
        rule.waitForIdle()
        assertEquals(listOf("previous"), calls.log)
    }

    @Test fun mouseActionsOverTheWholePlayer() {
        var s by mutableStateOf(gestures { copy(coverLongPress = PlayerGesture.LIKE) })
        val calls = Calls()
        rule.setContent {
            PrismDesktopTheme(settings = s, systemDark = true) {
                FullPlayerView(state(), false, FullPlayerTab.UP_NEXT, {}, {}, { calls.log += "like" }, {}, {}, {}, {}, {}, {}, {}, { _, _ -> })
            }
        }
        val column = node("full_player_column").getUnclippedBoundsInRoot()
        val cover = node("full_player_cover_standard").getUnclippedBoundsInRoot()
        // Just below the column's top edge, above the cover: outside it.
        val spot = Offset(((cover.left + cover.right) / 2).value, (cover.top - 8.dp).value - column.top.value)
        node("full_player_column").performMouseInput { moveTo(spot); rightClick(spot) }
        rule.waitForIdle()
        assertTrue(calls.log.isEmpty())
        s = gestures { copy(coverLongPress = PlayerGesture.LIKE) }.let { it.copy(behavior = it.behavior.copy(gesturesEverywhere = true)) }
        rule.waitForIdle()
        node("full_player_column").performMouseInput { moveTo(spot); rightClick(spot) }
        rule.waitForIdle()
        assertEquals(listOf("like"), calls.log)
    }

    @Test fun smallCoverBesideTheLyricsPlays() {
        val calls = show(base.copy(player = base.player.copy(layout = PlayerLayout.LYRICS), behavior = base.behavior.copy(lyricsCoverPlays = true)))
        node("full_player_small_cover").performMouseInput { click(center) }
        rule.waitForIdle()
        assertEquals(listOf("play"), calls.log)
    }

    @Test fun smallCoverBesideTheLyricsClosesThemWhenOff() {
        val calls = show(base.copy(player = base.player.copy(layout = PlayerLayout.LYRICS)))
        node("full_player_small_cover").performClick()
        rule.waitForIdle()
        assertTrue(calls.log.isEmpty())
        assertTrue(exists("full_player_cover_lyrics") && !exists("full_player_small_cover"))
    }

    @Test fun tonearmStylesDraw() {
        show(base.copy(player = base.player.copy(layout = PlayerLayout.VINYL, tonearm = com.prism.music.data.prefs.TonearmStyle.TURNTABLE)))
        node("full_player_cover_vinyl").assertIsDisplayed()
    }
}

