package desktop.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.prism.music.playback.FxParam
import com.prism.music.playback.FxRamp
import com.prism.music.playback.FxScript
import com.prism.music.playback.TransitionFx
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * The deck's effects ([DeckFx]) are the phone's [TransitionFx] made for the render thread: the same sound, sample for
 * sample, with the script read from arrays and nothing made while it runs; and timed in the song's own time.
 */
class DeckFxTest {
    private val rate = 48_000

    /** A made-up sound with lows, mids and highs on both sides. */
    private fun sound(frames: Int) = FloatArray(frames * 2) {
        val t = (it / 2).toDouble() / rate
        val side = if (it % 2 == 0) 1.0 else 0.8
        (side * (0.3 * sin(2 * PI * 55 * t) + 0.2 * sin(2 * PI * 440 * t + 1) + 0.1 * sin(2 * PI * 6_000 * t))).toFloat()
    }

    /** Every parameter moved, an echo, and all back where they leave the sound by 0.9 s, so it ends and fades back too. */
    private val script = FxScript(listOf(
        FxRamp(FxParam.HIGH_PASS_HZ, 100.0, 300.0, 600f), FxRamp(FxParam.HIGH_PASS_HZ, 600.0, 200.0, 10f),
        FxRamp(FxParam.LOW_PASS_HZ, 150.0, 250.0, 1_500f), FxRamp(FxParam.LOW_PASS_HZ, 600.0, 200.0, 22_000f),
        FxRamp(FxParam.BASS_DB, 50.0, 100.0, -24f), FxRamp(FxParam.BASS_DB, 700.0, 100.0, 0f),
        FxRamp(FxParam.DRY, 300.0, 200.0, 0.3f), FxRamp(FxParam.DRY, 650.0, 150.0, 1f),
        FxRamp(FxParam.ECHO_SEND, 100.0, 50.0, 0.6f), FxRamp(FxParam.ECHO_SEND, 600.0, 100.0, 0f),
        FxRamp(FxParam.ECHO_FEEDBACK, 100.0, 50.0, 0.5f), FxRamp(FxParam.ECHO_FEEDBACK, 600.0, 100.0, 0f),
    ), echoMs = 125.0)

    /** The phone's processor over [input] in [chunk]-frame buffers, from song time 0. */
    private fun phone(input: FloatArray, chunk: Int): FloatArray {
        val fx = TransitionFx()
        fx.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
        fx.flush()
        fx.arm(script, 0)
        fx.flush(AudioProcessor.StreamMetadata(7L, 0L))
        val out = FloatArray(input.size)
        val frames = input.size / 2
        var at = 0
        while (at < frames) {
            val n = minOf(chunk, frames - at)
            val buf = ByteBuffer.allocateDirect(n * 8).order(ByteOrder.nativeOrder())
            buf.asFloatBuffer().put(input, at * 2, n * 2)
            fx.queueInput(buf)
            val o = fx.getOutput().order(ByteOrder.nativeOrder())
            o.asFloatBuffer().get(out, at * 2, n * 2)
            at += n
        }
        return out
    }

    @Test fun theSameSoundAsThePhones() {
        val input = sound(rate * 3 / 2)
        for (chunk in listOf(480, 333)) {
            val want = phone(input, chunk)
            val fx = DeckFx(rate)
            fx.arm(script)
            val got = input.copyOf()
            var at = 0
            while (at < got.size / 2) {
                val n = minOf(chunk, got.size / 2 - at)
                fx.process(got, at, n, 7, at * 1e6 / rate, 1e6 / rate)
                at += n
            }
            var worst = 0f
            for (i in got.indices) worst = maxOf(worst, abs(got[i] - want[i]))
            println("deck effects vs the phone's ($chunk-frame pieces): worst difference $worst")
            assertTrue("the phone's sound, sample for sample ($worst)", worst < 1e-5f)
            // And it did something: the script ran (not a copy of the input).
            assertTrue(input.indices.any { abs(got[it] - input[it]) > 0.05f })
            assertTrue("over and back to the dry sound by the end", !fx.running)
            for (i in (got.size - 2_000) until got.size) assertEquals(input[i], got[i], 1e-6f)
        }
    }

    /**
     * A script is in the song's own time: on a song playing at 2× (each frame 2 frames of the song), the bass cut at 10.5 s
     * in comes at half the frames it would at 1×.
     */
    @Test fun itFollowsTheSongsTimeAtAnotherSpeed() {
        val tone = FloatArray(rate * 2) { (0.5 * sin(2 * PI * 60 * (it / 2) / rate)).toFloat() }
        val fx = DeckFx(rate)
        fx.arm(FxScript(listOf(FxRamp(FxParam.BASS_DB, 10_500.0, 10.0, -30f))))
        val worked = tone.copyOf()
        // From 10 s at 2×: the cut's 10.5 s is 0.25 s (12 000 frames) in.
        fx.process(worked, 0, rate, 7, 10_000_000.0, 2e6 / rate)
        fun rms(from: Int, to: Int): Double { var s = 0.0; for (i in from until to) s += worked[2 * i] * worked[2 * i]; return kotlin.math.sqrt(s / (to - from)) }
        val before = rms(2_000, 11_000); val after = rms(20_000, 40_000)
        println("at 2x: %.3f before the cut, %.3f after".format(before, after))
        assertTrue("before 10.5 s, untouched ($before)", before > 0.3)
        assertTrue("from 10.5 s of the song, cut ($after)", after < before * 0.25)
    }

    /** Another song on the deck ends a script at once; disarmed, it fades back over the phone's 10 ms. */
    @Test fun anotherSongEndsIt() {
        val fx = DeckFx(rate)
        fx.arm(FxScript(listOf(FxRamp(FxParam.DRY, 0.0, 0.0, 0.2f))))
        val a = FloatArray(960) { 0.5f }
        fx.process(a, 0, 480, 1, 0.0, 1e6 / rate)
        assertEquals("song 1 worked on", 0.1f, a[100], 1e-6f)
        val b = FloatArray(960) { 0.5f }
        fx.process(b, 0, 480, 2, 0.0, 1e6 / rate)
        assertEquals("song 2 as it is", 0.5f, b[100], 0f)
        assertTrue(!fx.running)
    }
}
