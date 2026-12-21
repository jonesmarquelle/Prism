package com.prism.music.playback

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which sources ask their decoder for float PCM: hi-res lossless ones in Lossless mode, nothing else. */
@androidx.annotation.OptIn(UnstableApi::class)
class FloatRequestTest {
    private fun audio(mime: String, pcmEncoding: Int = Format.NO_VALUE): Format =
        Format.Builder().setSampleMimeType(mime).setChannelCount(2).setSampleRate(48_000).setPcmEncoding(pcmEncoding).build()

    private val compressed = listOf(
        audio(MimeTypes.AUDIO_OPUS), audio(MimeTypes.AUDIO_AAC), audio(MimeTypes.AUDIO_MPEG), audio(MimeTypes.AUDIO_VORBIS),
        audio(MimeTypes.AUDIO_E_AC3), audio(MimeTypes.AUDIO_OPUS, C.ENCODING_PCM_FLOAT), audio(MimeTypes.AUDIO_AAC, C.ENCODING_PCM_24BIT),
    )
    private val sixteenBitLossless = listOf(
        audio(MimeTypes.AUDIO_FLAC, C.ENCODING_PCM_16BIT), audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_16BIT),
        audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_8BIT), audio(MimeTypes.AUDIO_ALAC, C.ENCODING_PCM_16BIT),
    )
    private val hiRes = listOf(
        audio(MimeTypes.AUDIO_FLAC, C.ENCODING_PCM_24BIT), audio(MimeTypes.AUDIO_FLAC, C.ENCODING_PCM_32BIT),
        audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_24BIT), audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_32BIT),
        audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_FLOAT), audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_24BIT_BIG_ENDIAN),
        audio(MimeTypes.AUDIO_ALAC, C.ENCODING_PCM_24BIT),
    )

    @Test fun compressedFormatsNeverAskForFloat() {
        compressed.forEach { assertFalse(it.sampleMimeType, FloatRequest.asks(it, lossless = true)) }
    }

    @Test fun sixteenBitLosslessDoesNotAskForFloat() {
        sixteenBitLossless.forEach { assertFalse("${it.sampleMimeType} ${it.pcmEncoding}", FloatRequest.asks(it, lossless = true)) }
    }

    @Test fun losslessOfUnknownDepthDoesNotAskForFloat() {
        // As the FLAC guard did: FLAC from a container that doesn't give the depth stays at 16-bit.
        assertFalse(FloatRequest.asks(audio(MimeTypes.AUDIO_FLAC), lossless = true))
        assertFalse(FloatRequest.asks(audio(MimeTypes.AUDIO_ALAC), lossless = true))
    }

    @Test fun hiResSourcesAskForFloatInLosslessMode() {
        hiRes.forEach { assertTrue("${it.sampleMimeType} ${it.pcmEncoding}", FloatRequest.asks(it, lossless = true)) }
    }

    @Test fun nothingAsksForFloatWithLosslessOff() {
        (compressed + sixteenBitLossless + hiRes).forEach { assertFalse(FloatRequest.asks(it, lossless = false)) }
    }
}
