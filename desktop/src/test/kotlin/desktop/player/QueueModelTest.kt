package desktop.player

import com.prism.music.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.random.Random

/** The queue's rules, as the Android app has them (HistoryShuffleOrder and Media3's next/previous). */
class QueueModelTest {
    private fun songs(vararg ids: String) = ids.map { Song(it, "Song $it") }
    private fun QueueModel.ids() = entries.map { it.song.id }
    private fun QueueModel.orderIds() = playOrder().map { entries[it].song.id }
    private fun QueueModel.currentId() = current?.song?.id

    @Test fun inOrderNextAndPreviousStopAtTheEnds() {
        val q = QueueModel().apply { set(songs("a", "b", "c"), 0) }
        assertEquals(1, q.nextIndex(auto = true))
        assertNull(q.previousIndex())
        q.moveTo(2)
        assertNull(q.nextIndex(auto = true))
        assertEquals(1, q.previousIndex())
    }

    @Test fun repeatAllWrapsBothWays() {
        val q = QueueModel().apply { set(songs("a", "b", "c"), 2); repeat = RepeatMode.ALL }
        assertEquals(0, q.nextIndex(auto = true))
        assertEquals(0, q.nextIndex(auto = false))
        q.moveTo(0)
        assertEquals(2, q.previousIndex())
    }

    /** Media3: a song ending replays under repeat one; Next moves on, and at the end stops as with repeat off. */
    @Test fun repeatOneReplaysOnlyWhenTheSongEndsByItself() {
        val q = QueueModel().apply { set(songs("a", "b"), 0); repeat = RepeatMode.ONE }
        assertEquals(0, q.nextIndex(auto = true))
        assertEquals(1, q.nextIndex(auto = false))
        q.moveTo(1)
        assertEquals(1, q.nextIndex(auto = true))
        assertNull(q.nextIndex(auto = false))
    }

    @Test fun shuffleStartsFromThePlayingSongAndOffGoesBackToTheQueuesOrder() {
        val q = QueueModel(Random(7)).apply { set(songs("a", "b", "c", "d", "e"), 2) }
        q.setShuffle(true)
        assertEquals("c", q.orderIds().first())
        assertEquals(5, q.orderIds().toSet().size)
        q.setShuffle(false)
        assertEquals(listOf("a", "b", "c", "d", "e"), q.orderIds())
        assertEquals("c", q.currentId())
    }

    /** HistoryShuffleOrder: Play next comes straight after the playing song; Add to queue at the end of the order. */
    @Test fun shuffledPlayNextAndAddToQueue() {
        val q = QueueModel(Random(1)).apply { set(songs("a", "b", "c", "d"), 0); setShuffle(true) }
        val before = q.orderIds()
        q.insertNext(songs("n"))
        assertEquals("n", q.entries[q.nextIndex(auto = false)!!].song.id)
        assertEquals(listOf("a", "n") + before.drop(1), q.orderIds())
        assertEquals("n", q.ids()[1]) // and in the queue, right after the playing song
        q.add(songs("z"))
        assertEquals("z", q.orderIds().last())
        assertEquals("z", q.ids().last())
    }

    /** What's been heard stays behind: Previous goes back to the song played last, even shuffled. */
    @Test fun shuffledPreviousGoesBackToTheSongPlayedLast() {
        val q = QueueModel(Random(3)).apply { set(songs("a", "b", "c", "d", "e"), 0); setShuffle(true) }
        val played = mutableListOf(q.currentId())
        repeat(3) { q.moveTo(q.nextIndex(auto = true)!!); played += q.currentId() }
        q.add(songs("x")) // added later: never slotted in among what was heard
        repeat(3) {
            q.moveTo(q.previousIndex()!!)
            played.removeAt(played.size - 1)
            assertEquals(played.last(), q.currentId())
        }
    }

    /**
     * As Android with its default settings (PlayerConnection.skipTo; "Tapping ahead skips the songs above it" off): a song
     * not heard yet plays next in the order, so Previous comes back, and the songs between stay to come after it.
     */
    @Test fun shuffledSkipToComesBackWithPrevious() {
        val q = QueueModel(Random(5)).apply { set(songs("a", "b", "c", "d", "e", "f"), 0); setShuffle(true) }
        val order = q.orderIds()
        val target = order[4]
        q.skipTo(q.ids().indexOf(target))
        assertEquals(target, q.currentId())
        assertEquals("a", q.entries[q.previousIndex()!!].song.id)
        assertEquals(listOf("a", target) + order.drop(1).filter { it != target }, q.orderIds())
    }

    /** Android (Q3, #604, "Played songs: a new shuffle" by default): a song already heard starts a fresh shuffle from it. */
    @Test fun shuffledSkipToAPlayedSongStartsAFreshShuffleFromIt() {
        val q = QueueModel(Random(11)).apply { set(songs("a", "b", "c", "d", "e", "f"), 0); setShuffle(true) }
        repeat(3) { q.moveTo(q.nextIndex(auto = true)!!) }
        val heard = q.orderIds()[1]
        q.skipTo(q.ids().indexOf(heard))
        assertEquals(heard, q.currentId())
        assertEquals(heard, q.orderIds().first())
        assertNull("a fresh start: nothing before it", q.previousIndex())
        assertEquals(6, q.orderIds().toSet().size)
    }

    @Test fun dragKeepsThePlayOrderAndThePlayingSong() {
        val q = QueueModel().apply { set(songs("a", "b", "c", "d"), 1) }
        q.move(0, 3)
        assertEquals(listOf("b", "c", "d", "a"), q.ids())
        assertEquals("b", q.currentId())
        assertEquals("c", q.entries[q.nextIndex(auto = false)!!].song.id)

        val s = QueueModel(Random(2)).apply { set(songs("a", "b", "c", "d"), 0); setShuffle(true) }
        val order = s.orderIds()
        s.move(3, 0)
        assertEquals(order, s.orderIds())
    }

    @Test fun removingThePlayingSongMovesToTheNextOneOrStopsAtTheEnd() {
        val q = QueueModel().apply { set(songs("a", "b", "c"), 1) }
        assertEquals(QueueModel.Removed.PLAYING_MOVED_ON, q.removeAt(1))
        assertEquals("c", q.currentId())
        assertEquals(QueueModel.Removed.NOT_PLAYING, q.removeAt(0))
        assertEquals("c", q.currentId())
        assertEquals(0, q.index)
        q.add(songs("d"))
        q.moveTo(1)
        assertEquals(QueueModel.Removed.PLAYING_WAS_LAST, q.removeAt(1))
        assertEquals("c", q.currentId())
    }

    @Test fun restoreKeepsTheSavedOrder() {
        val q = QueueModel(Random(9)).apply { set(songs("a", "b", "c", "d"), 2); setShuffle(true) }
        val r = QueueModel().apply { restore(q.entries.map { it.song }, q.index, true, q.playOrder()) }
        assertEquals(q.orderIds(), r.orderIds())
        assertEquals("c", r.currentId())
    }
}
