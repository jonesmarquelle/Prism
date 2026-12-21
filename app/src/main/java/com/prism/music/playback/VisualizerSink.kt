package com.prism.music.playback

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer

/**
 * I106 (#673): the visualizer's ear on the Lossless float path. With float output on, `DefaultAudioSink` sends hi-res
 * PCM (24-bit FLAC and the like) past Prism's whole processor chain (see [FlacFloatGuardRenderer]), so the chain's
 * [VisualizerTap] tee never sees it and the bars stand still. This sink hands those buffers to the tap instead, as the
 * sink takes them: only the bytes the inner sink consumed in each call (a buffer can come back several times), read in
 * place (no copy), and only while a visualizer is on screen.
 *
 * Everything else (16-bit sources, compressed streams, Lossless off) still goes through the chain and its tee; this
 * sink then only forwards. [floatOutput] must be the inner sink's own `setEnableFloatOutput` value.
 */
@UnstableApi
class VisualizerSink(sink: AudioSink, private val floatOutput: Boolean) : ForwardingAudioSink(sink) {
    // The input format while it skips the chain; 0 channels otherwise. Set as the sink is configured: every buffer
    // after that is in the new format (the old one's leftovers drain through the old chain, which has its own tee).
    @Volatile private var encoding = 0
    @Volatile private var channels = 0
    @Volatile private var rate = 0

    override fun configure(audioSinkConfig: AudioSink.AudioSinkConfig) {
        super.configure(audioSinkConfig)
        val format = audioSinkConfig.format
        val bypassesChain = skipsChain(floatOutput, format.sampleMimeType, format.pcmEncoding)
        encoding = format.pcmEncoding
        rate = format.sampleRate
        channels = if (bypassesChain) format.channelCount else 0
    }

    override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
        val ch = channels
        if (ch <= 0 || !VisualizerTap.listening) return super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val from = buffer.position()
        val handled = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
        val to = buffer.position()
        if (to > from) VisualizerTap.feed(buffer, from, to, encoding, ch, rate)
        return handled
    }

    companion object {
        /** `DefaultAudioSink`'s own rule (`shouldUseFloatOutput`): float output on and a PCM input deeper than 16 bits. */
        fun skipsChain(floatOutput: Boolean, mime: String?, pcmEncoding: Int): Boolean =
            floatOutput && mime == MimeTypes.AUDIO_RAW && Util.isEncodingHighResolutionPcm(pcmEncoding)
    }
}
