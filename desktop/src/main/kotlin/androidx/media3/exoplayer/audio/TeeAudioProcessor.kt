package androidx.media3.exoplayer.audio

/** Desktop stand-in for Media3's TeeAudioProcessor, as far as the shared visualizer's ear implements its sink. */
class TeeAudioProcessor {
    interface AudioBufferSink {
        fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int)
        fun handleBuffer(buffer: java.nio.ByteBuffer)
    }
}
