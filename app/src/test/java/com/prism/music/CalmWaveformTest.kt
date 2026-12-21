package com.prism.music

import com.prism.music.data.SongWaves
import com.prism.music.data.prefs.ScrubberStyle
import com.prism.music.ui.player.waveformFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * #635 (1.8.9): while a song is being scanned, the Waveform progress bar shows a calm placeholder outline instead of
 * falling back to a plain line.
 */
class CalmWaveformTest {
    @Test fun calmPlaceholderHasExpectedLengthAndGentleAmplitude() {
        assertEquals(SongWaves.POINTS, SongWaves.CALM.size)
        assertTrue("calm bars should be visible but low-amplitude", SongWaves.CALM.all { it in 0.12f..0.42f })
    }

    @Test fun waveformForUsesCalmWhileScanningAndScannedOnceReady() {
        assertSame(SongWaves.CALM, waveformFor(ScrubberStyle.WAVE, null))
        val scanned = FloatArray(SongWaves.POINTS) { 0.8f }
        assertSame(scanned, waveformFor(ScrubberStyle.WAVE, scanned))
        assertNull(waveformFor(ScrubberStyle.HAIRLINE, null))
        assertNull(waveformFor(ScrubberStyle.RIBBONS, scanned))
    }
}
