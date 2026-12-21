package com.prism.music.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * I92 second read (Neon): the notification's buttons on the song a skip-blend shows. "Not for me" on the last song in
 * the queue (repeat off) has nothing to go on to: a Next there restarted the disliked song. "Ahead 30 s" stops a second
 * before the end, in a blend as outside one.
 */
class NotificationBlendButtonsTest {
    private class Queue(private val items: List<MediaItem>) : Timeline() {
        override fun getWindowCount() = items.size
        override fun getWindow(windowIndex: Int, window: Window, defaultPositionProjectionUs: Long): Window =
            window.set(items[windowIndex].mediaId, items[windowIndex], null, 0, 0, 0, true, false, null, 0, C.TIME_UNSET, windowIndex, windowIndex, 0)
        override fun getPeriodCount() = items.size
        override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
            period.set(items[periodIndex].mediaId, items[periodIndex].mediaId, periodIndex, C.TIME_UNSET, 0)
        override fun getIndexOfPeriod(uid: Any) = items.indexOfFirst { it.mediaId == uid }
        override fun getUidOfPeriod(periodIndex: Int): Any = items[periodIndex].mediaId
    }
    private val three = Queue(listOf("a", "b", "c").map { MediaItem.Builder().setMediaId(it).build() })

    @Test fun nothingAfterTheLastSongWithRepeatOff() {
        assertTrue(hasNextAfter(three, 0, Player.REPEAT_MODE_OFF, false))
        assertTrue(hasNextAfter(three, 1, Player.REPEAT_MODE_OFF, false))
        assertFalse(hasNextAfter(three, 2, Player.REPEAT_MODE_OFF, false))
        // Repeat one moves on as if off, like Player's own Next.
        assertFalse(hasNextAfter(three, 2, Player.REPEAT_MODE_ONE, false))
        assertTrue(hasNextAfter(three, 2, Player.REPEAT_MODE_ALL, false))
        assertFalse("not in the queue", hasNextAfter(three, 5, Player.REPEAT_MODE_ALL, false))
    }

    @Test fun aheadThirtyStopsASecondBeforeTheEnd() {
        assertEquals(40_000L, ahead30(10_000, 200_000))
        assertEquals(199_000L, ahead30(190_000, 200_000))
        assertEquals(40_000L, ahead30(10_000, C.TIME_UNSET))
        assertEquals(0L, ahead30(0, 500))
    }
}
