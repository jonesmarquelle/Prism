package desktop.ui.settings.pages

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import desktop.data.setKeepPlayingInTray
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.AutoplayLength
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.AutoplaySource
import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.data.prefs.MAX_CROSSFADE_SECONDS
import com.prism.music.data.prefs.ExplicitContent
import com.prism.music.data.prefs.OwnInMix
import com.prism.music.data.prefs.PlayedTap
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.data.prefs.ShuffleButton
import com.prism.music.data.prefs.TapSong
import com.prism.music.tr
import com.prism.music.ui.screens.settings.ChoiceRow
import com.prism.music.ui.screens.settings.PickCardsRow
import com.prism.music.ui.screens.settings.PickListRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.SwitchRow
import desktop.ui.settings.DesktopWords
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame
import kotlin.math.roundToInt

/** When the queue ends: Autoplay's switch and its source as one choice (the phone's SoundChoices.QueueEnd). */
internal enum class QueueEnd(val label: String) {
    STOP(tr(R.string.stop)), YOURS(tr(R.string.your_music)), MIXED(tr(R.string.queue_end_mixed)), YOUTUBE(tr(R.string.prism_music));

    companion object {
        fun of(s: AppSettings): QueueEnd = if (!s.autoplay) STOP else when (s.autoplaySource) {
            AutoplaySource.YOURS -> YOURS
            AutoplaySource.MIXED -> MIXED
            AutoplaySource.YOUTUBE -> YOUTUBE
        }

        /** Stop keeps the source as it was, so Stop and back again finds the old source (as on the phone). */
        fun set(prefs: SettingsRepository, q: QueueEnd) {
            when (q) {
                STOP -> {}
                YOURS -> prefs.setAutoplaySource(AutoplaySource.YOURS)
                MIXED -> prefs.setAutoplaySource(AutoplaySource.MIXED)
                YOUTUBE -> prefs.setAutoplaySource(AutoplaySource.YOUTUBE)
            }
            prefs.setAutoplay(q != STOP)
        }
    }
}

/** Music videos: "Songs, not videos" and its "Everywhere" as one choice (the phone's SoundChoices.VideoPolicy). */
internal enum class VideoPolicy(val label: String) {
    PLAY(tr(R.string.play_them)), RADIOS(tr(R.string.songs_in_radios)), EVERYWHERE(tr(R.string.songs_everywhere));

    companion object {
        fun of(s: AppSettings): VideoPolicy = when {
            !s.radioSongsOnly -> PLAY
            s.songsEverywhere -> EVERYWHERE
            else -> RADIOS
        }

        fun set(prefs: SettingsRepository, v: VideoPolicy) {
            prefs.setRadioSongsOnly(v != PLAY)
            prefs.setSongsEverywhere(v == EVERYWHERE)
        }
    }
}

/** "1.25×" (the phone's speedText). */
internal fun speedText(speed: Float): String = "%.2f".format(java.util.Locale.US, speed).trimEnd('0').trimEnd('.') + "×"

/** "As recorded", "+3", "−2" (the phone's pitchText). */
internal fun pitchText(semitones: Int): String = when {
    semitones == 0 -> tr(R.string.as_recorded)
    semitones > 0 -> "+$semitones"
    else -> "−${-semitones}"
}

/**
 * Settings → Playback, as on the phone: What plays next · Queue and shuffle · Song to song · Speed and pitch · Stopping
 * and pausing. Keep playing videos, Pause on navigation and
 * Face down are phone-only. "Stop when swiped away" has no meaning here; the close button has the desktop's own "Keep playing in the tray"; "Pause when muted" is Windows'
 * mute.
 */
object PlaybackPage : PageSpec {
    override val keys = listOf(
        "autoplay", "autoplay_source", "own_in_mix", "autoplay_no_repeats", "autoplay_max_minutes", "radio_songs_only", "songs_everywhere",
        "explicit_content", "add_to_queue", "tap_song", "played_tap", "queue_tap_skips", "shuffle_button", "keep_shuffle",
        "music_speed", "music_pitch", "sleep_fade", "pause_fade", "pause_on_mute",
        "video_continues",
        // desktop/sound: Song to song (crossfade, Automix, Blend when I skip).
        "mix", "mix_auto", "mix_automix", "mix_seconds", "mix_beat_match", "mix_keep_albums", "crossfade_curve", "skip_blend",
    )

