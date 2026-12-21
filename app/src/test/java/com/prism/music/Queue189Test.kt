package com.prism.music

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.PlayedTap
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueDrag
import com.prism.music.playback.QueueEdit
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.playback.addedCopyComing
import com.prism.music.playback.queuedMark
import com.prism.music.playback.queuedTest
import com.prism.music.playback.replaceKeepingOrder
import com.prism.music.playback.toMediaItem
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 1.8.9, the queue, on the real [com.prism.music.playback.PlayerConnection] with a real player:
 * - I96 (#668, #671): shuffled, a tap on a played song with "Keep the order" leaves the order alone (as it comes, a new
 *   shuffle from it, [ShuffleTapPlayedTest]).
 * - I111: one Add to queue adds one song, and one row under "Next in queue", though the list has that song coming too.
 * - I113 (#677): a song dragged across "Next in queue"'s edge changes sides.
 * - I116 (#678): how fast the queue scrolls under a row held at its top or bottom.
 */
@RunWith(RobolectricTestRunner::class)
class Queue189Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val list = (0 until 8).map { Song("s$it", "Song $it") }
    private val playlist = QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest")

    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    private fun order(): List<Int> {
        val t = player.currentTimeline
        val out = ArrayList<Int>()
        var i = t.getFirstWindowIndex(player.shuffleModeEnabled)
        while (i != C.INDEX_UNSET && out.size < t.windowCount) {
            out += i
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        return out
    }

    private fun ids() = order().map { player.getMediaItemAt(it).mediaId }
    private fun comingFromNow() = ids().drop(order().indexOf(player.currentMediaItemIndex))

    /** What the queue lists under "Next in queue" and under "Next from". */
    private fun sections(): Pair<List<String>, List<String>> {
        val ahead = order().drop(order().indexOf(player.currentMediaItemIndex) + 1)
        val mine = player.queuedTest(c.queue.userQueued.value, ahead)
        val s = QueueEdit.sections(ahead, mine) { false }
        return s.queued.map { player.getMediaItemAt(it).mediaId } to s.upcoming.map { player.getMediaItemAt(it).mediaId }
    }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        settled { it.behavior.playedTap == PlayedTap.NEW_SHUFFLE && it.behavior.addToQueue == AddToQueue.AT_THE_END }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.smartShuffle.value = false
        c.queue.userQueued.value = emptySet()
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        c.queue.smartShuffle.value = false
        c.queue.userQueued.value = emptySet()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    private fun choose(mode: AddToQueue) {
        c.settings.setAddToQueue(mode)
        settled { it.behavior.addToQueue == mode }
    }

    private fun keepOrder() {
        c.settings.setPlayedTap(PlayedTap.KEEP_ORDER)
        settled { it.behavior.playedTap == PlayedTap.KEEP_ORDER }
    }

    /** Plays the list, shuffles it and goes on five songs. */
    private fun shuffledFiveIn() {
        c.player.playQueue(list, 0, playlist)
        c.player.toggleShuffle()
        assertTrue(player.shuffleModeEnabled)
        repeat(5) { player.seekToNextMediaItem() }
    }

    // ---- I96

    @Test fun i96AsItComesAPlayedSongIsStillANewShuffle() {
        assertEquals(PlayedTap.NEW_SHUFFLE, AppSettings().behavior.playedTap)
    }

    @Test fun i96KeepTheOrderInTheQueueLeavesTheShuffledOrderAlone() {
        keepOrder()
        shuffledFiveIn()
        val before = ids()
        val target = order()[1]
        c.player.skipTo(target)
        assertEquals(before, ids())
        assertEquals(target, player.currentMediaItemIndex)
        assertTrue(player.shuffleModeEnabled)
    }

    @Test fun i96KeepTheOrderOnTheListsOwnPageToo() {
        keepOrder()
        shuffledFiveIn()
        val before = ids()
        val played = player.getMediaItemAt(order()[2]).mediaId
        c.player.playTapped(list, list.indexOfFirst { it.id == played }, playlist)
        assertEquals(before, ids())
        assertEquals(played, player.currentMediaItem?.mediaId)
    }

    @Test fun i96ANotYetPlayedSongOrAnotherListIsAsBefore() {
        keepOrder()
        shuffledFiveIn()
        val target = order()[7]
        c.player.skipTo(target)
        // Not played: it moves up to be next, as ever.
        assertEquals(order().indexOf(target), 6)
        c.player.playTapped(list, 0, QueueSource(QueueKind.PLAYLIST, "Another", originId = "PLother"))
        assertEquals(QueueSource(QueueKind.PLAYLIST, "Another", originId = "PLother"), c.queue.source.value)
        assertEquals("s0", player.currentMediaItem?.mediaId)
    }

    // ---- I111

    private fun oneAddAddsOne(mode: AddToQueue, id: String) {
        choose(mode)
        c.player.playQueue(list, 0, playlist)
        c.player.addToQueue(list.first { it.id == id })
        assertEquals("one song more", list.size + 1, player.mediaItemCount)
        assertEquals("$mode $id", 2, ids().count { it == id })
    }

    @Test fun i111OneTapAddsOneAtTheEnd() {
        oneAddAddsOne(AddToQueue.AT_THE_END, "s1")
        // The list's own copy of the next song stays the list's.
        assertEquals(emptyList<String>(), sections().first)
        assertEquals("s1", sections().second.last())
        assertTrue(player.getMediaItemAt(order().last()).queuedMark)
    }

    @Test fun i111OneTapAddsOneNextInTheOrderAdded() {
        oneAddAddsOne(AddToQueue.NEXT_IN_ORDER, "s1")
        // It showed both under "Next in queue": the added one and the list's right after it.
        assertEquals(listOf("s1"), sections().first)
        assertEquals(list.drop(1).map { it.id }, sections().second)
        // And the next add went after the list's copy.
        c.player.addToQueue(list[5])
        assertEquals(listOf("s1", "s5"), sections().first)
        assertEquals(listOf("s0", "s1", "s5", "s1", "s2"), comingFromNow().take(5))
    }

    @Test fun i111TheListsCopyPlayingLeavesTheAddedOneQueued() {
        choose(AddToQueue.AT_THE_END)
        c.player.playQueue(list, 0, playlist)
        c.player.addToQueue(list[1])
        assertEquals(setOf("s1"), c.queue.userQueued.value)
        assertTrue(!player.getMediaItemAt(1).queuedMark)
    }

    @Test fun i111AnotherFormOfAQueuedSongKeepsItsMark() {
        c.player.playQueue(list, 0, playlist)
        c.player.addToQueue(list[3])
        val at = player.mediaItemCount - 1
        player.replaceKeepingOrder(at, list[3].toMediaItem("video3"))
        assertTrue(player.getMediaItemAt(at).queuedMark)
    }

    /** Review: the first of two added copies starting doesn't take the second out of "Next in queue". */
    @Test fun i111TheFirstOfTwoAddedCopiesPlayingKeepsTheSecond() {
        c.player.playQueue(list, 0, playlist)
        c.player.addToQueue(list[6])
        c.player.addToQueue(list[6])
        val copies = (0 until player.mediaItemCount).filter { player.getMediaItemAt(it).let { m -> m.mediaId == "s6" && m.queuedMark } }
        assertEquals(2, copies.size)
        player.seekTo(copies[0], 0)
        assertTrue("the second added copy is still to come", player.addedCopyComing("s6"))
        player.seekTo(copies[1], 0)
        assertTrue("the last one playing: none to come", !player.addedCopyComing("s6"))
    }

    /** Review: an added copy swiped away takes its song out of "Next in queue" (the list's copy stays the list's); Undo puts it back. */
    @Test fun i111RemovingTheAddedCopyLeavesTheListsCopyTheLists() {
        choose(AddToQueue.NEXT_IN_ORDER)
        c.player.playQueue(list, 0, playlist)
        c.player.addToQueue(list[1])
        assertEquals(listOf("s1"), sections().first)
        val added = (0 until player.mediaItemCount).first { player.getMediaItemAt(it).queuedMark }
        val undo = c.player.removeForUndo(added)!!
        assertEquals(emptyList<String>(), sections().first)
        assertEquals(list.drop(1).map { it.id }, sections().second)
        undo()
        assertEquals(listOf("s1"), sections().first)
    }

    // ---- I113

    private data class E(val index: Int, val uid: String)
    private val q1 = E(1, "q1")
    private val q2 = E(2, "q2")
    private val a = E(3, "a")
    private val b = E(4, "b")
    private val uid: (E?) -> String = { it?.uid ?: "h-next" }

    @Test fun i113AQueuedSongPastAPlaylistSongLeavesTheQueue() {
        val slots = listOf(q1, q2, null, a, b)
        // q2: over the heading, then over a.
        val drop = QueueEdit.dropped(slots, QueueDrag("q2", 2), 2, uid)!!
        assertEquals(a, drop.target)
        assertTrue(drop.after)
        assertEquals(false, drop.queued)
        // Only past the heading: the order stays, the side changes.
        val heading = QueueEdit.dropped(slots, QueueDrag("q2", 1), 2, uid)!!
        assertNull(heading.target)
        assertEquals(false, heading.queued)
    }

    @Test fun i113APlaylistSongDraggedIntoTheQueueJoinsIt() {
        val drop = QueueEdit.dropped(listOf(q1, q2, null, a, b), QueueDrag("a", -2), 2, uid)!!
        assertEquals(q2, drop.target)
        assertEquals(true, drop.queued)
        // Without headings: the queued songs' places say it.
        val plain = QueueEdit.dropped(listOf(q1, q2, a, b), QueueDrag("a", -1), 2, uid)!!
        assertEquals(true, plain.queued)
        assertEquals(false, QueueEdit.dropped(listOf(q1, q2, a, b), QueueDrag("q1", 3), 2, uid)!!.queued)
    }

    @Test fun i113WithinOneSideNothingChangesSides() {
        val slots = listOf(q1, q2, null, a, b)
        assertNull(QueueEdit.dropped(slots, QueueDrag("q1", 1), 2, uid)!!.queued)
        assertNull(QueueEdit.dropped(slots, QueueDrag("a", 1), 2, uid)!!.queued)
        assertNull(QueueEdit.dropped(slots, QueueDrag("a", 0), 2, uid))
    }

    @Test fun i113ThePlayerMovesItAndTheSectionsFollow() {
        choose(AddToQueue.NEXT_IN_ORDER)
        c.player.playQueue(list.take(4), 0, playlist)
        c.player.addToQueue(Song("x", "X"))
        c.player.addToQueue(Song("y", "Y"))
        assertEquals(listOf("x", "y") to listOf("s1", "s2", "s3"), sections())
        // y dragged past s1: out of the queue.
        c.player.move(2, 3)
        c.player.setQueued(3, false)
        assertEquals(listOf("x") to listOf("s1", "y", "s2", "s3"), sections())
        // s2 dragged up between x and nothing: into it.
        c.player.move(4, 1)
        c.player.setQueued(1, true)
        assertEquals(listOf("s2", "x") to listOf("s1", "y", "s3"), sections())
    }

    // ---- I116

    @Test fun i116TheQueueScrollsOnlyNearItsEnds() {
        fun at(top: Float) = QueueDrag.edgeScroll(top, top + 50f, 0f, 1000f, zone = 80f, max = 14f)
        assertEquals(0f, at(400f), 0f)
        assertTrue(at(930f) > 0f)
        assertTrue(at(30f) < 0f)
        assertTrue("faster further in", at(950f) > at(900f))
        assertEquals("at most", 14f, at(1200f), 0.01f)
        assertEquals(-14f, at(-300f), 0.01f)
    }
}
