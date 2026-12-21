package com.prism.music.playback

import android.content.Context
import android.media.AudioFormat
import android.media.MediaFormat
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * What the audio renderer both players use ([FlacFloatGuardRenderer]) asks a decoder for. Lossless mode turns on the
 * sink's float output, and Media3 then asks every decoder for float PCM; a decoder that honours that for a stream
 * (Opus, AAC) would make the sink skip every audio processor (speed, Sing, EQ, Spatial, normalizer, the visualizer).
 * Only hi-res sources may ask for float.
 */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(UnstableApi::class)
class FloatRequestRendererTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    /** The PCM encoding [format]'s decoder is asked for, or null when none is asked (the decoder's own choice). */
    private fun requested(format: Format, lossless: Boolean = true): Int? {
        // The sink PlaybackService and the Mix second player build: float output on exactly when Lossless is.
        val sink = DefaultAudioSink.Builder(context).setEnableFloatOutput(lossless).build()
        val renderer = FlacFloatGuardRenderer(context, MediaCodecSelector.DEFAULT, false, null, null, sink)
        val getMediaFormat = FlacFloatGuardRenderer::class.java.getDeclaredMethod(
            "getMediaFormat", Format::class.java, String::class.java, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val mediaFormat = getMediaFormat.invoke(renderer, format, format.sampleMimeType, 4096, -1f) as MediaFormat
        return if (mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) mediaFormat.getInteger(MediaFormat.KEY_PCM_ENCODING) else null
    }

    private fun audio(mime: String, pcmEncoding: Int = Format.NO_VALUE, rate: Int = 48_000): Format =
        Format.Builder().setSampleMimeType(mime).setChannelCount(2).setSampleRate(rate).setPcmEncoding(pcmEncoding).build()

    @Test fun opusDecoderIsNotAskedForFloat() {
        assertNull(requested(audio(MimeTypes.AUDIO_OPUS)))
    }

    @Test fun aacDecoderIsNotAskedForFloat() {
        assertNull(requested(audio(MimeTypes.AUDIO_AAC, rate = 44_100)))
    }

    @Test fun mp3AndVorbisDecodersAreNotAskedForFloat() {
        assertNull(requested(audio(MimeTypes.AUDIO_MPEG, rate = 44_100)))
        assertNull(requested(audio(MimeTypes.AUDIO_VORBIS)))
    }

    @Test fun sixteenBitFlacIsNotAskedForFloat() {
        assertNull(requested(audio(MimeTypes.AUDIO_FLAC, C.ENCODING_PCM_16BIT, 44_100)))
    }

    @Test fun twentyFourBitFlacStillAsksForFloat() {
        assertEquals(AudioFormat.ENCODING_PCM_FLOAT, requested(audio(MimeTypes.AUDIO_FLAC, C.ENCODING_PCM_24BIT, 96_000)))
    }

    @Test fun hiResWavStillAsksForFloatAndSixteenBitWavDoesNot() {
        assertEquals(AudioFormat.ENCODING_PCM_FLOAT, requested(audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_24BIT, 96_000)))
        assertEquals(AudioFormat.ENCODING_PCM_FLOAT, requested(audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_32BIT, 96_000)))
        assertEquals(AudioFormat.ENCODING_PCM_FLOAT, requested(audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_FLOAT, 96_000)))
        assertNull(requested(audio(MimeTypes.AUDIO_RAW, C.ENCODING_PCM_16BIT, 44_100)))
    }

    @Test fun nothingAsksForFloatWithLosslessOff() {
        assertNull(requested(audio(MimeTypes.AUDIO_FLAC, C.ENCODING_PCM_24BIT, 96_000), lossless = false))
        assertNull(requested(audio(MimeTypes.AUDIO_OPUS), lossless = false))
    }
}
