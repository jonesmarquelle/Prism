package desktop.player

import com.prism.music.data.model.Song
import kotlin.random.Random

/**
 * A song in the queue; [uid] tells two copies of the same song apart. [queued]: the listener lined it up (Play next, Add
 * to queue: "Next in queue"); [auto]: Autoplay added it when the queue neared its end; [smart]: Smart Shuffle slipped
 * it in (a recommendation, marked in the queue).
 */
class QueueEntry(val uid: Long, song: Song, val queued: Boolean = false, val auto: Boolean = false, val smart: Boolean = false) {
    /** The song; a music video can give way to its song ("Songs instead of videos everywhere", [QueueModel.replaceSong]). */
    var song: Song = song
        internal set
}

/**
 * The queue and its play order, with the Android app's rules (HistoryShuffleOrder, Media3's next/previous):
 * - Shuffled, what's been heard stays behind the playing song, so Previous goes back to the song played last.
 * - Play next goes straight after the playing song in the play order; Add to queue goes at the end of it.
 * - Jumping to a song not heard yet makes it the next one played, so Previous comes back and the songs it passed still
 *   follow; jumping to one already heard starts a fresh shuffle from it (Android's defaults, PlayerConnection.skipTo).
 * - Dragging a song keeps its place in the play order.
 * - Repeat one replays a song when it ends by itself; Next and Previous still move on, as on Android.
 * - Repeat all wraps around both ways.
 * Not thread-safe: the player uses it on its own thread.
 */
class QueueModel(private val random: Random = Random.Default) {
    private val list = ArrayList<QueueEntry>()
    /** Queue indices in play order. */
    private var order = IntArray(0)
    private var uidSeq = 1L

    val entries: List<QueueEntry> get() = list
    val size get() = list.size
    var index = -1; private set
    var shuffle = false; private set
    var repeat = RepeatMode.OFF

    val current: QueueEntry? get() = list.getOrNull(index)
    fun indexOf(uid: Long) = list.indexOfFirst { it.uid == uid }
    /** [uid]'s entry plays [song] instead (the same place in the queue and the order). */
    fun replaceSong(uid: Long, song: Song) { list.firstOrNull { it.uid == uid }?.song = song }

    /** The play order (queue indices), for saving and tests. */
    fun playOrder(): List<Int> = order.toList()

    private fun newEntries(songs: List<Song>, queued: Boolean = false, auto: Boolean = false) = songs.map { QueueEntry(uidSeq++, it, queued, auto) }

    /** A new queue starting at [start]; [shuffled] (as it was, unless said): that song first, the rest in a new order. */
    fun set(songs: List<Song>, start: Int, shuffled: Boolean = shuffle) {
        list.clear(); list += newEntries(songs)
        smartAdded = 0
        index = if (list.isEmpty()) -1 else start.coerceIn(0, list.size - 1)
        shuffle = shuffled
        order = if (shuffle) shuffled(list.size, index) else IntArray(list.size) { it }
    }

    /** The songs still to come after the playing one, as queue indices in play order. */
    fun ahead(): List<Int> = if (index < 0) emptyList() else order.drop(pos(index) + 1)

    /** The queue index of a song already played (before the playing one in the play order) that is [id], the latest; or null. */
    fun playedIndexOf(id: String): Int? = if (index < 0) null else order.take(pos(index)).lastOrNull { list[it].song.id == id }

    /** Restores a saved queue as it was, play order and all. */
    fun restore(songs: List<Song>, index: Int, shuffle: Boolean, order: List<Int>?) {
        list.clear(); list += newEntries(songs)
        smartAdded = 0
        this.index = if (list.isEmpty()) -1 else index.coerceIn(0, list.size - 1)
        this.shuffle = shuffle
        this.order = order?.takeIf { o -> o.size == list.size && o.toSet() == list.indices.toSet() }?.toIntArray()
            ?: if (shuffle) shuffled(list.size, this.index) else IntArray(list.size) { it }
    }

