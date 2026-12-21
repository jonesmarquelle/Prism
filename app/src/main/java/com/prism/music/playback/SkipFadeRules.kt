package com.prism.music.playback

import com.prism.music.data.prefs.CrossfadeCurve
import kotlin.math.abs
import kotlin.math.pow

/** How a skip asked for its song (1.8.8, "Blend when I skip"): Next, Previous (or the song before), or a place in the queue. */
enum class SkipKind { NEXT, PREVIOUS, JUMP }

/** What [SkipFadeRules.choose] says to do with a skip. */
enum class SkipChoice {
    /** As today: the main player moves at once. */
    PLAIN,
    /** A skip-blend is under way: it ends, and this skip is a plain cut to its song (skips don't stack). */
    CUT,
    /**
     * An end-of-song blend is being heard: this skip is today's (plan-mix §2.3.6), and the engine's own skip fade takes the
     * blend down over a moment, as with the switch off.
     */
    STOP_MIX_THEN_PLAIN,
    /** Performance mode or battery saver: the song fades out over [SkipFadeRules.FADE_OUT_MS], then the cut. No second player. */
    FADE_OUT,
    /** Fade first, catch up after (plan-mix §2.3, §2.3a). */
    BLEND,
}

/** What a skip is asked under: each a reason for [SkipFadeRules.choose]. */
data class SkipAsk(
    /** "Blend when I skip" is on. */
    val on: Boolean,
    /** A skip-blend (or a skip's short fade-out) is under way. */
    val underWay: Boolean = false,
    /** An end-of-song blend is being heard (MixEngine blending or settling). */
    val mixHeard: Boolean = false,
    /** The music is playing (not paused, not loading). */
    val playing: Boolean = true,
    /** The skip lands on the song playing (Previous starting it over, a tap on it): nothing to blend. */
    val sameSong: Boolean = false,
    /** May these two blend at all: no casting, Listen together, Sing, video mode, live or podcasts. (An album may.) */
    val allowed: Boolean = true,
    /** Performance mode or battery saver: no second player. */
    val light: Boolean = false,
)

/** One look at the two players: what [SkipFadeRules.step] goes by. Positions in the songs' own ms. */
data class SkipNow(
    val now: Long,
    /** The main player is playing (not paused, not loading). */
    val mainPlaying: Boolean,
    /** The main player wants to play (it isn't paused): the head follows it. */
    val mainWants: Boolean,
    val mainIndex: Int,
    val mainPos: Long,
    /** The second player (the head, on the chosen song) is playing. */
    val headPlaying: Boolean = false,
    val headPos: Long = 0L,
    /** The head stopped with an error (or there is none). */
    val headFailed: Boolean = false,
    /** The listener's own playback speed: positions move this fast, and the nudges are shares of it. */
    val speed: Float = 1f,
    /** 1.8.8.5: how loud each one's sound is now (dBFS, before its volume, [LevelMeter]); NaN when not known. */
    val mainDb: Float = Float.NaN,
    val headDb: Float = Float.NaN,
    /** C14 (1.8.9.5 check): each one's loudest sample lately (linear, before its volume, [LevelMeter.peak]); NaN when not known. */
    val mainPeak: Float = Float.NaN,
    val headPeak: Float = Float.NaN,
)

/** What to do now; null and false fields leave things as they are. */
class SkipStep {
    /** The chosen song's place in the queue, as it was when this step was worked out. */
    var target = -1
    var mainVolume: Float? = null
    var headVolume: Float? = null
    /** The head plays (or is paused) with the main player. */
    var headPlay: Boolean? = null
    /** The move: the main player to the chosen song, at this place in it. */
    var moveMs: Long? = null
    /** A plain skip: the main player to the chosen song's start, now. */
    var plain = false
    /** A seek within the chosen song (the catch-up's last resort, when far off). */
    var seekMs: Long? = null
    /** The main player's speed as a share of the listener's (1 = theirs again). */
    var nudge: Float? = null
    /** The short fade-out is over: what waits on it (the cut, a new queue) happens now. */
    var then = false
    /** It's over: the head goes, the main player is at full volume and the listener's speed. */
    var end: SkipEnd? = null
    var waitMs = 10L
}

