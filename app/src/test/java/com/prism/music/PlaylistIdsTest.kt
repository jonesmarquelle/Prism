package com.prism.music

import com.prism.music.data.innertube.YouTubeMusic
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * L2 (1.8.8.5, #605): a playlist made in Prism from Liked songs (175 songs) that YouTube Music itself then couldn't
 * open ("There was a problem with the server [404]"). Only YouTube video ids go to YouTube now, once each: a local
 * file's, a feed episode's or any other id YouTube has no video for stays out of the request.
 */
class PlaylistIdsTest {
    @Test fun onlyYouTubeVideoIdsGoOnceEach() {
        val ids = listOf(
            "dQw4w9WgXcQ", // a video id
            "local:12345", // a file on the phone
            "rss:https://feed.example/ep1", // a podcast feed's episode
            "dQw4w9WgXcQ", // the same song twice
            "a-B_c1D2e3F", // dashes and underscores are fine
            "MPREb_abcdefghij", // an album id, not a video
            "", // nothing
        )
        assertEquals(listOf("dQw4w9WgXcQ", "a-B_c1D2e3F"), YouTubeMusic.videoIdsFor(ids))
    }
}
