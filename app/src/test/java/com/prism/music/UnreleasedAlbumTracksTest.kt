package com.prism.music

import com.prism.music.data.innertube.Parser
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.playback.OfflineQueue
import com.prism.music.ui.screens.isCollectionRowDimmed
import com.prism.music.ui.screens.playableCollectionSongs
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.8.9.5 I169: an album track YouTube greys out (GREY_OUT, or a disabled play button) keeps its real id and is marked
 * `unavailable`: shown dimmed and left out of a whole list that is queued, but a tap on that row still tries to play it.
 * A greyed row without any video id isn't listed, as before.
 */
class UnreleasedAlbumTracksTest {
    private fun row(videoId: String?, title: String, grey: Boolean, disabledButton: Boolean = false): String {
        val policy = if (grey) """"musicItemRendererDisplayPolicy": "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT",""" else ""
        val id = if (videoId != null) """"playlistItemData": {"videoId": "$videoId"},""" else ""
        val overlay = if (disabledButton) """"overlay": {"musicItemThumbnailOverlayRenderer": {"content": {"musicPlayButtonRenderer": {"disabled": "true"}}}},""" else ""
        return """
        {
          $policy $id $overlay
          "flexColumns": [
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "$title"}]}}},
            {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Artist"}]}}}
          ],
          "fixedColumns": [{"musicResponsiveListItemFixedColumnRenderer": {"text": {"runs": [{"text": "3:20"}]}}}]
        }
        """.trimIndent()
    }

    private fun parse(json: String) = Parser.responsive(Json.parseToJsonElement(json).jsonObject)

    @Test fun greyedTrackWithAVideoIdKeepsItAndIsUnavailable() {
        val grey = (parse(row("vidGrey2", "Coming Soon", grey = true)) as SongItem).song
        val disabled = (parse(row("vidGrey3", "Disabled", grey = false, disabledButton = true)) as SongItem).song
        val normal = (parse(row("vidOk1", "Single", grey = false)) as SongItem).song
        assertEquals("vidGrey2", grey.id); assertTrue(grey.unavailable)
        assertEquals("vidGrey3", disabled.id); assertTrue(disabled.unavailable)
        assertEquals("vidOk1", normal.id); assertFalse(normal.unavailable)
    }

    @Test fun greyedTrackWithoutAVideoIdIsNotListed() {
        assertNull(parse(row(null, "Mystery Bonus", grey = true)))
    }

    private val ok1 = Song(id = "a", title = "A")
    private val grey = Song(id = "g", title = "G", unavailable = true)
    private val ok2 = Song(id = "b", title = "B")
    private val album = listOf(ok1, grey, ok2)

    @Test fun playOnAnAlbumQueuesTheOthersAndTheRowIsDimmed() {
        assertEquals(listOf("a", "b"), playableCollectionSongs(album, ready = null).map { it.id })
        assertTrue(isCollectionRowDimmed(grey, null))
        assertFalse(isCollectionRowDimmed(ok1, null))
        val (kept, at) = OfflineQueue.withoutGreyed(album, 0)!!
        assertEquals(listOf("a", "b"), kept.map { it.id }); assertEquals(0, at)
    }

    @Test fun aTapOnTheGreyedRowStillStartsIt() {
        val q = playableCollectionSongs(album, null, keep = grey)
        assertEquals(listOf("a", "g", "b"), q.map { it.id })
        val (kept, at) = OfflineQueue.withoutGreyed(album, 1)!!
        assertEquals("g", kept[at].id)
        assertEquals(3, kept.size)
    }

    @Test fun aDirectQueueOfOnlyThatSongStartsIt() {
        val (kept, at) = OfflineQueue.withoutGreyed(listOf(grey), 0)!!
        assertEquals(listOf("g"), kept.map { it.id }); assertEquals(0, at)
    }

    @Test fun shuffleLeavesGreyedOutEvenWhenTheStartIndexLandsOnIt() {
        val (kept, _) = OfflineQueue.withoutGreyed(album, 1, shuffle = true)!!
        assertEquals(listOf("a", "b"), kept.map { it.id })
    }
}
