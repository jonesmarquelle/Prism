package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.EqSettings
import com.prism.music.data.prefs.ExplicitContent
import com.prism.music.data.prefs.PlayedTap
import com.prism.music.data.prefs.TapSong
import com.prism.music.data.prefs.ShuffleButton

/**
 * The Playback and Sound & quality settings the player follows (read from [AppSettings] by [of]; tests give their own).
 * The defaults here are "everything off", so a player made without settings plays exactly as before.
 */
data class PlayerPrefs(
    /** Songs' speed (0.5..2) and pitch in semitones (-12..12): the phone's music_speed and music_pitch. */
    val speed: Float = 1f,
    val semitones: Int = 0,
    val skipSilence: Boolean = false,
    val skipSilenceEpisodes: Boolean = false,
    val normalize: Boolean = false,
    val normalizeTarget: Int = -14,
    val normalizeAlbums: Boolean = false,
    val pauseFade: Boolean = false,
    val sleepFadeSeconds: Int = 0,
    val pauseOnMute: Boolean = false,
    val addToQueue: AddToQueue = AddToQueue.AT_THE_END,
    val tapSong: TapSong = TapSong.PLAYS_THE_LIST,
    val playedTap: PlayedTap = PlayedTap.NEW_SHUFFLE,
    val queueTapSkips: Boolean = false,
    val keepShuffle: Boolean = false,
    val explicit: ExplicitContent = ExplicitContent.SHOW,
    val noRepeats: Boolean = false,
    /** "Songs instead of videos everywhere" (with "Radio: songs only"): a music video plays as its song. */
    val songsEverywhere: Boolean = false,
    /** The equalizer (the phone's `eq`: bands, preamp, bass boost, loudness; off unless switched on). */
    val eq: EqSettings = EqSettings(),
    /** Prism Spatial (`soft_spatial`) and its intensity (`soft_spatial_amount`, 0.1..1). */
    val spatial: Boolean = false,
    val spatialAmount: Float = 0.75f,
    /** Settings → Playback → Shuffle button: shuffle and Smart Shuffle, or shuffle only (`shuffle_button`). */
    val shuffleButton: ShuffleButton = ShuffleButton.SHUFFLE_AND_SMART,
    /**
     * Podcast episodes' speed (the phone's episodeSpeed: 1×, 1.25×, 1.5×, 1.75×, 2×, 0.75× from the speed button), for
     * this run only, as on the phone; given by desktop.podcasts.DesktopPodcasts.
     */
    val episodeSpeed: Float = 1f,
    /** Settings → Playback → Song to song: crossfade, Automix, "Blend when I skip" (all off unless given). */
    val mix: MixSettings = MixSettings(),
    /** DJ mode's energy curve (`dj_flow`, set in the queue). */
    val djFlow: com.prism.music.playback.DjFlow = com.prism.music.playback.DjFlow.STEADY,
) {
    /**
     * The speed and pitch [song] plays at: the picked ones for songs, the episode speed for episodes (the player's
     * speed button; no pitch shift), 1× for live streams.
     */
    fun speedOf(song: Song?): Pair<Double, Int> = when {
        song == null || song.isLive -> 1.0 to 0
        song.isEpisode -> episodeSpeed.toDouble().coerceIn(0.5, 2.0) to 0
        else -> speed.toDouble().coerceIn(0.5, 2.0) to semitones.coerceIn(-12, 12)
    }

    /** What skip silence does to [song]. */
    fun silenceOf(song: Song?): SilenceTrim.Kind =
        if (song?.isLive == true) SilenceTrim.Kind.NONE else SilenceTrim.kind(song?.isEpisode == true, skipSilence, skipSilenceEpisodes)

    val silenceOn: Boolean get() = skipSilence || skipSilenceEpisodes

    companion object {
        fun of(s: AppSettings) = PlayerPrefs(
            speed = s.sound.musicSpeed,
            semitones = s.sound.musicPitch,
            skipSilence = s.skipSilence,
            skipSilenceEpisodes = s.sound.skipSilenceEpisodes,
            normalize = s.normalize,
            normalizeTarget = s.sound.normalizeTarget,
            normalizeAlbums = s.sound.normalizeAlbums,
            pauseFade = s.sound.pauseFade,
            sleepFadeSeconds = s.sound.sleepFadeSeconds,
            pauseOnMute = s.behavior.pauseOnMute,
            addToQueue = s.behavior.addToQueue,
            tapSong = s.behavior.tapSong,
            playedTap = s.behavior.playedTap,
            queueTapSkips = s.behavior.queueTapSkips,
            keepShuffle = s.behavior.keepShuffle,
            explicit = s.behavior.explicitContent,
            noRepeats = s.behavior.autoplayNoRepeats,
            songsEverywhere = s.radioSongsOnly && s.songsEverywhere,
            eq = s.eq,
            spatial = s.spatial,
            spatialAmount = s.spatialAmount,
            shuffleButton = s.behavior.shuffleButton,
            mix = MixSettings.of(s),
            djFlow = s.djFlow,
        )
    }
}
