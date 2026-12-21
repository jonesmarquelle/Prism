package androidx.media3.common.audio

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Desktop stand-in for Media3's AudioProcessor, as far as the phone's own processors (headphone correction and Prism
 * Spatial, shared as they are: playback/ParametricEqProcessor.kt, SpatialAudioProcessor.kt) use it. Same calls and the
 * same order of configure, flush, input and output as Media3's; the desktop drives them from its sound chain
 * (desktop.player.ProcessorStage).
 */
interface AudioProcessor {
    /** A PCM format: rate, channels and Media3's encoding number (androidx.media3.common.C). */
    data class AudioFormat(val sampleRate: Int, val channelCount: Int, val encoding: Int) {
        val bytesPerFrame: Int get() = if (encoding == NOT_SET.encoding) -1 else channelCount * when (encoding) {
            androidx.media3.common.C.ENCODING_PCM_16BIT -> 2
            androidx.media3.common.C.ENCODING_PCM_FLOAT -> 4
            else -> 4
        }

        companion object {
            @JvmField val NOT_SET = AudioFormat(-1, -1, -1)
        }
    }

    /** What a flush says about the stream from here (Media3 1.8's): the song ([periodUid]) and where in it, when known. */
    class StreamMetadata(val periodUid: Any? = null, val positionOffsetUs: Long = androidx.media3.common.C.TIME_UNSET) {
        companion object { @JvmField val DEFAULT = StreamMetadata() }
    }

    class UnhandledAudioFormatException(format: AudioFormat) : Exception("Unhandled input format: $format")

    fun configure(inputAudioFormat: AudioFormat): AudioFormat
    fun isActive(): Boolean
    fun queueInput(inputBuffer: ByteBuffer)
    fun queueEndOfStream()
    fun getOutput(): ByteBuffer
    fun isEnded(): Boolean
    fun flush()
    fun reset()

    companion object {
        @JvmField val EMPTY_BUFFER: ByteBuffer = ByteBuffer.allocateDirect(0).order(ByteOrder.nativeOrder())
    }
}

/** Media3's BaseAudioProcessor: the formats, the output buffer and the hooks, as Media3 has them. */
abstract class BaseAudioProcessor : AudioProcessor {
    /** The format of the input now in use (set at [flush] from the last [configure]). */
    protected var inputAudioFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    protected var outputAudioFormat: AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var pendingInputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var pendingOutputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
    private var buffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var outputBuffer: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var inputEnded = false

    final override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        pendingInputAudioFormat = inputAudioFormat
        pendingOutputAudioFormat = onConfigure(inputAudioFormat)
        return if (isActive()) pendingOutputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    }

    override fun isActive(): Boolean = pendingOutputAudioFormat != AudioProcessor.AudioFormat.NOT_SET

    final override fun queueEndOfStream() {
        inputEnded = true
        onQueueEndOfStream()
    }

    override fun getOutput(): ByteBuffer {
        val out = outputBuffer
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        return out
    }

    override fun isEnded(): Boolean = inputEnded && outputBuffer === AudioProcessor.EMPTY_BUFFER

    final override fun flush() = flush(AudioProcessor.StreamMetadata.DEFAULT)

    /** A flush that says which song the stream is in from here, and where (Media3 1.8's). */
    fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        outputBuffer = AudioProcessor.EMPTY_BUFFER
        inputEnded = false
        inputAudioFormat = pendingInputAudioFormat
        outputAudioFormat = pendingOutputAudioFormat
        onFlush(streamMetadata)
    }

    final override fun reset() {
        flush()
        buffer = AudioProcessor.EMPTY_BUFFER
        pendingInputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        pendingOutputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        inputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        outputAudioFormat = AudioProcessor.AudioFormat.NOT_SET
        onReset()
    }

    /** An output buffer of at least [size] bytes in native order, made the next [getOutput]. */
    protected fun replaceOutputBuffer(size: Int): ByteBuffer {
        if (buffer.capacity() < size) buffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
        else buffer.clear()
        outputBuffer = buffer
        return buffer
    }

    protected fun hasPendingOutput(): Boolean = outputBuffer.hasRemaining()

    protected open fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat = AudioProcessor.AudioFormat.NOT_SET
    protected open fun onQueueEndOfStream() {}
    protected open fun onFlush() {}
    protected open fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) = onFlush()
    protected open fun onReset() {}
}