/** How a skip-blend went, for its one line in Share diagnostics. Times are from the press. */
data class SkipEnd(
    val how: String,
    /** Handed over in step (or faded out and cut as it should). */
    val clean: Boolean,
    /** When the chosen song began to be heard (its fade started); null when it never was. */
    val heardMs: Long?,
    /** When the main player moved to the chosen song (title, notification, history); null when it didn't by the blend. */
    val movedMs: Long?,
    /** How far apart the two were at the hand-over (ms, main ahead positive); null when not measured. */
    val offsetMs: Long?,
    val totalMs: Long,
)

/**
 * 1.8.8 "Blend when I skip" (plan-mix §2.3, with the A16 trial's §2.3a), as a pure state machine on a clock it's given, so
 * every rule is a unit test. [SkipFade] reads the players into a [SkipNow] each step and does what the [SkipStep] says.
 *
 * - LOADING: a second player (the head) loads the chosen song at its first sound; the old song plays on. 4 s at most, then
 *   a plain skip ([LOAD_LIMIT_MS]).
 * - FADING: the head comes up and (after [HOLD_SHARE] of it) the main player goes down along the listener's crossfade
 *   curve, over [FADE_MS] of music
 *   (a pause holds it). 1.8.8.5: the head comes in at the level of the song it leaves, as heard then ([matchGain]: a
 *   louder chosen song is turned down, up to [MAX_MATCH_DB]), rising to its own level by the fade's end. At its end the main player, now silent, moves to the chosen song a learned lead ahead of the head
 *   ([moveMs]): the session, history, lyrics and notification follow from here, as after any skip.
 * - CATCHING: the silent main player is measured against the head over [WINDOW_MS] windows and brought in step by playing
 *   5 to 20 % fast or slow for as long as the gap needs (never by seeks, which on the A16 took 0.24 to 1 s to restart and
 *   overshot), a seek only when over [SEEK_OVER_MS] off (1.8.9: or over [LAST_CHANCE_MS] when speed can't close it before
 *   the limit, [seekRatherThanNudge]). Leads are learned apart for warmed (or downloaded) and cold songs.
 * - HANDOVER: within [IN_STEP_MS], head → main over [HANDOVER_MS]; after [MAX_TRIES] tries, over [NEAR_HANDOVER_MS]
 *   within [NEAR_STEP_MS], over [SLOW_HANDOVER_MS] within [LAST_CHANCE_MS], else a [DIP_MS] dip. Then the head goes.
 *   (1.8.8.5: the two play the same sound a little apart while they cross, which sounds robotic for as long as it lasts:
 *   in step now means 10 ms, not 45, and the cross-over is 40 ms, not 120.)
 * - FADE_OUT: Performance mode, battery saver and a new queue: the song fades out over [FADE_OUT_MS], then the cut.
 *
 * Whatever happens, [LIMIT_MS] after the press the main player is on the chosen song at full volume and the head is gone
 * ([finishNow]); a second skip ends a run at once ([cut]); a seek by the listener finishes it on the new song.
 */
class SkipFadeRules(private val curve: () -> CrossfadeCurve = { CrossfadeCurve.EQUAL_POWER }) {
    enum class Phase { IDLE, FADE_OUT, LOADING, FADING, CATCHING, HANDOVER }

    var phase = Phase.IDLE
        private set
    /** The chosen song's place in the queue (-1 for a new queue's fade-out). */
    var target = -1
        private set
    /** The chosen song was warmed ahead of time (the next song) or is on the phone. */
    var warm = false
        private set
    /** How far in the fade is (0 … 1), for the player's cover and title. */
    var progress = 0f
        private set

    /** Under way: the main player and the head are the run's until it ends. */
    val active: Boolean get() = phase != Phase.IDLE

    /** The main player hasn't moved to the chosen song yet: a second Next counts from the chosen song, not the one heard. */
    val pending: Boolean get() = phase == Phase.LOADING || phase == Phase.FADING || (phase == Phase.FADE_OUT && target >= 0)

    /** How far ahead of the head the main player is sent at the move, in real ms (the restart it takes), warmed and cold. */
    var leadWarmMs = START_LEAD_WARM_MS
        private set
    var leadColdMs = START_LEAD_COLD_MS
        private set

