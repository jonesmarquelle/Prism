package desktop.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.BleedFit
import com.prism.music.data.prefs.CanvasKinds
import com.prism.music.data.prefs.CoverSize
import com.prism.music.data.prefs.DeckPart
import com.prism.music.data.prefs.ImmersiveArt
import com.prism.music.data.prefs.ImmersiveLyrics
import com.prism.music.data.prefs.LyricsBackground
import com.prism.music.data.prefs.MenuAction
import com.prism.music.data.prefs.PanelPlayer
import com.prism.music.data.prefs.PlayerBackground
import com.prism.music.data.prefs.PlayerButton
import com.prism.music.data.prefs.PlayerLayout
import com.prism.music.data.prefs.PlayerPart
import com.prism.music.data.prefs.PlayerTimes
import com.prism.music.data.prefs.PlayerTitleAlign
import com.prism.music.data.prefs.PlayerTitleSize
import com.prism.music.data.prefs.PlayerTitleWeight
import com.prism.music.data.prefs.ScrubberColor
import com.prism.music.data.prefs.ScrubberStyle
import com.prism.music.data.prefs.ScrubberThumb
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.TonearmStyle
import com.prism.music.data.prefs.TransportStyle
import com.prism.music.data.prefs.VisualizerStyle
import com.prism.music.data.prefs.VolumeControl
import com.prism.music.data.prefs.canHide
import com.prism.music.data.prefs.shows
import com.prism.music.tr
import com.prism.music.ui.screens.ShowOption
import com.prism.music.ui.screens.settings.ChoiceRow
import com.prism.music.ui.screens.settings.PickCardsRow
import com.prism.music.ui.screens.settings.PickListRow
import com.prism.music.ui.screens.settings.PickRow
import com.prism.music.ui.screens.settings.ShowChipsRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import com.prism.music.ui.screens.worded
import desktop.ui.settings.DesktopWords
import desktop.ui.settings.Group
import desktop.ui.settings.OrderRow
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import desktop.ui.settings.SheetOfRows
import desktop.ui.settings.percent
import kotlin.math.roundToInt

/** The phone's backdrop slider ends (ui/player/Backdrop.kt): the stored value runs from a fully dark player up. */
private const val BACKDROP_SHOW_MIN = -0.25f
private fun backdropShowOnSlider(show: Float): Float = ((show - BACKDROP_SHOW_MIN) / (1f - BACKDROP_SHOW_MIN)).coerceIn(0f, 1f)
private fun backdropShowFromSlider(at: Float): Float = BACKDROP_SHOW_MIN + at.coerceIn(0f, 1f) * (1f - BACKDROP_SHOW_MIN)

private fun backdropShowWords(at: Float): String {
    val show = backdropShowFromSlider(at)
    return worded(if (at < 0.01f) tr(R.string.dark) else if (show < 0.2f) tr(R.string.subtle) else if (show < 0.7f) tr(R.string.balanced) else tr(R.string.vivid), at)
}

/** The mesh's movement and how far its colors go, from one slider (the phone's meshMovement). */
private fun meshMovement(v: Float): Pair<Float, Float> = if (v < 0.05f) 0f to 1f else v to 1f + 0.5f * v

private fun movementWords(speed: Float): String =
    if (speed < 0.05f) tr(R.string.still) else worded(if (speed < 0.5f) tr(R.string.gentle) else tr(R.string.lively), speed)

private fun thicknessWords(v: Float): String =
    if (v < 0.85f) worded(tr(R.string.thinner), v) else if (v <= 1.15f) {
        if ((v * 100).roundToInt() == 100) tr(R.string.standard) else worded(tr(R.string.standard), v)
    } else worded(tr(R.string.thicker), v)

private fun artCornerWords(v: Int): String = when {
    v <= 0 -> tr(R.string.square)
    v <= 8 -> tr(R.string.subtle)
    v <= 20 -> tr(R.string.round)
    else -> tr(R.string.extra)
}

private fun artistLinksWords(separate: Boolean) = if (separate) tr(R.string.each_name_opens_its_artist) else tr(R.string.d_override_one_click_asks)
private fun immersiveBackgroundWords(b: LyricsBackground) = if (b == LyricsBackground.PLAYER) tr(R.string.the_cover) else b.label

/** The Vinyl layout's tonearm as one choice (the phone's TonearmChoice). */
private enum class Tonearm(val label: String) { OFF(tr(R.string.off)), CLASSIC(tr(R.string.tonearm_classic)), TURNTABLE(tr(R.string.tonearm_turntable)) }

