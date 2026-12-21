package com.prism.music.playback

import android.content.Context
import android.media.AudioFormat
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * Which decoders are asked for float PCM. Lossless mode turns on the sink's float output so 24-bit files keep
 * their resolution, and Media3 then asks *every* decoder for float. A decoder that hands back float (or 24/32-bit)
 * makes `DefaultAudioSink` skip every audio processor: speed and pitch, Sing, EdgeSilence, TransitionFx, the
 * headphone EQ, Spatial, the normalizer, the level meter, the chain's visualizer tee (since I106 [VisualizerSink] taps
 * that path itself) and Mix's shift. So only hi-res
 * sources ask: raw PCM (WAV and the like), FLAC or ALAC known to be 24-bit, 32-bit or float. Compressed formats
 * (Opus, AAC, MP3, Vorbis, ...) and 16-bit lossless never do, whatever the device's decoder would do with it; a
 * lossless file of unknown depth doesn't either.
 *
 * Before 1.8.8.5 only FLAC was guarded: Samsung's FLAC decoder (`c2.sec.flac.decoder`) takes the request for 16-bit
 * files but still writes 16-bit samples, which then play as float: twice as fast and as harsh noise (#25, 44.1 kHz
 * / 16-bit FLAC on a Galaxy A55; 24-bit files were fine).
 */
@UnstableApi
object FloatRequest {
    private val LOSSLESS = setOf(MimeTypes.AUDIO_RAW, MimeTypes.AUDIO_FLAC, MimeTypes.AUDIO_ALAC, MimeTypes.AUDIO_WAV)

    /** Whether [format]'s decoder is asked for float PCM, with Lossless mode [lossless]. */
    fun asks(format: Format, lossless: Boolean): Boolean = lossless && isHiRes(format)

    /** A lossless source known to be deeper than 16 bits. */
    fun isHiRes(format: Format): Boolean = format.sampleMimeType in LOSSLESS && isDeep(format.pcmEncoding)

    private fun isDeep(encoding: Int) = encoding == C.ENCODING_PCM_24BIT || encoding == C.ENCODING_PCM_32BIT ||
        encoding == C.ENCODING_PCM_FLOAT || encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN
}

/**
 * The audio renderer of every player Prism builds (the main one and Mix's second player, which also plays the
 * skip-blend's tail and the transition editor's previews): Media3's own, except that a decoder is asked for float
 * only by [FloatRequest]'s rule. The sink offers float only in Lossless mode, so the request is only ever taken away.
 * Once the phone's own decoder has failed on an Apple Lossless file (I85), it leaves the ALAC Prism's decoder plays to
 * [AlacFallbackRenderer], which [install] puts right after it.
 */
@UnstableApi
class FlacFloatGuardRenderer(
    context: Context,
    selector: MediaCodecSelector,
    enableDecoderFallback: Boolean,
    handler: Handler?,
    listener: AudioRendererEventListener?,
    sink: AudioSink,
) : MediaCodecAudioRenderer(context, selector, enableDecoderFallback, handler, listener, sink) {

    override fun getMediaFormat(format: Format, codecMimeType: String, codecMaxInputSize: Int, codecOperatingRate: Float): MediaFormat {
        val mediaFormat = super.getMediaFormat(format, codecMimeType, codecMaxInputSize, codecOperatingRate)
        // Media3 set the key only because the sink offers float, which it does only in Lossless mode.
        if (!FloatRequest.asks(format, lossless = true) && mediaFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
            if (Build.VERSION.SDK_INT >= 29) mediaFormat.removeKey(MediaFormat.KEY_PCM_ENCODING)
            else mediaFormat.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
        }
        return mediaFormat
    }

    override fun supportsFormat(mediaCodecSelector: MediaCodecSelector, format: Format): Int =
        if (AlacFallback.takes(format)) RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        else super.supportsFormat(mediaCodecSelector, format)

    companion object {
        /**
         * Swaps the stock audio renderer [DefaultRenderersFactory.buildAudioRenderers] made for this one, with Prism's
         * ALAC decoder after it on the same sink (I85). The track selector picks the first renderer that takes a
         * format, so the phone's decoder plays ALAC until it has failed on it.
         */
        fun install(
            out: ArrayList<Renderer>,
            context: Context,
            selector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            sink: AudioSink,
            handler: Handler,
            listener: AudioRendererEventListener,
        ) {
            val i = out.indexOfFirst { it is MediaCodecAudioRenderer }
            if (i < 0) return
            out[i] = FlacFloatGuardRenderer(context, selector, enableDecoderFallback, handler, listener, sink)
            out.add(i + 1, AlacFallbackRenderer(handler, listener, sink))
        }
    }
}
