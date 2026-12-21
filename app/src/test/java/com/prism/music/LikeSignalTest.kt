package com.prism.music

import androidx.test.core.app.ApplicationProvider
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.sync.SyncSignal
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.concurrent.atomic.AtomicInteger

/**
 * A16 retest of 7bfa0534: a like or an unlike on the phone starts home sync (a scan in a few seconds), as a dislike or a
 * tag does. Before, a like waited for the next sync started by something else.
 */
@RunWith(RobolectricTestRunner::class)
class LikeSignalTest {
    private val song = Song("vid_likesig1", "Made-up Signal", listOf(ArtistRef("Made-up Artist", "UCmadeup")), durationSec = 200)

    @Test fun aLikeOrAnUnlikeSignalsHomeSync() {
        val app = ApplicationProvider.getApplicationContext<PrismApp>()
        val lib = app.container.library
        val signals = AtomicInteger()
        val before = SyncSignal.listener
        SyncSignal.listener = { signals.incrementAndGet() }
        try {
            lib.setLiked(song, true)
            waitFor { signals.get() >= 1 && runBlocking { app.container.db.songs().get(song.id)?.liked } == true }
            lib.setLiked(song, false)
            waitFor { signals.get() >= 2 && runBlocking { app.container.db.songs().get(song.id)?.liked } == false }
            assertEquals(2, signals.get())
        } finally {
            SyncSignal.listener = before
        }
    }

    private fun waitFor(what: () -> Boolean) {
        val by = System.currentTimeMillis() + 10_000
        while (!what() && System.currentTimeMillis() < by) Thread.sleep(20)
        assertTrue("in time", what())
    }
}
