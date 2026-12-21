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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Q3 (1.8.8.5, #604), on the real [com.prism.music.playback.PlayerConnection] with a real player: shuffled, a song that
 * already played, tapped (in the queue's Played, or on its list's page), starts the queue again from it: every other song
 * of the queue comes after it, in a fresh order, the ones already heard included. It used to play the songs not yet
 * heard only, so after a few the queue ran out.
 */
@RunWith(RobolectricTestRunner::class)
class ShuffleTapPlayedTest {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private val list = (0 until 8).map { Song("s$it", "Song $it") }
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
        settled { !it.behavior.keepShuffle }
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.smartShuffle.value = false
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
        c.queue.smartShuffle.value = false
        runBlocking { c.settings.editNow { it.clear() } }
    }

    /** Plays the first song, then on through [n] more, shuffle on after the first. */
    private fun playSome(n: Int) {
        c.player.playQueue(list, 0, playlist)
        c.player.toggleShuffle()
        assertTrue(player.shuffleModeEnabled)
        repeat(n) { player.seekToNextMediaItem() }
    }

    @Test fun inTheQueueAPlayedSongStartsTheWholeQueueAgainFromIt() {
        playSome(5)
        c.player.skipTo(0)
        val coming = comingFromNow()
        assertEquals("s0", coming.first())
        assertEquals("every song of the queue, once", list.map { it.id }.sorted(), coming.sorted())
        assertTrue("shuffle is still on", player.shuffleModeEnabled)
    }

    @Test fun inTheQueueASongNotYetPlayedStillJumpsAsBefore() {
        playSome(1)
        val before = comingFromNow()
        val target = before[3]
        c.player.skipTo(list.indexOfFirst { it.id == target })
        // What was still to come stays still to come; nothing played comes round again.
        assertEquals(before.drop(1).filter { it != target }.toSet() + target, comingFromNow().toSet())
    }

    @Test fun onTheListPageATapWhileShuffledStartsAFreshShuffleFromIt() {
        playSome(5)
        c.player.playQueue(list, 2, playlist)
        val coming = comingFromNow()
        assertEquals("s2", coming.first())
        assertEquals(list.map { it.id }.sorted(), coming.sorted())
        assertTrue("the list's own page keeps shuffle on while that list plays shuffled", player.shuffleModeEnabled)
    }
}
