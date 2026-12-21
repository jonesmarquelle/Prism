package com.prism.music.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.upstream.Allocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * I75: on a phone whose apps get a 48 MB heap (Firebase's Android 10 phone; budget phones such as #103's Honor X6a),
 * Prism ran out of memory seconds into the first skip-blend of a queue of WAV files. The main player loaded the whole
 * queue ahead (4 × 40 s of WAV = 28 MB, under its 32 MB cap), and the blend's second player then loaded the ending song
 * (up to 13 MB) on top. Each player's loading is driven here the way ExoPlayer drives it, 64 KB at a time, until its
 * load control says stop, and what it holds is counted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlayerBuffersTest {
    private val mb = 1024L * 1024
    /** 44.1 kHz stereo 16-bit, as the in-app test's tones. */
    private val wavBytesPerSecond = 44_100L * 4

    /** What a player with [control] has loaded of a long local WAV queue when its load control stops it. */
    private fun loadedBytes(control: DefaultLoadControl, aheadSeconds: Int = 600): Long {
        val id = PlayerId("buffers-test")
        val item = MediaItem.fromUri(Uri.parse("file:///data/user/0/com.prism.music/files/queue.wav"))
        val timeline = SinglePeriodTimeline(aheadSeconds * 1_000_000L, true, false, false, null, item)
        val period = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))
        control.onPrepared(id)
        val allocator = control.getAllocator(id)
        val held = ArrayList<Allocation>()
        var bytes = 0L
        fun params() = LoadControl.Parameters(id, timeline, period, 0, bytes * 1_000_000 / wavBytesPerSecond, 1f, true, false, androidx.media3.common.C.TIME_UNSET, androidx.media3.common.C.TIME_UNSET)
        while (bytes < aheadSeconds * wavBytesPerSecond && control.shouldContinueLoading(params())) {
            held += allocator.allocate()
            bytes += allocator.individualAllocationLength
        }
        assertEquals(bytes, allocator.totalBytesAllocated.toLong())
        control.onReleased(id)
        return bytes
    }

    @Test fun onA48MbHeapBothPlayersTogetherHoldAtMostThreeEighthsOfIt() {
        val heap = 48 * mb
        val main = loadedBytes(PlayerBuffers.mainLoadControl(300_000, heap))
        val tail = loadedBytes(PlayerBuffers.tailLoadControl(60_000, heap))
        // Before: 32 MB + 10.6 MB (60 s of WAV under the tail's 13 MB) = 42.6 MB of a 48 MB heap.
        assertTrue("main ${main / mb} MB + blend ${tail / mb} MB within 3/8 of a 48 MB heap", main + tail <= heap * 3 / 8)
        // Still well ahead: half a minute of a WAV (minutes of a stream) for the main player, the ending's 35 s blend
        // and lead-in of a 256 kbps stream many times over for the blend's.
        assertTrue("main still loads ${main / wavBytesPerSecond} s of a WAV ahead", main >= 30 * wavBytesPerSecond)
        assertTrue("blend's player still loads ${tail / mb} MB", tail >= 4 * mb)
    }

    @Test fun withRoomNothingChanges() {
        for (heap in listOf(128 * mb, 256 * mb, 512 * mb)) {
            assertEquals(32 * 1024 * 1024, PlayerBuffers.mainBytes(heap))
            assertEquals(DefaultLoadControl.DEFAULT_AUDIO_BUFFER_SIZE, PlayerBuffers.tailBytes(heap))
            // The main player: the whole queue up to 32 MB (here 190 s of WAV), as before.
            assertEquals(32 * mb, loadedBytes(PlayerBuffers.mainLoadControl(300_000, heap)))
            // The blend's: 60 s of WAV (10.6 MB, under Media3's 13 MB), as before.
            val tail = loadedBytes(PlayerBuffers.tailLoadControl(60_000, heap))
            assertTrue("blend's player loads 60 s: ${tail / wavBytesPerSecond} s", tail in 60 * wavBytesPerSecond..61 * wavBytesPerSecond)
        }
    }

    @Test fun aTinyHeapStillLoadsSomething() {
        assertEquals(2 * 1024 * 1024, PlayerBuffers.tailBytes(8 * mb))
        assertEquals(4 * 1024 * 1024, PlayerBuffers.mainBytes(16 * mb))
    }
}
