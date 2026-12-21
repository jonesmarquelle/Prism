package com.prism.music.download

/**
 * I296 (1.8.9.6, #810): tapping Download on mobile data with "Wi-Fi only" on queues the song, but nothing said why it
 * didn't start. [take] decides when the one hint ("Waiting for Wi-Fi", with "Download now") is shown: only when the
 * phone is online on a metered network with Wi-Fi only on, and at most once a minute. Pure, so it is tested without a
 * phone.
 */
class WifiHint(private val clock: () -> Long) {
    private var last: Long? = null

    /** True when a tap at this moment would show the hint (nothing is counted). */
    @Synchronized
    fun peek(wifiOnly: Boolean, online: Boolean, metered: Boolean): Boolean {
        if (!wifiOnly || !online || !metered) return false
        val before = last
        return before == null || clock() - before >= EVERY_MS
    }

    /** True when a tap at this moment should show the hint (and counts as having shown it). */
    @Synchronized
    fun take(wifiOnly: Boolean, online: Boolean, metered: Boolean): Boolean {
        if (!peek(wifiOnly, online, metered)) return false
        last = clock()
        return true
    }

    companion object {
        const val EVERY_MS = 60_000L
    }
}

/**
 * "Download now" (this song only, over mobile data, once): the download manager's network requirement is one for all
 * downloads, so mobile data is allowed only while every download still waiting is one the listener asked for this way.
 */
object OnceOnMobile {
    fun allows(waiting: Set<String>, once: Set<String>): Boolean = waiting.isNotEmpty() && once.containsAll(waiting)

    /** [mobile]: downloads may use mobile data now. [hold]: those to hold (stop) first, until the ones asked for are done. */
    data class Plan(val mobile: Boolean, val hold: Set<String>)

    /**
     * What to do while the ids in [once] were asked for: [songs] and [videoParts] are the downloads waiting or running (a
     * music video's picture and sound are downloads of their own, held like any other song: 1.9.0 check, P2), [held] those
     * already held.
     */
    fun plan(songs: Set<String>, videoParts: Set<String>, once: Set<String>, held: Set<String>): Plan {
        if (once.isEmpty()) return Plan(mobile = false, hold = emptySet())
        val waiting = songs + videoParts - held
        return Plan(mobile = allows(waiting, once), hold = waiting - once)
    }

    /** How long a "Download now" id may wait to show up in the download list before it stops counting. */
    const val GRACE_MS = 15_000L

    /**
     * The ids to keep (id -> when it was asked for): those waiting right now, and those asked for within [GRACE_MS]
     * (they may not have reached the list yet). Nothing is kept once the network is [unmetered].
     */
    fun prune(once: Map<String, Long>, waiting: Set<String>, now: Long, unmetered: Boolean): Map<String, Long> =
        if (unmetered) emptyMap() else once.filter { (id, at) -> id in waiting || now - at < GRACE_MS }
}
