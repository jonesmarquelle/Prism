package com.prism.music.connect

import com.prism.music.playback.together.fromPeer
import kotlin.math.abs

/**
 * Playing on a Prism TV from the phone (1.8.0): the rules both sides follow, worked out without a player. The phone
 * leads what plays (its own player carries on, muted, and sends the songs around the one playing); the TV leads where
 * (it's what's heard, so the phone's playhead follows the TV's, as when casting).
 */
object TvSync {
    /** Off by more than this, the phone's playhead goes to the TV's (Listen Together's tolerance). */
    const val DRIFT_MS = 650L
    /** A song the TV has nearly finished isn't cut short when the phone got to the next one first: it runs out. */
    const val LET_FINISH_MS = 4_000L
    /** The phone sends the song before the one playing (so Previous on the TV works) and this many after it. */
    const val BEFORE = 1
    const val AHEAD = 24

    /** The TV's queue as it stands: the songs' ids, the one playing, and how much of it is left (ms; -1: not known). */
    data class Have(val ids: List<String>, val index: Int, val remainingMs: Long)

    /**
     * What the TV does with a [FollowState]: [load] the songs and start at [startMs]; or keep the song playing and only
     * set the songs [around] it; [seekTo] a place in it; [wait] for the song to run out into the next by itself.
     */
    data class Plan(
        val playing: Boolean,
        val load: Boolean = false,
        val startMs: Long = 0,
        val around: Boolean = false,
        val seekTo: Long? = null,
        val wait: Boolean = false,
    )

    /**
     * Whether the TV takes [f] at all: not when the phone sent it before it had the TV's latest act ([actsDone], the
     * TV's last [TvAct.n]); a Next or a Pause on the TV then a state from before it reloaded the song or played again.
     */
    fun current(f: FollowState, actsDone: Long): Boolean = f.acts >= actsDone

    /**
     * [reachedFrom]: the song the TV just played into the next from by itself, a moment ahead of the phone; a state
     * still naming it (the phone's muted player not there yet) leaves the TV where it is rather than starting it over.
     */
    fun plan(have: Have, f: FollowState, reachedFrom: String? = null): Plan {
        // Nothing the TV can play (a file on the phone): it pauses, and the phone plays it itself.
        val target = f.songs.getOrNull(f.index)?.id ?: return Plan(playing = false)
        val ids = f.songs.map { it.id }
        val seek = f.seekTo.takeIf { it >= 0 }
        val current = have.ids.getOrNull(have.index)
        return when {
            seek == null && reachedFrom != null && target == reachedFrom && current != null && current == ids.getOrNull(f.index + 1) -> Plan(f.playing)
            current == target -> Plan(f.playing, around = have.ids != ids, seekTo = seek)
            seek == null && have.ids.getOrNull(have.index + 1) == target && have.remainingMs in 0..LET_FINISH_MS -> Plan(f.playing, wait = true)
            else -> Plan(f.playing, load = true, startMs = seek ?: 0)
        }
    }

    /**
     * The play-order window the phone sends around [current] (queue indices, by [previous] and [next] in play order):
     * up to [before] songs before it, it, and up to [ahead] after; with where [current] is in it. A queue that loops
     * (repeat all) is sent once round.
     */
    fun window(current: Int, previous: (Int) -> Int?, next: (Int) -> Int?, before: Int = BEFORE, ahead: Int = AHEAD): Pair<List<Int>, Int> {
        val seen = hashSetOf(current)
        val back = ArrayList<Int>()
        var i: Int? = previous(current)
        while (i != null && back.size < before && seen.add(i)) { back.add(0, i); i = previous(i) }
        val forward = ArrayList<Int>()
        i = next(current)
        while (i != null && forward.size < ahead && seen.add(i)) { forward += i; i = next(i) }
        return (back + current + forward) to back.size
    }

    /**
     * Where the phone's playhead goes to stay with the TV ([w], received [ageMs] ago), or null when it's close enough or
     * the TV isn't moving (paused, or still loading the song).
     */
    fun follow(phoneMs: Long, w: TvWhere, ageMs: Long, capMs: Long = Long.MAX_VALUE): Long? {
        if (!w.playing || w.buffering) return null
        // 1.8.9.5 C4 (I171): a TV playing the song's longer video is past the song's end for a while; the phone's
        // playhead goes no further than [capMs] (where it's held, [holdAt]), as past its end it would move on.
        val tv = minOf(w.positionMs + ageMs.coerceIn(0, 2_000), capMs)
        return if (abs(phoneMs - tv) > DRIFT_MS) tv else null
    }

    /**
     * 1.8.9.5 I250: whether the TV ([w]) plays on: playing, not loading, and not at its song's end ([TvWhere.playing] is
     * its play-when-ready, still on when its last song has ended).
     */
    fun moves(w: TvWhere): Boolean = w.playing && !w.buffering && !(w.durationMs > 0 && w.positionMs >= w.durationMs)

