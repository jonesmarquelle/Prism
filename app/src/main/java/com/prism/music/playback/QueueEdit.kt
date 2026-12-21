package com.prism.music.playback

/** Moving several of the queue's songs at once (R11, #159), worked out apart from the player so it can be tested. */
object QueueEdit {
    /**
     * Q4 (1.8.8.5, #405): the line under the queue's title, "42 songs · 2 hr 50 min": how many [songs] are still to
     * come and how long they last (songs with no known length count, but add no time); null when nothing is to come.
     */
    fun summary(songs: List<com.prism.music.data.model.Song>): String? {
        if (songs.isEmpty()) return null
        val count = com.prism.music.data.model.songCount(songs.size)
        val sec = songs.sumOf { it.durationSec.coerceAtLeast(0).toLong() }
        val minutes = sec / 60
        if (minutes < 1) return count
        val h = minutes / 60
        val m = minutes % 60
        val length = if (h > 0) com.prism.music.tr(com.prism.music.R.string.hr_min, h, m) else com.prism.music.tr(com.prism.music.R.string.min, m)
        return "$count · $length"
    }

    /** What "Save the queue" sends to YouTube Music: [ids], and how many of the queue's phone files stayed out. */
    class ForYouTube(val ids: List<String>, val phoneFilesLeftOut: Int)

    /** The most songs "Save the queue" puts in a YouTube Music playlist. */
    const val SAVE_MAX = 300

    /**
     * #620: the ids "Save the queue" sends to YouTube Music, signed in, from [songs] (the playing song, then what's to
     * come). A file on the phone (YouTube has no copy of it: one in the request made the whole save fail), a live stream
     * or an episode stays out, as the signed-out save and "Add to playlist" leave them out; only YouTube video ids
     * ([com.prism.music.data.innertube.YouTubeMusic.videoIdsFor]), once each, in order, at most [SAVE_MAX].
     * Empty when nothing of the queue can go there: then YouTube isn't asked at all.
     */
    fun forYouTube(songs: List<com.prism.music.data.model.Song>): ForYouTube {
        val ids = com.prism.music.data.innertube.YouTubeMusic.videoIdsFor(songs.filter { !it.isLive && !it.isEpisode && !it.isLocal }.map { it.id })
        return ForYouTube(ids.take(SAVE_MAX), songs.filter { it.isLocal }.distinctBy { it.id }.size)
    }

    /** The player's moves (from, to) in order, the queue's order after them, and where autoplay's suggestions start. */
    class Plan(val moves: List<Pair<Int, Int>>, val order: List<Int>, val autoplayStart: Int)

    /**
     * Moves the songs at [indices] (of a queue of [size]) one after another: each comes out, and [to] gives its new place
     * in a running copy of the queue's order (the songs' original indices). The songs moved are the listener's from then
     * on, so autoplay's suggestions ([autoplayStart], -1 for none) start again at the first of theirs that stayed.
     */
    fun plan(size: Int, indices: List<Int>, autoplayStart: Int, to: (MutableList<Int>, Int) -> Int): Plan {
        val list = MutableList(size) { it }
        val moves = ArrayList<Pair<Int, Int>>()
        for (s in indices) {
            val from = list.indexOf(s)
            if (from < 0) continue
            list.removeAt(from)
            val at = to(list, s).coerceIn(0, list.size)
            list.add(at, s)
            moves += from to at
        }
        val moved = indices.toSet()
        val auto = if (autoplayStart < 0) -1 else list.indexOfFirst { it >= autoplayStart && it !in moved }.let { if (it < 0) list.size else it }
        return Plan(moves, list, auto)
    }

    /**
     * #368: Play next on a song already coming up moves it up instead of putting it in twice. [ahead]: the ids of the
     * songs still to come, in play order; [wanted]: the songs tapped. The places in [ahead] of the copies that make way
     * (the first copy of each song, so a list that holds a song twice keeps its other copy), lowest first.
     */
    fun copiesMovingUp(ahead: List<String>, wanted: List<String>): List<Int> {
        val taken = java.util.TreeSet<Int>()
        for (id in wanted) ahead.indices.firstOrNull { it !in taken && ahead[it] == id }?.let { taken += it }
        return taken.toList()
    }

    /**
     * Q1 (1.8.8.5, #428 #554 #568 #589 #599), "Add to queue puts songs: Next, in the order added": the queue index a
     * song added to the queue goes in at. [ahead]: the queue indices still to come, in play order (shuffled, the shuffled
     * order); [current]: the playing song's. It goes straight after the listener's own songs that come next (Play next's
     * and earlier adds), or straight after the playing song when there are none: the first add plays next, the second
     * after it. Shuffled, the queue index alone doesn't say where it plays: it's placed in the play order straight after
     * [nextInOrderAfter] (1.8.8.5 check: with the playing song last in the queue, or below the queued songs after a tap,
     * an add went to the end of the order or in front of the earlier adds).
     */
    fun nextInOrderSpot(ahead: List<Int>, current: Int, isQueued: (Int) -> Boolean): Int =
        nextInOrderAfter(ahead, current, isQueued) + 1

    /** The queue index of the song an add plays straight after: the last of the listener's songs that come next, or [current]. */
    fun nextInOrderAfter(ahead: List<Int>, current: Int, isQueued: (Int) -> Boolean): Int =
        ahead.takeWhile(isQueued).lastOrNull() ?: current

    /**
     * 1.8.8.5 check: the new list's songs (queue indices of [ids]) that go in when [kept] (the ids of the listener's queued
     * songs a new list keeps, I24) follow its first song at [start]: the list's own copy of a kept song that would play
     * later is left out, so the song plays once, as queued (shuffled every other song plays later; in order, those after
     * [start]). The song it starts on always stays.
     */
    fun listBesideKept(ids: List<String>, start: Int, kept: Set<String>, shuffled: Boolean): List<Int> =
        ids.indices.filter { i -> i == start || ids[i] !in kept || (!shuffled && i < start) }

