package com.prism.music.ui.screens.settings

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.AutoplayLength
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.TapSong
import com.prism.music.data.prefs.PlayedTap
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.data.prefs.ExplicitContent
import com.prism.music.data.prefs.MAX_CROSSFADE_SECONDS
import com.prism.music.data.prefs.OwnInMix
import com.prism.music.data.prefs.ShuffleButton
import com.prism.music.playback.MixRefusal
import com.prism.music.playback.MixWhy
import com.prism.music.tr
import com.prism.music.ui.screens.Crossfade
import com.prism.music.ui.screens.CrossfadeSample
import com.prism.music.ui.screens.CurveSample
import com.prism.music.ui.screens.crossfadeDetail
import com.prism.music.ui.screens.QueueEnd
import com.prism.music.ui.screens.SettingEntry
import com.prism.music.ui.screens.SettingNeeds
import com.prism.music.ui.screens.SoundChoices
import com.prism.music.ui.screens.VideoPolicy
import com.prism.music.ui.screens.pitchText
import com.prism.music.ui.screens.speedText
import com.prism.music.ui.theme.LocalAppSettings
import com.prism.music.ui.theme.LocalContainer
import kotlin.math.roundToInt

private val page = SettingsPageId.PLAYBACK

/**
 * Settings → Playback (1.8.4's map, plan §2.3), built with the kit: what plays next, the Shuffle button, crossfade
 * with its curve, speed and pitch when Prism starts, stopping and pausing with the two fades. This file is the only
 * place for the page: its composable, its lines in Settings' search ([playbackIndex]), its "Reset this page" keys
 * ([playbackLookKeys]), its line on the root ([playbackValue]) and the old group names it answers to
 * ([playbackOldGroups]).
 *
 * The choices that are one face over two stored settings (when the queue ends, music videos, crossfade) read and write
 * through [SoundChoices], as the page before 1.8.4 did: nothing stored changes. Nothing here is part of a Look, so
 * "Reset this page" puts each row back through its own setter.
 */