    private var pressAt = 0L
    private var lastAt = 0L
    private var fadedMs = 0L
    private var heardAt = 0L
    private var movedAt = 0L
    private var settleUntil = 0L
    private var nudgeUntil = 0L
    private var handAt = 0L
    private var handMs = HANDOVER_MS
    private var handHow = ""
    private var handClean = true
    private var tries = 0
    private var seeks = 0
    private var windows = 0
    private var windowFrom = 0L
    private var mainLead = Long.MIN_VALUE
    private var headLead = Long.MIN_VALUE
    /** The lead the last move or seek was sent with (real ms), corrected by what the first window then read. */
    private var seekLeadMs = 0L
    private var lastWasMove = false
    private var lastErr: Long? = null
    private var offsetAtHand: Long? = null
    /** The head's level match (a share of full volume, 1 = none) as it glides ([matchStep]). */
    private var match = 1f
    private var lastMatchAt = 0L

    /** Starts a skip-blend to [target] at [now]. */
    fun start(now: Long, target: Int, warm: Boolean) {
        reset()
        phase = Phase.LOADING
        this.target = target
        this.warm = warm
        pressAt = now
        lastAt = now
    }

    /** Starts a short fade-out at [now]: before a cut to [target], or (-1) before a new queue. */
    fun fadeOut(now: Long, target: Int = -1) {
        reset()
        phase = Phase.FADE_OUT
        this.target = target
        pressAt = now
        lastAt = now
    }

    private fun reset() {
        phase = Phase.IDLE
        target = -1; warm = false; progress = 0f
        pressAt = 0L; lastAt = 0L; fadedMs = 0L; heardAt = 0L; movedAt = 0L; settleUntil = 0L; nudgeUntil = 0L
        handAt = 0L; handMs = HANDOVER_MS; handHow = ""; handClean = true
        tries = 0; seeks = 0; windows = 0; windowFrom = 0L; mainLead = Long.MIN_VALUE; headLead = Long.MIN_VALUE
        seekLeadMs = 0L; lastWasMove = false; lastErr = null; offsetAtHand = null
        match = 1f; lastMatchAt = 0L
    }

