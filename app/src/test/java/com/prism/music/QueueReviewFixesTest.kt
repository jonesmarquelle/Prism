package com.prism.music

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueEdit
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.playback.queuedMark
import com.prism.music.playback.queuedTest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * 1.8.9 release check, on the real [com.prism.music.playback.PlayerConnection] with a real player:
 * - N1: `removeAt` with a stale index (past the end) does nothing instead of throwing.
 * - N2: taking out an added copy takes its song out of "Next in queue" even when a played copy of it still carries the mark.
 * - N4: "Play next" on one of two unmarked copies of a song marks only that one (the other stays the list's).
 */
@RunWith(RobolectricTestRunner::class)
class QueueReviewFixesTest {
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

    /** What the queue lists under "Next in queue" and under "Next from". */
    private fun sections(): Pair<List<String>, List<String>> {
        val ahead = order().drop(order().indexOf(player.currentMediaItemIndex) + 1)
        val mine = player.queuedTest(c.queue.userQueued.value, ahead)
        val s = QueueEdit.sections(ahead, mine) { false }
        return s.queued.map { player.getMediaItemAt(it).mediaId } to s.upcoming.map { player.getMediaItemAt(it).mediaId }
    }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        settled { it.behavior.addToQueue == AddToQueue.AT_THE_END }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.userQueued.value = emptySet()
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        c.queue.userQueued.value = emptySet()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    @Test fun n1AStaleIndexRemovesNothingAndDoesntThrow() {
        c.player.playQueue(list.take(3), 0, playlist)
        c.player.removeAt(3)
        c.player.removeAt(99)
        c.player.removeAt(-1)
        assertEquals(3, player.mediaItemCount)
        c.player.removeAt(2)
        assertEquals(2, player.mediaItemCount)
    }

    @Test fun n2RemovingTheAddedCopyIgnoresAPlayedCopysMark() {
        c.settings.setAddToQueue(AddToQueue.NEXT_IN_ORDER)
        settled { it.behavior.addToQueue == AddToQueue.NEXT_IN_ORDER }
        c.player.playQueue(list, 0, playlist)
        c.player.addToQueue(list[6])
        player.seekTo(1, 0) // the added copy plays, then it's behind
        player.seekTo(6, 0) // the list's s5, with its own s6 next
        c.player.addToQueue(list[6]) // a second added copy, still to come
        val marked = (0 until player.mediaItemCount).filter { player.getMediaItemAt(it).queuedMark }
        assertEquals("a played added copy and one still to come: $marked", 2, marked.size)
        val coming = marked.first { it > player.currentMediaItemIndex }
        c.player.removeAt(coming)
        assertEquals("the list's own copy of s6 isn't 'Next in queue'", emptyList<String>(), sections().first)
    }

    @Test fun n4PlayNextOnOneOfTwoUnmarkedCopiesMarksOnlyThatOne() {
        val twice = listOf(list[0], list[1], list[2], list[1], list[4])
        c.player.playQueue(twice, 0, playlist)
        c.player.moveNext(listOf(3))
        assertEquals("only the one moved is under Next in queue", listOf("s1"), sections().first)
        val marks = (0 until player.mediaItemCount).count { player.getMediaItemAt(it).queuedMark }
        assertTrue("one copy carries the mark", marks == 1)
    }
}
