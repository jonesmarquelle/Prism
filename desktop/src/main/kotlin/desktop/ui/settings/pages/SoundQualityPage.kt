package desktop.ui.settings.pages

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.unit.dp
import com.prism.music.R
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.AudioQuality
import com.prism.music.data.prefs.NORMALIZE_TARGETS
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.tr
import com.prism.music.playback.EqPresets
import com.prism.music.ui.screens.settings.ChoiceRow
import com.prism.music.ui.screens.settings.LinkRow
import com.prism.music.ui.screens.settings.SliderRow
import com.prism.music.ui.screens.settings.PickCardsRow
import com.prism.music.ui.screens.settings.SwitchRow
import kotlin.math.roundToInt
import desktop.ui.settings.Group
import desktop.ui.settings.PageContext
import desktop.ui.settings.PageSpec
import desktop.ui.settings.SettingsPage
import desktop.ui.settings.SettingsPageFrame

/** Skip silence for songs and for podcast episodes as one choice (the phone's SoundChoices.TrimSilence). */
internal enum class TrimSilence(val label: String) {
    OFF(tr(R.string.off)), SONGS(tr(R.string.songs_only)), PODCASTS(tr(R.string.podcasts_only)), ALL(tr(R.string.songs_and_podcasts));

    companion object {
        fun of(s: AppSettings): TrimSilence = when {
            s.skipSilence && s.sound.skipSilenceEpisodes -> ALL
            s.skipSilence -> SONGS
            s.sound.skipSilenceEpisodes -> PODCASTS
            else -> OFF
        }

        fun set(prefs: SettingsRepository, t: TrimSilence) {
            prefs.setSkipSilence(t == SONGS || t == ALL)
            prefs.setSkipSilenceEpisodes(t == PODCASTS || t == ALL)
        }
    }
}

/** Normalize's switch and its level as one choice (the phone's Loudness): [OFF] or a level in LUFS. */
internal object Loudness {
    const val OFF = Int.MIN_VALUE
    val options: List<Int> get() = listOf(OFF) + NORMALIZE_TARGETS.map { it.first }
    fun of(s: AppSettings): Int = if (s.normalize) s.sound.normalizeTarget else OFF
    fun label(merged: Int): String =
        if (merged == OFF) tr(R.string.off) else NORMALIZE_TARGETS.firstOrNull { it.first == merged }?.second ?: "$merged LUFS"
    fun detail(merged: Int): String = if (merged == OFF) tr(R.string.as_each_song_was_mastered) else "$merged LUFS" + when (merged) {
        -14 -> tr(R.string.like_spotify_and_youtube)
        -16 -> tr(R.string.like_apple_music)
        -23 -> tr(R.string.like_tv_and_radio)
        else -> ""
    }

    /** Off leaves the stored level alone, for when it's turned back on. */
    fun set(prefs: SettingsRepository, merged: Int) {
        if (merged != OFF) prefs.setNormalizeTarget(merged)
        prefs.setNormalize(merged != OFF)
    }
}

/**
 * Settings → Sound & quality, as on the phone: Quality · Sound. One streaming quality on a computer (no Wi-Fi or mobile
 * data split). Lossless is the switch alone (no files on the phone to look for); music video quality waits for the
 * desktop's video. Prism Spatial and the Equalizer are the phone's own effects on the desktop's sound
 * (desktop.player.SoundEffects); the Equalizer, a screen of its own on the phone, opens in the page's place
 * ([EqualizerPage]).
 */
object SoundQualityPage : PageSpec {
    override val keys = listOf(
        "lossless", "lossless_local", "audio_quality", "premium_stream", "normalize", "normalize_target", "normalize_albums", "skip_silence", "skip_silence_episodes",
        "soft_spatial", "soft_spatial_amount", "eq", "video_max_height",
    )

    override fun value(s: AppSettings): String = listOfNotNull(
        if (s.lossless) tr(R.string.lossless) else tr(R.string.audio_quality_x, s.audioQuality.label),
        if (s.normalize) tr(R.string.normalized) else null,
        if (s.spatial) tr(R.string.prism_spatial) else null,
        if (s.eq.enabled) "EQ ${EqPresets.label(s.eq.preset)}" else null,
    ).joinToString(" · ")