    /** One step at [r]. */
    fun step(r: SkipNow): SkipStep {
        val s = SkipStep()
        s.target = target
        if (phase == Phase.IDLE) { s.waitMs = 1000; return s }
        val age = r.now - pressAt
        // Whatever happened, [LIMIT_MS] after the press all is normal.
        if (age >= LIMIT_MS) return finishNow(r, "the ${LIMIT_MS / 1000.0} s limit (${phase.name.lowercase()})", s)
        when (phase) {
            Phase.IDLE -> Unit
            Phase.FADE_OUT -> {
                val x = (age.toFloat() / FADE_OUT_MS).coerceIn(0f, 1f)
                if (x >= 1f) {
                    s.then = true
                    s.mainVolume = 1f
                    return end(s, r, "faded out and cut", clean = true)
                }
                s.mainVolume = (1f - x) * (1f - x)
                s.waitMs = 10
            }
            Phase.LOADING -> {
                s.headPlay = r.mainWants
                when {
                    r.headFailed -> { s.plain = true; s.mainVolume = 1f; return end(s, r, "the chosen song didn't load: a plain skip", clean = false) }
                    age >= LOAD_LIMIT_MS -> { s.plain = true; s.mainVolume = 1f; return end(s, r, "the chosen song wasn't ready in ${LOAD_LIMIT_MS / 1000} s: a plain skip", clean = false) }
                    r.headPlaying && r.mainPlaying -> {
                        phase = Phase.FADING
                        heardAt = r.now
                        lastAt = r.now
                        fadedMs = 0L
                        match = matchGain(r.mainDb, r.headDb)
                        lastMatchAt = r.now
                        s.headVolume = 0f
                    }
                }
                s.waitMs = 5
            }
            Phase.FADING -> {
                s.headPlay = r.mainWants
                if (r.headFailed) { s.plain = true; s.mainVolume = 1f; return end(s, r, "the chosen song stopped in the fade: a plain skip", clean = false) }
                // Only music counts: a pause (or either one loading) holds the fade where it is.
                if (r.headPlaying && r.mainPlaying) fadedMs += r.now - lastAt
                lastAt = r.now
                val p = (fadedMs.toFloat() / FADE_MS).coerceIn(0f, 1f)
                progress = p
                val incoming = curve().gains(p).first
                // The song left stays full while the chosen one comes up, then goes down (the owner: it "gets too quiet too quick").
                val outgoing = curve().gains(holdOut(p)).second
                match = matchStep(match, matchGain(r.mainDb, r.headDb), r.now - lastMatchAt)
                lastMatchAt = r.now
                val head = incoming * (match + (1f - match) * p)
                // C14 (1.8.9.5 check): Android adds the two players with no limiter, so two loud masters held up together
                // went over full scale (+2.1 dBFS on Pendulum, the volumes summing to 1.6). Both come down in the same
                // balance only as far as their peaks need; songs with room to spare keep the curve as it was.
                val room = fullScale(outgoing, head, r.mainPeak, r.headPeak)
                s.headVolume = head * room
                s.mainVolume = outgoing * room
                if (p >= 1f) {
                    s.headVolume = 1f
                    s.mainVolume = 0f
                    seekLeadMs = if (warm) leadWarmMs else leadColdMs
                    s.moveMs = r.headPos + (seekLeadMs * r.speed).toLong()
                    movedAt = r.now
                    settleUntil = r.now + SETTLE_SEEK_MS
                    lastWasMove = true
                    phase = Phase.CATCHING
                }
                s.waitMs = 10
            }
            Phase.CATCHING -> {
                s.headPlay = r.mainWants
                s.mainVolume = 0f
                if (r.headFailed) { s.mainVolume = 1f; s.nudge = 1f; return end(s, r, "the head stopped while catching up: the main player brought up", clean = false) }
                if (r.mainIndex != target) { s.mainVolume = 1f; s.nudge = 1f; return end(s, r, "the main player went to another song", clean = false) }
                if (!r.mainPlaying || !r.headPlaying) {
                    // Paused (or one is loading): readings start again from scratch once both play, a speed nudge is let go.
                    if (nudgeUntil != 0L) { s.nudge = 1f; nudgeUntil = 0L }
                    windowFrom = 0L
                    settleUntil = maxOf(settleUntil, r.now + SETTLE_NUDGE_MS)
                    s.waitMs = 20
                    return s
                }
                // Near the limit, handed over however it stands (within a quarter second slowly, else a dip).
                if (age >= LIMIT_MS - FINAL_MS) {
                    val e = lastErr
                    return when {
                        e != null && abs(e) <= NEAR_STEP_MS -> handover(s, r, NEAR_HANDOVER_MS, "near step at the limit ($e ms)", e, clean = false)
                        e != null && abs(e) <= LAST_CHANCE_MS -> handover(s, r, SLOW_HANDOVER_MS, "slow hand-over near the limit ($e ms)", e, clean = false)
                        else -> handover(s, r, DIP_MS, "dip near the limit (${e ?: "?"} ms)", e, clean = false)
                    }
                }
                if (nudgeUntil != 0L) {
                    if (r.now < nudgeUntil) { s.waitMs = 5; return s }
                    s.nudge = 1f
                    nudgeUntil = 0L
                    settleUntil = r.now + SETTLE_NUDGE_MS
                    s.waitMs = 10
                    return s
                }
                if (r.now < settleUntil) { s.waitMs = 10; return s }
                val err = window(r) ?: run { s.waitMs = 5; return s }
                lastErr = err
                if (lastWasMove) {
                    // What the move (or seek) fell behind by is what the next one is sent ahead by.
                    seekLeadMs = (seekLeadMs - (err / r.speed).toLong()).coerceIn(0L, MAX_LEAD_MS)
                    if (seeks == 0) learn(seekLeadMs)
                    lastWasMove = false
                }
                when {
                    abs(err) <= IN_STEP_MS -> return handover(s, r, HANDOVER_MS, "in step", err, clean = true)
                    tries >= MAX_TRIES -> return when {
                        abs(err) <= NEAR_STEP_MS -> handover(s, r, NEAR_HANDOVER_MS, "near step ($err ms apart after $tries tries)", err, clean = true)
                        abs(err) <= LAST_CHANCE_MS -> handover(s, r, SLOW_HANDOVER_MS, "slow hand-over ($err ms apart after $tries tries)", err, clean = false)
                        else -> handover(s, r, DIP_MS, "dip ($err ms apart after $tries tries)", err, clean = false)
                    }
                    // 1.8.9: also when speed can't close the gap before the limit (the main player's restart after the
                    // move far slower than the lead: the mid emulator's output ran 1.15 s behind late in the suite). It
                    // used to nudge for 5.75 s and end in a dip at the limit; the main player is silent, so the one seek,
                    // sent ahead by the lead just learned, costs nothing heard.
                    seeks < MAX_SEEKS && (abs(err) > SEEK_OVER_MS || seekRatherThanNudge(err, r.speed, LIMIT_MS - FINAL_MS - age)) -> {
                        seeks++; tries++
                        s.seekMs = r.headPos + (seekLeadMs * r.speed).toLong()
                        lastWasMove = true
                        settleUntil = r.now + SETTLE_SEEK_MS
                    }
                    else -> {
                        tries++
                        val rate = nudgeRate(err)
                        s.nudge = if (err < 0) 1f + rate else 1f - rate
                        nudgeUntil = r.now + nudgeMs(err, rate, r.speed)
                    }
                }
                s.waitMs = 5
            }
            Phase.HANDOVER -> {
                if (r.mainIndex != target) { s.mainVolume = 1f; s.nudge = 1f; return end(s, r, "the main player went to another song", clean = false) }
                val x = ((r.now - handAt).toFloat() / handMs).coerceIn(0f, 1f)
                s.mainVolume = x
                s.headVolume = 1f - x
                if (x >= 1f) { s.mainVolume = 1f; s.nudge = 1f; return end(s, r, handHow, handClean) }
                s.waitMs = 5
            }
        }
        return s
    }

