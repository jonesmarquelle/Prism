package com.prism.music.playback

import com.prism.music.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #620: "Save the queue", signed in, sends YouTube Music only what it can hold. */
class QueueSaveTest {
    private fun yt(n: Int) = Song(id = "vid%08d".format(n), title = "Song $n")
    private fun local(n: Int) = Song(id = "${Song.LOCAL_PREFIX}$n", title = "File $n")

    @Test fun phoneFilesStayOutAndAreCounted() {
        val songs = listOf(yt(1), local(7), yt(2), local(8), local(7), yt(3))
        val pick = QueueEdit.forYouTube(songs)
        assertEquals(listOf(yt(1).id, yt(2).id, yt(3).id), pick.ids)
        assertEquals(2, pick.phoneFilesLeftOut)
    }

    @Test fun liveStreamsAndEpisodesStayOut() {
        val songs = listOf(yt(1), yt(2).copy(isLive = true), yt(3).copy(isEpisode = true), Song(id = "${Song.RSS_PREFIX}abc", title = "Feed", isEpisode = true), yt(4))
        val pick = QueueEdit.forYouTube(songs)
        assertEquals(listOf(yt(1).id, yt(4).id), pick.ids)
        assertEquals(0, pick.phoneFilesLeftOut)
    }

    @Test fun orderKeptOnceEachAndCappedAfterFiltering() {
        // 50 phone files first: the cap of 300 counts only what's sent, so all 300 YouTube songs still go.
        val songs = (1..50).map { local(it) } + (1..320).map { yt(it) } + listOf(yt(5), yt(1))
        val pick = QueueEdit.forYouTube(songs)
        assertEquals(QueueEdit.SAVE_MAX, pick.ids.size)
        assertEquals((1..300).map { yt(it).id }, pick.ids)
        assertEquals(50, pick.phoneFilesLeftOut)
    }

    @Test fun aQueueOfPhoneFilesOnlySendsNothing() {
        val pick = QueueEdit.forYouTube(listOf(local(1), local(2), local(3)))
        assertTrue(pick.ids.isEmpty())
        assertEquals(3, pick.phoneFilesLeftOut)
    }
}
