package com.prism.music.playback

import com.prism.music.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Q4 (1.8.8.5, #405): one line under the queue's title, "42 songs · 2 hr 51 min": how many songs are still to come and
 * how long they last. Autoplay's suggestions aren't passed in, so they don't count.
 */
@RunWith(RobolectricTestRunner::class)
class QueueSummaryTest {
    private fun songs(vararg sec: Int) = sec.mapIndexed { i, s -> Song("s$i", "Song $i", durationSec = s) }

    @Test fun countAndLengthWithHours() {
        // 42 songs of 4:04 = 10,248 s = 2 h 50 min 48 s.
        assertEquals("42 songs · 2 hr 50 min", QueueEdit.summary(songs(*IntArray(42) { 244 })))
    }

    @Test fun underAnHourIsMinutesOnly() {
        assertEquals("3 songs · 11 min", QueueEdit.summary(songs(200, 240, 260)))
    }

    @Test fun oneSong() {
        assertEquals("1 song · 3 min", QueueEdit.summary(songs(200)))
    }

    @Test fun songsWithNoKnownLengthCountButAddNothing() {
        assertEquals("3 songs · 7 min", QueueEdit.summary(songs(200, 0, 240)))
        assertEquals("2 songs", QueueEdit.summary(songs(0, 0)))
    }

    @Test fun nothingToComeNoLine() {
        assertNull(QueueEdit.summary(emptyList()))
    }
}
