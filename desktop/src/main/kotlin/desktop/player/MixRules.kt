package desktop.player

import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.playback.FxScript
import com.prism.music.playback.MixEngine
import com.prism.music.playback.MixMoves
import com.prism.music.playback.MixSide
import com.prism.music.playback.Move
import com.prism.music.playback.MusicKey
import com.prism.music.playback.SkipFadeRules
import com.prism.music.playback.Tempo
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.ln

/**
 * Settings → Playback → Song to song, as the player reads them (the phone's MixPrefs, crossfade_curve, skip_blend).
 * The defaults are the phone's: everything off.
 */
data class MixSettings(
    /** Crossfade (`mix`). */
    val on: Boolean = false,
    /** Its length when it isn't automatic (`mix_seconds`, 1..30). */
    val seconds: Int = 6,
    /** The length worked out for each pair of songs (`mix_auto`). */
    val auto: Boolean = true,
    /** The next song at the ending one's tempo, beats lined up (`mix_beat_match`). */
    val beatMatch: Boolean = false,
    /** An album's songs never cross into each other, wherever they meet (`mix_keep_albums`). */
    val keepAlbums: Boolean = false,
    /** Automix: a DJ-style move for each pair (`mix_automix`; it implies the automatic length and beat matching). */
    val automix: Boolean = false,
    /** How the two volumes cross (`crossfade_curve`). */
    val curve: CrossfadeCurve = CrossfadeCurve.EQUAL_POWER,
    /** Next, Previous and a click in the queue blend instead of cutting (`skip_blend`), with Crossfade off too. */
    val skipBlend: Boolean = false,
    /** Performance mode: a skip fades out over 200 ms and cuts, with no second song playing. */
    val light: Boolean = false,
) {
    val automixOn: Boolean get() = on && automix

    companion object {
        fun of(s: AppSettings) = MixSettings(
            on = s.mix.on, seconds = s.mix.seconds, auto = s.mix.auto, beatMatch = s.mix.beatMatch,
            keepAlbums = s.mix.keepAlbums, automix = s.mix.automix, curve = s.sound.crossfadeCurve,
            skipBlend = s.sound.skipBlend, light = s.performanceMode,
        )
    }
}

/**
 * Why two songs weren't blended, as a listener would put it (the phone's MixWhy, #493; its sentences are the phone's).
 * On the desktop these go to the diagnostics log and the player's state ([PlayerState.mixWhy]).
 */
enum class MixWhy(val text: Int) {
    NOTHING_NEXT(R.string.mix_why_nothing_next),
    REPEAT_ONE(R.string.mix_why_repeat_one),
    SAME_SONG(R.string.mix_why_same_song),
    LIVE(R.string.mix_why_live),
    PODCAST(R.string.mix_why_podcast),
    ALBUM(R.string.mix_why_album),
    SHORT(R.string.mix_why_short),
    NEXT_SHORT(R.string.mix_why_next_short),
    TOO_LONG(R.string.mix_why_too_long),
    TOO_LATE(R.string.mix_why_too_late),
    SLOW(R.string.mix_why_slow),
    SKIPPED(R.string.mix_why_skipped),
}

/** Which songs may blend: the phone's PlaybackService.mayBlend and maySkipBlend, and its album rule. */
object MixRules {
    /**
     * The gapless album rule (the phone's blendsAcrossAlbum): two songs of one album don't cross while the album plays
     * through ([albumPlaying]), or anywhere they meet with "Keep an album's songs whole" ([keepAlbums]); a DJ set blends.
     */
    fun blendsAcrossAlbum(from: String?, to: String?, albumPlaying: Boolean, keepAlbums: Boolean, dj: Boolean): Boolean {
        val sameAlbum = from != null && from == to
        return dj || !(sameAlbum && (albumPlaying || keepAlbums))
    }

    /** "Blend when I skip" (no album rule: a skip inside an album isn't gapless listening): not live streams, not talk. */
    fun maySkipBlend(a: Song, b: Song): Boolean = !(a.isLive || b.isLive) && !(a.isEpisode || b.isEpisode)

    /** Crossfade at a song's end: as [maySkipBlend], and the album rule. */
    fun mayBlend(a: Song, b: Song, albumPlaying: Boolean, keepAlbums: Boolean, dj: Boolean = false): Boolean =
        maySkipBlend(a, b) && blendsAcrossAlbum(a.album?.id, b.album?.id, albumPlaying, keepAlbums, dj)

    /** Why [mayBlend] said no (the phone's mixWhyNot, in its order). */
    fun whyNot(a: Song, b: Song): MixWhy = when {
        a.isLive || b.isLive -> MixWhy.LIVE
        a.isEpisode || b.isEpisode -> MixWhy.PODCAST
        else -> MixWhy.ALBUM
    }
}