    fun setShuffle(on: Boolean) {
        if (on == shuffle) return
        shuffle = on
        // On: a new random order starting from the playing song. Off: the queue's own order.
        order = if (on) shuffled(list.size, index) else IntArray(list.size) { it }
    }

    private fun shuffled(count: Int, first: Int): IntArray {
        val rest = (0 until count).filter { it != first }.shuffled(random)
        return (if (first in 0 until count) listOf(first) + rest else rest).toIntArray()
    }

    private fun pos(i: Int) = order.indexOf(i)

    /** Songs left in play order, the playing one included (0 with nothing playing). */
    fun remaining(): Int = if (index < 0) 0 else pos(index).let { p -> if (p < 0) 0 else order.size - p }

    /**
     * The song after the playing one. [auto]: the song ended by itself (repeat one replays it); otherwise the listener
     * pressed Next (repeat one moves on, and stops at the end like repeat off, as Media3 does).
     */
    fun nextIndex(auto: Boolean): Int? {
        if (index < 0) return null
        if (auto && repeat == RepeatMode.ONE) return index
        val p = pos(index)
        if (p + 1 < order.size) return order[p + 1]
        return if (repeat == RepeatMode.ALL || (auto && repeat == RepeatMode.ONE)) order.firstOrNull() else null
    }

    fun previousIndex(): Int? {
        if (index < 0) return null
        val p = pos(index)
        if (p > 0) return order[p - 1]
        return if (repeat == RepeatMode.ALL) order.lastOrNull() else null
    }

    /** Moves to queue index [i] as the playing song, by Next/Previous or a song ending (the order stays). */
    fun moveTo(i: Int) { if (i in list.indices) index = i }

    /**
     * The listener picked queue index [i] to play now. Shuffled, as Android with its default settings: a song not heard
     * yet moves to right after the playing one in the play order (HistoryShuffleOrder.playingNext), so Previous comes
     * back and the songs it was behind still play after it; a song already heard (before the playing one in the order)
     * starts a fresh shuffle with it first ("Played songs: a new shuffle", Q3, #604).
     */
    fun skipTo(i: Int) = skipTo(i, tapSkips = false, playedNewShuffle = true, carryQueued = false)

    /**
     * [skipTo] with the phone's Playback settings. Shuffled: a song still to come plays next, the songs it passed still
     * to follow, or with [tapSkips] ("Clicking a song further down skips the ones above it", I231) those are passed over
     * into what's been heard; a song already heard starts a new shuffle from it ([playedNewShuffle]) or just plays again
     * with the order going on from there (Played songs: "Keep the order", I96). [carryQueued] ("Add to queue: next, in
     * the order added"): the listener's own queued songs aren't passed over, they follow the song clicked.
     */
    fun skipTo(i: Int, tapSkips: Boolean, playedNewShuffle: Boolean, carryQueued: Boolean) {
        if (i !in list.indices) return
        if (index < 0 || i == index) { index = i; return }
        if (shuffle) {
            val from = pos(index); val to = pos(i)
            if (to < from) {
                if (playedNewShuffle) order = shuffled(list.size, i)
            } else if (tapSkips) {
                val between = order.slice(from + 1 until to)
                val (kept, passed) = between.partition { carryQueued && list[it].queued }
                order = (order.take(from) + passed + index + i + kept + order.drop(to + 1)).toIntArray()
            } else {
                order = order.filter { it != i }.toMutableList().apply { add(indexOf(index) + 1, i) }.toIntArray()
            }
            index = i
            return
        }
        if (carryQueued && i > index) {
            // Q1: the listener's queued songs between the playing one and the one clicked follow it, in their order.
            val carry = (index + 1 until i).filter { list[it].queued }
            var target = i
            for (k in carry.asReversed()) { move(k, target); target-- }
            index = target
            return
        }
        index = i
    }

    /** Play next: straight after the playing song, in the queue and in the play order. */
    fun insertNext(songs: List<Song>, queued: Boolean = true): List<QueueEntry> {
        val added = newEntries(songs, queued = queued)
        if (added.isEmpty()) return added
        val at = if (index < 0) list.size else index + 1
        insertAt(at, added) { posOfCurrent -> posOfCurrent + 1 }
        return added
    }