    /** 1.8.9.5 C4 (I171): the TV's song longer than the phone's by more than this (a music video's intro or outro) is waited for. */
    const val HOLD_MARGIN_MS = 1_000L
    /** How far before the end of its song the phone's muted player is held while the TV's video plays on. */
    const val HOLD_LEAD_MS = 1_000L
    /** The phone's muted player's speed while held: it all but stands still, and still plays (its Pause still pauses the TV). */
    const val HOLD_SPEED = 0.001f
    /** Let go, the phone's player goes to this close to its song's end, so it moves on at once. */
    const val RUN_OUT_MS = 150L
    /** The TV not heard from for this long, the phone isn't held for it any more. */
    const val HOLD_STALE_MS = 8_000L
    /** Held, the TV this far back from the phone's place started the song over (repeat one): it's done with it. */
    const val TV_BACK_MS = 10_000L

    /**
     * Whether the TV ([w]) plays [songId] for longer than the phone's own [phoneDurationMs] (I171: a music video with an
     * intro or an outro): the phone then waits for the TV's end rather than moving on at its own.
     */
    fun longerOnTv(songId: String?, phoneDurationMs: Long, w: TvWhere?): Boolean =
        w != null && songId != null && w.songId == songId && phoneDurationMs > 0 && w.durationMs > phoneDurationMs + HOLD_MARGIN_MS

    /** Where the phone's muted player is held in a song of [durationMs] while the TV's longer video plays on. */
    fun holdAt(durationMs: Long): Long = (durationMs - HOLD_LEAD_MS).coerceAtLeast(0)

    /**
     * Held at the end of [songId] (at [phoneMs]), whether the TV ([w]) is done with it: on to another song by itself, at
     * its own end (the last song), or back at its start (repeat one).
     */
    fun tvDone(songId: String?, phoneMs: Long, w: TvWhere): Boolean =
        w.songId != songId || (w.durationMs > 0 && w.positionMs >= w.durationMs - RUN_OUT_MS) ||
            // Back at its start (repeat one): for a short song, half of where the phone is counts as "back".
            w.positionMs + minOf(TV_BACK_MS, phoneMs / 2) < phoneMs

    /** The longest the phone is held for a TV video of [tvDurationMs] over a song of [songDurationMs]: its extra time and 10 s. */
    fun maxHoldMs(tvDurationMs: Long, songDurationMs: Long): Long = (tvDurationMs - songDurationMs).coerceAtLeast(0) + 10_000

    /**
     * A song picked on the TV as the phone's queue index now: the sent window's ([picked]) if the phone's queue still
     * has that song there ([idAt], of [count] songs); else the same song where it is now, the nearest to the one
     * playing ([current]); null when it's gone (the review: a queue edit, then a pick, went to the wrong song).
     */
    fun pickIndex(act: TvAct, sent: List<Int>, sentIds: List<String>, idAt: (Int) -> String?, count: Int, current: Int): Int? {
        val id = act.songId ?: return null
        picked(act, sent, sentIds)?.let { i -> if (i < count && idAt(i) == id) return i }
        if (act.kind != TvAct.PICK) return null
        return (0 until count).filter { idAt(it) == id }.minByOrNull { abs(it - current) }
    }

    /** How long a volume set on the phone outranks what the TV last said its volume is. */
    const val VOLUME_SETTLE_MS = 2_000L

    /** Whether the TV's word on its volume is taken ([setAtMs]: when the phone last set it, 0 never; [nowMs]: now). */
    fun takesVolume(nowMs: Long, setAtMs: Long): Boolean = setAtMs == 0L || nowMs - setAtMs > VOLUME_SETTLE_MS

    /** At most this many songs either way ([FollowState.songs], or a queue the TV started of its own). */
    const val MAX_SONGS = 200

    /** [s] as it goes between the phone and the TV, or null when it can't: only YouTube songs ([fromPeer]). */
    fun goes(s: com.prism.music.data.model.Song): com.prism.music.data.model.Song? =
        com.prism.music.TestHooks.prismTvSong?.invoke(s) ?: s.fromPeer()

    /**
     * A [FollowState] made safe to play on the TV: only YouTube songs, pictures only from YouTube's own image servers
     * (as any song from another device), [FollowState.index] moved to match (-1 when the song playing was one that
     * can't come).
     */
    fun FollowState.cleaned(): FollowState {
        val kept = songs.take(MAX_SONGS).mapIndexedNotNull { i, s -> goes(s)?.let { i to it } }
        return copy(
            songs = kept.map { it.second }, index = kept.indexOfFirst { it.first == index },
            seekTo = seekTo.coerceAtLeast(-1), title = title.take(200),
        )
    }

    /**
     * A song picked on the TV ([act], a [TvAct.PICK]) as the phone's queue index: the [sent] window's index for it, if it's
     * still the song that was sent there ([sentIds]).
     */
    fun picked(act: TvAct, sent: List<Int>, sentIds: List<String>): Int? {
        if (act.kind != TvAct.PICK) return null
        val at = act.index.takeIf { it in sent.indices } ?: return null
        return sent[at].takeIf { sentIds.getOrNull(at) == act.songId }
    }
}