    /** A second skip while this one is under way: it ends now, the main player at full volume (the caller then cuts). */
    fun cut(r: SkipNow): SkipStep {
        val s = SkipStep()
        s.target = target
        if (!active) return s
        // A short fade-out's cut (or new queue) happens first, then the new skip.
        if (phase == Phase.FADE_OUT) s.then = true
        s.mainVolume = 1f
        s.nudge = 1f
        return end(s, r, "a second skip in ${phase.name.lowercase()}: cut to the newest", clean = false)
    }

    /**
     * Ends the run at once, on the new song: the limit, a seek by the listener, the switch turned off, casting starting.
     * Not moved yet, the main player goes to the chosen song where the head is (to its start if the head isn't playing).
     */
    fun finishNow(r: SkipNow, how: String, s: SkipStep = SkipStep()): SkipStep {
        if (!active) return s
        s.target = target
        when (phase) {
            Phase.FADE_OUT -> s.then = true
            Phase.LOADING -> s.plain = true
            Phase.FADING -> if (r.headPlaying && !r.headFailed) s.moveMs = r.headPos else s.plain = true
            else -> Unit
        }
        s.mainVolume = 1f
        s.nudge = 1f
        return end(s, r, how, clean = false)
    }

    /**
     * The listener moved in the song: finished at once on the new song. Not before the move, if it was the run's own
     * corrective seek: [SkipFade] tells those apart.
     */
    fun seeked(r: SkipNow): SkipStep = finishNow(r, "the listener seeked")

    /**
     * 1.8.8.5 check: the listener moved in the chosen song while the player showed it, before the main player had moved
     * to it (its bar shows the chosen song from the press, Q0): finished at once with the main player on the chosen song
     * at [ms], where they put it. Their seek used to go to the song being left, and the run then finished where the head
     * was (around 0:03). Nothing to do (an empty step) once the main player has moved: a seek on it is then [seeked].
     */
    fun seekedChosen(r: SkipNow, ms: Long): SkipStep {
        if (!pending) return SkipStep()
        val s = SkipStep()
        s.target = target
        s.moveMs = ms.coerceAtLeast(0L)
        s.mainVolume = 1f
        s.nudge = 1f
        return end(s, r, "the listener seeked the chosen song", clean = false)
    }

    private fun handover(s: SkipStep, r: SkipNow, ms: Long, how: String, err: Long?, clean: Boolean): SkipStep {
        // At the listener's own speed from here: the two play the same audio side by side for the cross-over.
        s.nudge = 1f
        nudgeUntil = 0L
        offsetAtHand = err
        handAt = r.now
        handMs = ms
        handHow = how
        handClean = clean
        phase = Phase.HANDOVER
        s.mainVolume = 0f
        s.headVolume = 1f
        s.waitMs = 5
        return s
    }