    @Composable
    override fun Content(ctx: PageContext) {
        val s = ctx.s
        val d = ctx.d
        val prefs = ctx.prefs
        val loudness = Loudness.of(s)
        val silence = TrimSilence.of(s)
        // The Equalizer, in this page's place (the phone's own screen, opened from the Sound group).
        var equalizer by remember { mutableStateOf(false) }
        if (equalizer) {
            EqualizerPage(ctx, EqWrites(prefs::setEq, prefs::setSpatial, prefs::setSpatialAmount), ctx.actions.corrections, onBack = { equalizer = false }, presets = ctx.actions.eqPresets)
            return
        }
        SettingsPageFrame(SettingsPage.SOUND_QUALITY, ctx, keys) {
            Group(tr(R.string.quality)) {
                SwitchRow(
                    tr(R.string.lossless_playback), s.lossless, info = tr(R.string.d_override_lossless_info), changed = s.lossless != d.lossless,
                ) { prefs.setLossless(it) }
                // desktop/offline (B25): lossless files in your music folders play instead of the stream.
                if (desktop.offline.LocalOffline.current != null) SwitchRow(
                    tr(R.string.d_offline_lossless_files), s.losslessLocal, info = tr(R.string.d_offline_lossless_files_info),
                    changed = s.losslessLocal != d.losslessLocal,
                ) { prefs.setLosslessLocal(it) }
                if (!s.lossless) ChoiceRow(
                    tr(R.string.sound_streaming_quality), AudioQuality.entries, s.audioQuality, { it.label }, changed = s.audioQuality != d.audioQuality,
                ) { prefs.setAudioQuality(it) }
                if (s.isLoggedIn || ctx.actions.signedIn) SwitchRow(
                    tr(R.string.premium_quality), s.premiumStream,
                    value = if (s.premiumStream) tr(R.string.t_256_kbps_with_youtube_music_premium) else null,
                    info = tr(R.string.prism_normally_fetches_songs_without_your), changed = s.premiumStream != d.premiumStream,
                ) { prefs.setPremiumStream(it) }
                // desktop/picture (B28): the music videos' picture, at most this tall (the phone's heights).
                ChoiceRow(
                    tr(R.string.music_video_quality), listOf(480, 720, 1080, 1440), s.videoMaxHeight, { "${it}p" }, changed = s.videoMaxHeight != d.videoMaxHeight,
                ) { prefs.setVideoMaxHeight(it) }
            }
            Group(tr(R.string.sound)) {
                PickCardsRow(
                    tr(R.string.same_loudness_for_every_song), Loudness.options, loudness, { Loudness.label(it) },
                    info = tr(R.string.d_override_volume_leveling_info) + " " + tr(R.string.how_loud_normalize_volume_makes_every),
                    changed = loudness != Loudness.of(d), exampleScale = 1f,
                    onPick = { Loudness.set(prefs, it) },
                ) { LoudnessSample(it) }
                if (s.normalize) SwitchRow(
                    tr(R.string.albums_as_they_are), s.sound.normalizeAlbums, info = tr(R.string.while_an_album_plays_through_every),
                    changed = s.sound.normalizeAlbums != d.sound.normalizeAlbums,
                ) { prefs.setNormalizeAlbums(it) }
                // A software spatializer, so it works without Dolby Atmos or spatial-audio hardware.
                SwitchRow(
                    tr(R.string.prism_spatial), s.spatial, info = tr(R.string.software_spatial_audio_a_wider_stage), changed = s.spatial != d.spatial,
                ) { prefs.setSpatial(it) }
                if (s.spatial) SliderRow(
                    tr(R.string.intensity), s.spatialAmount, 0.1f..1f, { "${(it * 100).roundToInt()}%" }, changed = s.spatialAmount != d.spatialAmount,
                ) { prefs.setSpatialAmount(it) }
                LinkRow(
                    tr(R.string.equalizer), Modifier.testTag(EqualizerTags.LINK),
                    value = if (s.eq.enabled) tr(R.string.on, EqPresets.label(s.eq.preset)) else tr(R.string.off),
                    info = tr(R.string.equalizer_info), changed = s.eq.enabled,
                ) { equalizer = true }
                ChoiceRow(
                    tr(R.string.skip_silence), TrimSilence.entries, silence, { it.label },
                    info = tr(R.string.skip_silence_choice_info), changed = silence != TrimSilence.of(d),
                ) { TrimSilence.set(prefs, it) }
            }
        }
    }
}

/** A loudness choice's card: its level as a bar, and what it is like (the phone's LoudnessSample). */
@Composable
private fun LoudnessSample(level: Int) {
    val ink = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f)
    Column {
        Canvas(Modifier.fillMaxWidth().height(10.dp)) {
            val f = if (level == Loudness.OFF) 0f else ((level + 30f) / 25f).coerceIn(0.05f, 1f)
            drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
            if (f > 0f) drawRoundRect(ink, size = size.copy(width = size.width * f), cornerRadius = CornerRadius(size.height / 2))
        }
        Spacer(Modifier.height(6.dp))
        Text(Loudness.detail(level), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
