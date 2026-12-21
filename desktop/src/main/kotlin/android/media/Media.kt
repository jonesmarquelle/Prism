package android.media

import java.nio.ByteBuffer

// Desktop stand-ins for the Android decoder classes the phone's song scan and music-video sync name (MixTempo.kt, VideoSync.kt,
// QuickScan.kt). They're shared for their maths; the desktop decodes with its own decoders (desktop.player.Decoders) and
// feeds that maths through desktop.player.mix.SongScan, so nothing here is ever called: each throws if it is.

private fun notHere(): Nothing = throw UnsupportedOperationException("Android's decoders aren't on the desktop")

class MediaFormat {
    fun getString(key: String): String? = notHere()
    fun getInteger(key: String): Int = notHere()
    fun getLong(key: String): Long = notHere()
    fun containsKey(key: String): Boolean = notHere()

    companion object {
        const val KEY_MIME = "mime"
        const val KEY_SAMPLE_RATE = "sample-rate"
        const val KEY_CHANNEL_COUNT = "channel-count"
        const val KEY_PCM_ENCODING = "pcm-encoding"
        const val KEY_DURATION = "durationUs"
    }
}

object AudioFormat {
    const val ENCODING_PCM_16BIT = 2
    const val ENCODING_PCM_FLOAT = 4
}

abstract class MediaDataSource : java.io.Closeable {
    abstract fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int
    abstract fun getSize(): Long
}

class MediaExtractor {
    val trackCount: Int get() = notHere()
    val sampleTime: Long get() = notHere()
    fun setDataSource(path: String): Unit = notHere()
    fun setDataSource(context: android.content.Context, uri: android.net.Uri, headers: Map<String, String>?): Unit = notHere()
    fun setDataSource(source: MediaDataSource): Unit = notHere()
    fun getTrackFormat(index: Int): MediaFormat = notHere()
    fun selectTrack(index: Int): Unit = notHere()
    fun readSampleData(buffer: ByteBuffer, offset: Int): Int = notHere()
    fun advance(): Boolean = notHere()
    fun seekTo(timeUs: Long, mode: Int): Unit = notHere()
    fun release() {}

    companion object {
        const val SEEK_TO_PREVIOUS_SYNC = 0
    }
}

class MediaCodec private constructor() {
    class BufferInfo {
        @JvmField var offset = 0
        @JvmField var size = 0
        @JvmField var presentationTimeUs = 0L
        @JvmField var flags = 0
    }

    val outputFormat: MediaFormat get() = notHere()
    fun configure(format: MediaFormat, surface: Any?, crypto: Any?, flags: Int): Unit = notHere()
    fun start(): Unit = notHere()
    fun stop() {}
    fun release() {}
    fun flush(): Unit = notHere()
    fun dequeueInputBuffer(timeoutUs: Long): Int = notHere()
    fun getInputBuffer(index: Int): ByteBuffer? = notHere()
    fun queueInputBuffer(index: Int, offset: Int, size: Int, timeUs: Long, flags: Int): Unit = notHere()
    fun dequeueOutputBuffer(info: BufferInfo, timeoutUs: Long): Int = notHere()
    fun getOutputBuffer(index: Int): ByteBuffer? = notHere()
    fun releaseOutputBuffer(index: Int, render: Boolean): Unit = notHere()

    companion object {
        const val BUFFER_FLAG_END_OF_STREAM = 4
        const val INFO_OUTPUT_FORMAT_CHANGED = -2
        const val INFO_TRY_AGAIN_LATER = -1
        fun createDecoderByType(mime: String): MediaCodec = notHere()
    }
}