@Composable
fun PlaybackPage(bottomPadding: Dp, find: String? = null, showBack: Boolean = true, onSearch: (() -> Unit)? = null) {
    val c = LocalContainer.current
    val s = LocalAppSettings.current
    val prefs = c.settings
    val d = remember { AppSettings() }
    val reset = ListeningResets()
    // #493: why the last two songs didn't blend, when they didn't (until one does): a last line in Crossfade's ⓘ.
    val lastWhy = c.mixState.why.collectAsState().value

    val onOff: (Boolean) -> String = { ListeningResets.onOff(it) }
    val seconds: (Int) -> String = { ListeningResets.seconds(it) }
    val queueEnd = SoundChoices.queueEnd(s)
    val videos = SoundChoices.videoPolicy(s)
    val crossfade = SoundChoices.crossfade(s)
    val minutes: (Int) -> String = { if (it <= 0) tr(R.string.autoplay_no_length_limit) else tr(R.string.min, it) }
    val fade: (Int) -> String = { if (it < 1) tr(R.string.off) else seconds(it) }

    // What differs from how Prism comes, for the rows' dots and for Reset this page (top to bottom, as the page).
    val queueEndChanged = reset.add(tr(R.string.when_the_queue_ends), queueEnd, SoundChoices.queueEnd(d), { it.label }) { SoundChoices.setQueueEnd(prefs, it) }
    val ownInMixChanged = reset.add(tr(R.string.own_in_mix), s.behavior.ownInMix, d.behavior.ownInMix, { it.label }) { prefs.setOwnInMix(it) }
    val noRepeatsChanged = reset.add(tr(R.string.no_repeats_title), s.behavior.autoplayNoRepeats, d.behavior.autoplayNoRepeats, onOff) { prefs.setAutoplayNoRepeats(it) }
    val longestChanged = reset.add(tr(R.string.longest_song_for_autoplay), s.behavior.autoplayMaxMinutes, d.behavior.autoplayMaxMinutes, minutes) { prefs.setAutoplayMaxMinutes(it) }
    val videosChanged = reset.add(tr(R.string.music_videos_label), videos, SoundChoices.videoPolicy(d), { it.label }) { SoundChoices.setVideoPolicy(prefs, it) }
    val keepVideosChanged = reset.add(tr(R.string.keep_playing_videos), s.videoContinues, d.videoContinues, onOff) { prefs.setVideoContinues(it) }
    val explicitChanged = reset.add(tr(R.string.explicit_songs), s.behavior.explicitContent, d.behavior.explicitContent, { it.label }) { prefs.setExplicitContent(it) }
    val preferExplicitChanged = reset.add(tr(R.string.prefer_explicit_title), s.behavior.preferExplicit, d.behavior.preferExplicit, onOff) { prefs.setPreferExplicit(it) }
    val videoAsSongChanged = reset.add(tr(R.string.video_as_song_title), s.behavior.videoAsSong, d.behavior.videoAsSong, onOff) { prefs.setVideoAsSong(it) }
    val addToQueueChanged =reset.add(tr(R.string.add_to_queue_puts), s.behavior.addToQueue, d.behavior.addToQueue, { it.label }) { prefs.setAddToQueue(it) }
    val tapSongChanged = reset.add(tr(R.string.tap_song_title), s.behavior.tapSong, d.behavior.tapSong, { it.label }) { prefs.setTapSong(it) }
    val playedTapChanged = reset.add(tr(R.string.played_tap_title), s.behavior.playedTap, d.behavior.playedTap, { it.label }) { prefs.setPlayedTap(it) }
    val queueTapSkipsChanged = reset.add(tr(R.string.queue_tap_skips_title), s.behavior.queueTapSkips, d.behavior.queueTapSkips, onOff) { prefs.setQueueTapSkips(it) }
    val shuffleButtonChanged = reset.add(tr(R.string.playback_shuffle_button), s.behavior.shuffleButton, d.behavior.shuffleButton, { it.label }) { prefs.setShuffleButton(it) }
    val keepShuffleChanged = reset.add(tr(R.string.playback_keep_shuffle), s.behavior.keepShuffle, d.behavior.keepShuffle, onOff) { prefs.setKeepShuffle(it) }
    val crossfadeChanged = reset.add(tr(R.string.crossfade), crossfade, SoundChoices.crossfade(d), { it.label }) {
        // Off keeps whether the length was automatic, and whether it was Automix: put those back too.
        prefs.setMixAuto(d.mix.auto)
        prefs.setMixAutomix(d.mix.automix)
        prefs.setMix(d.mix.on)
    }
    // 1.8.8: "Hear it on the next song" in Crossfade's sheet, 12 s before the coming transition of the song playing.
    val mark = c.mixState.mark.collectAsState().value
    val playingNow = c.player.currentSong.collectAsState().value
    val hearAt = SoundChoices.hearItAt(s, mark, playingNow?.id)
    val automix = crossfade == Crossfade.AUTOMIX
    val skipBlendChanged = reset.add(tr(R.string.skip_blend), s.sound.skipBlend, d.sound.skipBlend, onOff) { prefs.setSkipBlend(it) }
    val lengthChanged = reset.add(tr(R.string.length), s.mix.seconds, d.mix.seconds, seconds) { prefs.setMixSeconds(it) }
    val beatMatchChanged = reset.add(tr(R.string.match_tempo_and_beats_dj_style), s.mix.beatMatch, d.mix.beatMatch, onOff) { prefs.setMixBeatMatch(it) }
    val keepAlbumsChanged = reset.add(tr(R.string.keep_an_album_s_songs_whole), s.mix.keepAlbums, d.mix.keepAlbums, onOff) { prefs.setMixKeepAlbums(it) }
    val curveChanged = reset.add(tr(R.string.how_they_cross), s.sound.crossfadeCurve, d.sound.crossfadeCurve, { it.label }) { prefs.setCrossfadeCurve(it) }
    // The two are stored together: either one's reset writes the pair as it will be once both are back.
    val speedAfter = d.sound.musicSpeed
    val pitchAfter = d.sound.musicPitch
    val speedChanged = reset.add(tr(R.string.speed_when_prism_starts), s.sound.musicSpeed, speedAfter, ::speedText) {
        prefs.setMusicDefaults(speedAfter, pitchAfter); c.player.setMusicSpeed(speedAfter)
    }
    val pitchChanged = reset.add(tr(R.string.pitch_when_prism_starts), s.sound.musicPitch, pitchAfter, ::pitchText) {
        prefs.setMusicDefaults(speedAfter, pitchAfter); c.player.setMusicPitch(pitchAfter)
    }
    val sleepFadeChanged = reset.add(tr(R.string.sleep_timer_fades_out), s.sound.sleepFadeSeconds, d.sound.sleepFadeSeconds, fade) { prefs.setSleepFade(it) }
    val pauseFadeChanged = reset.add(tr(R.string.fade_on_pause_and_play), s.sound.pauseFade, d.sound.pauseFade, onOff) { prefs.setPauseFade(it) }
    val stopOnSwipeChanged = reset.add(tr(R.string.stop_when_swiped_away), s.stopOnSwipeAway, d.stopOnSwipeAway, onOff) { prefs.setStopOnSwipeAway(it) }
    val pauseOnMuteChanged = reset.add(tr(R.string.pause_when_muted), s.behavior.pauseOnMute, d.behavior.pauseOnMute, onOff) { prefs.setPauseOnMute(it) }
    val pauseOnDuckChanged = reset.add(tr(R.string.playback_pause_on_duck), s.behavior.pauseOnDuck, d.behavior.pauseOnDuck, onOff) { prefs.setPauseOnDuck(it) }
    val faceDownChanged = reset.add(tr(R.string.playback_face_down_pause), s.behavior.faceDownPause, d.behavior.faceDownPause, onOff) { prefs.setFaceDownPause(it) }
    val faceDownStayChanged = reset.add(tr(R.string.playback_face_down_stay), s.behavior.faceDownStayPaused, d.behavior.faceDownStayPaused, onOff) { prefs.setFaceDownStayPaused(it) }
    val faceDownSensChanged = reset.add(tr(R.string.playback_face_down_sensitivity), s.behavior.faceDownSensitivity, d.behavior.faceDownSensitivity, { faceDownSensLabel(it) }) { prefs.setFaceDownSensitivity(it) }

    SettingsPageScaffold(page.title, bottomPadding, showBack = showBack, onSearch = onSearch, find = find, reset = reset.pageReset()) {
        group(tr(R.string.what_plays_next)) {
            // Example cards in a sheet (1.9.0, B1), not chips: its four names don't fit one capsule on a 360 dp phone.
            PickCardsRow(
                tr(R.string.when_the_queue_ends), QueueEnd.entries, queueEnd, { it.label },
                info = tr(R.string.when_the_queue_ends_info), changed = queueEndChanged, exampleScale = 1f,
                onPick = { SoundChoices.setQueueEnd(prefs, it) },
            ) { QueueEndSample(it) }
            // #461 (1.8.8.5): with Both, fewer of your own songs if you like. Some as Prism comes.
            if (queueEnd == QueueEnd.MIXED) ChoiceRow(
                tr(R.string.own_in_mix), OwnInMix.entries, s.behavior.ownInMix, { it.label },
                info = tr(R.string.own_in_mix_info), changed = ownInMixChanged,
            ) { prefs.setOwnInMix(it) }
            // #159: off, what's left out is what's in the queue and what was heard in the last hours.
            SwitchRow(tr(R.string.no_repeats_title), s.behavior.autoplayNoRepeats, info = tr(R.string.no_repeats_info), changed = noRepeatsChanged) { prefs.setAutoplayNoRepeats(it) }
            // #299: long mixes and compilations stay out of Autoplay.
            if (s.autoplay) SliderRow(
                tr(R.string.longest_song_for_autoplay), s.behavior.autoplayMaxMinutes.toFloat(), 0f..AutoplayLength.MAX_MINUTES.toFloat(),
                { minutes(it.roundToInt()) }, steps = AutoplayLength.MAX_MINUTES / AutoplayLength.STEP_MINUTES - 1,
                info = tr(R.string.longest_song_for_autoplay_info), changed = longestChanged,
            ) { prefs.setAutoplayMaxMinutes(it.roundToInt()) }
        }
        // I294 (1.8.9.6): which songs and videos play, and as what (the first group would pass the seven-row budget with it).
        group(tr(R.string.playback_songs_and_videos)) {
            ChoiceRow(
                tr(R.string.music_videos_label), VideoPolicy.entries, videos, { it.label },
                info = tr(R.string.music_videos_label_info), changed = videosChanged,
            ) { SoundChoices.setVideoPolicy(prefs, it) }
            SwitchRow(tr(R.string.keep_playing_videos), s.videoContinues, info = tr(R.string.after_a_video_the_next_song), changed = keepVideosChanged) { prefs.setVideoContinues(it) }
            // I296 (#810): a video tapped in search or Home opens as its song, without its picture, when YouTube Music has the song.
            SwitchRow(tr(R.string.video_as_song_title), s.behavior.videoAsSong, info = tr(R.string.video_as_song_info), changed = videoAsSongChanged) { prefs.setVideoAsSong(it) }
            // #216 (1.8.1): explicit songs as before, never played, or not shown either.
            ChoiceRow(
                tr(R.string.explicit_songs), ExplicitContent.entries, s.behavior.explicitContent, { it.label },
                info = tr(R.string.explicit_songs_info), changed = explicitChanged,
            ) { prefs.setExplicitContent(it) }
            // I294 (#810): at play time, a clean song plays as its explicit copy; never with Skip or Hide, never offline.
            SwitchRow(tr(R.string.prefer_explicit_title), s.behavior.preferExplicit, info = tr(R.string.prefer_explicit_info), changed = preferExplicitChanged) { prefs.setPreferExplicit(it) }
        }
        // D57, #416 (1.8.4); Q1, Q2 (1.8.8.5): what the listener's own taps and adds do to the queue.
        group(tr(R.string.playback_queue_and_shuffle)) {
            // Q1 (1.8.8.5): two example cards, each a small queue: the playing song, then yours and the list's in order.
            PickCardsRow(
                tr(R.string.add_to_queue_puts), AddToQueue.entries, s.behavior.addToQueue, { it.label },
                modifier = com.prism.music.ui.tour.TourAnchor.ADD_TO_QUEUE.mark,
                info = tr(R.string.add_to_queue_puts_info), changed = addToQueueChanged, exampleScale = 1f,
                onPick = { prefs.setAddToQueue(it) },
            ) { AddToQueueSample(it) }
            // Q2 (1.8.8.5, #453): a song tapped in a list plays the list from it, or plays now with the queue kept.
            PickCardsRow(
                tr(R.string.tap_song_title), TapSong.entries, s.behavior.tapSong, { it.label },
                info = tr(R.string.tap_song_info), changed = tapSongChanged, exampleScale = 1f,
                onPick = { prefs.setTapSong(it) },
            ) { TapSongSample(it) }
            // I96 (1.8.9, #668 #671): shuffled, a tap on a song already played.
            PickCardsRow(
                tr(R.string.played_tap_title), PlayedTap.entries, s.behavior.playedTap, { it.label },
                info = tr(R.string.played_tap_info), changed = playedTapChanged, exampleScale = 1f,
                onPick = { prefs.setPlayedTap(it) },
            ) { PlayedTapSample(it) }
            // I231 (1.8.9.5, #767): shuffled, a tap down "Next from" skips the songs above it.
            SwitchRow(tr(R.string.queue_tap_skips_title), s.behavior.queueTapSkips, info = tr(R.string.queue_tap_skips_info), changed = queueTapSkipsChanged) { prefs.setQueueTapSkips(it) }
            ChoiceRow(
                tr(R.string.playback_shuffle_button), ShuffleButton.entries, s.behavior.shuffleButton, { it.label },
                info = tr(R.string.playback_shuffle_button_info), changed = shuffleButtonChanged,
            ) { prefs.setShuffleButton(it) }
            SwitchRow(tr(R.string.playback_keep_shuffle), s.behavior.keepShuffle, info = tr(R.string.playback_keep_shuffle_info), changed = keepShuffleChanged) { prefs.setKeepShuffle(it) }
        }
        // Not "Crossfade": that is its first row's name (§2.7). 1.9.0 (B4): "Transitions", with the pause/play fade too.
        group(tr(R.string.playback_transitions)) {
            // 1.8.8: four choices with Automix, so example cards in a sheet (each draws the two volumes over the change).
            PickCardsRow(
                tr(R.string.crossfade), Crossfade.entries, crossfade, { it.label },
                modifier = com.prism.music.ui.tour.TourAnchor.CROSSFADE.mark,
                info = crossfadeInfo(lastWhy), changed = crossfadeChanged, exampleScale = 1f,
                // Only with something playing and a crossfade chosen; greyed until a transition is coming.
                footer = if (crossfade == Crossfade.OFF || playingNow == null) null else ({
                    HearItButton(hearAt) { at ->
                        c.player.seekTo(at)
                        if (!c.player.isPlaying.value) c.player.togglePlay()
                    }
                }),
                onPick = { SoundChoices.setCrossfade(prefs, it) },
            ) { x ->
                Column {
                    CrossfadeSample(x)
                    Spacer(Modifier.height(4.dp))
                    Text(crossfadeDetail(x), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // 1.8.8 (#481): Next, Previous and a tap in the queue blend instead of cutting, with Crossfade off too.
            SwitchRow(tr(R.string.skip_blend), s.sound.skipBlend, info = tr(R.string.skip_blend_info), changed = skipBlendChanged) { prefs.setSkipBlend(it) }
            // #351: up to 30 s (a song's blend is still at most a third of it: MixEngine.makePlan).
            // Hidden with Automatic and with Automix alike (both work the length out for each pair of songs).
            if (s.mix.on && !s.mix.auto && !automix) SliderRow(
                tr(R.string.length), s.mix.seconds.toFloat(), 1f..MAX_CROSSFADE_SECONDS.toFloat(), { seconds(it.roundToInt()) },
                steps = MAX_CROSSFADE_SECONDS - 2, changed = lengthChanged,
            ) { prefs.setMixSeconds(it.roundToInt()) }
            if (s.mix.on) {
                // With Automix it matches the beats itself: greyed and shown on, the stored choice kept for the others.
                SwitchRow(
                    tr(R.string.match_tempo_and_beats_dj_style), s.mix.beatMatch || automix, value = if (automix) tr(R.string.automix_does_this) else null,
                    info = tr(R.string.the_next_song_plays_at_the), changed = beatMatchChanged, enabled = !automix,
                ) { prefs.setMixBeatMatch(it) }
                // #247: an album played as an album never blended; this keeps its songs whole anywhere they meet.
                SwitchRow(tr(R.string.keep_an_album_s_songs_whole), s.mix.keepAlbums, info = tr(R.string.an_album_playing_through_never_blends), changed = keepAlbumsChanged) { prefs.setMixKeepAlbums(it) }
            }
            // Each card draws the two volumes over the blend (1.7.8, A1), with what the curve does under it.
            PickCardsRow(
                tr(R.string.how_they_cross), CrossfadeCurve.entries, s.sound.crossfadeCurve, { it.label },
                info = tr(R.string.how_the_ending_song_goes_down), changed = curveChanged, exampleScale = 1f,
                onPick = { prefs.setCrossfadeCurve(it) },
            ) { curve ->
                Column {
                    CurveSample(curve)
                    Spacer(Modifier.height(4.dp))
                    Text(curve.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            SwitchRow(tr(R.string.fade_on_pause_and_play), s.sound.pauseFade, info = tr(R.string.pausing_fades_the_sound_out_over), changed = pauseFadeChanged) { prefs.setPauseFade(it) }
        }
        // One group for the two sliders and the stopping rows (I294: the page was at six groups).
        group(tr(R.string.speed_pitch_and_fades)) {
            SliderRow(
                tr(R.string.speed_when_prism_starts), s.sound.musicSpeed, 0.5f..2f, { speedText(it) }, steps = 29,
                info = tr(R.string.songs_start_at_this_speed_each), changed = speedChanged,
            ) { prefs.setMusicDefaults(it, s.sound.musicPitch); c.player.setMusicSpeed(it) }
            SliderRow(
                tr(R.string.pitch_when_prism_starts), s.sound.musicPitch.toFloat(), -12f..12f, { pitchText(it.roundToInt()) }, steps = 23,
                info = tr(R.string.moves_every_song_up_or_down), changed = pitchChanged,
            ) { prefs.setMusicDefaults(s.sound.musicSpeed, it.roundToInt()); c.player.setMusicPitch(it.roundToInt()) }
            SliderRow(
                tr(R.string.sleep_timer_fades_out), s.sound.sleepFadeSeconds.toFloat(), 0f..60f, { fade(it.roundToInt()) }, steps = 11,
                info = tr(R.string.the_music_fades_out_over_the), changed = sleepFadeChanged,
            ) { prefs.setSleepFade(it.roundToInt()) }
            SwitchRow(tr(R.string.stop_when_swiped_away), s.stopOnSwipeAway, info = tr(R.string.swiping_prism_out_of_recent_apps), changed = stopOnSwipeChanged) { prefs.setStopOnSwipeAway(it) }
            SwitchRow(tr(R.string.pause_when_muted), s.behavior.pauseOnMute, info = tr(R.string.only_the_phone_s_media_volume), changed = pauseOnMuteChanged) { prefs.setPauseOnMute(it) }
            // I41 (1.8.9.5, #627): pause instead of lowering volume when navigation speaks (playback/PauseOnDuckFocus.kt).
            SwitchRow(tr(R.string.playback_pause_on_duck), s.behavior.pauseOnDuck, info = tr(R.string.playback_pause_on_duck_info), changed = pauseOnDuckChanged) { prefs.setPauseOnDuck(it) }
        }
        // A group of its own (I287, 1.8.9.6): with its two rows the stopping group would pass the page's seven-row budget.
        group(tr(R.string.playback_face_down_group)) {
            // 1.8.5: the accelerometer, only while this is on and music plays (playback/FaceDown.kt).
            SwitchRow(tr(R.string.playback_face_down_pause), s.behavior.faceDownPause, info = tr(R.string.playback_face_down_pause_info), changed = faceDownChanged) { prefs.setFaceDownPause(it) }
            // I287 (1.8.9.6): only while the switch above is on.
            if (s.behavior.faceDownPause) {
                SwitchRow(tr(R.string.playback_face_down_stay), s.behavior.faceDownStayPaused, info = tr(R.string.playback_face_down_stay_info), changed = faceDownStayChanged) { prefs.setFaceDownStayPaused(it) }
                ChoiceRow(
                    tr(R.string.playback_face_down_sensitivity), listOf(0, 1, 2), s.behavior.faceDownSensitivity, { faceDownSensLabel(it) },
                    info = tr(R.string.playback_face_down_sensitivity_info), changed = faceDownSensChanged,
                ) { prefs.setFaceDownSensitivity(it) }
            }
        }
    }
}

/**
 * The Crossfade row's ⓘ: what the four choices do (Automix's in a paragraph of its own, 1.8.8), and (#493) a last line
 * "Last time: …" when the last blend didn't happen.
 */
fun crossfadeInfo(last: MixRefusal?): String {
    // I208: where the per-song transition editor is, behind the ⓘ (settings show no visible notes).
    val base = tr(R.string.crossfade_choice_info) + "\n\n" + tr(R.string.automix_info) + "\n\n" + tr(R.string.crossfade_transition_editor_hint)
    return if (last == null) base else base + "\n\n" + mixWhyLine(last.why)
}

/** Tags for tests. */
object PlaybackTags {
    /** Crossfade sheet's "Hear it on the next song". */
    const val HEAR_IT = "playback:hearit"
}

/**
 * "Hear it on the next song" (1.8.8, plan-mix §3.2), under Crossfade's cards: jumps the song playing to [at] (12 s before
 * its coming transition) and plays, so the choice can be judged by ear. Greyed, with a line saying so, while nothing is
 * coming ([at] null: the last song of the queue, a refused pair, or the transition not known yet).
 */
@Composable
internal fun HearItButton(at: Long?, onHear: (Long) -> Unit) {
    Spacer(Modifier.height(6.dp))
    Box(Modifier.testTag(PlaybackTags.HEAR_IT)) {
        LinkRow(
            tr(R.string.hear_it_on_the_next_song),
            value = if (at == null) tr(R.string.hear_it_on_the_next_song_none) else null,
            action = true, enabled = at != null,
        ) { at?.let(onHear) }
    }
}

/** "Last time: One of the two is a music video." (Crossfade's ⓘ and the DJ chip's in the queue.) */
fun mixWhyLine(why: MixWhy): String = tr(R.string.mix_why_last, tr(why.text))

/**
 * What "Reset this page" lists and puts back on Playback and on Sound & quality. Their settings aren't part of a Look
 * (so not in the pages' look keys): each row adds itself with [add], which also says whether it differs from how Prism
 * comes (the row's dot).
 */
internal class ListeningResets {
    private val lines = ArrayList<String>()
    private val undo = ArrayList<() -> Unit>()

    /**
     * A row of the page: its [title], the value [now] and Prism's [default] ([words] says either). Returns whether they
     * differ; if so, the reset lists it (unless [listed] is false: a second stored value behind a row already listed)
     * and [put] is called with the default.
     */
    fun <T> add(title: String, now: T, default: T, words: (T) -> String, put: (T) -> Unit): Boolean {
        if (now == default) return false
        lines += resetLine(title, words(now), words(default))
        undo += { put(default) }
        return true
    }

    fun pageReset() = PageReset(lines.toList()) { undo.toList().forEach { it() } }

    companion object {
        /** "On" / "Off", for a switch's line. */
        fun onOff(on: Boolean): String = if (on) tr(R.string.on_2) else tr(R.string.off)

        /** "6 s". */
        fun seconds(n: Int): String = "$n s"
    }
}

/** Face-down sensitivity 0..2 as Low / Medium / High. */
internal fun faceDownSensLabel(v: Int): String = tr(when (v) { 0 -> R.string.low; 2 -> R.string.high; else -> R.string.medium })

/** The root's line for Playback: the crossfade, and "No repeats" when it's on ("Crossfade 6 s · No repeats this session"). */
fun playbackValue(s: AppSettings, dark: Boolean): String = listOfNotNull(
    when {
        !s.mix.on -> tr(R.string.root_crossfade_off)
        s.mix.automix -> tr(R.string.automix)
        s.mix.auto -> tr(R.string.crossfade)
        else -> tr(R.string.root_crossfade_seconds, s.mix.seconds)
    },
    if (s.behavior.autoplayNoRepeats) tr(R.string.no_repeats_title) else null,
).joinToString(" · ")

/** The look settings "Reset this page" puts back: none (what plays and how isn't part of a look; the page resets its rows itself). */
val playbackLookKeys: List<String> = emptyList()

/**
 * Old group titles → this page's groups: "Crossfade" and "How they cross" (a fold of its own before 1.8.4) are the
 * group around the Crossfade row, and "Speed, pitch and fades" is where the two sliders are (the fades went to
 * Stopping and pausing; search opens them there).
 */
val playbackOldGroups: Map<String, String> by lazy {
    mapOf(
        tr(R.string.crossfade) to tr(R.string.playback_transitions),
        tr(R.string.how_they_cross) to tr(R.string.playback_transitions),
        tr(R.string.playback_song_to_song) to tr(R.string.playback_transitions),
        tr(R.string.speed_pitch_and_fades) to tr(R.string.speed_pitch_and_fades),
        tr(R.string.playback_speed_and_pitch) to tr(R.string.speed_pitch_and_fades),
        tr(R.string.stopping_and_pausing) to tr(R.string.speed_pitch_and_fades),
    )
}

/** The page's lines in Settings' search (each names the group it is drawn in). */
val playbackIndex: List<SettingEntry> by lazy {
    val next = tr(R.string.what_plays_next)
    val shuffle = tr(R.string.playback_queue_and_shuffle)
    val between = tr(R.string.playback_transitions)
    val songsVideos = tr(R.string.playback_songs_and_videos)
    val speed = tr(R.string.speed_pitch_and_fades)
    val stopping = speed
    val faceDownGroup = tr(R.string.playback_face_down_group)
    with(SettingNeeds) {
        listOf(
            // 1.8.0 (#210): merged choices; the old titles stay as search words.
            SettingEntry(page, next, next),
            SettingEntry(page, next, tr(R.string.when_the_queue_ends), tr(R.string.radio_continue_similar) + " " + tr(R.string.autoplay) + " " + tr(R.string.autoplay_from) + " " + tr(R.string.radio_your_music_prism_radio_youtube)),
            // #461 (1.8.8.5).
            SettingEntry(page, next, tr(R.string.own_in_mix), tr(R.string.own_in_mix_keywords) + " " + tr(R.string.own_in_mix_little),
                needs = com.prism.music.ui.screens.Needs(tr(R.string.own_in_mix_needs)) { com.prism.music.ui.screens.SoundChoices.queueEnd(it) == QueueEnd.MIXED }),
            SettingEntry(page, next, tr(R.string.no_repeats_title), tr(R.string.no_repeats_detail)),
            SettingEntry(page, next, tr(R.string.longest_song_for_autoplay), tr(R.string.longest_song_for_autoplay_keywords), needs = turnOn(tr(R.string.autoplay)) { it.autoplay }),
            SettingEntry(page, songsVideos, tr(R.string.music_videos_label), tr(R.string.music_videos_audio) + " " + tr(R.string.songs_not_videos) + " " + tr(R.string.songs_not_videos_everywhere)),
            SettingEntry(page, songsVideos, tr(R.string.keep_playing_videos), tr(R.string.music_video_2)),
            // 1.8.9.6: I296.
            SettingEntry(page, songsVideos, tr(R.string.video_as_song_title), tr(R.string.video_as_song_keywords)),
            SettingEntry(page, songsVideos, songsVideos),
            SettingEntry(page, songsVideos, tr(R.string.explicit_songs), tr(R.string.explicit_songs_keywords)),
            // 1.8.9.6: I294.
            SettingEntry(page, songsVideos, tr(R.string.prefer_explicit_title), tr(R.string.prefer_explicit_keywords)),
            // 1.8.8.5: Q1, Q2.
            SettingEntry(page, shuffle, tr(R.string.add_to_queue_puts), tr(R.string.add_to_queue_keywords) + " " + tr(R.string.add_to_queue_at_the_end) + " " + tr(R.string.add_to_queue_next_in_order)),
            SettingEntry(page, shuffle, tr(R.string.tap_song_title), tr(R.string.tap_song_keywords) + " " + tr(R.string.tap_song_plays_the_list) + " " + tr(R.string.tap_song_keeps_the_queue)),
            // 1.8.9: I96.
            SettingEntry(page, shuffle, tr(R.string.played_tap_title), tr(R.string.played_tap_keywords) + " " + tr(R.string.played_tap_new_shuffle) + " " + tr(R.string.played_tap_keep_order)),
            // 1.8.9.5: I231.
            SettingEntry(page, shuffle, tr(R.string.queue_tap_skips_title), tr(R.string.queue_tap_skips_keywords)),
            // 1.8.4: D57, #416.
            SettingEntry(page, shuffle, tr(R.string.playback_shuffle_button), tr(R.string.playback_shuffle_keywords) + " " + tr(R.string.shuffle_button_both) + " " + tr(R.string.shuffle_button_only)),
            SettingEntry(page, shuffle, tr(R.string.playback_keep_shuffle), tr(R.string.playback_shuffle_keywords)),
            SettingEntry(page, between, tr(R.string.crossfade), tr(R.string.mix_blend_transition_fade) + " " + tr(R.string.crossfade_songs) + " " + tr(R.string.automatic_length) + " " + tr(R.string.automix_keywords)),
            // 1.8.8: in Crossfade's sheet, under the cards.
            SettingEntry(page, between, tr(R.string.hear_it_on_the_next_song), tr(R.string.automix_keywords), needs = crossfade),
            SettingEntry(page, between, tr(R.string.skip_blend), tr(R.string.skip_blend_keywords)),
            SettingEntry(page, between, tr(R.string.length), needs = manualLength),
            SettingEntry(page, between, tr(R.string.match_tempo_and_beats_dj_style), tr(R.string.bpm_beatmatch), needs = crossfade),
            SettingEntry(page, between, tr(R.string.keep_an_album_s_songs_whole), tr(R.string.keep_albums_keywords), needs = crossfade),
            SettingEntry(page, between, tr(R.string.how_they_cross), tr(R.string.curve_equal_power_linear_s_curve)),
            SettingEntry(page, between, tr(R.string.fade_on_pause_and_play), tr(R.string.pause_fade_gentle_soft)),
            SettingEntry(page, speed, speed),
            SettingEntry(page, speed, tr(R.string.speed_when_prism_starts), tr(R.string.playback_speed_default_tempo_faster_slower)),
            SettingEntry(page, speed, tr(R.string.pitch_when_prism_starts), tr(R.string.key_semitones_transpose_higher_lower_slowed)),
            SettingEntry(page, stopping, tr(R.string.sleep_timer_fades_out), tr(R.string.sleep_fade_out_bedtime)),
            SettingEntry(page, stopping, tr(R.string.stop_when_swiped_away), tr(R.string.recents_background)),
            SettingEntry(page, stopping, tr(R.string.pause_when_muted), tr(R.string.volume_zero_mute_pause_resume)),
            SettingEntry(page, stopping, tr(R.string.playback_pause_on_duck), tr(R.string.playback_pause_on_duck_keywords)),
            SettingEntry(page, faceDownGroup, faceDownGroup),
            SettingEntry(page, faceDownGroup, tr(R.string.playback_face_down_pause), tr(R.string.playback_face_down_keywords)),
            SettingEntry(page, faceDownGroup, tr(R.string.playback_face_down_stay), tr(R.string.playback_face_down_stay_keywords), needs = SettingNeeds.turnOn(tr(R.string.playback_face_down_pause)) { it.behavior.faceDownPause }),
            SettingEntry(page, faceDownGroup, tr(R.string.playback_face_down_sensitivity), tr(R.string.playback_face_down_sensitivity_keywords), needs = SettingNeeds.turnOn(tr(R.string.playback_face_down_pause)) { it.behavior.faceDownPause }),
        )
    }
}

/** Which rows a small queue shows for [choice], top to bottom after the playing song: true is a song you added. */
internal fun addToQueueRows(choice: AddToQueue): List<Boolean> = when (choice) {
    AddToQueue.AT_THE_END -> listOf(false, false, false, true, true)
    AddToQueue.NEXT_IN_ORDER -> listOf(true, true, false, false, false)
}

/** Q1 (1.8.8.5): an example card's drawing: the playing song, then the songs you added (accent) among the list's. */
@Composable
internal fun AddToQueueSample(choice: AddToQueue) {
    val now = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    val yours = MaterialTheme.colorScheme.primary
    val list = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(44.dp).testTag("addToQueueSample")) {
        val rows = listOf<Boolean?>(null) + addToQueueRows(choice)
        val gap = 2.dp.toPx()
        val h = (size.height - gap * (rows.size - 1)) / rows.size
        rows.forEachIndexed { i, mine ->
            val color = when (mine) { null -> now; true -> yours; false -> list }
            val w = if (mine == null) size.width * 0.55f else size.width * (if (i % 2 == 0) 0.8f else 0.68f)
            drawRoundRect(color, androidx.compose.ui.geometry.Offset(0f, i * (h + gap)), androidx.compose.ui.geometry.Size(w, h), androidx.compose.ui.geometry.CornerRadius(h / 2))
        }
    }
}

/** An example card's drawing, as [AddToQueueSample]'s: the tapped song playing, then the list's songs or your queue. */
@Composable
internal fun TapSongSample(choice: TapSong) {
    val now = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    val after = when (choice) {
        TapSong.PLAYS_THE_LIST -> MaterialTheme.colorScheme.primary
        TapSong.KEEPS_THE_QUEUE -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
    }
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(44.dp).testTag("tapSongSample")) {
        val rows = 6
        val gap = 2.dp.toPx()
        val h = (size.height - gap * (rows - 1)) / rows
        repeat(rows) { i ->
            val w = if (i == 0) size.width * 0.55f else size.width * (if (i % 2 == 0) 0.8f else 0.68f)
            drawRoundRect(if (i == 0) now else after, androidx.compose.ui.geometry.Offset(0f, i * (h + gap)), androidx.compose.ui.geometry.Size(w, h), androidx.compose.ui.geometry.CornerRadius(h / 2))
        }
    }
}
