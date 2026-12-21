package desktop.player

import androidx.media3.common.C
import com.prism.music.playback.VisualizerTap
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The visualizer's ear on the desktop: a read-only tap on the engine's mixed sound ([AudioEngine.taps], before the
 * player's volume, as the phone taps the end of its own chain before the system's volume), handed to the phone's shared
 * [VisualizerTap]. It copies the block only while a visualizer is on screen ([VisualizerTap.listening]); otherwise it
 * returns at once. It never writes to the sound, so playback is exactly as without it.
 */
class VisualizerFeed : SoundTap {
    /** Reused for each block (the render thread is the only caller). */
    private var buf: ByteBuffer = ByteBuffer.allocate(0)

    override fun onSound(data: FloatArray, frames: Int, rate: Int) {
        if (!VisualizerTap.listening || frames <= 0) return
        val bytes = frames * 2 * 4
        if (buf.capacity() < bytes) buf = ByteBuffer.allocate(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val b = buf
        b.clear()
        for (i in 0 until frames * 2) b.putFloat(i * 4, data[i])
        VisualizerTap.feed(b, 0, bytes, C.ENCODING_PCM_FLOAT, 2, rate)
    }

    companion object {
        /** Attaches a feed to [engine] (once). */
        fun attach(engine: AudioEngine) {
            if (engine.taps.none { it is VisualizerFeed }) engine.taps += VisualizerFeed()
        }
    }
}
