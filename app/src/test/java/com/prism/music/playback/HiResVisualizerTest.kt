package com.prism.music.playback

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioOutput
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioOutputProvider
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowSystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Duration
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * I106 (#673): 24-bit / 48 kHz FLAC with Lossless on. The sink's float output skips Prism's whole chain, the
 * visualizer's tee included, so the bars stood still; [VisualizerSink] taps that path itself. The fixture is a tone
 * made here (no recorded audio), as the FLAC decoder hands it to the sink: 24-bit little-endian PCM.
 *
 * The second half of the issue (the AudioTrack made again at each skip) is Media3's own rule, shown at the end:
 * `DefaultAudioSink.flush()` releases the output whatever the format, and a skip or seek always flushes.
 */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(UnstableApi::class)
class HiResVisualizerTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before fun quiet() {
        // Past anything another test fed the tap (it counts as heard for 300 ms). Robolectric's clock can start over
        // between tests while the tap keeps its last time, so "heard nothing" is checked with [VisualizerTap.framesHeard].
        ShadowSystemClock.advanceBy(Duration.ofMillis(400))
    }

    /** [seconds] of a [hz] tone, stereo, 24-bit little-endian at [rate]. */
    private fun tone24(hz: Double, seconds: Double, rate: Int = 48_000): ByteBuffer {
        val frames = (rate * seconds).toInt()
        val b = ByteBuffer.allocateDirect(frames * 6).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val v = (sin(2 * PI * hz * i / rate) * 0.5 * 8_388_607).roundToInt()
            repeat(2) { b.put(v.toByte()); b.put((v shr 8).toByte()); b.put((v shr 16).toByte()) }
        }
        b.flip()
        return b
    }

    private fun tone16(hz: Double, seconds: Double, rate: Int = 48_000): ByteBuffer {
        val frames = (rate * seconds).toInt()
        val b = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val v = (sin(2 * PI * hz * i / rate) * 0.5 * Short.MAX_VALUE).toInt().toShort()
            b.putShort(v); b.putShort(v)
        }
        b.flip()
        return b
    }

    private fun pcm(encoding: Int, rate: Int = 48_000): Format = Format.Builder()
        .setSampleMimeType(MimeTypes.AUDIO_RAW).setPcmEncoding(encoding).setChannelCount(2).setSampleRate(rate).build()

    /** The main player's sink as [PlaybackService] builds it: the chain ends in the visualizer's tee. */
    private fun mainSink(floatOutput: Boolean, wrapped: Boolean, provider: AudioOutputProvider? = null): AudioSink {
        val inner = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(floatOutput)
            .setAudioProcessorChain(DefaultAudioSink.DefaultAudioProcessorChain(TeeAudioProcessor(VisualizerTap)))
            .apply { if (provider != null) setAudioOutputProvider(provider) }
            .build()
        return if (wrapped) VisualizerSink(inner, floatOutput) else inner
    }

    /** Hands [buffer] to [sink] the way the renderer does: the same buffer again until it is taken. */
    private fun play(sink: AudioSink, buffer: ByteBuffer, startUs: Long = 0) {
        sink.play()
        var tries = 0
        while (!sink.handleBuffer(buffer, startUs, 1)) {
            check(++tries < 200) { "the sink never took the buffer (${buffer.remaining()} bytes left)" }
        }
    }

    private fun loudestBand(): Int {
        val s = Spectrum()
        repeat(10) { s.update(16f) }
        return s.bands.indices.maxBy { s.bands[it] }
    }

    @Test fun twentyFourBitFlacWithLosslessOnReachesTheVisualizer() {
        fun band(hz: Double): Int {
            ShadowSystemClock.advanceBy(Duration.ofMillis(400))
            val sink = mainSink(floatOutput = true, wrapped = true)
            VisualizerTap.listen()
            try {
                sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(C.ENCODING_PCM_24BIT)).build())
                val before = VisualizerTap.framesHeard
                play(sink, tone24(hz, 0.6))
                // Every frame once: a buffer the sink takes over several calls isn't counted twice.
                assertEquals("frames heard at $hz Hz", 28_800L, VisualizerTap.framesHeard - before)
                assertTrue(VisualizerTap.window(FloatArray(1024)))
                assertEquals(48_000, VisualizerTap.sampleRate)
                return loudestBand()
            } finally {
                VisualizerTap.stop()
                sink.reset()
            }
        }
        val low = band(110.0)
        val high = band(5_000.0)
        assertTrue("110 Hz peaked in band $low", low < Spectrum.BANDS / 3)
        assertTrue("5 kHz peaked in band $high", high > Spectrum.BANDS * 2 / 3)
    }

    @Test fun theBareSinkSkipsTheTeeOnTheFloatPath() {
        // The cause, as 1.8.9 shipped: the same sink without the wrapper, and the bars get nothing.
        val sink = mainSink(floatOutput = true, wrapped = false)
        VisualizerTap.listen()
        try {
            sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(C.ENCODING_PCM_24BIT)).build())
            val before = VisualizerTap.framesHeard
            play(sink, tone24(440.0, 0.6))
            assertEquals(0L, VisualizerTap.framesHeard - before)
        } finally {
            VisualizerTap.stop()
            sink.reset()
        }
    }

    @Test fun nothingIsReadWithoutAVisualizerOnScreen() {
        val sink = mainSink(floatOutput = true, wrapped = true)
        sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(C.ENCODING_PCM_24BIT)).build())
        val before = VisualizerTap.framesHeard
        play(sink, tone24(440.0, 0.6))
        assertEquals(0L, VisualizerTap.framesHeard - before)
        sink.reset()
    }

    @Test fun sixteenBitStillGoesThroughTheChainOnly() {
        // 16-bit input with float output on stays on the chain, so its tee hears it and the wrapper stays out.
        assertFalse(VisualizerSink.skipsChain(true, MimeTypes.AUDIO_RAW, C.ENCODING_PCM_16BIT))
        assertFalse(VisualizerSink.skipsChain(false, MimeTypes.AUDIO_RAW, C.ENCODING_PCM_24BIT))
        assertTrue(VisualizerSink.skipsChain(true, MimeTypes.AUDIO_RAW, C.ENCODING_PCM_24BIT))
        assertTrue(VisualizerSink.skipsChain(true, MimeTypes.AUDIO_RAW, C.ENCODING_PCM_FLOAT))
        val sink = mainSink(floatOutput = true, wrapped = true)
        VisualizerTap.listen()
        try {
            sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(C.ENCODING_PCM_16BIT)).build())
            val before = VisualizerTap.framesHeard
            play(sink, tone16(110.0, 0.6))
            // Heard once, through the chain's tee: the wrapper adds nothing.
            assertEquals(28_800L, VisualizerTap.framesHeard - before)
            assertTrue(VisualizerTap.window(FloatArray(1024)))
            assertTrue(loudestBand() < Spectrum.BANDS / 3)
        } finally {
            VisualizerTap.stop()
            sink.reset()
        }
    }

    /** [seconds] of a [hz] tone, stereo, in any PCM [encoding] Media3 names, at half scale. */
    private fun toneAs(encoding: Int, hz: Double, seconds: Double, rate: Int = 48_000): ByteBuffer {
        val big = encoding == C.ENCODING_PCM_24BIT_BIG_ENDIAN || encoding == C.ENCODING_PCM_32BIT_BIG_ENDIAN ||
            encoding == C.ENCODING_PCM_FLOAT_BIG_ENDIAN || encoding == C.ENCODING_PCM_DOUBLE_BIG_ENDIAN
        val bytes = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN -> 3
            C.ENCODING_PCM_DOUBLE, C.ENCODING_PCM_DOUBLE_BIG_ENDIAN -> 8
            else -> 4
        }
        val frames = (rate * seconds).toInt()
        val b = ByteBuffer.allocateDirect(frames * 2 * bytes).order(if (big) ByteOrder.BIG_ENDIAN else ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val x = sin(2 * PI * hz * i / rate) * 0.5
            repeat(2) {
                when (encoding) {
                    C.ENCODING_PCM_16BIT -> b.putShort((x * Short.MAX_VALUE).toInt().toShort())
                    C.ENCODING_PCM_24BIT -> { val v = (x * 8_388_607).roundToInt(); b.put(v.toByte()); b.put((v shr 8).toByte()); b.put((v shr 16).toByte()) }
                    C.ENCODING_PCM_24BIT_BIG_ENDIAN -> { val v = (x * 8_388_607).roundToInt(); b.put((v shr 16).toByte()); b.put((v shr 8).toByte()); b.put(v.toByte()) }
                    C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN -> b.putInt((x * 2_147_483_647.0).toInt())
                    C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT_BIG_ENDIAN -> b.putFloat(x.toFloat())
                    else -> b.putDouble(x)
                }
            }
        }
        b.flip()
        return b
    }

    @Test fun everyEncodingThatSkipsTheChainIsDecodedWithTheRightByteOrder() {
        val encodings = listOf(
            C.ENCODING_PCM_24BIT, C.ENCODING_PCM_24BIT_BIG_ENDIAN, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_32BIT_BIG_ENDIAN,
            C.ENCODING_PCM_FLOAT, C.ENCODING_PCM_FLOAT_BIG_ENDIAN, C.ENCODING_PCM_DOUBLE, C.ENCODING_PCM_DOUBLE_BIG_ENDIAN,
        )
        for (encoding in encodings) {
            fun band(hz: Double): Int {
                ShadowSystemClock.advanceBy(Duration.ofMillis(400))
                VisualizerTap.listen()
                try {
                    val buffer = toneAs(encoding, hz, 0.5)
                    val limit = buffer.limit()
                    val before = VisualizerTap.framesHeard
                    VisualizerTap.feed(buffer, 0, limit, encoding, 2, 48_000)
                    assertEquals("frames heard, encoding $encoding", 24_000L, VisualizerTap.framesHeard - before)
                    // Read in place: the caller's buffer is left as it was.
                    assertEquals(0, buffer.position())
                    assertEquals(limit, buffer.limit())
                    assertTrue(VisualizerTap.window(FloatArray(1024)))
                    return loudestBand()
                } finally {
                    VisualizerTap.stop()
                }
            }
            val low = band(110.0)
            val high = band(5_000.0)
            assertTrue("encoding $encoding: 110 Hz peaked in band $low", low < Spectrum.BANDS / 3)
            assertTrue("encoding $encoding: 5 kHz peaked in band $high", high > Spectrum.BANDS * 2 / 3)
        }
    }

    @Test fun theRateStaysCurrentWithoutAListener() {
        // A float feed (48 kHz) leaves its rate; the chain's tee then announces 44.1 kHz while nobody listens, as the
        // in-app GaplessAppTest sees it (it reads sampleRate with no visualizer on screen).
        ShadowSystemClock.advanceBy(Duration.ofMillis(400))
        VisualizerTap.listen()
        try {
            val buffer = toneAs(C.ENCODING_PCM_FLOAT, 440.0, 0.2)
            VisualizerTap.feed(buffer, 0, buffer.limit(), C.ENCODING_PCM_FLOAT, 2, 48_000)
            assertEquals(48_000, VisualizerTap.sampleRate)
        } finally {
            VisualizerTap.stop()
        }
        assertFalse(VisualizerTap.listening)
        VisualizerTap.flush(44_100, 2, C.ENCODING_PCM_16BIT)
        assertEquals(44_100, VisualizerTap.sampleRate)
        // And a tee buffer without a listener keeps it so.
        VisualizerTap.flush(96_000, 2, C.ENCODING_PCM_16BIT)
        VisualizerTap.handleBuffer(tone16(440.0, 0.1, 96_000))
        assertEquals(96_000, VisualizerTap.sampleRate)
    }

    /** An inner sink that takes only [sliceFrames] frames a call, and returns false until the buffer is drained. */
    private class Slicing(inner: AudioSink, private val sliceBytes: Int) : ForwardingAudioSink(inner) {
        var calls = 0
        val positionsAfter = mutableListOf<Int>()
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            calls++
            buffer.position(buffer.position() + minOf(sliceBytes, buffer.remaining()))
            positionsAfter += buffer.position()
            return !buffer.hasRemaining()
        }
    }

    private fun partialWrites(encoding: Int) {
        ShadowSystemClock.advanceBy(Duration.ofMillis(400))
        val bytesPerFrame = if (encoding == C.ENCODING_PCM_32BIT || encoding == C.ENCODING_PCM_FLOAT) 8 else 6
        val slicing = Slicing(DefaultAudioSink.Builder(context).setEnableFloatOutput(true).build(), 4_000 * bytesPerFrame)
        val sink = VisualizerSink(slicing, floatOutput = true)
        VisualizerTap.listen()
        try {
            sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(encoding)).build())
            val buffer = toneAs(encoding, 440.0, 0.6)
            val limit = buffer.limit()
            val before = VisualizerTap.framesHeard
            var tries = 0
            while (!sink.handleBuffer(buffer, 0, 1)) check(++tries < 50)
            assertTrue("calls ${slicing.calls}", slicing.calls > 1)
            // The buffer is as the inner sink left it: every slice moved the position, the limit never moved.
            assertEquals(slicing.calls, slicing.positionsAfter.size)
            assertEquals(limit, buffer.position())
            assertEquals(limit, buffer.limit())
            assertEquals(slicing.positionsAfter.sorted(), slicing.positionsAfter)
            // Every frame exactly once, whatever the slicing.
            assertEquals(28_800L, VisualizerTap.framesHeard - before)
        } finally {
            VisualizerTap.stop()
            sink.reset()
        }
    }

    @Test fun aBufferTakenInSlicesIsHeardOnceInFloat() = partialWrites(C.ENCODING_PCM_FLOAT)

    @Test fun aBufferTakenInSlicesIsHeardOnceIn32Bit() = partialWrites(C.ENCODING_PCM_32BIT)

    @Test fun switchingFrom24BitTo16BitWithoutAFlushLeavesOnlyTheTeeToHear() {
        // The sink is configured again with no flush between (a song ending into one of another depth). The inner sink
        // here takes everything but runs no chain, so any frame counted after the switch would be the wrapper's: the
        // 16-bit buffer must add none (in the real sink the chain's tee hears it, once).
        ShadowSystemClock.advanceBy(Duration.ofMillis(400))
        val inner = Slicing(DefaultAudioSink.Builder(context).setEnableFloatOutput(true).build(), Int.MAX_VALUE)
        val sink = VisualizerSink(inner, floatOutput = true)
        VisualizerTap.listen()
        try {
            sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(C.ENCODING_PCM_24BIT)).build())
            val before = VisualizerTap.framesHeard
            assertTrue(sink.handleBuffer(tone24(440.0, 0.2), 0, 1))
            assertEquals(9_600L, VisualizerTap.framesHeard - before)
            sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(C.ENCODING_PCM_16BIT)).build())
            assertTrue(sink.handleBuffer(tone16(440.0, 0.2), 200_000, 1))
            assertEquals(9_600L, VisualizerTap.framesHeard - before)
            // And back to hi-res: the wrapper hears again.
            sink.configure(AudioSink.AudioSinkConfig.Builder(pcm(C.ENCODING_PCM_24BIT)).build())
            assertTrue(sink.handleBuffer(tone24(440.0, 0.2), 400_000, 1))
            assertEquals(19_200L, VisualizerTap.framesHeard - before)
        } finally {
            VisualizerTap.stop()
            sink.reset()
        }
    }

    /** Counts the outputs (AudioTracks) the sink makes. */
    private class Counting(context: Context) : ForwardingAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(context).build()) {
        var made = 0
        override fun getAudioOutput(config: AudioOutputProvider.OutputConfig): AudioOutput = super.getAudioOutput(config).also { made++ }
    }

    @Test fun sameFormatSongsBackToBackKeepOneAudioTrack() {
        // A song ending by itself into one of the same format: the sink is configured again without a flush and keeps
        // its AudioTrack (the 1.8.8.5 log on #673 shows no new track at those transitions).
        val outputs = Counting(context)
        val sink = mainSink(floatOutput = true, wrapped = true, provider = outputs)
        val config = AudioSink.AudioSinkConfig.Builder(pcm(C.ENCODING_PCM_24BIT)).build()
        sink.configure(config)
        play(sink, tone24(440.0, 0.2))
        sink.configure(config)
        play(sink, tone24(440.0, 0.2), startUs = 200_000)
        assertEquals(1, outputs.made)
        sink.reset()
    }

    @Test fun aSkipRemakesTheAudioTrackWhateverTheFormat_media3sOwnRule() {
        // I106's second half, moved out: a skip or seek makes the renderer flush the sink (MediaCodecAudioRenderer's
        // onPositionReset / onDisabled), and DefaultAudioSink.flush() always releases its output ("known AudioTrack
        // flush issues on some devices", b/143500232), even for the same format, and on the 16-bit path too. If this
        // ever fails, Media3 has started keeping the track and the item can be closed.
        for ((floatOutput, encoding) in listOf(true to C.ENCODING_PCM_24BIT, false to C.ENCODING_PCM_16BIT)) {
            val outputs = Counting(context)
            val sink = mainSink(floatOutput = floatOutput, wrapped = true, provider = outputs)
            val config = AudioSink.AudioSinkConfig.Builder(pcm(encoding)).build()
            val song = { if (encoding == C.ENCODING_PCM_16BIT) tone16(440.0, 0.2) else tone24(440.0, 0.2) }
            sink.configure(config)
            play(sink, song())
            repeat(2) {
                sink.flush()
                sink.configure(config)
                play(sink, song())
            }
            assertEquals("float output $floatOutput", 3, outputs.made)
            sink.reset()
        }
    }
}
