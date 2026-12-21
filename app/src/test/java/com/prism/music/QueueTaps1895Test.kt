package com.prism.music

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.playback.HistoryShuffleOrder
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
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

/**
 * 1.8.9.5, on the real [com.prism.music.playback.PlayerConnection] with a real player:
 * - I197 (#731): starting a song radio keeps what was played in "Just played".
 * - I231 (#767): shuffled, with "Tapping ahead skips the songs above it", a tap on a song down "Next from" plays it and
 *   the order carries on after it; off, the songs above it still play after it, as before.
 */
@RunWith(RobolectricTestRunner::class)
class QueueTaps1895Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val list = (0 until 10).map { Song("s$it", "Song $it") }
    private val playlist = QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLtest")

    private fun settled(until: (AppSettings) -> Boolean) = runBlocking { withTimeout(10_000) { c.settings.flow.first(until) } }

    private fun comingFromNow(): List<String> {
        val t = player.currentTimeline
        val out = ArrayList<String>()
        var i = player.currentMediaItemIndex
        while (i != C.INDEX_UNSET && out.size < t.windowCount) {
            out += player.getMediaItemAt(i).mediaId
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, player.shuffleModeEnabled)
        }
        return out
    }

    @Before fun setUp() {
        runBlocking { c.settings.editNow { it.clear() } }
        settled { !it.behavior.queueTapSkips }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.smartShuffle.value = false
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        runBlocking { c.settings.editNow { it.clear() } }
    }

    @Test fun i197ASongRadioKeepsWhatWasPlayed() {
        c.player.playQueue(list, 3, playlist)
        c.player.refreshForTest()
        assertEquals(listOf(0, 1, 2), c.player.played.value.takeLast(3))
        c.player.playRadio(list[3])
        c.player.refreshForTest()
        assertEquals("the played songs stay", listOf("s0", "s1", "s2", "s3"), (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId })
        assertEquals("s3", player.currentMediaItem?.mediaId)
        assertEquals("still listed as played", listOf(0, 1, 2), c.player.played.value)
    }

    /** Release check P4: a song radio the explicit filter stops from starting doesn't leave "Radio started" waiting. */
    @Test fun aSongRadioThatCantStartAnnouncesNothing() {
        c.player.playQueue(list, 2, playlist)
        c.settings.setExplicitContent(com.prism.music.data.prefs.ExplicitContent.HIDE)
        settled { it.behavior.explicitContent == com.prism.music.data.prefs.ExplicitContent.HIDE }
        c.player.playRadio(Song("x1", "Explicit seed", explicit = true), announce = true)
        c.player.refreshForTest()
        assertFalse("nothing waits to be announced", c.player.radioNotice.isWaiting)
        assertEquals("the queue is as it was", listOf("s0", "s1", "s2", "s3", "s4", "s5", "s6", "s7", "s8", "s9"), ids())
    }

    @Test fun aSongRadioThatStartsStillAnnounces() {
        c.player.playQueue(list, 2, playlist)
        c.player.playRadio(Song("r1", "Radio seed"), announce = true)
        c.player.refreshForTest()
        assertEquals(true, c.player.radioNotice.isWaiting)
    }

    private fun shuffledAtTheFirst(): List<String> {
        c.player.playQueue(list, 0, playlist)
        c.player.toggleShuffle()
        assertEquals(true, player.shuffleModeEnabled)
        return comingFromNow()
    }

    @Test fun i231OffTheSongsAboveATappedOneStillPlayAfterIt() {
        val before = shuffledAtTheFirst()
        val tapped = before[4]
        c.player.skipTo(list.indexOfFirst { it.id == tapped })
        val after = comingFromNow()
        assertEquals(tapped, after.first())
        assertEquals("as before: the ones above it come next", before.subList(1, 4), after.subList(1, 4))
    }

    @Test fun i231OnTheOrderCarriesOnDownFromATappedOne() {
        c.settings.setQueueTapSkips(true)
        settled { it.behavior.queueTapSkips }
        val before = shuffledAtTheFirst()
        val tapped = before[4]
        c.player.skipTo(list.indexOfFirst { it.id == tapped })
        val after = comingFromNow()
        assertEquals(listOf(tapped) + before.subList(5, before.size), after)
        for (skipped in before.subList(1, 4)) assertFalse("$skipped is passed over", skipped in after)
        // They are in the history now, and Previous from the tapped song still comes back to where it was.
        assertEquals(before[0], player.currentTimeline.let { t ->
            player.getMediaItemAt(t.getPreviousWindowIndex(player.currentMediaItemIndex, Player.REPEAT_MODE_OFF, true)).mediaId
        })
    }

    private fun ids() = (0 until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId }

    @Test fun i197ShuffledTheSongsHeardStayInTheOrderHeard() {
        c.player.playQueue(list, 0, playlist)
        c.player.toggleShuffle()
        val order = comingFromNow()
        repeat(3) { player.seekToNextMediaItem() }
        assertEquals(order[3], player.currentMediaItem?.mediaId)
        c.player.playRadio(list.first { it.id == order[3] })
        c.player.refreshForTest()
        assertFalse(player.shuffleModeEnabled)
        assertEquals("only what was heard, in the order heard", order.take(4), ids())
        assertEquals(order[3], player.currentMediaItem?.mediaId)
    }

    @Test fun i197ARadioFromAnotherSongKeepsWhatWasPlayedAndThePlayingOne() {
        c.player.playQueue(list, 2, playlist)
        c.player.playRadio(Song("r1", "Radio seed"))
        c.player.refreshForTest()
        assertEquals(listOf("s0", "s1", "s2", "r1"), ids())
        assertEquals("r1", player.currentMediaItem?.mediaId)
        assertEquals(listOf(0, 1, 2), c.player.played.value)
    }

    @Test fun i231OnTheListenersQueuedSongsAreNotPassedOverInTheOrderAdded() {
        c.settings.setQueueTapSkips(true)
        c.settings.setAddToQueue(com.prism.music.data.prefs.AddToQueue.NEXT_IN_ORDER)
        settled { it.behavior.queueTapSkips && it.behavior.addToQueue == com.prism.music.data.prefs.AddToQueue.NEXT_IN_ORDER }
        shuffledAtTheFirst()
        c.player.addToQueue(Song("q1", "Queued one"))
        val before = comingFromNow()
        val at = before.indexOf("q1")
        assertEquals("the queued song comes next", 1, at)
        val tapped = before[4]
        c.player.skipTo((0 until player.mediaItemCount).first { player.getMediaItemAt(it).mediaId == tapped })
        val after = comingFromNow()
        assertEquals("the queued song follows the tapped one", listOf(tapped, "q1"), after.take(2))
        for (skipped in before.subList(2, 4)) assertFalse("$skipped is passed over", skipped in after)
    }
}