    private fun end(s: SkipStep, r: SkipNow, how: String, clean: Boolean): SkipStep {
        // 1.9.0 check: the head is let go right after this step; until it's gone it would sound beside the main player at
        // full volume (the hand-over's last step left it at its last share: the same song twice, in step).
        s.headVolume = 0f
        s.end = SkipEnd(
            how, clean,
            heardMs = heardAt.takeIf { it != 0L }?.let { it - pressAt },
            movedMs = movedAt.takeIf { it != 0L }?.let { it - pressAt },
            offsetMs = offsetAtHand,
            totalMs = r.now - pressAt,
        )
        reset()
        s.waitMs = 100
        return s
    }

    private fun learn(leadMs: Long) {
        if (warm) leadWarmMs = (leadWarmMs + leadMs) / 2 else leadColdMs = (leadColdMs + leadMs) / 2
    }

    /** One window of readings, each player at its freshest (a reported position can be stale, never early): main's lead over the head, or null until it's done. */
    private fun window(r: SkipNow): Long? {
        if (windowFrom == 0L) { windowFrom = r.now; mainLead = Long.MIN_VALUE; headLead = Long.MIN_VALUE }
        val moved = ((r.now - windowFrom) * r.speed).toLong()
        mainLead = maxOf(mainLead, r.mainPos - moved)
        headLead = maxOf(headLead, r.headPos - moved)
        if (r.now - windowFrom < WINDOW_MS) return null
        windowFrom = 0L
        windows++
        return mainLead - headLead
    }

