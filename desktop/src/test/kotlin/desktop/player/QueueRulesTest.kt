package desktop.player

import com.prism.music.data.model.Song
import desktop.player.DesktopPlayer.Companion.StartKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Playback page's queue settings in the queue itself (the phone's PlayerConnection and HistoryShuffleOrder rules). */
class QueueRulesTest {
    private fun songs(vararg ids: String) = ids.map { Song(it, "Song $it") }
    private fun QueueModel.ids() = entries.map { it.song.id }
    private fun QueueModel.orderIds() = playOrder().map { entries[it].song.id }
    private fun QueueModel.currentId() = current?.song?.id

    /** A shuffled queue a..f in the order given (queue indices), playing [at]. */
    private fun shuffled(order: List<Int>, at: Int) = QueueModel().apply { restore(songs("a", "b", "c", "d", "e", "f"), at, true, order) }

    @Test fun shuffledAClickFurtherDownPlaysNextAndTheSkippedStillFollow() {
        val q = shuffled(listOf(0, 1, 2, 3, 4, 5), 1)
        q.skipTo(4, tapSkips = false, playedNewShuffle = true, carryQueued = false)
        assertEquals("e", q.currentId())
        assertEquals(listOf("a", "b", "e", "c", "d", "f"), q.orderIds())
    }

    @Test fun withQueueTapSkipsTheSongsAboveArePassedOver() {
        val q = shuffled(listOf(0, 1, 2, 3, 4, 5), 1)
        q.skipTo(4, tapSkips = true, playedNewShuffle = true, carryQueued = false)
        assertEquals("e", q.currentId())
        // c and d go behind, among what's been heard; Previous from e still comes back to b; f follows e.
        assertEquals(listOf("a", "c", "d", "b", "e", "f"), q.orderIds())
        assertEquals(1, q.previousIndex())
        assertEquals(5, q.nextIndex(auto = false))
    }

    @Test fun queueTapSkipsKeepsTheListenersOwnQueuedSongsWithNextInOrder() {
        val q = QueueModel().apply { set(songs("a", "b", "c", "d"), 0, shuffled = true) }
        q.restore(songs("a", "b", "c", "d"), 0, true, listOf(0, 1, 2, 3))
        q.insertNext(songs("x")) // a, x, b, c, d; x is the listener's
        assertEquals(listOf("a", "x", "b", "c", "d"), q.orderIds())
        q.skipTo(q.ids().indexOf("c"), tapSkips = true, playedNewShuffle = true, carryQueued = true)
        assertEquals("c", q.currentId())
        assertEquals("b is passed over (behind a), x follows c", listOf("b", "a", "c", "x", "d"), q.orderIds())
    }

    @Test fun aPlayedSongClickedStartsANewShuffleOrKeepsTheOrder() {
        val q = shuffled(listOf(0, 1, 2, 3, 4, 5), 3)
        q.skipTo(1, tapSkips = false, playedNewShuffle = false, carryQueued = false)
        assertEquals("b", q.currentId())
        assertEquals("Keep the order", listOf("a", "b", "c", "d", "e", "f"), q.orderIds())
        val r = shuffled(listOf(0, 1, 2, 3, 4, 5), 3)
        r.skipTo(1, tapSkips = false, playedNewShuffle = true, carryQueued = false)
        assertEquals("a new shuffle starts from it", "b", r.orderIds().first())
    }

    @Test fun inOrderTheListenersQueuedSongsFollowAClickWithNextInOrder() {
        val q = QueueModel().apply { set(songs("a", "b", "c", "d"), 0, shuffled = false) }
        q.insertNext(songs("y")) // a, y, b, c, d
        q.skipTo(q.ids().indexOf("c"), tapSkips = false, playedNewShuffle = true, carryQueued = true)
        assertEquals("c", q.currentId())
        assertEquals(listOf("a", "b", "c", "y", "d"), q.ids())
        // Without the setting the queued song is left behind.
        val r = QueueModel().apply { set(songs("a", "b", "c", "d"), 0, shuffled = false) }
        r.insertNext(songs("y"))
        r.skipTo(r.ids().indexOf("c"), tapSkips = false, playedNewShuffle = true, carryQueued = false)
        assertEquals(listOf("a", "y", "b", "c", "d"), r.ids())
    }

    @Test fun addToQueueGoesBeforeAutoplaysSongs() {
        val q = QueueModel().apply { set(songs("a", "b"), 0, shuffled = false) }
        q.addAutoplay(songs("r1", "r2"))
        q.add(songs("x"))
        assertEquals(listOf("a", "b", "x", "r1", "r2"), q.ids())
        // Already into Autoplay's songs: after what else is queued, before the next suggestion.
        q.moveTo(q.ids().indexOf("r1"))
        q.add(songs("y"))
        q.add(songs("z"))
        assertEquals(listOf("a", "b", "x", "r1", "y", "z", "r2"), q.ids())
        assertTrue(q.entries.first { it.song.id == "r1" }.auto)
        assertTrue(q.entries.first { it.song.id == "x" }.queued)
    }

    @Test fun nextInOrderShuffledGoesAfterTheLastQueuedSongInThePlayOrder() {
        val q = shuffled(listOf(5, 2, 0, 4, 1, 3), 5)
        q.addInOrder(songs("x"))
        q.addInOrder(songs("y"))
        val order = q.orderIds()
        assertEquals("f plays, then x, then y", listOf("f", "x", "y"), order.take(3))
        assertEquals(8, order.size)
    }

    @Test fun keepShuffleOnlyCarriesOverToALaterList() {
        // As Prism comes: its own Shuffle, else off.
        assertFalse(DesktopPlayer.carryShuffle(was = true, keep = false, kind = StartKind.LIST, asked = false))
        assertTrue(DesktopPlayer.carryShuffle(was = false, keep = false, kind = StartKind.LIST, asked = true))
        // Kept on: a list keeps it; radios, single songs and episodes don't.
        assertTrue(DesktopPlayer.carryShuffle(was = true, keep = true, kind = StartKind.LIST, asked = false))
        assertFalse(DesktopPlayer.carryShuffle(was = false, keep = true, kind = StartKind.LIST, asked = false))
        assertFalse(DesktopPlayer.carryShuffle(was = true, keep = true, kind = StartKind.RADIO, asked = false))
        assertFalse(DesktopPlayer.carryShuffle(was = true, keep = true, kind = StartKind.SINGLE, asked = false))
        val one = QueueSource(QueueSource.Kind.ALBUM, "al1")
        assertTrue(one.sameList(QueueSource(QueueSource.Kind.ALBUM, "al1")))
        assertFalse(one.sameList(QueueSource(QueueSource.Kind.PLAYLIST, "al1")))
        assertFalse(QueueSource.NONE.sameList(QueueSource.NONE))
        assertEquals(StartKind.SPOKEN, DesktopPlayer.startKind(QueueSource.NONE, listOf(Song("e", "E", isEpisode = true), Song("f", "F")), 0))
        assertEquals(StartKind.SINGLE, DesktopPlayer.startKind(QueueSource.NONE, songs("a"), 0))
    }
}