private fun tonearmOf(s: AppSettings): Tonearm = when {
    !s.vinylTonearm -> Tonearm.OFF
    s.player.tonearm == TonearmStyle.TURNTABLE -> Tonearm.TURNTABLE
    else -> Tonearm.CLASSIC
}

/** Off keeps the arm's shape for when it's back. */
private fun setTonearm(prefs: SettingsRepository, choice: Tonearm) {
    prefs.setVinylTonearm(choice != Tonearm.OFF)
    if (choice == Tonearm.CLASSIC) prefs.setVinylTonearmStyle(TonearmStyle.CLASSIC)
    if (choice == Tonearm.TURNTABLE) prefs.setVinylTonearmStyle(TonearmStyle.TURNTABLE)
}

/** Cover flies into place + Cover flies back too (the phone's CoverAnimation). */
private enum class CoverAnimation {
    OFF, OPENING, OPENING_AND_CLOSING;

    val label: String
        get() = when (this) {
            OFF -> tr(R.string.off)
            OPENING -> tr(R.string.settings_player_opening)
            OPENING_AND_CLOSING -> tr(R.string.settings_player_opening_and_closing)
        }

    companion object {
        fun of(s: AppSettings): CoverAnimation = when {
            !s.view.coverFlight -> OFF
            s.view.coverFlightBack -> OPENING_AND_CLOSING
            else -> OPENING
        }
    }
}

/** The parts a computer's player has (the phone's minus its handle, the band behind Android's buttons and the crossfade's). */
private val desktopParts: List<PlayerPart>
    get() = PlayerPart.entries - PlayerPart.HANDLE - PlayerPart.NAV_BAND - PlayerPart.CROSSFADE

/** The ⋯ menu's actions in words (the phone's menuLabel). */
internal fun menuLabel(a: MenuAction): String = when (a) {
    MenuAction.ADD_TO_PLAYLIST -> tr(R.string.add_to_playlist)
    MenuAction.TAGS -> tr(R.string.add_a_tag)
    MenuAction.RADIO -> tr(R.string.start_radio)
    MenuAction.DOWNLOAD -> tr(R.string.download)
    MenuAction.ALBUM -> tr(R.string.go_to_album)
    MenuAction.ARTIST -> tr(R.string.go_to_artist)
    MenuAction.CREDITS -> tr(R.string.song_credits)
    MenuAction.DETAILS -> tr(R.string.song_details)
    MenuAction.VERSION -> tr(R.string.play_a_different_version)
    MenuAction.COVER -> tr(R.string.change_cover)
    MenuAction.NOT_FOR_ME -> tr(R.string.not_for_me)
    MenuAction.SING -> tr(R.string.sing)
    MenuAction.LYRICS_SOURCE -> tr(R.string.lyrics_source)
    MenuAction.LYRICS_TIMING -> tr(R.string.lyrics_timing)
    MenuAction.SYNC_LYRICS -> tr(R.string.sync_these_lyrics)
    MenuAction.SHARE_LYRICS_LRCLIB -> tr(R.string.share_to_lrclib)
    MenuAction.REPORT_WRONG_LYRICS -> tr(R.string.report_wrong_lyrics)
    MenuAction.TRANSLATE -> tr(R.string.translate_lyrics)
    MenuAction.ROMANIZE -> tr(R.string.romanize_lyrics)
    MenuAction.LYRICS_ON_VIDEOS -> tr(R.string.look_lyrics_on_videos)
    MenuAction.LYRICS_AGAIN -> tr(R.string.download_lyrics_again)
    MenuAction.LYRICS_INTO_FILE -> tr(R.string.save_lyrics_into_the_file)
    MenuAction.OPEN_LYRICS -> tr(R.string.show_lyrics)
    MenuAction.OPEN_QUEUE -> tr(R.string.up_next)
    MenuAction.VIDEO_SWITCH -> tr(R.string.music_video_3)
    MenuAction.PREVIOUS -> tr(R.string.previous_song)
    MenuAction.NEXT -> tr(R.string.next_song)
    MenuAction.DJ -> tr(R.string.dj_mode)
    MenuAction.EQUALIZER -> tr(R.string.equalizer)
    MenuAction.SLEEP -> tr(R.string.sleep_timer)
    MenuAction.SPEED_PITCH -> tr(R.string.speed_pitch_2)
    MenuAction.OUTPUT -> tr(R.string.play_on_a_speaker_or_tv)
    MenuAction.IMMERSIVE -> tr(R.string.immersive_mode)
    MenuAction.VIDEO_DOWNLOAD -> tr(R.string.download_video)
    MenuAction.LISTEN_TOGETHER -> tr(R.string.listen_together)
    MenuAction.BEST_PART -> tr(R.string.your_best_part)
    MenuAction.SPOTIFY_CANVAS -> tr(R.string.spotify_canvas)
    MenuAction.ANIMATED_COVER -> tr(R.string.animated_cover)
    MenuAction.CANVAS -> tr(R.string.prism_canvas)
    MenuAction.CANVAS_PART -> tr(R.string.canvas_pick_part)
    MenuAction.CANVAS_VIDEO -> tr(R.string.canvas_pick_video)
    MenuAction.CANVAS_USE -> tr(R.string.canvas_use)
    MenuAction.CANVAS_NOT_THIS_VIDEO -> tr(R.string.canvas_not_this_video)
    MenuAction.SAVE_ANIMATED_COVER -> tr(R.string.save_animated_cover)
    MenuAction.STATS -> tr(R.string.stats_for_nerds)
    MenuAction.MARK_STUTTER -> tr(R.string.mark_a_stutter)
}

