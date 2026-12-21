package com.prism.music.ui.player

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C13 (1.8.9.6): on the A16, Get Lucky's animated cover drew no frame for 10 to 12 s and nothing said why. A clip that
 * should move but shows no frame after [CLIP_STALL_LOG_MS] now leaves one line that tells loading, decoding and failing
 * apart, and whether the clip was set over another one still loaded.
 */
class CanvasStallLineTest {
    private val square = "https://mvod.itunes.apple.com/itunes-assets/HLSVideo116/v4/22/9d/a9/x/P629560320_default.m3u8"

    @Test fun loadedButNoFrameAfterALiveSwitch() {
        val line = com.prism.music.data.canvas.clipStallLine(square, CLIP_STALL_LOG_MS, Player.STATE_READY, true, "video/avc 360x360 avc1.64001f", 9_800, null, liveSwitch = true)
        assertEquals("no frame 5000 ms after P629560320_default.m3u8: ready, video video/avc 360x360 avc1.64001f, loaded 9800 ms, set over another clip", line)
    }

    @Test fun stillLoadingOnAFreshPlayer() {
        val line = com.prism.music.data.canvas.clipStallLine("$square?x=1", CLIP_STALL_LOG_MS, Player.STATE_BUFFERING, true, null, 0, null, liveSwitch = false)
        assertTrue(line, line.contains(": buffering, video none chosen, loaded 0 ms"))
        assertTrue(line, line.endsWith(", fresh player"))
        assertFalse("only the file's name, no query", line.contains("x=1"))
    }

    @Test fun failedAndHeld() {
        val line = com.prism.music.data.canvas.clipStallLine("file:///data/clip.mp4#0", 5_000, Player.STATE_IDLE, false, null, 0, "ERROR_CODE_DECODER_INIT_FAILED", liveSwitch = true)
        assertTrue(line, line.startsWith("no frame 5000 ms after clip.mp4: idle (held)"))
        assertTrue(line, line.contains(", error ERROR_CODE_DECODER_INIT_FAILED"))
    }

    @Test fun waitsLongerThanANormalStart() {
        // Animated covers and loops normally show within about 2.5 s on the A16 (1.8.9.5 C13): no line for those.
        assertTrue(CLIP_STALL_LOG_MS >= 4_000L)
    }
}