    override fun value(s: AppSettings): String = listOfNotNull(
        QueueEnd.of(s).label, if (s.behavior.autoplayNoRepeats) tr(R.string.no_repeats_title) else null,
    ).joinToString(" · ")

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        val prefs = ctx.prefs
        val queueEnd = QueueEnd.of(s)
        val videos = VideoPolicy.of(s)
        val minutes: (Int) -> String = { if (it <= 0) tr(R.string.autoplay_no_length_limit) else tr(R.string.min, it) }
        val fade: (Int) -> String = { if (it < 1) tr(R.string.off) else "$it s" }
        SettingsPageFrame(SettingsPage.PLAYBACK, ctx, keys) {
            Group(tr(R.string.what_plays_next)) {
                // desktop/picture (B28): the Song / Video switch stays on for the next song.
                SwitchRow(
                    tr(R.string.keep_playing_videos), s.videoContinues, info = tr(R.string.after_a_video_the_next_song), changed = s.videoContinues != d.videoContinues,
                ) { prefs.setVideoContinues(it) }
                PickListRow(
                    tr(R.string.when_the_queue_ends), QueueEnd.entries, queueEnd, { it.label },
                    info = tr(R.string.when_the_queue_ends_info), changed = queueEnd != QueueEnd.of(d),
                ) { QueueEnd.set(prefs, it) }
                if (queueEnd == QueueEnd.MIXED) ChoiceRow(
                    tr(R.string.own_in_mix), OwnInMix.entries, s.behavior.ownInMix, { it.label },
                    info = tr(R.string.own_in_mix_info), changed = s.behavior.ownInMix != d.behavior.ownInMix,
                ) { prefs.setOwnInMix(it) }
                SwitchRow(
                    tr(R.string.no_repeats_title), s.behavior.autoplayNoRepeats, info = tr(R.string.no_repeats_info),
                    changed = s.behavior.autoplayNoRepeats != d.behavior.autoplayNoRepeats,
                ) { prefs.setAutoplayNoRepeats(it) }
                if (s.autoplay) SliderRow(
                    tr(R.string.longest_song_for_autoplay), s.behavior.autoplayMaxMinutes.toFloat(), 0f..AutoplayLength.MAX_MINUTES.toFloat(),
                    { minutes(it.roundToInt()) }, steps = AutoplayLength.MAX_MINUTES / AutoplayLength.STEP_MINUTES - 1,
                    info = tr(R.string.longest_song_for_autoplay_info), changed = s.behavior.autoplayMaxMinutes != d.behavior.autoplayMaxMinutes,
                ) { prefs.setAutoplayMaxMinutes(it.roundToInt()) }
                ChoiceRow(
                    tr(R.string.music_videos_label), VideoPolicy.entries, videos, { it.label },
                    info = tr(R.string.d_override_music_videos_info), changed = videos != VideoPolicy.of(d),
                ) { VideoPolicy.set(prefs, it) }
                ChoiceRow(
                    tr(R.string.explicit_songs), ExplicitContent.entries, s.behavior.explicitContent, { it.label },
                    info = tr(R.string.d_override_explicit_songs_info), changed = s.behavior.explicitContent != d.behavior.explicitContent,
                ) { prefs.setExplicitContent(it) }
            }
            Group(tr(R.string.playback_queue_and_shuffle)) {
                PickCardsRow(
                    tr(R.string.add_to_queue_puts), AddToQueue.entries, s.behavior.addToQueue, { it.label },
                    info = tr(R.string.add_to_queue_puts_info), changed = s.behavior.addToQueue != d.behavior.addToQueue, exampleScale = 1f,
                    onPick = { prefs.setAddToQueue(it) },
                ) { QueueSample(addToQueueRows(it)) }
                PickCardsRow(
                    tr(R.string.d_override_click_song_title), TapSong.entries, s.behavior.tapSong, { it.label },
                    info = tr(R.string.tap_song_info), changed = s.behavior.tapSong != d.behavior.tapSong, exampleScale = 1f,
                    onPick = { prefs.setTapSong(it) },
                ) { QueueSample(List(5) { _ -> it == TapSong.PLAYS_THE_LIST }) }
                PickListRow(
                    tr(R.string.d_override_played_click_title), PlayedTap.entries, s.behavior.playedTap, { it.label },
                    info = tr(R.string.played_tap_info), changed = s.behavior.playedTap != d.behavior.playedTap,
                ) { prefs.setPlayedTap(it) }
                SwitchRow(
                    tr(R.string.d_override_queue_click_skips_title), s.behavior.queueTapSkips, info = tr(R.string.d_override_queue_click_skips_info),
                    changed = s.behavior.queueTapSkips != d.behavior.queueTapSkips,
                ) { prefs.setQueueTapSkips(it) }
                ChoiceRow(
                    tr(R.string.playback_shuffle_button), ShuffleButton.entries, s.behavior.shuffleButton, { it.label },
                    info = tr(R.string.d_override_shuffle_button_info), changed = s.behavior.shuffleButton != d.behavior.shuffleButton,
                ) { prefs.setShuffleButton(it) }
                SwitchRow(
                    tr(R.string.playback_keep_shuffle), s.behavior.keepShuffle, info = tr(R.string.d_override_keep_shuffle_info),
                    changed = s.behavior.keepShuffle != d.behavior.keepShuffle,
                ) { prefs.setKeepShuffle(it) }
            }
            // desktop/sound: Transitions, as on the phone (1.9.0 batch E: renamed from "From one song to the next", with Fade on
            // pause and play moved in at its end; the phone's "Hear it on the next song" waits for the player's mark).
            Group(tr(R.string.playback_transitions)) {
                val crossfade = Crossfade.of(s)
                val automix = crossfade == Crossfade.AUTOMIX
                PickCardsRow(
                    tr(R.string.crossfade), Crossfade.entries, crossfade, { it.label },
                    info = Crossfade.info(desktop.ui.mix.LocalMixItYourself.current?.lastWhy?.invoke()), changed = crossfade != Crossfade.of(d),
                    exampleScale = 1f, onPick = { setCrossfade(prefs, it) },
                ) { x ->
                    androidx.compose.foundation.layout.Column {
                        CrossfadeSample(x)
                        androidx.compose.foundation.layout.Spacer(Modifier.height(4.dp))
                        androidx.compose.material3.Text(Crossfade.detail(x), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SwitchRow(
                    tr(R.string.skip_blend), s.sound.skipBlend, info = tr(R.string.skip_blend_info), changed = s.sound.skipBlend != d.sound.skipBlend,
                ) { prefs.setSkipBlend(it) }
                if (s.mix.on && !s.mix.auto && !automix) SliderRow(
                    tr(R.string.length), s.mix.seconds.toFloat(), 1f..MAX_CROSSFADE_SECONDS.toFloat(), { tr(R.string.transition_seconds, it.roundToInt()) },
                    steps = MAX_CROSSFADE_SECONDS - 2, changed = s.mix.seconds != d.mix.seconds,
                ) { prefs.setMixSeconds(it.roundToInt()) }
                if (s.mix.on) {
                    // With Automix it matches the beats itself: greyed and shown on, the stored choice kept for the others.
                    SwitchRow(
                        tr(R.string.match_tempo_and_beats_dj_style), s.mix.beatMatch || automix, value = if (automix) tr(R.string.automix_does_this) else null,
                        info = tr(R.string.the_next_song_plays_at_the), changed = s.mix.beatMatch != d.mix.beatMatch, enabled = !automix,
                    ) { prefs.setMixBeatMatch(it) }
                    SwitchRow(
                        tr(R.string.keep_an_album_s_songs_whole), s.mix.keepAlbums, info = tr(R.string.an_album_playing_through_never_blends),
                        changed = s.mix.keepAlbums != d.mix.keepAlbums,
                    ) { prefs.setMixKeepAlbums(it) }
                }
                PickCardsRow(
                    tr(R.string.how_they_cross), CrossfadeCurve.entries, s.sound.crossfadeCurve, { it.label },
                    info = tr(R.string.how_the_ending_song_goes_down), changed = s.sound.crossfadeCurve != d.sound.crossfadeCurve, exampleScale = 1f,
                    onPick = { prefs.setCrossfadeCurve(it) },
                ) { curve ->
                    androidx.compose.foundation.layout.Column {
                        CurveSample(curve)
                        androidx.compose.foundation.layout.Spacer(Modifier.height(4.dp))
                        androidx.compose.material3.Text(curve.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SwitchRow(
                    tr(R.string.fade_on_pause_and_play), s.sound.pauseFade, info = tr(R.string.d_override_pause_fade_info),
                    changed = s.sound.pauseFade != d.sound.pauseFade,
                ) { prefs.setPauseFade(it) }
            }
            Group(tr(R.string.playback_speed_and_pitch)) {
                SliderRow(
                    tr(R.string.speed_when_prism_starts), s.sound.musicSpeed, 0.5f..2f, { speedText(it) }, steps = 29,
                    info = tr(R.string.songs_start_at_this_speed_each), changed = s.sound.musicSpeed != d.sound.musicSpeed,
                ) { prefs.setMusicDefaults(it, s.sound.musicPitch) }
                SliderRow(
                    tr(R.string.pitch_when_prism_starts), s.sound.musicPitch.toFloat(), -12f..12f, { pitchText(it.roundToInt()) }, steps = 23,
                    info = tr(R.string.moves_every_song_up_or_down), changed = s.sound.musicPitch != d.sound.musicPitch,
                ) { prefs.setMusicDefaults(s.sound.musicSpeed, it.roundToInt()) }
            }
            Group(tr(R.string.stopping_and_pausing)) {
                SliderRow(
                    tr(R.string.sleep_timer_fades_out), s.sound.sleepFadeSeconds.toFloat(), 0f..60f, { fade(it.roundToInt()) }, steps = 11,
                    info = tr(R.string.the_music_fades_out_over_the), changed = s.sound.sleepFadeSeconds != d.sound.sleepFadeSeconds,
                ) { prefs.setSleepFade(it.roundToInt()) }
                // The desktop's own key (desktop.data.DesktopSettings.keepPlayingInTray), not the phone's swipe-away one.
                val raw by prefs.prefsNow.collectAsState()
                val inTray = raw[desktop.data.DesktopSettings.keepPlayingInTray] == true
                SwitchRow(
                    DesktopWords.CLOSE_BUTTON, inTray, info = DesktopWords.CLOSE_BUTTON_INFO, changed = inTray,
                ) { prefs.setKeepPlayingInTray(it) }
                SwitchRow(
                    DesktopWords.PAUSE_ON_MUTE, s.behavior.pauseOnMute, changed = s.behavior.pauseOnMute != d.behavior.pauseOnMute,
                ) { prefs.setPauseOnMute(it) }
            }
        }
    }
}

/**
 * Crossfade's choice stored (the phone's SoundChoices.setCrossfade): Off keeps whether the length was automatic and
 * whether it was Automix, for when it's turned back on; any other choice but Automix turns Automix off.
 */
internal fun setCrossfade(prefs: SettingsRepository, x: Crossfade) {
    when (x) {
        Crossfade.OFF -> {}
        Crossfade.AUTO -> { prefs.setMixAuto(true); prefs.setMixAutomix(false) }
        Crossfade.FIXED -> { prefs.setMixAuto(false); prefs.setMixAutomix(false) }
        Crossfade.AUTOMIX -> { prefs.setMixAuto(true); prefs.setMixAutomix(true) }
    }
    prefs.setMix(x != Crossfade.OFF)
}

/** Which rows a small queue shows after the playing song: true is a song you added (the phone's addToQueueRows). */
internal fun addToQueueRows(choice: AddToQueue): List<Boolean> = when (choice) {
    AddToQueue.AT_THE_END -> listOf(false, false, false, true, true)
    AddToQueue.NEXT_IN_ORDER -> listOf(true, true, false, false, false)
}

/** A small queue (the phone's AddToQueueSample and TapSongSample): the playing song, then rows in accent (true) or gray. */
@Composable
internal fun QueueSample(rows: List<Boolean>) {
    val now = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    val yours = MaterialTheme.colorScheme.primary
    val list = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    Canvas(Modifier.fillMaxWidth().height(44.dp)) {
        val all = listOf<Boolean?>(null) + rows
        val gap = 2.dp.toPx()
        val h = (size.height - gap * (all.size - 1)) / all.size
        all.forEachIndexed { i, mine ->
            val color = when (mine) { null -> now; true -> yours; false -> list }
            val w = if (mine == null) size.width * 0.55f else size.width * (if (i % 2 == 0) 0.8f else 0.68f)
            drawRoundRect(color, Offset(0f, i * (h + gap)), Size(w, h), CornerRadius(h / 2))
        }
    }
}