/**
 * Settings → Player, as on the phone: Layout · Progress bar and times · Title · Cover · On it · Modes, in the phone's
 * words. Picks are lists (the phone's player samples need its player drawing; the desktop's full player draws only some
 * of these yet, see the report). Immersive mode is the full window view; the lock screen, desk mode, Canvas and
 * controls over videos are phone-only or wait for those on the desktop.
 */
object PlayerPage : PageSpec {
    override val keys = listOf(
        "player_layout", "vinyl_tonearm", "vinyl_tonearm_style", "player_background", "mesh_speed", "mesh_intensity", "player_gradient_depth",
        "player_backdrop_show", "player_blur", "transport_style", "play_ring", "player_buttons_pill",
        "scrubber_style", "scrubber_color", "scrubber_thickness", "scrubber_thumb", "volume_matches_progress", "player_times", "show_track_length",
        "player_title_align", "player_title_size", "player_title_weight", "player_title_scroll", "player_artist_links",
        "cover_size", "player_art_corners", "cover_shape_player", "full_bleed_artwork", "bleed_fit", "bleed_roomy", "art_shrink_on_pause",
        "canvas_enabled", "canvas_covers", "canvas_use_videos", "canvas_video_first", "canvas_lighter", "canvas_fills_background",
        "canvas_brightness", "canvas_keep_controls", "canvas_lyrics", "canvas_spotify_first", "show_video_switch",
        "player_hidden_parts", "show_playing_from", "lyrics_on_player", "show_quality", "best_part_button", "player_shuffle_repeat", "hide_volume_bar",
        "show_output_device", "player_deck", "player_buttons", "player_menu_hidden", "player_menu_tiles", "panel_player",
        "scroll_shows_controls", "player_remembers_page", "lyrics_steady", "queue_headings", "queue_lengths", "queue_played_moves", "queue_tidy",
        "volume_control",
        "visualizer", "visualizer_color", "cover_flight", "cover_flight_back", "immersive_player", "immersive_art", "immersive_lyrics",
        "immersive_controls", "immersive_background", "player_screen_on",
    )