    /**
     * Add to queue, as on the phone: after what's queued, before Autoplay's suggestions (they used to land after
     * those, so a song added could be a long way off); shuffled, at the end of the play order.
     */
    fun add(songs: List<Song>): List<QueueEntry> {
        val added = newEntries(songs, queued = true)
        if (added.isEmpty()) return added
        val auto = list.indexOfFirst { it.auto }
        val at = when {
            index < 0 || auto < 0 -> list.size
            auto > index -> auto
            // Already into Autoplay's songs: after anything else queued, before the next suggestion.
            else -> { var i = index + 1; while (i < list.size && list[i].queued) i++; i }
        }
        insertAt(at, added) { order.size }
        return added
    }

    /**
     * Add to queue with "Next, in the order added" (Q1): straight after the listener's own songs that come next (Play
     * next's and earlier adds), or straight after the playing song: the first add plays next, the second after it.
     */
    fun addInOrder(songs: List<Song>): List<QueueEntry> {
        if (index < 0) return add(songs)
        val added = newEntries(songs, queued = true)
        if (added.isEmpty()) return added
        val after = ahead().takeWhile { list[it].queued }.lastOrNull() ?: index
        val at = (after + 1).coerceIn(index + 1, list.size)
        val afterUid = list[after].uid
        insertAt(at, added) { posOfCurrent -> posOfCurrent + 1 }
        if (shuffle) {
            // In the play order straight after [after] itself (by the queue index alone, it could land elsewhere).
            val newIdx = (at until at + added.size).toList()
            val rest = order.filter { it !in newIdx }.toMutableList()
            rest.addAll(rest.indexOf(indexOf(afterUid)) + 1, newIdx)
            order = rest.toIntArray()
        }
        return added
    }

    /** Autoplay's suggestions: at the end of the queue and of the play order, marked as Autoplay's. */
    fun addAutoplay(songs: List<Song>): List<QueueEntry> {
        val added = newEntries(songs, auto = true)
        if (added.isEmpty()) return added
        insertAt(list.size, added) { order.size }
        return added
    }

    private fun insertAt(at: Int, added: List<QueueEntry>, orderPos: (Int) -> Int) {
        val n = added.size
        list.addAll(at, added)
        val shifted = order.map { if (it >= at) it + n else it }.toMutableList()
        val newIdx = (at until at + n).toList()
        if (index >= at) index += n
        if (index < 0) index = at
        if (!shuffle) { order = IntArray(list.size) { it }; return }
        val curPos = shifted.indexOf(index).takeIf { it >= 0 }
        val p = if (curPos == null) shifted.size else orderPos(curPos).coerceAtMost(shifted.size)
        shifted.addAll(p, newIdx)
        order = shifted.toIntArray()
    }

    // ------------------------------------------------------------------ Smart Shuffle

    /** Smart Shuffle's picks put in since the queue started (the phone's smartPicks, counted). */
    var smartAdded = 0; private set

    /**
     * Where Smart Shuffle's next picks go (the phone's PlaybackService.smartAhead): a recommendation after every three or
     * four of the queue's own songs, alternately, in the play order. Only the next [lookAhead] songs are looked at, so it
     * keeps step as the queue plays; at most [max] places. The songs the listener lined up aren't the list's, so no pick
     * goes among them. Each place is a queue index a pick goes right after ([insertSmart]).
     */
    fun smartAnchors(lookAhead: Int = SMART_LOOK_AHEAD, max: Int = 2): List<Int> {
        if (index < 0) return emptyList()
        var k = pos(index)
        if (k < 0) return emptyList()
        // Own songs since the last pick, counting the one playing.
        var run = if (list[index].smart) 0 else 1
        val anchors = ArrayList<Int>()
        var seen = 0
        while (seen < lookAhead && anchors.size < max && k + 1 < order.size) {
            val next = order[k + 1]
            seen++
            k++
            val e = list[next]
            if (e.smart) { run = 0; continue }
            if (e.queued) continue
            run++
            val gap = 3 + (smartAdded + anchors.size) % 2
            val after = order.getOrNull(k + 1)
            if (run >= gap && (after == null || !list[after].smart)) { anchors += next; run = 0 }
        }
        return anchors
    }

