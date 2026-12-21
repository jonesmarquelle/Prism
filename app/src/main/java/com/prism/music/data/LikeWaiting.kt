package com.prism.music.data

import kotlinx.serialization.Serializable

/**
 * L1 (1.8.8.5, #609): a like or unlike sent to YouTube Music that no sync has seen land yet. Prism keeps it as it is
 * here ([liked]) meanwhile: a sync doesn't take a waiting like away (a like that never reached the account used to be
 * dropped at the next sync, so likes made in Prism vanished), and doesn't bring a waiting unlike back.
 */
@Serializable
data class WaitingLike(val liked: Boolean, val at: Long, val tries: Int = 1, val told: Boolean = false)

object LikeWaiting {
    /** Sends before Prism stops sending one again and says so (once). */
    const val MAX_TRIES = 3

    /**
     * How long an unlike given up on keeps the song unliked here. After that the account's word goes again: liked again
     * in another app, it comes back (kept for good, an unlike that never landed hid the song for ever).
     */
    const val GIVEN_UP_UNLIKE_MS = 7 * 24 * 3_600_000L

    /**
     * What a sync makes of the waiting likes, given the account's liked songs ([remote]):
     * - [still]: what keeps waiting (sent again: one more try; given up: kept here, [WaitingLike.told]);
     * - [resend]: sent again now, (id, liked);
     * - [givenUp]: reached [MAX_TRIES] with this sync and not told yet: the listener is told once.
     * One the account shows as Prism has it has landed and stops waiting. When the list wasn't read to the end
     * ([complete] false), an entry missing from it (like or unlike) may be further down: it waits as it was, with no try counted.
     */
    data class Settle(val still: Map<String, WaitingLike>, val resend: List<Pair<String, Boolean>>, val givenUp: List<String>)

    fun settle(waiting: Map<String, WaitingLike>, remote: Set<String>, now: Long = System.currentTimeMillis(), complete: Boolean = true): Settle {
        val still = LinkedHashMap<String, WaitingLike>()
        val resend = ArrayList<Pair<String, Boolean>>()
        val givenUp = ArrayList<String>()
        for ((id, w) in waiting) {
            val inRemote = id in remote
            if (!complete && !inRemote) { still[id] = w; continue }
            if (w.liked == inRemote) continue // landed
            when {
                w.told -> if (w.liked || now - w.at < GIVEN_UP_UNLIKE_MS) still[id] = w
                w.tries >= MAX_TRIES -> { givenUp += id; still[id] = w.copy(told = true) }
                else -> { resend += id to w.liked; still[id] = w.copy(tries = w.tries + 1) }
            }
        }
        return Settle(still, resend, givenUp)
    }

    /** Likes a sync mustn't take away (still waiting to land, liked here). */
    fun keepLiked(waiting: Map<String, WaitingLike>): Set<String> = waiting.filterValues { it.liked }.keys

    /** Unlikes a sync mustn't bring back (still waiting to land, unliked here). */
    fun keepUnliked(waiting: Map<String, WaitingLike>): Set<String> = waiting.filterValues { !it.liked }.keys
}