    override fun value(s: AppSettings): String = listOf(s.player.layout.label, s.player.background.label).joinToString(" · ")

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        val prefs = ctx.prefs
        SettingsPageFrame(SettingsPage.PLAYER, ctx, keys) {
            Group(tr(R.string.settings_player_layout_group)) {
                ChoiceRow(tr(R.string.layout), PlayerLayout.entries, s.player.layout, { it.label }, changed = s.player.layout != d.player.layout) { prefs.setPlayerLayout(it) }
                if (s.player.layout == PlayerLayout.VINYL) ChoiceRow(
                    tr(R.string.tonearm), Tonearm.entries, tonearmOf(s), { it.label },
                    info = tr(R.string.swings_onto_the_record_while_it) + ". " + tr(R.string.tonearm_choice_info), changed = tonearmOf(s) != tonearmOf(d),
                ) { setTonearm(prefs, it) }
                PickListRow(
                    tr(R.string.background), PlayerBackground.entries, s.player.background, { it.label },
                    info = tr(R.string.d_override_player_bg_white_info) + " " + tr(R.string.cover_gradient_info), changed = s.player.background != d.player.background,
                ) { prefs.setPlayerBackground(it) }
                when (s.player.background) {
                    PlayerBackground.MESH -> SliderRow(
                        tr(R.string.background_movement), s.meshSpeed, 0f..1f, ::movementWords, changed = s.meshSpeed != d.meshSpeed || s.meshIntensity != d.meshIntensity,
                    ) { v -> meshMovement(v).let { (speed, colors) -> prefs.setMeshSpeed(speed); prefs.setMeshIntensity(colors) } }
                    PlayerBackground.GRADIENT, PlayerBackground.ONE_COLOR -> SliderRow(
                        tr(R.string.gradient_depth), s.view.gradientDepth, 0f..1f, ::percent, info = tr(R.string.gradient_depth_info),
                        changed = s.view.gradientDepth != d.view.gradientDepth,
                    ) { prefs.setGradientDepth(it) }
                    PlayerBackground.BLUR -> {
                        ShowBackgroundRow(ctx)
                        SliderRow(tr(R.string.softness), s.player.blur, 0.5f..1.5f, ::percent, changed = s.player.blur != d.player.blur) { prefs.setPlayerBlur(it) }
                    }
                    PlayerBackground.APPEARANCE -> ShowBackgroundRow(ctx)
                    else -> {}
                }
                PickListRow(tr(R.string.controls), TransportStyle.entries, s.transportStyle, { it.label }, changed = s.transportStyle != d.transportStyle) { prefs.setTransportStyle(it) }
                SwitchRow(
                    tr(R.string.ring_on_the_play_button), s.view.playRing, info = tr(R.string.the_split_light_around_play_and_pause), changed = s.view.playRing != d.view.playRing,
                ) { prefs.setPlayRing(it) }
                ChoiceRow(
                    tr(R.string.buttons), listOf(true, false), s.view.buttonsPill, { if (it) tr(R.string.in_a_capsule) else tr(R.string.apart) },
                    changed = s.view.buttonsPill != d.view.buttonsPill,
                ) { prefs.setButtonsPill(it) }
            }
            Group(tr(R.string.settings_player_progress_and_times)) {
                PickListRow(
                    tr(R.string.style), ScrubberStyle.entries, s.scrubberStyle, { it.label },
                    info = when (s.scrubberStyle) {
                        ScrubberStyle.WAVE -> tr(R.string.waveform_each_song_s_own_shape)
                        ScrubberStyle.RIBBONS -> tr(R.string.ribbons_flow_only_while_a_song)
                        else -> null
                    },
                    changed = s.scrubberStyle != d.scrubberStyle,
                ) { prefs.setScrubberStyle(it) }
                ChoiceRow(tr(R.string.progress_bar_color), ScrubberColor.entries, s.scrubberColor, { it.label }, changed = s.scrubberColor != d.scrubberColor) { prefs.setScrubberColor(it) }
                SliderRow(
                    tr(R.string.progress_bar_thickness), s.scrubberThickness, 0.6f..2f, ::thicknessWords,
                    info = if (s.scrubberStyle == ScrubberStyle.WAVE) tr(R.string.the_waveform_keeps_its_own_height) else null,
                    changed = s.scrubberThickness != d.scrubberThickness,
                ) { prefs.setScrubberThickness(if (it in 0.93f..1.07f) 1f else it) }
                ChoiceRow(tr(R.string.progress_bar_knob), ScrubberThumb.entries, s.scrubberThumb, { it.label }, changed = s.scrubberThumb != d.scrubberThumb) { prefs.setScrubberThumb(it) }
                SwitchRow(
                    tr(R.string.volume_bar_like_the_progress_bar), s.volumeMatchesProgress, info = tr(R.string.same_style_and_thickness),
                    changed = s.volumeMatchesProgress != d.volumeMatchesProgress,
                ) { prefs.setVolumeMatchesProgress(it) }
                ChoiceRow(tr(R.string.times), PlayerTimes.entries, s.player.times, { it.label }, changed = s.player.times != d.player.times) { prefs.setPlayerTimes(it) }
                ChoiceRow(
                    tr(R.string.settings_player_right_hand_time), listOf(false, true), s.showTrackLength, { if (it) tr(R.string.song_length) else tr(R.string.time_left) },
                    info = tr(R.string.d_override_right_hand_time_info), changed = s.showTrackLength != d.showTrackLength,
                ) { prefs.setShowTrackLength(it) }
            }
            Group(tr(R.string.title)) {
                ChoiceRow(tr(R.string.alignment), PlayerTitleAlign.entries, s.player.titleAlign, { it.label }, changed = s.player.titleAlign != d.player.titleAlign) { prefs.setPlayerTitleAlign(it) }
                ChoiceRow(tr(R.string.size), PlayerTitleSize.entries, s.player.titleSize, { it.label }, changed = s.player.titleSize != d.player.titleSize) { prefs.setPlayerTitleSize(it) }
                ChoiceRow(
                    tr(R.string.weight), PlayerTitleWeight.entries, s.type.playerTitleWeight, { it.label }, info = tr(R.string.light_is_prism_s_own_and),
                    changed = s.type.playerTitleWeight != d.type.playerTitleWeight,
                ) { prefs.setPlayerTitleWeight(it) }
                SwitchRow(
                    tr(R.string.scrolling_titles), s.player.titleScroll, info = tr(R.string.a_long_title_scrolls_across_off), changed = s.player.titleScroll != d.player.titleScroll,
                ) { prefs.setPlayerTitleScroll(it) }
                ChoiceRow(
                    tr(R.string.each_artist_its_own_link), listOf(false, true), s.view.artistLinks, ::artistLinksWords, info = tr(R.string.d_override_artist_link_info),
                    changed = s.view.artistLinks != d.view.artistLinks,
                ) { prefs.setArtistLinks(it) }
            }
            Group(tr(R.string.cover)) {
                ChoiceRow(tr(R.string.cover_size), CoverSize.entries, s.coverSize, { it.label }, changed = s.coverSize != d.coverSize) { prefs.setCoverSize(it) }
                SliderRow(
                    tr(R.string.cover_corners), s.player.artCorners.toFloat(), 0f..32f, { artCornerWords(it.roundToInt()) }, steps = 7,
                    changed = s.player.artCorners != d.player.artCorners,
                ) { prefs.setPlayerArtCorners(it.roundToInt()) }
                PickCardsRow(
                    tr(R.string.settings_player_cover_shape), com.prism.music.data.prefs.CoverShape.entries, s.shapes.player, { it.label },
                    changed = s.shapes.player != d.shapes.player, columns = 3, onPick = { prefs.setCoverShape("player", it) },
                ) { CoverShapeExample(it, round = false) }
                SwitchRow(
                    tr(R.string.settings_player_edge_to_edge), s.fullBleedArtwork, info = tr(R.string.the_cover_runs_to_the_screen),
                    changed = s.fullBleedArtwork != d.fullBleedArtwork,
                ) { prefs.setFullBleedArtwork(it) }
                if (s.fullBleedArtwork) {
                    ChoiceRow(tr(R.string.how_the_cover_fits), BleedFit.entries, s.view.bleedFit, { it.label }, changed = s.view.bleedFit != d.view.bleedFit) { prefs.setBleedFit(it) }
                    SwitchRow(
                        tr(R.string.more_room_for_the_picture), s.view.bleedRoomy, info = tr(R.string.more_room_for_the_picture_info), changed = s.view.bleedRoomy != d.view.bleedRoomy,
                    ) { prefs.setBleedRoomy(it) }
                }
                SwitchRow(
                    tr(R.string.shrink_when_paused), s.artShrinkOnPause, info = tr(R.string.the_cover_eases_back_while_paused),
                    changed = s.artShrinkOnPause != d.artShrinkOnPause,
                ) { prefs.setArtShrinkOnPause(it) }
                // desktop/picture (B29, B30): the phone's "Animated covers" switch and Canvas's sheet, in the phone's place.
                // Written as the phone writes them, with Canvas's two kinds.
                val kinds = CanvasKinds.shown(s)
                SwitchRow(
                    tr(R.string.animated_covers), kinds.covers, info = tr(R.string.motion_artwork_and_video_covers_turn),
                    changed = kinds.covers != CanvasKinds.shown(d).covers,
                ) { prefs.setCanvasKinds(covers = it, videos = kinds.videos) }
                CanvasRow(ctx)
            }
            Group(tr(R.string.settings_player_on_it)) {
                PartsRow(ctx)
                // desktop/picture (B28): the Song / Video switch at the top of the player (the phone's, with its buttons).
                SwitchRow(tr(R.string.song_video), s.showVideoSwitch, changed = s.showVideoSwitch != d.showVideoSwitch) { prefs.setShowVideoSwitch(it) }
                OrderRow(
                    tr(R.string.under_the_title), DeckPart.entries, s.player.deck, { it.label }, info = tr(R.string.top_to_bottom_as_they_sit),
                    changed = s.player.deck != d.player.deck, min = DeckPart.entries.size,
                ) { prefs.setPlayerDeck(it) }
                if (s.shows(PlayerPart.BUTTONS)) OrderRow(
                    tr(R.string.buttons_in_the_row), PlayerButton.entries, s.player.buttons, { it.label }, changed = s.player.buttons != d.player.buttons,
                ) { prefs.setPlayerButtons(it) }
                MenuRow(ctx)
                ChoiceRow(
                    tr(R.string.settings_player_while_panels_open), PanelPlayer.entries, s.view.panelPlayer, { it.label }, info = tr(R.string.the_player_s_controls_while_the),
                    changed = s.view.panelPlayer != d.view.panelPlayer,
                ) { prefs.setPanelPlayer(it) }
                val b = s.behavior
                ShowChipsRow(
                    tr(R.string.lyrics_and_the_queue),
                    listOfNotNull(
                        if (s.view.panelPlayer == PanelPlayer.AUTO_HIDE) ShowOption(tr(R.string.settings_player_scroll_for_controls), b.scrollShowsControls) { prefs.setScrollShowsControls(it) } else null,
                        ShowOption(tr(R.string.reopen_on_the_last_page), b.playerRemembersPage) { prefs.setPlayerRemembersPage(it) },
                        ShowOption(tr(R.string.steadier_lyrics), b.lyricsSteady) { prefs.setLyricsSteady(it) },
                    ),
                    changed = b.scrollShowsControls != d.behavior.scrollShowsControls || b.playerRemembersPage != d.behavior.playerRemembersPage ||
                        b.lyricsSteady != d.behavior.lyricsSteady,
                )
                val v = s.view
                ShowChipsRow(
                    tr(R.string.settings_player_in_the_queue),
                    listOf(
                        ShowOption(tr(R.string.settings_player_queue_headings), v.queueHeadings) { prefs.setQueueHeadings(it) },
                        ShowOption(tr(R.string.settings_player_queue_lengths), v.queueLengths) { prefs.setQueueLengths(it) },
                        ShowOption(tr(R.string.settings_player_queue_move_played), v.queuePlayedMoves) { prefs.setQueuePlayedMoves(it) },
                        ShowOption(tr(R.string.settings_player_queue_tidier), v.queueTidy) { prefs.setQueueTidy(it) },
                    ),
                    changed = v.queueHeadings != d.view.queueHeadings || v.queueLengths != d.view.queueLengths ||
                        v.queuePlayedMoves != d.view.queuePlayedMoves || v.queueTidy != d.view.queueTidy,
                )
                if (s.shows(PlayerPart.VOLUME)) ChoiceRow(
                    tr(R.string.the_volume_slider_changes), VolumeControl.entries, s.volumeControl, { it.label },
                    changed = s.volumeControl != d.volumeControl,
                ) { prefs.setVolumeControl(it) }
            }
            Group(tr(R.string.settings_player_modes)) {
                ChoiceRow(
                    tr(R.string.visualizer), VisualizerStyle.entries, s.visualizer, { it.label }, info = tr(R.string.d_override_visualizer_info),
                    changed = s.visualizer != d.visualizer,
                ) { prefs.setVisualizer(it) }
                if (s.visualizer != VisualizerStyle.OFF) ChoiceRow(
                    tr(R.string.visualizer_color), ScrubberColor.entries, s.visualizerColor, { it.label }, changed = s.visualizerColor != d.visualizerColor,
                ) { prefs.setVisualizerColor(it) }
                val flight = CoverAnimation.of(s)
                ChoiceRow(
                    tr(R.string.settings_player_cover_animation), CoverAnimation.entries, flight, { it.label },
                    info = tr(R.string.opening_the_player_the_mini_player), changed = flight != CoverAnimation.of(d),
                ) { a ->
                    when (a) {
                        CoverAnimation.OFF -> prefs.setCoverFlight(false)
                        CoverAnimation.OPENING -> { prefs.setCoverFlight(true); prefs.setCoverFlightBack(false) }
                        CoverAnimation.OPENING_AND_CLOSING -> { prefs.setCoverFlight(true); prefs.setCoverFlightBack(true) }
                    }
                }
                SwitchRow(
                    DesktopWords.FULL_WINDOW_VIEW, s.immersivePlayer, info = tr(R.string.the_cover_fills_the_screen_lyrics),
                    changed = s.immersivePlayer != d.immersivePlayer,
                ) { prefs.setImmersivePlayer(it) }
                if (s.immersivePlayer) ImmersiveRow(ctx)
                SwitchRow(
                    DesktopWords.KEEP_SCREEN_ON, s.behavior.playerScreenOn, changed = s.behavior.playerScreenOn != d.behavior.playerScreenOn,
                ) { prefs.setPlayerScreenOn(it) }
            }
        }
    }
}

