package com.prism.music

import com.prism.music.ui.player.EdgeFade
import com.prism.music.ui.player.VIDEO_EDGE_FADE
import com.prism.music.ui.player.videoEdgeFade
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** I267 (1.8.9.6): no hard line where the music video's bottom edge meets the player's gradient. */
class VideoEdgeFadeTest {
    @Test fun aVideoShorterThanItsAreaFadesOverItsOwnBottom() {
        // A 16:9 video fitted in a box 1080 wide and 1200 tall: 607.5 tall, with the background above and below it.
        val e = videoEdgeFade(fill = false, videoAspect = 16f / 9f, areaW = 1080f, areaH = 1200f)
        assertTrue("a fade is passed", e.share > 0f)
        assertTrue("it ends at the video's bottom, above the area's", e.inset > 0f)
        assertEquals("the video's bottom edge", (1200f - 607.5f) / 2f / 1200f, e.inset, 0.001f)
        assertEquals("a share of the video's own height", VIDEO_EDGE_FADE * 607.5f / 1200f, e.share, 0.001f)
        assertTrue(e.share + e.inset <= 1f)
    }

    @Test fun aVideoThatReachesTheBottomFadesOverTheAreasLastShare() {
        assertEquals(EdgeFade(VIDEO_EDGE_FADE, 0f), videoEdgeFade(fill = true, videoAspect = 16f / 9f, areaW = 1080f, areaH = 1200f))
        // Fitted, but as tall as the area allows.
        assertEquals(EdgeFade(VIDEO_EDGE_FADE, 0f), videoEdgeFade(fill = false, videoAspect = 0.9f, areaW = 1080f, areaH = 1200f))
    }

    @Test fun noFadeAskedOrNoAreaYetIsNone() {
        assertEquals(EdgeFade(0f, 0f), videoEdgeFade(fill = false, videoAspect = 1.78f, areaW = 1080f, areaH = 1200f, fade = 0f))
        assertEquals(EdgeFade(0f, 0f), videoEdgeFade(fill = true, videoAspect = 1.78f, areaW = 0f, areaH = 0f))
    }

    @Test fun anUnknownVideoSizeIsTakenAsFilling() {
        assertEquals(EdgeFade(VIDEO_EDGE_FADE, 0f), videoEdgeFade(fill = false, videoAspect = 0f, areaW = 1080f, areaH = 1200f))
    }
}
