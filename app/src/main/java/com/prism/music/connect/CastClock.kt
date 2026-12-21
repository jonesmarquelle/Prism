package com.prism.music.connect

import kotlin.math.abs

/**
 * 1.8.9.5 I250: the lyrics' time while a Prism TV plays. Since 1.8.9 (I84) the phone's own player has its sound off while
 * casting, and Media3 then wakes its playback thread only once a second (dynamic scheduling, no renderer on), so the
 * phone's playhead moves in one-second steps and the lyrics stuttered: they ran on a quarter second, snapped back, then
 * jumped. This clock runs on smoothly from the TV's own reports instead ([report], once a second), and from what the
 * phone itself does (a song picked, a seek, play or pause: [set], [setMoving]).
 *
 * A small difference from a report is taken up by running a little faster or slower for a moment (never backward, never
 * a step); a big one (a seek on the TV, a song it took a while to load) is jumped to. The phone's main thread writes it;
 * the lyrics read it from anywhere ([read]). Times are `SystemClock.elapsedRealtime()`, passed in so tests can drive it.
 */
internal class CastClock {
    /** Where the music is ([ms]), whether it moves on, and how fast (1 but for a moment while a difference is taken up). */
    class Reading(val ms: Long, val moving: Boolean, val rate: Float)

    private var song: String? = null
    private var base = 0.0
    private var baseAt = 0L
    private var moving = false
    private var rate = 1.0
    /** Till when it runs at [rate]; at 1 after. */
    private var slewUntil = 0L
    /** When it was last set or heard from the TV: a clock not heard of for a while isn't trusted ([STALE_MS]). */
    private var heardAt = 0L

    /** At [ms] in [songId] now, moving on or not: a seek, a song picked, the TV's word on a big difference. */
    @Synchronized fun set(songId: String?, ms: Long, moving: Boolean, now: Long) {
        song = songId
        base = ms.coerceAtLeast(0).toDouble()
        baseAt = now
        this.moving = moving
        rate = 1.0
        slewUntil = now
        heardAt = now
    }

    /** Whether it moves on now. */
    val isMoving: Boolean @Synchronized get() = song != null && moving

    /** Play or pause on the phone: on from where it is, or held there. A clock the TV went quiet on stays untrusted. */
    @Synchronized fun setMoving(moving: Boolean, now: Long) {
        if (song == null || this.moving == moving || now - heardAt > STALE_MS) return
        base = at(now)
        baseAt = now
        this.moving = moving
        rate = 1.0
        slewUntil = now
        heardAt = now
    }

    /** What the TV says: at [ms] in [songId], moving on ([moving]: playing, not loading) or not. */
    @Synchronized fun report(songId: String?, ms: Long, moving: Boolean, now: Long) {
        if (songId == null) return
        if (songId != song || now - heardAt > STALE_MS) { set(songId, ms, moving, now); return }
        val here = at(now)
        val err = ms - here
        if (abs(err) > JUMP_MS) { set(songId, ms, moving, now); return }
        base = here
        baseAt = now
        heardAt = now
        this.moving = moving
        rate = 1.0
        slewUntil = now
        // Held (the TV paused or loading) a little away from it: held where the lyrics are, and the difference taken up
        // once it moves on again (that report has it).
        if (!moving || abs(err) < 1) return
        val r = (err / SLEW_WINDOW_MS).coerceIn(-MAX_SLOWER, MAX_FASTER)
        rate = 1 + r
        slewUntil = now + (err / r).toLong()
    }

    @Synchronized fun clear() { song = null }

    /** Where [songId] is now, or null: another song, or not heard of lately. */
    @Synchronized fun read(songId: String?, now: Long): Reading? {
        if (songId == null || songId != song || now - heardAt > STALE_MS) return null
        return Reading(at(now).toLong(), moving, if (moving && now < slewUntil) rate.toFloat() else 1f)
    }

    private fun at(now: Long): Double {
        if (!moving) return base
        val dt = (now - baseAt).coerceAtLeast(0).toDouble()
        val slewed = minOf(dt, (slewUntil - baseAt).coerceAtLeast(0).toDouble())
        return base + slewed * rate + (dt - slewed)
    }

    companion object {
        /** A difference bigger than this (a seek on the TV, a slow start) is jumped to; a smaller one is taken up. */
        const val JUMP_MS = 1_000L
        /** A difference is taken up over about this long, within [MAX_SLOWER] and [MAX_FASTER]. */
        const val SLEW_WINDOW_MS = 1_000.0
        const val MAX_SLOWER = 0.25
        const val MAX_FASTER = 0.5
        /** Not set nor heard from the TV for this long, it isn't trusted (the phone's own playhead is used). */
        const val STALE_MS = 5_000L
    }
}