/** How much of a blurred cover or your own background shows. */
@Composable
private fun ShowBackgroundRow(ctx: PageContext) {
    val s = ctx.s
    SliderRow(
        tr(R.string.show_background), backdropShowOnSlider(s.player.backdropShow), 0f..1f, ::backdropShowWords,
        info = tr(R.string.show_background_info), changed = s.player.backdropShow != ctx.d.player.backdropShow,
    ) { ctx.prefs.setPlayerBackdropShow(backdropShowFromSlider(it)) }
}

/** What's on the player: each part a switch (the phone draws the player and a tap hides a part). */
@Composable
private fun PartsRow(ctx: PageContext) {
    val s = ctx.s
    var open by remember { mutableStateOf(false) }
    val hidden = desktopParts.filter { !s.shows(it) }
    PickRow(
        tr(R.string.what_s_on_the_player),
        if (hidden.isEmpty()) tr(R.string.settings_player_all_shown) else tr(R.string.hidden_s, hidden.joinToString(", ") { it.label }),
        changed = desktopParts.any { s.shows(it) != ctx.d.shows(it) },
    ) { open = true }
    if (open) SheetOfRows(tr(R.string.what_s_on_the_player), { open = false }) {
        desktopParts.forEach { part ->
            SwitchRow(part.label, s.shows(part), enabled = s.canHide(part) || !s.shows(part)) { ctx.prefs.setPartShown(part, it) }
        }
    }
}

