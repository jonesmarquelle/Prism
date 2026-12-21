package com.prism.music.playback

import androidx.media3.common.C
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #510: the outputs Media3 can change speed and pitch on (its processors run), and the ones it can't. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SpeedOutputTest {
    @Test fun sixteenBitPcmPlaysTheSpeed() {
        assertTrue(SpeedOutput.plays(C.ENCODING_PCM_16BIT, offload = false, tunneling = false))
    }

    @Test fun floatPcmSkipsTheProcessorsSoPlaysAtOneOnly() {
        assertFalse(SpeedOutput.plays(C.ENCODING_PCM_FLOAT, offload = false, tunneling = false))
    }

    @Test fun offloadTunnelingAndEncodedOutputPlayAtOneOnly() {
        assertFalse(SpeedOutput.plays(C.ENCODING_PCM_16BIT, offload = true, tunneling = false))
        assertFalse(SpeedOutput.plays(C.ENCODING_PCM_16BIT, offload = false, tunneling = true))
        assertFalse(SpeedOutput.plays(C.ENCODING_AC3, offload = false, tunneling = false))
    }
}
