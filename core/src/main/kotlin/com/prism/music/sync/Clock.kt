package com.prism.music.sync

import kotlinx.serialization.Serializable

/**
 * When a change was made, as a hybrid logical clock gives it: the device's clock in ms ([wall]), a [counter] for changes
 * within the same ms (or while the clock stands still or went back), and the [device] that made it.
 *
 * Stamps are ordered by wall, then counter, then device id (plain string order): two different changes to one item never
 * tie, and every device orders them the same way.
 */
@Serializable
data class Stamp(val wall: Long, val counter: Int, val device: String) : Comparable<Stamp> {
    override fun compareTo(other: Stamp): Int = when {
        wall != other.wall -> wall.compareTo(other.wall)
        counter != other.counter -> counter.compareTo(other.counter)
        else -> device.compareTo(other.device)
    }

    override fun toString() = "$wall.$counter@$device"

    /** The smallest stamp of [device] above this one (the next ms once the counter is at its limit). */
    fun next(device: String): Stamp =
        if (counter >= HybridClock.MAX_COUNTER) Stamp(wall + 1, 0, device) else Stamp(wall, counter + 1, device)
}

/**
 * A hybrid logical clock for one device. It never runs backward (a clock set back, or a restart, keeps counting from
 * [last]), and a device whose clock is far off can't drag everyone's clocks with it.
 *
 * The skew rule (bounded at [maxDriftMs], 5 minutes):
 * - [receive]: a stamp from another device moves this clock forward only when it is at most [maxDriftMs] ahead of this
 *   device's own time. A stamp further ahead (a PC whose clock is hours fast) is still applied to its item as it is, so
 *   every device merges the same, but it doesn't move this clock: the fast clock doesn't spread.
 * - [tickAfter]: a change made to an item always gets a stamp above the item's current one, whatever the clocks say. So
 *   an edit made after seeing another one wins over it, even against a clock hours fast; a fast clock can win only
 *   against edits made at the same time without seeing it, and only for as long as it is ahead.
 * - A device whose clock is hours slow is covered by the same rule: its edits after seeing others still win.
 * - A clock years slow (a dead clock battery: 1970) is held up at [floorMs], this build's date: no stamp is older.
 * - The counter can't run past [MAX_COUNTER]: at the limit the stamp moves on to the next ms instead.
 *
 * Thread-safe.
 */
class HybridClock(
    val device: String,
    private val now: () -> Long = System::currentTimeMillis,
    last: Stamp? = null,
    val maxDriftMs: Long = MAX_DRIFT_MS,
    /** No stamp is made before this (a clock years slow); tests of plain small times pass 0. */
    val floorMs: Long = FLOOR_MS,
) {
    @Volatile
    var last: Stamp = last?.copy(device = device) ?: Stamp(0, 0, device)
        private set

    /** A new stamp for a change made on this device: above every stamp this clock gave or accepted before. */
    @Synchronized
    fun tick(): Stamp {
        val pt = physical()
        last = when {
            pt > last.wall -> Stamp(pt, 0, device)
            last.counter >= MAX_COUNTER -> Stamp(last.wall + 1, 0, device)
            else -> Stamp(last.wall, last.counter + 1, device)
        }
        return last
    }

    /** This device's time, held up at [floorMs]. */
    fun physical(): Long = maxOf(now(), floorMs)

    /**
     * A stamp for a change to an item whose current stamp is [after] (null: a new item): above both this clock and
     * [after]. When [after] is beyond the accepted skew, the stamp is placed just above it but the clock itself stays.
     */
    @Synchronized
    fun tickAfter(after: Stamp?): Stamp {
        val s = tick()
        if (after == null || s > after) return s
        val bumped = after.next(device)
        if (bumped.wall <= physical() + maxDriftMs) last = bumped
        return bumped
    }

    /** Takes in a stamp seen from another device (see the skew rule above). */
    @Synchronized
    fun receive(remote: Stamp) {
        if (remote.wall > physical() + maxDriftMs || remote.counter > MAX_COUNTER) return
        val r = Stamp(remote.wall, remote.counter, device)
        if (r > last) last = r
    }

    /**
     * Brings the clock back to [saved], its own [last] as the store wrote it before a restart, so it never runs
     * backward even when the device's time was set back in between.
     */
    @Synchronized
    internal fun restore(saved: Stamp) {
        val r = Stamp(saved.wall, saved.counter, device)
        if (r > last) last = r
    }

    companion object {
        /** How far ahead of this device's own time another device's stamp may move its clock: 5 minutes. */
        const val MAX_DRIFT_MS = 5 * 60_000L

        /** The earliest time a stamp may carry: 1 Dec 2026, before this code was written. */
        const val FLOOR_MS = 1_796_083_200_000L

        /** The highest counter a stamp may carry. Incoming changes above it are refused. */
        const val MAX_COUNTER = Int.MAX_VALUE / 2
    }
}
