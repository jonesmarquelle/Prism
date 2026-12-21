package com.prism.music.playback

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import java.io.File

/**
 * 1.8.9.5 (I257, #787): Smart Shuffle turned back into plain shuffle, its ✦ marks gone, after Android ended Prism in the
 * background: queue.json didn't hold it.
 */
@RunWith(RobolectricTestRunner::class)
class SmartShuffleRestore1895Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private var service: ServiceController<PlaybackService>? = null
    private val queueFile get() = File(app.filesDir, "queue.json")

    private val own = (0 until 12).map { Song("own$it", "Own $it") }
    private val picks = listOf(Song("pick0", "Pick 0"), Song("pick1", "Pick 1"))
    /** Two picks among the list's songs, as Smart Shuffle puts them in. */
    private val songs = own.take(3) + picks[0] + own.subList(3, 7) + picks[1] + own.drop(7)
    private val playlist = QueueSource(QueueKind.PLAYLIST, "A playlist", originId = "PLmine")

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun clearQueueState() {
        c.queue.source.value = QueueSource(QueueKind.OTHER, "")
        c.queue.autoplayStart.value = -1
        c.queue.userQueued.value = emptySet()
        c.queue.smartShuffle.value = false
        c.queue.smartPicks.value = emptySet()
    }

    @Before fun setUp() {
        queueFile.delete()
        File(app.filesDir, "queue-place.json").delete()
        clearQueueState()
    }

    @After fun tearDown() {
        end()
        clearQueueState()
        queueFile.delete()
        File(app.filesDir, "queue-place.json").delete()
        idle()
    }

    private fun startService(): PlaybackService {
        val s = Robolectric.buildService(PlaybackService::class.java).create()
        service = s
        idle()
        return s.get()
    }

    private fun end() {
        service?.let { runCatching { it.destroy() } }
        service = null
        PlaybackServices.running = null
    }

    private fun order(p: ExoPlayer): List<String> {
        val t = p.currentTimeline
        val out = ArrayList<String>()
        var i = t.getFirstWindowIndex(p.shuffleModeEnabled)
        while (i != C.INDEX_UNSET && out.size < t.windowCount) {
            out += p.getMediaItemAt(i).mediaId
            i = t.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, p.shuffleModeEnabled)
        }
        return out
    }

    /**
     * A shuffled playlist with its ✦ picks, saved as the service ends; returns the play order. Nothing is run between
     * Smart Shuffle going on and the end, so the first service asks YouTube for nothing.
     */
    private fun saveShuffled(smart: Boolean): List<String> {
        val s = startService()
        val p = s.player
        c.queue.source.value = playlist
        p.setMediaItems(songs.map { it.toMediaItem() }, 0, 0)
        // The song playing first, then the rest back to front: an order a new shuffle wouldn't hit on.
        p.setShuffleOrder(HistoryShuffleOrder(intArrayOf(0) + (songs.lastIndex downTo 1).toList().toIntArray()) { p.currentMediaItemIndex })
        p.shuffleModeEnabled = true
        idle()
        val order = order(p)
        if (smart) {
            c.queue.smartShuffle.value = true
            c.queue.smartPicks.value = picks.map { it.id }.toSet()
        }
        end()
        idle()
        return order
    }

    private fun field(s: PlaybackService, name: String): Any? =
        PlaybackService::class.java.getDeclaredField(name).apply { isAccessible = true }.get(s)

    @Test fun aRestartKeepsSmartShuffleItsPicksAndTheOrder() {
        val order = saveShuffled(smart = true)
        // A new process knows nothing of the queue.
        clearQueueState()
        val s = startService()
        val p = s.player
        assertTrue("Smart Shuffle on", c.queue.smartShuffle.value)
        assertTrue("shuffle on", p.shuffleModeEnabled)
        assertEquals(picks.map { it.id }.toSet(), c.queue.smartPicks.value)
        assertEquals(order, order(p))
        // It goes on as before: more picks as the songs play.
        assertTrue("Smart Shuffle may add to it", c.queue.smartAllowed())
        assertEquals("PLmine", c.queue.source.value.originId)
        // The restore itself asks for none.
        assertNull("no search for picks", field(s, "smartJob"))
        assertEquals(songs.size, p.mediaItemCount)
    }

    /** The service ended and came back while the app lived on: the queue's source still allows Smart Shuffle. */
    @Test fun aServiceRestartedInTheSameProcessKeepsAddingPicks() {
        val order = saveShuffled(smart = true)
        val s = startService()
        assertTrue(c.queue.smartShuffle.value)
        assertTrue(c.queue.smartAllowed())
        assertEquals(picks.map { it.id }.toSet(), c.queue.smartPicks.value)
        assertEquals(order, order(s.player))
        assertNull(field(s, "smartJob"))
    }

    /** queue.json as 1.8.9 wrote it. */
    @Test fun aQueueSavedByAnOlderVersionComesBackAsPlainShuffle() {
        val list = InnerTube.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Song.serializer()), own.take(4))
        queueFile.writeText("""{"songs":$list,"index":1,"positionMs":0,"title":"A playlist","shuffle":true,"shuffleOrder":[1,3,0,2]}""")
        val p = startService().player
        assertTrue(p.shuffleModeEnabled)
        assertEquals(listOf("own1", "own3", "own0", "own2"), order(p))
        assertFalse(c.queue.smartShuffle.value)
        assertEquals(emptySet<String>(), c.queue.smartPicks.value)
        assertEquals(QueueSource(QueueKind.OTHER, "A playlist"), c.queue.source.value)
    }

    @Test fun smartShuffleOffComesBackOff() {
        val order = saveShuffled(smart = false)
        clearQueueState()
        val p = startService().player
        assertTrue(p.shuffleModeEnabled)
        assertEquals(order, order(p))
        assertFalse(c.queue.smartShuffle.value)
        assertEquals(emptySet<String>(), c.queue.smartPicks.value)
        assertEquals(QueueSource(QueueKind.OTHER, "A playlist"), c.queue.source.value)
    }

    /** A list started as the service comes up doesn't take the saved queue's Smart Shuffle. */
    @Test fun aQueueAlreadyStartedIsNotGivenTheSavedOnesSmartShuffle() {
        saveShuffled(smart = true)
        clearQueueState()
        // As [PlayerConnection.playQueue] leaves it before the player is there.
        c.queue.source.value = QueueSource(QueueKind.ALBUM, "Another")
        startService()
        assertFalse(c.queue.smartShuffle.value)
        assertEquals(emptySet<String>(), c.queue.smartPicks.value)
    }

    /** A pick the listener keeps (its ✦ goes) is saved, though the queue itself doesn't change. */
    @Test fun aKeptPickStaysKeptAfterTheNextRestart() {
        saveShuffled(smart = true)
        clearQueueState()
        startService()
        val before = queueFile.readText()
        c.queue.smartPicks.value = setOf(picks[1].id)
        idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        val until = System.currentTimeMillis() + 15_000
        while (queueFile.readText() == before) {
            assertTrue("timed out waiting for the save", System.currentTimeMillis() < until)
            idle(); Thread.sleep(20)
        }
        end()
        idle()
        clearQueueState()
        startService()
        assertTrue(c.queue.smartShuffle.value)
        assertEquals(setOf(picks[1].id), c.queue.smartPicks.value)
    }
}
