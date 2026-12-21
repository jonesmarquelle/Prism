package desktop.ui.player

import com.prism.music.playback.VisualizerTap
import desktop.player.VisualizerFeed
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin

/** The visualizer's ear on the desktop: a read-only tap on the mixed sound, fed to the phone's VisualizerTap. */
class VisualizerFeedTest {
    private fun sine(frames: Int, rate: Int, hz: Double = 220.0) = FloatArray(frames * 2) { i ->
        (0.5 * sin(2 * PI * hz * (i / 2) / rate)).toFloat()
    }

    @Test
    fun hearsNothingWhileNoVisualizerListens() {
        val feed = VisualizerFeed()
        val before = VisualizerTap.framesHeard
        feed.onSound(sine(480, 48_000), 480, 48_000)
        assertEquals(before, VisualizerTap.framesHeard)
    }

    @Test
    fun aListeningVisualizerHearsTheSoundAndTheSoundIsUntouched() {
        val feed = VisualizerFeed()
        val block = sine(480, 48_000)
        val original = block.copyOf()
        VisualizerTap.listen()
        try {
            val before = VisualizerTap.framesHeard
            repeat(60) { feed.onSound(block, 480, 48_000) }
            assertEquals(before + 60 * 480, VisualizerTap.framesHeard)
            assertEquals(48_000, VisualizerTap.sampleRate)
            val window = FloatArray(1024)
            assertTrue("a window of what was just heard", VisualizerTap.window(window))
            assertTrue("the sine is in it", window.any { it > 0.3f } && window.any { it < -0.3f })
        } finally {
            VisualizerTap.stop()
        }
        // Read only: the block that goes on to the speakers is exactly as it was.
        assertArrayEquals(original, block, 0f)
    }

    @Test
    fun attachesOnceToAnEngine() {
        val engine = desktop.player.AudioEngine(desktop.player.NullOutput())
        try {
            VisualizerFeed.attach(engine)
            VisualizerFeed.attach(engine)
            assertEquals(1, engine.taps.count { it is VisualizerFeed })
        } finally {
            engine.close()
        }
    }
}
