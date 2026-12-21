package com.prism.music.playback

import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import com.prism.music.PrismApp
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import com.prism.music.ui.screens.LiveCollection
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * 1.9.0 I342 (#831): a playlist of more than 100 songs, played right away (before its pages had all loaded), queued only
 * what had loaded (the first page, 99 songs). Play and Shuffle now hand the player the pages still coming as `rest`.
 * A fake playlist of 250 songs in pages of 100, 100 and 50.
 */
@RunWith(RobolectricTestRunner::class)
class PlaylistPlayAllI342Test {
    private val app get() = ApplicationProvider.getApplicationContext<PrismApp>()
    private val c get() = app.container
    private lateinit var player: ExoPlayer

    private fun song(i: Int) = Song("s$i", "Song $i")
    private fun page(range: IntRange, next: String?) = YouTubeMusic.PlaylistChunk(range.map(::song), next, emptyMap())
    private val source = QueueSource(QueueKind.PLAYLIST, "Long list", originId = "PLlong")

    @Before fun setUp() {
        player = ExoPlayer.Builder(app).build()
        player.setShuffleOrder(HistoryShuffleOrder(IntArray(0)) { player.currentMediaItemIndex })
        c.player.testPlayer = player
        c.queue.source.value = QueueSource(QueueKind.OTHER, "")
    }

    @After fun tearDown() {
        c.player.testPlayer = null
        player.release()
    }

    /** The collection as the page loads it: 100 songs now, the rest page by page once [gate] opens. */
    private fun collection(gate: CompletableDeferred<Unit>): LiveCollection {
        val pages = mapOf("t2" to page(101..200, "t3"), "t3" to page(201..250, null))
        val first = CollectionPage("PLlong", CollectionKind.PLAYLIST, "Long list", "x", thumbnail = null, songs = (1..100).map(::song), continuation = "t2")
        return LiveCollection(first, c.scope, { token -> gate.await(); pages.getValue(token) }, retryDelayMs = 0L)
    }

    private fun waitForCount(n: Int) {
        val end = System.currentTimeMillis() + 15_000
        while (player.mediaItemCount < n && System.currentTimeMillis() < end) {
            shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    @Test fun playRightAwayStillQueuesTheWholePlaylist() {
        val gate = CompletableDeferred<Unit>()
        val live = collection(gate)
        val now = live.songs.value
        assertEquals(100, now.size)
        // Play, while pages 2 and 3 are still loading.
        c.player.playQueue(now, 0, source, rest = live.restAfter(now))
        gate.complete(Unit)
        waitForCount(250)
        assertEquals(250, player.mediaItemCount)
        assertEquals((1..250).map { "s$it" }, (0 until 250).map { player.getMediaItemAt(it).mediaId })
    }

    @Test fun shuffleRightAwayStillQueuesTheWholePlaylist() {
        val gate = CompletableDeferred<Unit>()
        val live = collection(gate)
        val now = live.songs.value
        c.player.playQueue(now, 0, source, shuffle = true, rest = live.restAfter(now))
        gate.complete(Unit)
        waitForCount(250)
        assertEquals((1..250).map { "s$it" }.toSet(), (0 until 250).map { player.getMediaItemAt(it).mediaId }.toSet())
        assertEquals("no song twice", 250, player.mediaItemCount)
    }

    @Test fun nothingToWaitForWhenThePlaylistIsAllIn() = runBlocking {
        val gate = CompletableDeferred<Unit>().also { it.complete(Unit) }
        val live = collection(gate)
        withTimeout(10_000) { live.loadingMore.let { f -> f.first { !it } } }
        assertNull(live.restAfter(live.songs.value))
    }
}