/** The ⋯ menu: its four tiles and which actions are in it (the rest fold under More). */
@Composable
private fun MenuRow(ctx: PageContext) {
    val s = ctx.s
    var open by remember { mutableStateOf(false) }
    val parts = s.view.parts
    PickRow(
        tr(R.string.settings_player_edit_menu), tr(R.string.the_player_s_menu_its_tiles_and_actions),
        changed = parts.menuHidden != ctx.d.view.parts.menuHidden || parts.menuTiles != ctx.d.view.parts.menuTiles,
    ) { open = true }
    if (open) SheetOfRows(tr(R.string.settings_player_edit_menu), { open = false }) {
        OrderRow(tr(R.string.settings_player_edit_menu), MenuAction.entries, parts.menuTiles, ::menuLabel, changed = parts.menuTiles != ctx.d.view.parts.menuTiles) {
            ctx.prefs.setMenuTiles(it.take(MenuAction.MAX_TILES))
        }
        MenuAction.entries.forEach { a ->
            SwitchRow(menuLabel(a), a !in parts.menuHidden) { ctx.prefs.setMenuShown(a, it) }
        }
    }
}

/** Full window view's options (the phone's Immersive options). */
@Composable
private fun ImmersiveRow(ctx: PageContext) {
    val s = ctx.s
    val d = ctx.d
    val prefs = ctx.prefs
    var open by remember { mutableStateOf(false) }
    val title = tr(R.string.settings_player_immersive_options)
    PickRow(
        title, listOf(s.immersiveArt.label, s.immersiveLyrics.label, immersiveBackgroundWords(s.immersiveBackground)).joinToString(" · "),
        changed = s.immersiveArt != d.immersiveArt || s.immersiveLyrics != d.immersiveLyrics || s.immersiveControls != d.immersiveControls ||
            s.immersiveBackground != d.immersiveBackground,
    ) { open = true }
    if (open) SheetOfRows(title, { open = false }) {
        ChoiceRow(tr(R.string.artwork), ImmersiveArt.entries, s.immersiveArt, { it.label }, changed = s.immersiveArt != d.immersiveArt) { prefs.setImmersiveArt(it) }
        ChoiceRow(tr(R.string.lyrics), ImmersiveLyrics.entries, s.immersiveLyrics, { it.label }, changed = s.immersiveLyrics != d.immersiveLyrics) { prefs.setImmersiveLyrics(it) }
        SwitchRow(
            tr(R.string.keep_controls_on_screen), s.immersiveControls, info = tr(R.string.previous_play_and_next_stay_up), changed = s.immersiveControls != d.immersiveControls,
        ) { prefs.setImmersiveControls(it) }
        PickListRow(
            tr(R.string.background), LyricsBackground.entries, s.immersiveBackground, ::immersiveBackgroundWords, changed = s.immersiveBackground != d.immersiveBackground,
        ) { prefs.setImmersiveBackground(it) }
    }
}