    /** Puts [song] in as Smart Shuffle's pick right after queue index [anchor], in the queue and in the play order. */
    fun insertSmart(anchor: Int, song: Song): QueueEntry? {
        if (anchor !in list.indices) return null
        val e = QueueEntry(uidSeq++, song, smart = true)
        val at = anchor + 1
        list.add(at, e)
        if (index >= at) index++
        if (shuffle) {
            val shifted = order.map { if (it >= at) it + 1 else it }.toMutableList()
            shifted.add(shifted.indexOf(anchor) + 1, at)
            order = shifted.toIntArray()
        } else order = IntArray(list.size) { it }
        smartAdded++
        return e
    }

    /** Smart Shuffle off: its picks still to come leave the queue (the one playing stays). True when any went. */
    fun dropSmart(): Boolean {
        var any = false
        for (i in list.indices.reversed()) {
            if (i == index || !list[i].smart) continue
            removeAt(i)
            any = true
        }
        return any
    }

    enum class Removed { NOT_PLAYING, PLAYING_MOVED_ON, PLAYING_WAS_LAST }

    /**
     * Takes queue index [i] out. If it was the playing song, the playing index moves to the song that follows it in the
     * play order (the player starts that one), or, when nothing follows, to the song before it (the player stops).
     */
    fun removeAt(i: Int): Removed {
        if (i !in list.indices) return Removed.NOT_PLAYING
        val wasCurrent = i == index
        val follow = if (wasCurrent) nextIndex(auto = false)?.takeIf { it != i } else null
        val before = if (wasCurrent && follow == null) previousIndex()?.takeIf { it != i } else null
        list.removeAt(i)
        order = order.filter { it != i }.map { if (it > i) it - 1 else it }.toIntArray()
        fun shift(x: Int) = if (x > i) x - 1 else x
        index = when {
            list.isEmpty() -> -1
            !wasCurrent -> shift(index)
            follow != null -> shift(follow)
            before != null -> shift(before)
            else -> i.coerceAtMost(list.size - 1)
        }
        return when {
            !wasCurrent -> Removed.NOT_PLAYING
            follow != null -> Removed.PLAYING_MOVED_ON
            else -> Removed.PLAYING_WAS_LAST
        }
    }

    companion object {
        /** How many songs ahead Smart Shuffle looks for places (the phone's SMART_LOOK_AHEAD). */
        const val SMART_LOOK_AHEAD = 12
    }

    /**
     * DJ mode's new order ([DjSet]): the songs from queue index [base] on, as many as [desired] names, put in that order
     * ([desired] holds their indices among themselves). Only with shuffle off; the playing song is before them.
     */
    fun reorder(base: Int, desired: List<Int>) {
        val n = desired.size
        if (shuffle || base <= index || base < 0 || base + n > list.size || desired.sorted() != (0 until n).toList()) return
        val items = list.subList(base, base + n).toList()
        for ((k, d) in desired.withIndex()) list[base + k] = items[d]
        order = IntArray(list.size) { it }
    }

    /** Drags queue index [from] to [to]; the play order keeps each song's place. */
    fun move(from: Int, to: Int) {
        if (from !in list.indices || to !in list.indices || from == to) return
        val newIndexOf = IntArray(list.size)
        val q = list.indices.toMutableList()
        q.removeAt(from); q.add(to, from)
        for ((newI, old) in q.withIndex()) newIndexOf[old] = newI
        val e = list.removeAt(from); list.add(to, e)
        order = if (shuffle) order.map { newIndexOf[it] }.toIntArray() else IntArray(list.size) { it }
        if (index >= 0) index = newIndexOf[index]
    }
}