    /**
     * I24 (1.8.8.5, Ege on Ko-fi): with "Next, in the order added", the songs a new list keeps from the queue it replaces:
     * the listener's own songs that came next ([ahead] in play order, from the one after the playing song), as "Next in
     * queue" listed them. They follow the new list's first song, as Spotify keeps its "Next in queue".
     */
    fun keptForNewList(ahead: List<Int>, isQueued: (Int) -> Boolean): List<Int> = ahead.takeWhile(isQueued)

    /**
     * Q1: tapping a song further on in the queue ([target], not shuffled) with "Next, in the order added": the listener's
     * own songs between the playing one ([current]) and it, which then follow it instead of being left behind.
     */
    fun carriedOnJump(current: Int, target: Int, isQueued: (Int) -> Boolean): List<Int> =
        if (target <= current) emptyList() else (current + 1 until target).filter(isQueued)

    /**
     * I111 (1.8.9): whether a queue item is one the listener lined up ("Next in queue"). [queued] holds song ids, so a
     * second copy of a song the list already has coming used to make the list's own copy count as added too: one tap on
     * Add to queue showed two rows under "Next in queue", and the next add went after the list's copy. An added copy
     * carries a mark; where one is coming ([markedAhead]: their ids), the unmarked ones are the list's.
     */
    fun queuedByListener(id: String, marked: Boolean, queued: Set<String>, markedAhead: Set<String>): Boolean =
        id in queued && (marked || id !in markedAhead)

    /**
     * What letting go of a dragged queue row does (I113, 1.8.9). [target]: the song whose place it takes, null when the
     * order stays; [after]: moved down (shuffled, it then goes after [target] in the play order, else before it).
     * [queued]: set when it crossed between "Next in queue" and what the list had coming; null when it didn't.
     */
    class Drop<T>(val target: T?, val after: Boolean, val queued: Boolean?)

    /**
     * [slots]: the rows being dragged among, as the player has them, with a null where the "Next from" heading stands
     * (only with headings on). [queuedCount]: how many of them are under "Next in queue" (0: nothing to cross). With the
     * heading a song crosses when it passes it (even if the order stays the same); without, when it passes the last of
     * the queued songs' places. Null: nothing changed.
     */
    fun <T : Any> dropped(slots: List<T?>, drag: QueueDrag, queuedCount: Int, uid: (T?) -> String): Drop<T>? {
        val shown = QueueDrag.shown(slots, drag, uid)
        val before = slots.filterNotNull()
        val now = shown.filterNotNull()
        val from = before.indexOfFirst { uid(it) == drag.uid }
        val to = now.indexOfFirst { uid(it) == drag.uid }
        if (from < 0 || to < 0) return null
        val queued = if (queuedCount <= 0) null else {
            val was = from < queuedCount
            val isNow = if (null in slots) shown.indexOfFirst { uid(it) == drag.uid } < shown.indexOf(null) else to < queuedCount
            isNow.takeIf { it != was }
        }
        val target = if (to == from) null else before[to]
        if (target == null && queued == null) return null
        return Drop(target, after = to > from, queued = queued)
    }

    /** The queue's sections, which between them list the songs in exactly the order they play. */
    class Sections<T>(val queued: List<T>, val upcoming: List<T>, val autoplay: List<T>)

    /**
     * #368: [order] (what's still to come, in play order) under the queue's headings. "Next in queue" is the listener's
     * songs that really come next; the rest stay where they play. It used to pick the listener's songs out from anywhere:
     * a song added to the queue was listed first though it plays after the list's own songs (Next seemed to skip it), and
     * a song tapped with Play next had its other copy, further down, listed right beside it.
     */
    fun <T> sections(order: List<T>, isQueued: (T) -> Boolean, isAutoplay: (T) -> Boolean): Sections<T> {
        val queued = order.takeWhile(isQueued)
        val rest = order.drop(queued.size)
        val upcoming = rest.takeWhile { !isAutoplay(it) }
        return Sections(queued, upcoming, rest.drop(upcoming.size))
    }

    /**
     * Where Undo puts a song taken out of the queue back (#149; Reddit, 1.8.1.1: "Undo does nothing"): its place in the
     * play order as it is when Undo is tapped. [order]: the songs' ids in play order now (the shuffled order while
     * shuffled); [now]: the playing song's place in it (-1: none). [after] / [before]: the songs it played after and
     * before when it went; [ahead]: it was still to come then; [near]: its place in the play order then.
     *
     * It goes back beside those songs (the nearest, for a song in the queue twice), on its own side of the playing song.
     * It used to go back by its old index, or (shuffled, 1.8.0) beside its neighbours matched as the player's items, so
     * once the song before it had finished (or a neighbour's item changed, as the next song's does when its stream is
     * lined up) it landed among the songs already played, or at the end of the shuffled order: out of sight.
     */
    fun undoSpot(order: List<String>, now: Int, after: String?, before: String?, ahead: Boolean, near: Int): Int {
        fun nearest(id: String?) = id?.let { order.indices.filter { i -> order[i] == it }.minByOrNull { i -> kotlin.math.abs(i - near) } }
        fun fits(spot: Int) = now < 0 || (if (ahead) spot > now else spot <= now)
        nearest(after)?.let { it + 1 }?.takeIf(::fits)?.let { return it }
        nearest(before)?.takeIf(::fits)?.let { return it }
        return when {
            now < 0 -> near.coerceIn(0, order.size)
            ahead -> near.coerceIn(now + 1, order.size)
            else -> near.coerceIn(0, now)
        }
    }
}