/**
 * A crossfade at a song's end: it starts [startMs] into the ending song, the next song comes in [inMs] into itself and
 * plays at [ratio] of its speed meanwhile (beat matching; 1 without), and they overlap for [lengthMs].
 */
data class EndPlan(
    val startMs: Long,
    val inMs: Long,
    val lengthMs: Long,
    val ratio: Float = 1f,
    val beats: Boolean = false,
    val beatMs: Double = 0.0,
    /** Automix's move ([MixMoves]), its moment as a share of the blend, and each song's effects (ending, next); null for a plain blend. */
    val move: Move? = null,
    val pivot: Float = 0.5f,
    val fx: Pair<FxScript, FxScript>? = null,
    /** A transition the listener made (Mix it yourself): its style's volumes ([com.prism.music.playback.TransitionSound]). */
    val style: com.prism.music.playback.TransitionStyle? = null,
)

/** The plain blend's plan (the phone's MixEngine.makePlan and chosenLength, without Automix or the listener's own). */
object MixPlanner {
    sealed interface Result
    data class Blend(val plan: EndPlan) : Result
    data class No(val why: MixWhy) : Result

    /**
     * The blend after a song [durMs] long into one [nextDurMs] long (null: not known), from their scans [a] and [b]
     * (null: not scanned). [harmonic]: DJ mode's key clash (0 the same … 1 a clash), null when not in play.
     */
    fun plan(durMs: Long, nextDurMs: Long?, a: Tempo?, b: Tempo?, mix: MixSettings, harmonic: Double? = null): Result {
        val dur = durMs
        val nextDur = nextDurMs?.takeIf { it > 0 } ?: Long.MAX_VALUE
        val len = minOf(chosenLength(a, b, mix, harmonic), dur / 3, nextDur / 3)
        if (len < 1000 || dur < 30_000) return No(if (dur < 30_000) MixWhy.SHORT else MixWhy.NEXT_SHORT)
        val end = (a?.lastSoundMs?.takeIf { it in dur / 2..dur } ?: dur)
        var start = end - len
        // Silence before the next song's music is skipped (up to 10 s; a quiet intro is music, and stays).
        var inMs = (b?.firstSoundMs ?: 0L).coerceIn(0, 10_000)
        var ratio = 1f
        var beats = false
        var beatMs = 0.0
        if ((mix.beatMatch || mix.automixOn) && a != null && b != null && a.steady && b.steady) {
            // Tempo compared octave-free: a 170 BPM song against an 85 BPM one already shares a beat.
            val bBpm = listOf(b.bpm, b.bpm * 2, b.bpm / 2).minBy { abs(ln(it / a.bpm)) }
            val r = a.bpm / bBpm
            if (abs(r - 1) <= MixEngine.MAX_STRETCH && b.firstBeatMs <= 4000) {
                // The blend starts on one of the ending song's beats, with the next song's first beat.
                val beat = a.periodMs
                val k = floor((start - a.outroBeatMs) / beat)
                start = (a.outroBeatMs + k * beat).toLong()
                inMs = b.firstBeatMs
                ratio = r.toFloat()
                beats = true
                beatMs = beat * r
            }
        }
        if (start < dur / 2) return No(MixWhy.TOO_LONG)
        return Blend(EndPlan(start, inMs, len, ratio, beats, beatMs))
    }

    /**
     * Automix (the phone's MixEngine.movePlan): the move [MixMoves.pick] chooses for the pair (from their scans and keys,
     * and the [recent] moves), placed on a phrase ([MixMoves.place]) with each song's effects; a move that can't be
     * placed is the blend at Automix's place; null when even that can't be placed (then the plain blend, [plan]).
     * Beat matched when the tempos allow it.
     */
    fun automix(durMs: Long, nextDurMs: Long?, a: Tempo?, b: Tempo?, keyA: MusicKey?, keyB: MusicKey?, recent: List<Move>): EndPlan? {
        val ending = MixSide(a, keyA, null, durMs)
        val coming = MixSide(b, keyB, null, nextDurMs?.takeIf { it > 0 } ?: 0L)
        val picked = MixMoves.pick(ending, coming, recent)
        var place = MixMoves.place(picked, ending, coming)
        var scripts = place?.let { MixMoves.scripts(it) }
        if (place == null && picked != Move.BLEND) {
            place = MixMoves.place(Move.BLEND, ending, coming)
            scripts = null
        }
        val pl = place ?: return null
        val beats = a != null && MixMoves.matchedRatio(a, b) != null && pl.move != Move.ECHO_OUT && pl.move != Move.CUT
        val fx = scripts?.takeIf { it.first.ramps.isNotEmpty() || it.second.ramps.isNotEmpty() }
        return EndPlan(pl.startMs, pl.inMs, pl.lengthMs, if (beats) pl.ratio else 1f, beats, if (beats) a!!.periodMs * pl.ratio else 0.0,
            move = pl.move, pivot = pl.pivot, fx = fx)
    }

