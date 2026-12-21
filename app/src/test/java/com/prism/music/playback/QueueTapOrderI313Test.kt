package com.prism.music.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AddToQueue
import com.prism.music.data.prefs.AppSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 1.9.0 I313 (#829): with "Add to queue puts songs: Next, in the order added", tapping a song further down in the queue
 * carries the listener's queued songs along (the default, owner-approved in 1.8.8.5). With "Tapping ahead skips the songs
 * above it" on, and not shuffled, the tapped song plays in place and every song above it, queued ones too, is skipped.
 */
@RunWith(RobolectricTestRunner::class)
class QueueTapOrderI313Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val playlist = QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest")
    private fun songs(vararg ids: String) = ids.map { Song(it, "Song $it") }
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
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

    private fun sections(): Pair<List<String>, List<String>> {
        val ahead = order().drop(order().indexOf(player.currentMediaItemIndex) + 1)
        val mine = player.queuedTest(c.queue.userQueued.value, ahead)
        val s = QueueEdit.sections(ahead, mine) { false }
        return s.queued.map { player.getMediaItemAt(it).mediaId } to s.upcoming.map { player.getMediaItemAt(it).mediaId }
    }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        settled { it.behavior.addToQueue == AddToQueue.AT_THE_END && !it.behavior.queueTapSkips }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.source.value = QueueSource(QueueKind.OTHER, "")
        c.queue.autoplayStart.value = -1
        c.queue.userQueued.value = emptySet()
        c.queue.smartShuffle.value = false
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        c.queue.userQueued.value = emptySet()
        c.queue.autoplayStart.value = -1
        runBlocking { c.settings.editNow { it.clear() } }
        idle()
    }

    private fun nextInOrder(tapSkips: Boolean = false) {
        c.settings.setAddToQueue(AddToQueue.NEXT_IN_ORDER)
        c.settings.setQueueTapSkips(tapSkips)
        settled { it.behavior.addToQueue == AddToQueue.NEXT_IN_ORDER && it.behavior.queueTapSkips == tapSkips }
    }

    @Test fun tappingLaterSongInQueueDoesNotJumpAheadOfQueuedSongs() {
        nextInOrder(tapSkips = true)
        c.player.playQueue(songs("p0", "p1", "p2", "p3", "p4"), 0, playlist)
        c.player.addToQueue(Song("A", "Added A"))
        c.player.addToQueue(Song("B", "Added B"))
        assertEquals(listOf("p0", "A", "B", "p1", "p2", "p3", "p4"), ids())
        assertEquals(listOf("A", "B") to listOf("p1", "p2", "p3", "p4"), sections())

        // Tap p3 further down in the queue itself.
        c.player.skipTo(5)
        assertEquals("p3", player.currentMediaItem?.mediaId)
        assertEquals("queue order stays as it was", listOf("p0", "A", "B", "p1", "p2", "p3", "p4"), ids())
        assertEquals("p3 plays in place, queued songs before it are skipped past", listOf("p3", "p4"), comingFromNow())
        assertEquals(emptyList<String>() to listOf("p4"), sections())
    }

    @Test fun tappingSecondQueuedSongDoesNotMoveFirstQueuedSongAfterIt() {
        nextInOrder(tapSkips = true)
        c.player.playQueue(songs("p0", "p1", "p2"), 0, playlist)
        c.player.addToQueue(Song("A", "Added A"))
        c.player.addToQueue(Song("B", "Added B"))
        c.player.addToQueue(Song("C", "Added C"))
        // Tap B (index 2): A stays behind, C still follows B.
        c.player.skipTo(2)
        assertEquals("B", player.currentMediaItem?.mediaId)
        assertEquals(listOf("p0", "A", "B", "C", "p1", "p2"), ids())
        assertEquals(listOf("B", "C", "p1", "p2"), comingFromNow())
        assertEquals(listOf("C") to listOf("p1", "p2"), sections())
    }

    @Test fun skippingPastQueuedCopyDoesNotMarkListsLaterCopyAsQueued() {
        nextInOrder(tapSkips = true)
        c.player.playQueue(songs("p0", "p1", "p2", "p3", "A"), 0, playlist)
        c.player.addToQueue(Song("A", "Added A"))
        // Queue: p0, A (added), p1, p2, p3, A (list's copy).
        c.player.skipTo(4) // tap p3
        assertEquals("p3", player.currentMediaItem?.mediaId)
        assertEquals(emptyList<String>() to listOf("A"), sections())
        assertFalse("skipped queued song cleared from userQueued", "A" in c.queue.userQueued.value)
    }

    @Test fun withTheSwitchOffTheQueuedSongsStillComeAlong() {
        nextInOrder(tapSkips = false)
        c.player.playQueue(songs("p0", "p1", "p2", "p3", "p4"), 0, playlist)
        c.player.addToQueue(Song("A", "Added A"))
        c.player.addToQueue(Song("B", "Added B"))
        c.player.skipTo(5) // tap p3
        assertEquals("p3", player.currentMediaItem?.mediaId)
        assertEquals(listOf("p3", "A", "B", "p4"), comingFromNow())
        assertEquals(listOf("A", "B") to listOf("p4"), sections())
    }
}