/** desktop/picture (B31): the test tag of "Spotify's canvas first" in Canvas's sheet. */
internal const val CANVAS_SPOTIFY_FIRST_TAG = "canvas_spotify_first"

/**
 * desktop/picture (B30): Canvas's row and sheet, as on the phone (plan-canvas §3.1): its switch (loops cut from music
 * videos) and the rows that only matter with it, and Spotify's canvas first while signed in with the Spotify session
 * (owner: everything Canvas under Canvas). Not here: mobile data (a computer is never on it here), battery saver (none
 * on a computer).
 */
@Composable
private fun CanvasRow(ctx: PageContext) {
    val s = ctx.s
    val d = ctx.d
    val prefs = ctx.prefs
    val c = s.behavior.canvas
    val dc = d.behavior.canvas
    val kinds = CanvasKinds.shown(s)
    var open by remember { mutableStateOf(false) }
    val place = if (c.fillsBackground) tr(R.string.full_screen) else tr(R.string.settings_player_on_the_cover)
    PickRow(
        tr(R.string.canvas), if (kinds.videos) place else tr(R.string.off),
        changed = kinds.videos != CanvasKinds.shown(d).videos || c.videoFirst != dc.videoFirst || c.lighter != dc.lighter ||
            c.fillsBackground != dc.fillsBackground || c.brightness != dc.brightness || c.keepControls != dc.keepControls || c.lyrics != dc.lyrics ||
            c.spotifyFirst != dc.spotifyFirst,
    ) { open = true }
    if (open) SheetOfRows(tr(R.string.canvas), { open = false }) {
        SwitchRow(
            tr(R.string.canvas_loops_from_videos), kinds.videos, info = tr(R.string.canvas_use_videos_info), changed = kinds.videos != CanvasKinds.shown(d).videos,
        ) { prefs.setCanvasKinds(covers = kinds.covers, videos = it) }
        // Spotify's own canvas first (B31), as on the phone: for those signed in to Spotify with the session sign-in
        // (hidden otherwise), whatever Canvas and "Animated covers" say. Off until turned on.
        val spotifySession by desktop.canvas.SpotifyCanvasSession.on.collectAsState()
        if (spotifySession) SwitchRow(
            tr(R.string.spot_canvas_first), c.spotifyFirst, Modifier.testTag(CANVAS_SPOTIFY_FIRST_TAG), info = tr(R.string.spot_canvas_first_info),
            changed = c.spotifyFirst != dc.spotifyFirst,
        ) { prefs.setCanvasSpotifyFirst(it) }
        if (kinds.videos) {
            ChoiceRow(
                tr(R.string.canvas_both), listOf(false, true), c.videoFirst, { if (it) tr(R.string.music_video_3) else tr(R.string.animated_cover) },
                info = tr(R.string.canvas_both_info), changed = c.videoFirst != dc.videoFirst,
            ) { prefs.setCanvasVideoFirst(it) }
            SwitchRow(tr(R.string.canvas_lighter), c.lighter, info = tr(R.string.canvas_lighter_info), changed = c.lighter != dc.lighter) { prefs.setCanvasLighter(it) }
            // Where Canvas's loops show; animated covers always play in the cover (owner, 2026-11-13).
            ChoiceRow(
                tr(R.string.canvas_where), listOf(false, true), c.fillsBackground, { if (it) tr(R.string.full_screen) else tr(R.string.settings_player_on_the_cover) },
                info = tr(R.string.the_moving_artwork_fills_the_whole), changed = c.fillsBackground != dc.fillsBackground,
            ) { prefs.setCanvasFillsBackground(it) }
            if (c.fillsBackground) {
                SliderRow(
                    tr(R.string.look_canvas_brightness), c.brightness, 0.5f..1.5f, ::percent,
                    info = tr(R.string.canvas_brightness_info), changed = c.brightness != dc.brightness,
                ) { prefs.setCanvasBrightness(it) }
                SwitchRow(
                    tr(R.string.canvas_keep_controls), c.keepControls, info = tr(R.string.canvas_keep_controls_info), changed = c.keepControls != dc.keepControls,
                ) { prefs.setCanvasKeepControls(it) }
                SwitchRow(tr(R.string.canvas_lyrics), c.lyrics, info = tr(R.string.canvas_lyrics_info), changed = c.lyrics != dc.lyrics) { prefs.setCanvasLyrics(it) }
            }
        }
    }
}