    /**
     * The listener's own transition [t] between songs [durMs] and [nextDurMs] long (the phone's MixEngine.savedPlan):
     * fitted to the songs ([com.prism.music.playback.Transitions.fit]), placed and with its style's effects
     * ([com.prism.music.playback.TransitionSound]); [beatMs] the first song's beat (0: none clear). Played as made, never
     * beat matched. A length of 0 is a cut.
     */
    fun saved(t: com.prism.music.playback.Transition, durMs: Long, nextDurMs: Long?, beatMs: Double): EndPlan {
        val f = com.prism.music.playback.Transitions.fit(t, durMs, nextDurMs)
        val place = com.prism.music.playback.TransitionSound.place(t.style, f, beatMs)
        val fx = com.prism.music.playback.TransitionSound.scripts(t.style, place).takeIf { it.first.ramps.isNotEmpty() || it.second.ramps.isNotEmpty() }
        return EndPlan(f.startMs, f.inMs, f.lengthMs, pivot = place.pivot, fx = fx, style = t.style)
    }

    /** The blend's length before the songs' own lengths cap it: the listener's, or worked out for the pair; DJ mode's keys stretch or cut it. */
    fun chosenLength(a: Tempo?, b: Tempo?, mix: MixSettings, harmonic: Double?): Long {
        var chosen = if (mix.auto || mix.automixOn) MixEngine.autoLengthMs(a, b) else mix.seconds.coerceIn(1, 30) * 1000L
        harmonic?.let { clash ->
            chosen = when {
                clash <= 0.25 -> maxOf(chosen, MixEngine.HARMONIC_LONG_MS)
                clash >= 1.0 -> minOf(chosen, MixEngine.HARMONIC_SHORT_MS)
                else -> chosen
            }
        }
        return chosen
    }

    /** How long before its end a song's next one is opened, so a blend of the longest kind [mix] makes has time to start. */
    fun prepareAheadMs(mix: MixSettings): Long = when {
        !mix.on -> 0
        mix.automixOn -> MixEngine.AUTOMIX_AHEAD_MS + PREPARE_MS
        mix.auto -> MixEngine.AUTO_MAX_MS + PREPARE_MS
        else -> mix.seconds.coerceIn(1, 30) * 1000L + PREPARE_MS
    }

    /** Time to open the next song (resolve, fetch, decode its start) before its blend. */
    const val PREPARE_MS = 12_000L
}

/** How a blend's volumes go, on the decks: each sampled once into a table where it's made, not on the render thread. */
object BlendLaws {
    /** A crossfade at a song's end along the listener's [curve]. */
    fun curve(curve: CrossfadeCurve): BlendLaw = BlendLaw.table { p -> curve.gains(p) }

    /** A saved transition's volumes, as the phone plays them ([com.prism.music.playback.TransitionSound.gains]). */
    fun style(style: com.prism.music.playback.TransitionStyle, pivot: Float, curve: CrossfadeCurve): BlendLaw =
        BlendLaw.table { p -> com.prism.music.playback.TransitionSound.gains(style, p, pivot, curve) }

    /** An Automix move's volumes, as the phone's players get them ([MixMoves.fullScale]: within full scale together). */
    fun move(move: Move, pivot: Float, curve: CrossfadeCurve): BlendLaw = BlendLaw.table { p -> MixMoves.fullScale(move, p, pivot, curve) }

    /**
     * "Blend when I skip" (the phone's SkipFadeRules FADING phase): the chosen song comes up along the curve while the
     * song left stays full for [SkipFadeRules.HOLD_SHARE] of it, then goes down; the chosen song comes in at the level of
     * the one it leaves ([SkipFadeRules.matchGain], up to 12 dB down), gliding to its own by the end. Over
     * [SkipFadeRules.FADE_MS].
     */
    class Skip(curve: CrossfadeCurve) : BlendLaw {
        private val table = GainTable { p -> curve.gains(p) }
        private var match = Float.NaN
        private var lastP = 0f

        override fun gains(p: Float, outDb: Float, inDb: Float, out: FloatArray) {
            val want = SkipFadeRules.matchGain(outDb, inDb)
            match = if (match.isNaN()) want
            else SkipFadeRules.matchStep(match, want, ((p - lastP).coerceAtLeast(0f) * SkipFadeRules.FADE_MS).toLong())
            lastP = p
            out[0] = table.incoming(p) * (match + (1f - match) * p)
            out[1] = table.outgoing(SkipFadeRules.holdOut(p))
        }
    }
}
