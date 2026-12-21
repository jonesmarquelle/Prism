package com.prism.music.playback

// Desktop stand-in for the phone's MixEngine (playback/Mix.kt), which drives two ExoPlayers and so stays on the phone.
// The desktop's crossfade is its own (desktop.player.mix, on the two decks of one mixer); the shared Mix files name a
// few of MixEngine's rules, which are here word for word (MixRulesTest pins them to the phone's).
object MixEngine {
    /** Automix's moves kept as heard. */
    const val RECENT_MOVES = 16

    /** A move as diagnostics name it: "bass swap", "filter out", "echo out", "blend", "cut". */
    fun moveName(m: Move): String = m.name.lowercase().replace('_', ' ')

    /**
     * Auto crossfade's length for [ending] running into [next] (their scans; null or [Tempo.edgesUnknown] when not
     * known yet). A song that fades out is crossfaded over its fade (so it's heard dying away under the next one,
     * not cut off); an abrupt ending runs into a quiet intro over that intro; two hard edges just touch briefly.
     */
    fun autoLengthMs(ending: Tempo?, next: Tempo?): Long {
        val fade = ending?.fadeOutMs?.takeIf { it >= 0 } ?: return AUTO_UNKNOWN_MS
        val intro = next?.quietIntroMs?.takeIf { it >= 0 } ?: 0L
        return when {
            fade >= AUTO_SHORT_MS -> fade
            intro >= AUTO_SHORT_MS -> minOf(intro, AUTO_INTRO_MAX_MS)
            else -> AUTO_SHORT_MS
        }.coerceIn(AUTO_SHORT_MS, AUTO_MAX_MS)
    }

    /**
     * #432: whether a blend refused [atMs] into its song, with [wasNext] up next, is still refused at [positionMs] with
     * [next] up next. Not once the song has been taken back, nor once another song is next.
     */
    fun stillRefused(atMs: Long, wasNext: String?, positionMs: Long, next: String?): Boolean =
        next == wasNext && positionMs >= atMs - WENT_BACK_SLACK_MS

    /**
     * How long the phone's two players cross over the ending song, [d] ms apart (the skip-blend's hand-over shares its
     * figures). The desktop's two decks share one clock, so it never crosses over; kept for the shared rules' tests.
     */
    fun handoverMsFor(d: Long): Long = when {
        kotlin.math.abs(d) <= QUICK_HANDOVER_WITHIN_MS -> QUICK_HANDOVER_MS
        kotlin.math.abs(d) <= IN_STEP_DOUBLING_MS -> HANDOVER_MS
        else -> LONG_HANDOVER_MS
    }

    /** In step for the quickest cross-over ([SkipFadeRules.IN_STEP_MS] too). */
    const val QUICK_HANDOVER_WITHIN_MS = 10L
    const val QUICK_HANDOVER_MS = 40L
    private const val IN_STEP_DOUBLING_MS = 45L
    private const val HANDOVER_MS = 120L
    private const val LONG_HANDOVER_MS = 350L

    /** How far back a reading may be from the furthest seen before it counts as the song going back. */
    const val WENT_BACK_SLACK_MS = 1_000L
    /** Auto's longest crossfade, as Spotify's slider's. (A fixed length may be longer: MAX_CROSSFADE_SECONDS, #351.) */
    const val AUTO_MAX_MS = 12_000L
    /** DJ mode: songs in keys that sit together blend at least this long. */
    const val HARMONIC_LONG_MS = 10_000L
    /** DJ mode: songs in clashing keys blend no longer than this. */
    const val HARMONIC_SHORT_MS = 3_000L
    /** Auto's shortest: two hard edges barely overlap. */
    const val AUTO_SHORT_MS = 1_500L
    /** The most of an abrupt ending that's faded over a quiet intro. */
    const val AUTO_INTRO_MAX_MS = 4_000L
    /** Auto's length while the ending song hasn't been scanned yet. */
    const val AUTO_UNKNOWN_MS = 6_000L
    /** With Automix, plans are made this far before the music's end. */
    const val AUTOMIX_AHEAD_MS = 40_000L
    /** The shortest blend worth starting late (Auto's own shortest). */
    const val LATE_MIN_MS = 1_500L
    /** A skip mid-blend: how long the ending song takes to fade out. */
    const val SKIP_FADE_MS = 150L
    /** How quickly the next song comes up when the ending song is let go. */
    const val RUSH_MS = 700L
    /** The furthest the next song's tempo is stretched to match (±6%, a DJ's usual range). */
    const val MAX_STRETCH = 0.06
    /** How long the next song takes to ease back to its own tempo after a tempo-matched blend. */
    const val SETTLE_MS = 4000L
}
