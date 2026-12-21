package com.prism.music

import androidx.media3.ui.AspectRatioFrameLayout
import com.prism.music.data.prefs.AppSettings
import com.prism.music.ui.player.resizeModeFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** #805 (1.8.9.6): Fill / Fit for a music video in full screen. Off is today's Fit. */
class VideoFillFullscreenTest {
    @Test fun offByDefaultSoFullScreenStaysFit() {
        val fill = AppSettings().player.videoFillFullscreen
        assertFalse(fill)
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_FIT, resizeModeFor(fill))
    }

    @Test fun onFullScreenUsesZoom() {
        val fill = AppSettings().player.copy(videoFillFullscreen = true).videoFillFullscreen
        assertEquals(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, resizeModeFor(fill))
    }
}
