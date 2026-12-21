package com.prism.music

import com.prism.music.ui.player.clampBestPartMs
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * #643 (1.8.9): "Your best part" crashed with IllegalArgumentException on a 0-length song because
 * `ms.coerceIn(0L, duration - 1_000L)` passed a negative maximum when `duration` was 1 ms.
 */
class BestPartZeroLengthTest {
    @Test fun zeroAndSubSecondSongsNeverThrowAndClampToZero() {
        assertEquals(0L, clampBestPartMs(0L, 0L))
        assertEquals(0L, clampBestPartMs(0L, 1L))
        assertEquals(0L, clampBestPartMs(5_000L, 1L))
        assertEquals(0L, clampBestPartMs(-5_000L, 500L))
        assertEquals(0L, clampBestPartMs(500L, 999L))
    }

    @Test fun normalSongsClampToValidRange() {
        assertEquals(0L, clampBestPartMs(-5_000L, 180_000L))
        assertEquals(45_000L, clampBestPartMs(45_000L, 180_000L))
        assertEquals(179_000L, clampBestPartMs(200_000L, 180_000L))
    }
}