    companion object {
        /** What a skip does, in this order (plan-mix §2.1, §2.3.6). */
        fun choose(a: SkipAsk): SkipChoice = when {
            a.underWay -> SkipChoice.CUT
            !a.on -> SkipChoice.PLAIN
            a.mixHeard -> SkipChoice.STOP_MIX_THEN_PLAIN
            a.sameSong || !a.playing || !a.allowed -> SkipChoice.PLAIN
            a.light -> SkipChoice.FADE_OUT
            else -> SkipChoice.BLEND
        }

        /** How much faster or slower the silent main player plays to close [err] ms: 5 % for small gaps, up to 20 %. */
        fun nudgeRate(err: Long): Float = (abs(err) / 2500f).coerceIn(MIN_NUDGE, MAX_NUDGE)

        /** For how long (real ms) a nudge of [rate] at the listener's [speed] closes [err] ms of song. */
        fun nudgeMs(err: Long, rate: Float, speed: Float): Long = (abs(err) / (rate * speed)).toLong().coerceAtLeast(1)

        /**
         * 1.8.9: [err] ms apart with [leftMs] real ms before the limit's last stretch: a nudge closing it, its settle and a
         * window of readings wouldn't end in time, but a seek's settle and window would. Then the seek. Only past
         * [LAST_CHANCE_MS]: closer than that the limit's slow hand-over sounds fine, and a seek could overshoot.
         */
        fun seekRatherThanNudge(err: Long, speed: Float, leftMs: Long): Boolean =
            abs(err) > LAST_CHANCE_MS && leftMs >= SETTLE_SEEK_MS + WINDOW_MS &&
                nudgeMs(err, nudgeRate(err), speed) + SETTLE_NUDGE_MS + WINDOW_MS > leftMs

        /**
         * The head's level match at the fade's start (a share of full volume): the song left's level over the chosen one's,
         * never louder than full, never below [MAX_MATCH_DB] down. Not known: the song left's level unknown, no match (1);
         * the chosen song's unknown yet, the lowest (it's measured within its first 0.15 s, while the fade is near silent).
         */
        fun matchGain(mainDb: Float, headDb: Float): Float {
            val floor = 10f.pow(-MAX_MATCH_DB / 20f)
            if (mainDb.isNaN()) return 1f
            if (headDb.isNaN()) return floor
            return 10f.pow((mainDb - headDb) / 20f).coerceIn(floor, 1f)
        }

        /** [from] glides toward [to] over [MATCH_GLIDE_MS] ([dtMs] since the last step): the match follows the music slowly. */
        fun matchStep(from: Float, to: Float, dtMs: Long): Float =
            from + (to - from) * (dtMs.toFloat() / MATCH_GLIDE_MS).coerceIn(0f, 1f)

        /**
         * The fade, over this much music (plan-mix §10, decision 3: fixed, no slider). 1.8.8.5, the owner's listen: 1.5 s
         * was "too sudden"; 3 s, and again "too quick, the first song gets too quiet too quick": 6 s, the song left held
         * full for its first [HOLD_SHARE] ([holdOut]).
         */
        const val FADE_MS = 6_000L

        /** The share of the fade the song left stays at full volume before it goes down. */
        const val HOLD_SHARE = 0.35f

        /** The loudest the two may be together (linear): full scale, which one song alone at full volume may reach by itself. */
        const val CEILING = 1f

        /**
         * C14: the share of [mainVolume] and [headVolume] that keeps their peaks' sum ([mainPeak], [headPeak], before the
         * volumes) under [CEILING]; 1 when there's room. 1.9.0 check: a peak not known yet (the chosen song's first 0.15 s)
         * counts as full scale while the other's is known; neither known (a path the meters don't see), nothing to go by.
         */
        fun fullScale(mainVolume: Float, headVolume: Float, mainPeak: Float, headPeak: Float): Float {
            if (mainPeak.isNaN() && headPeak.isNaN()) return 1f
            if (mainPeak.isNaN()) return fullScale(mainVolume, headVolume, CEILING, headPeak)
            if (headPeak.isNaN()) return fullScale(mainVolume, headVolume, mainPeak, CEILING)
            if (mainPeak.isInfinite() || headPeak.isInfinite()) return 1f
            // A song already over full scale on its own (float output, untouched by the normalizer) sets the ceiling, so
            // it doesn't drop the moment the fade starts nor the chosen one jump at its end: only the sum is kept down.
            val ceiling = maxOf(CEILING, mainVolume * mainPeak, headVolume * headPeak)
            val sum = mainVolume * mainPeak + headVolume * headPeak
            return if (sum <= ceiling) 1f else ceiling / sum
        }

        /** Where the song left is on the curve at the fade's [p]: at its start until [HOLD_SHARE], then over the rest. */
        fun holdOut(p: Float): Float = ((p - HOLD_SHARE) / (1f - HOLD_SHARE)).coerceIn(0f, 1f)
        /** The level match's limit (dB down) and how slowly it follows the music. */
        const val MAX_MATCH_DB = 12f
        const val MATCH_GLIDE_MS = 600L
        /** The chosen song not playing by this long after the press: a plain skip. */
        const val LOAD_LIMIT_MS = 4_000L
        /** All is normal this long after the press (8 s with the 1.5 s fade; 4.5 s more with the 6 s one). */
        const val LIMIT_MS = 12_500L
        /** Still catching up this close to the limit: handed over as it stands. */
        const val FINAL_MS = 500L
        /** Performance mode, battery saver, a new queue: the fade-out before the cut. */
        const val FADE_OUT_MS = 200L
        /**
         * Closer than this the two are in step: the quick hand-over (Mix's [MixEngine.QUICK_HANDOVER_WITHIN_MS]). 1.8.8.5: was
         * 45 ms over 120 ms; two copies of the sound that far apart sound robotic while they cross.
         */
        const val IN_STEP_MS = 10L
        const val HANDOVER_MS = 40L
        /** Not in step after [MAX_TRIES] but within this: the old quick hand-over. */
        const val NEAR_STEP_MS = 45L
        const val NEAR_HANDOVER_MS = 120L
        const val SLOW_HANDOVER_MS = 350L
        /** Not in step after [MAX_TRIES]: within this, the slow hand-over; further apart, the dip. */
        const val LAST_CHANCE_MS = 250L
        const val DIP_MS = 60L
        const val MAX_TRIES = 3
        /** Only this far off is a seek worth its restart (or closer, when speed can't close it in time: [seekRatherThanNudge]). */
        const val SEEK_OVER_MS = 1_500L
        const val MAX_SEEKS = 1
        const val WINDOW_MS = 450L
        /** After the move or a seek, readings wait for the restart; after a nudge, for the speed to take. */
        const val SETTLE_SEEK_MS = 800L
        const val SETTLE_NUDGE_MS = 500L
        const val MIN_NUDGE = 0.05f
        const val MAX_NUDGE = 0.20f
        /** The A16 trial's restarts: 0.3 to 0.4 s warmed or downloaded, 0.5 to 1 s cold. */
        const val START_LEAD_WARM_MS = 350L
        const val START_LEAD_COLD_MS = 700L
        const val MAX_LEAD_MS = 1_500L
    }
}
