package com.prism.music.playback

import android.content.Context
import android.media.MediaCodec
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp4.Mp4Extractor
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowMediaCodec
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

/**
 * I85 (#657): Apple Lossless through Prism's own decoder when the phone's fails on it.
 *
 * The fixtures in `test/resources/alac/` are tones made for this test, no recorded audio: [source]'s samples written
 * as WAV (16-bit stereo at 44.1 kHz, 24-bit stereo at 48 kHz, 16-bit mono), then
 * `ffmpeg -i x.wav -c:a alac [-sample_fmt s32p] -map_metadata -1 -fflags +bitexact -flags:a +bitexact x.m4a`
 * (ffmpeg 9.0.2). Each is a 440 Hz tone on the left and 660 Hz on the right, with a burst of noise in its second
 * 4096-sample frame (which ALAC stores uncompressed), and a short last frame. ALAC is lossless, so the decoder must give
 * back [source] exactly. `tone.flac` is 0.1 s of the mono one as FLAC.
 */
@RunWith(RobolectricTestRunner::class)
@androidx.annotation.OptIn(UnstableApi::class)
class AlacFallbackTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Before fun fresh() {
        AlacFallback.resetForTest()
        // These phones have an ALAC decoder (Robolectric lists none); the no-decoder tests say otherwise.
        AlacFallback.platformLookup = { true }
    }

    @After fun clean() {
        AlacFallback.resetForTest()
        ShadowMediaCodec.clearCodecs()
    }

    // ---- the fixtures' samples -------------------------------------------------------------------------------------

    /** The samples the fixtures were made from, little-endian PCM (the generator's formula, Python's rounding). */
    private fun source(rate: Int, bits: Int, channels: Int, frames: Int): ByteArray {
        val full = (1L shl (bits - 1)) - 1
        var x = 12345L
        val out = ByteArrayOutputStream()
        for (n in 0 until frames) {
            x = (x * 1103515245L + 12345L) and 0x7fffffffL
            val noisy = n in 4096 until 8192
            for (ch in 0 until channels) {
                val hz = if (ch == 0) 440.0 else 660.0
                var v = Math.rint(sin(2 * PI * hz * n / rate) * 0.5 * full).toLong()
                if (noisy) v = Math.floorMod(x shr (ch * 7), 2 * (full / 4) + 1) - full / 4 + Math.floorDiv(v, 2L)
                for (b in 0 until bits / 8) out.write((v shr (8 * b)).toInt() and 0xff)
            }
        }
        return out.toByteArray()
    }

    private fun fixture(name: String): ByteArray =
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("alac/$name")) { "no fixture $name" }.use { it.readBytes() }

    // ---- reading an MP4 the way the player does ---------------------------------------------------------------------

    private class Track(val format: Format, val samples: List<ByteArray>)

    /** The audio track's format and its samples (ALAC frames), read with Media3's own MP4 reader. */
    private fun readMp4(bytes: ByteArray): Track {
        var format: Format? = null
        val data = ByteArrayOutputStream()
        val samples = ArrayList<ByteArray>()
        val output = object : TrackOutput {
            override fun format(f: Format) { format = f }
            override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, part: Int): Int {
                val buf = ByteArray(length)
                val read = input.read(buf, 0, length)
                if (read == C.RESULT_END_OF_INPUT) return read
                data.write(buf, 0, read)
                return read
            }
            override fun sampleData(d: ParsableByteArray, length: Int, part: Int) {
                val buf = ByteArray(length); d.readBytes(buf, 0, length); data.write(buf)
            }
            override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                val all = data.toByteArray()
                val end = all.size - offset
                samples += all.copyOfRange(end - size, end)
            }
        }
        val extractor = Mp4Extractor()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        var position = 0L
        val holder = PositionHolder()
        while (true) {
            val reader = object : DataReader {
                var at = position.toInt()
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (at >= bytes.size) return C.RESULT_END_OF_INPUT
                    val n = minOf(length, bytes.size - at)
                    System.arraycopy(bytes, at, buffer, offset, n)
                    at += n
                    return n
                }
            }
            val input = DefaultExtractorInput(reader, position, bytes.size.toLong())
            var result: Int
            do { result = extractor.read(input, holder) } while (result == Extractor.RESULT_CONTINUE)
            if (result == Extractor.RESULT_END_OF_INPUT) break
            position = holder.position
        }
        return Track(checkNotNull(format), samples)
    }

    /** [track]'s samples through [AlacDecoder], as the renderer feeds it: its whole PCM. */
    private fun decode(track: Track): ByteArray {
        val decoder = AlacDecoder(checkNotNull(AlacConfig.of(track.format)) { "not playable: ${track.format}" }, track.format.maxInputSize)
        val pcm = ByteArrayOutputStream()
        fun drain(untilEnd: Boolean) {
            val deadline = System.currentTimeMillis() + 10_000
            while (true) {
                val out = decoder.dequeueOutputBuffer()
                if (out == null) {
                    if (!untilEnd) return
                    check(System.currentTimeMillis() < deadline) { "the decoder never finished" }
                    Thread.sleep(2)
                    continue
                }
                if (out.isEndOfStream) { out.release(); return }
                val d = out.data!!
                val bytes = ByteArray(d.remaining()); d.get(bytes); pcm.write(bytes)
                out.release()
            }
        }
        try {
            for (sample in track.samples + listOf<ByteArray?>(null)) {
                var input: DecoderInputBuffer? = null
                while (input == null) { input = decoder.dequeueInputBuffer(); if (input == null) { drain(false); Thread.sleep(1) } }
                if (sample == null) input.addFlag(C.BUFFER_FLAG_END_OF_STREAM)
                else { input.ensureSpaceForWrite(sample.size); input.data!!.put(sample); input.data!!.flip() }
                decoder.queueInputBuffer(input)
                drain(false)
            }
            drain(true)
        } finally {
            decoder.release()
        }
        return pcm.toByteArray()
    }

    // ---- (a) the decoder: 16-bit and 24-bit files give back their samples exactly ----------------------------------

    @Test fun sixteenBitStereoDecodesToItsSamples() {
        val track = readMp4(fixture("stereo16.m4a"))
        val config = checkNotNull(AlacConfig.of(track.format))
        assertEquals(16, config.bitDepth); assertEquals(2, config.channels); assertEquals(44_100, config.sampleRate)
        assertEquals(C.ENCODING_PCM_16BIT, config.pcmFormat().pcmEncoding)
        assertArrayEquals(source(44_100, 16, 2, 13_230), decode(track))
    }

    @Test fun twentyFourBitStereoDecodesToItsSamples() {
        val track = readMp4(fixture("stereo24.m4a"))
        val config = checkNotNull(AlacConfig.of(track.format))
        assertEquals(24, config.bitDepth); assertEquals(48_000, config.sampleRate)
        // 24-bit PCM: with Lossless on the sink plays it as float, as a 24-bit FLAC's ([FloatRequest]).
        assertEquals(C.ENCODING_PCM_24BIT, config.pcmFormat().pcmEncoding)
        assertArrayEquals(source(48_000, 24, 2, 14_400), decode(track))
    }

    @Test fun sixteenBitMonoDecodesToItsSamples() {
        val track = readMp4(fixture("mono16.m4a"))
        assertEquals(1, checkNotNull(AlacConfig.of(track.format)).channels)
        assertArrayEquals(source(44_100, 16, 1, 9_000), decode(track))
    }

    @Test fun damagedFramesAreSoundOrADecoderErrorNeverACrash() {
        val track = readMp4(fixture("stereo16.m4a"))
        val random = java.util.Random(85)
        var errors = 0
        repeat(40) { i ->
            // A real frame cut short (its end reads as silence) or with bytes overwritten, or bytes that were never a frame.
            val frame = when (i % 3) {
                0 -> track.samples[1].copyOf(1 + random.nextInt(track.samples[1].size - 1))
                1 -> track.samples[1].copyOf().also { f -> repeat(8) { f[random.nextInt(f.size)] = random.nextInt(256).toByte() } }
                else -> ByteArray(16 + random.nextInt(4000)).also { random.nextBytes(it) }
            }
            val failure = runCatching { decode(Track(track.format, listOf(track.samples[0], frame))) }.exceptionOrNull()
            if (failure != null) {
                assertTrue("frame $i: $failure", failure is AlacDecoderException)
                errors++
            }
        }
        assertTrue("no garbage frame was refused", errors > 0)
    }

    @Test fun onlyMonoAndStereoSixteenAndTwentyFourBitAlacIsTaken() {
        fun alac(bits: Int, channels: Int, frame: Int = 4096) = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_ALAC)
            .setInitializationData(listOf(ByteBuffer.allocate(24).putInt(frame).put(0).put(bits.toByte()).put(40).put(10).put(14)
                .put(channels.toByte()).putShort(255).putInt(0).putInt(0).putInt(44_100).array())).build()
        assertNotNull(AlacConfig.of(alac(16, 2)))
        assertNotNull(AlacConfig.of(alac(24, 1)))
        assertNull(AlacConfig.of(alac(20, 2)))
        assertNull(AlacConfig.of(alac(32, 2)))
        assertNull(AlacConfig.of(alac(16, 6)))
        assertNull(AlacConfig.of(alac(16, 2, frame = 65_536)))
        assertNull(AlacConfig.of(Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).build()))
    }

    // ---- the players: a phone decoder that fails on the first frame, as #657's ---------------------------------------

    /** A phone decoder for [mime] that throws on its first frame, as #657's `c2.qti.alac.sw.decoder` did. */
    private fun brokenPhoneDecoder(name: String) = ShadowMediaCodec.addDecoder(name, ShadowMediaCodec.CodecConfig(64 * 1024, 64 * 1024) { _, _ ->
        val ctor = MediaCodec.CodecException::class.java.getDeclaredConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, String::class.java)
        ctor.isAccessible = true
        throw ctor.newInstance(0x80000000.toInt(), 0, "Error 0x80000000")
    })

    /** The phone's decoders as the player is told of them: [name] for ALAC and FLAC. */
    private fun phoneCodecs(name: String) = MediaCodecSelector { mime, _, _ ->
        if (mime == MimeTypes.AUDIO_ALAC || mime == MimeTypes.AUDIO_FLAC) listOf(MediaCodecInfo.newInstance(name, mime, mime, null, false, true, false, false, false))
        else emptyList()
    }

    /** What reaches the sink: every buffer once (the renderer hands one again until the sink has taken it all). */
    private class CapturingSink(sink: AudioSink) : ForwardingAudioSink(sink) {
        val pcm = ByteArrayOutputStream()
        var inputFormat: Format? = null
        private var offered = false
        override fun configure(config: AudioSink.AudioSinkConfig) {
            inputFormat = config.format
            super.configure(config)
        }
        override fun handleBuffer(buffer: ByteBuffer, presentationTimeUs: Long, encodedAccessUnitCount: Int): Boolean {
            if (!offered) {
                val copy = ByteArray(buffer.remaining()); buffer.duplicate().get(copy); synchronized(pcm) { pcm.write(copy) }
                offered = true
            }
            val taken = super.handleBuffer(buffer, presentationTimeUs, encodedAccessUnitCount)
            if (taken) offered = false
            return taken
        }
        override fun flush() { offered = false; super.flush() }
    }

    private class Run(val player: ExoPlayer, val sink: CapturingSink, val decoders: MutableList<String>, val errors: MutableList<PlaybackException>)

    /**
     * A player built as [PlaybackService] builds its own ([FlacFloatGuardRenderer.install] on the sink), its phone decoders
     * [selector], playing [file] (a fixture). On an error it does what the service's `onPlayerError` does for ALAC: tries
     * the song again once if [AlacFallback.takeOver] says so.
     */
    private fun play(file: String, selector: MediaCodecSelector, lossless: Boolean = false): Run {
        lateinit var capture: CapturingSink
        val renderers = object : AudioOnlyRenderers(context) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioTrackPlaybackParams: Boolean): AudioSink =
                CapturingSink(VisualizerSink(DefaultAudioSink.Builder(context).setEnableFloatOutput(lossless).build(), lossless)).also { capture = it }

            override fun buildAudioRenderers(
                context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
                audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
            ) {
                super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
                FlacFloatGuardRenderer.install(out, context, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener)
            }
        }.setMediaCodecSelector(selector)
        val player = ExoPlayer.Builder(context, renderers).build()
        val decoders = mutableListOf<String>()
        val errors = mutableListOf<PlaybackException>()
        var retried = false
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                decoders += decoderName
            }
        })
        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                errors += error
                if (!retried && AlacFallback.takeOver(error)) {
                    retried = true
                    player.prepare()
                    player.play()
                }
            }
        })
        val f = File(context.cacheDir, file).apply { writeBytes(fixture(file)) }
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(f)))
        player.prepare()
        player.play()
        val deadline = System.currentTimeMillis() + 20_000
        while (true) {
            // Robolectric's clock only moves when told: the player's work and the sink's playback follow it.
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(10))
            val done = player.playbackState == Player.STATE_ENDED || (player.playbackState == Player.STATE_IDLE && (errors.size >= 2 || (errors.isNotEmpty() && !retried)))
            if (done) break
            assertTrue("timed out: state ${player.playbackState}, decoders $decoders, errors ${errors.map { it.errorCodeName }}", System.currentTimeMillis() < deadline)
            Thread.sleep(10)
        }
        return Run(player, capture, decoders, errors)
    }

    // ---- I85 second read: long frames, damaged frames, which errors count, phones with no ALAC decoder -------------

    @Test fun framesLongerThan4096SamplesDecodeToTheirSamples() {
        // ffmpeg's encoder only makes 4096-sample frames, so this one is written by hand: an uncompressed mono frame
        // of 8192 samples (the format's frame length says 8192), after a normal frame so the buffers are reused.
        val mono = readMp4(fixture("mono16.m4a"))
        val setup = mono.format.initializationData[0].copyOf().also { it[0] = 0; it[1] = 0; it[2] = 0x20; it[3] = 0 }
        val format = mono.format.buildUpon().setInitializationData(listOf(setup)).build()
        assertEquals(8192, checkNotNull(AlacConfig.of(format)).frameLength)
        val samples = ShortArray(8192) { i -> (sin(2 * PI * 440 * i / 44_100) * 12_000).toInt().toShort() }
        val bits = StringBuilder("000" + "0000" + "0".repeat(12) + "1" + "00" + "1")
        bits.append("0".repeat(18) + "1" + "0".repeat(13)) // 8192 as 32 bits
        for (v in samples) bits.append(String.format("%16s", Integer.toBinaryString(v.toInt() and 0xffff)).replace(' ', '0'))
        while (bits.length % 8 != 0) bits.append('0')
        val frame = ByteArray(bits.length / 8) { i -> bits.substring(i * 8, i * 8 + 8).toInt(2).toByte() }
        val expected = ByteBuffer.allocate(8192 * 2).order(ByteOrder.LITTLE_ENDIAN).also { b -> samples.forEach { b.putShort(it) } }.array()
        val pcm = decode(Track(format, listOf(frame)))
        assertArrayEquals(expected, pcm)
        // The same decoder after it: a cut frame is an error, not the long frame's leftovers.
        val failure = runCatching { decode(Track(format, listOf(frame, mono.samples[1].copyOf(12)))) }.exceptionOrNull()
        assertTrue("$failure", failure is AlacDecoderException)
    }

    @Test fun twentyFourBitMonoDecodesToItsSamples() {
        val track = readMp4(fixture("mono24.m4a"))
        val config = checkNotNull(AlacConfig.of(track.format))
        assertEquals(24, config.bitDepth); assertEquals(1, config.channels)
        assertArrayEquals(sine(48_000, 24, 1, 10_000), decode(track))
    }

    /** The tone the two new fixtures were made from (440 Hz left, 660 Hz right, half scale). */
    private fun sine(rate: Int, bits: Int, channels: Int, frames: Int): ByteArray {
        val full = (1L shl (bits - 1)) - 1
        val out = ByteArrayOutputStream()
        for (n in 0 until frames) for (ch in 0 until channels) {
            val v = Math.rint(sin(2 * PI * (if (ch == 0) 440.0 else 660.0) * n / rate) * 0.5 * full).toLong()
            for (b in 0 until bits / 8) out.write((v shr (8 * b)).toInt() and 0xff)
        }
        return out.toByteArray()
    }

    @Test fun aCutFrameAfterALargeOneIsAnErrorNotSound() {
        val track = readMp4(fixture("stereo16.m4a"))
        val large = track.samples.maxByOrNull { it.size }!!
        // The same decoder: a large frame, then the start of one (its end reads as zeros: before, stale bytes and silence).
        for (cut in listOf(6, 20, 200)) {
            val frame = track.samples[1].copyOf(cut)
            val failure = runCatching { decode(Track(track.format, listOf(large, frame))) }.exceptionOrNull()
            assertTrue("cut at $cut: $failure", failure is AlacDecoderException)
        }
    }

    @Test fun aDamagedSampleCountIsAnErrorNotOldSamples() {
        val track = readMp4(fixture("mono16.m4a"))
        // A mono frame that says its sample count follows (hassize) and then gives 0xC0000001, 0 and 99999.
        fun frame(count: Long): ByteArray {
            val bits = StringBuilder("000" + "0000" + "0".repeat(12) + "1" + "00" + "0")
            bits.append(java.lang.Long.toBinaryString(count or (1L shl 32)).substring(1))
            while (bits.length % 8 != 0) bits.append('0')
            return ByteArray(bits.length / 8 + 64) { i -> if (i < bits.length / 8) bits.substring(i * 8, i * 8 + 8).toInt(2).toByte() else 0 }
        }
        for (count in listOf(0xC0000001L, 0L, 99_999L)) {
            val failure = runCatching { decode(Track(track.format, listOf(track.samples[0], frame(count)))) }.exceptionOrNull()
            assertTrue("count $count: $failure", failure is AlacDecoderException)
        }
    }

    @Test fun aDisconnectOrAReclaimedCodecDoesNotTurnItOn() {
        fun failure(code: Int) = ExoPlaybackException.createForRenderer(IllegalStateException("x"), "MediaCodecAudioRenderer", 1, stereo16, C.FORMAT_HANDLED, false, code)
        for (code in listOf(PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED, PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED, PlaybackException.ERROR_CODE_UNSPECIFIED)) {
            assertFalse("code $code", AlacFallback.takeOver(failure(code)))
            assertFalse(AlacFallback.active)
        }
        for (code in listOf(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED, PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED, PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)) {
            AlacFallback.resetForTest()
            assertTrue("code $code", AlacFallback.takeOver(failure(code)))
        }
    }

    @Test fun aPhoneWithNoAlacDecoderPlaysThroughPrismsFromTheFirstFrame() {
        AlacFallback.platformLookup = { false }
        val run = play("stereo16.m4a", MediaCodecSelector { _, _, _ -> emptyList() })
        try {
            assertEquals(listOf(AlacDecoder.NAME), run.decoders)
            assertTrue(run.errors.isEmpty())
            assertFalse("no failure was needed", AlacFallback.active)
            assertArrayEquals(source(44_100, 16, 2, 13_230), run.sink.pcm.toByteArray())
        } finally {
            run.player.release()
        }
    }

    @Test fun thePlatformListIsAskedOncePerRun() {
        var asked = 0
        AlacFallback.platformLookup = { asked++; false }
        assertTrue(AlacFallback.wanted()); assertTrue(AlacFallback.wanted())
        assertEquals(1, asked)
    }

    // ---- (b) with the phone's decoder failing, the file plays through Prism's decoder --------------------------------

    @Test fun aFailedPhoneDecoderHandsTheSixteenBitFileToPrismsDecoder() {
        brokenPhoneDecoder("c2.test.alac.broken")
        val run = play("stereo16.m4a", phoneCodecs("c2.test.alac.broken"))
        try {
            // (d) too: the phone's decoder went first; Prism's only after it failed on the first frame.
            assertEquals(listOf("c2.test.alac.broken", AlacDecoder.NAME), run.decoders)
            val failure = run.errors.single() as ExoPlaybackException
            assertEquals(PlaybackException.ERROR_CODE_DECODING_FAILED, failure.errorCode)
            assertEquals(MimeTypes.AUDIO_ALAC, failure.rendererFormat?.sampleMimeType)
            assertEquals(Player.STATE_ENDED, run.player.playbackState)
            assertTrue(AlacFallback.active)
            // Played to the end, every sample as it was, through the sink the service gives every renderer.
            assertEquals(C.ENCODING_PCM_16BIT, run.sink.inputFormat?.pcmEncoding)
            assertArrayEquals(source(44_100, 16, 2, 13_230), run.sink.pcm.toByteArray())
        } finally {
            run.player.release()
        }
    }

    @Test fun aFailedPhoneDecoderHandsTheTwentyFourBitFileToPrismsDecoderWithLosslessOn() {
        brokenPhoneDecoder("c2.test.alac.broken")
        val run = play("stereo24.m4a", phoneCodecs("c2.test.alac.broken"), lossless = true)
        try {
            assertEquals(listOf("c2.test.alac.broken", AlacDecoder.NAME), run.decoders)
            assertEquals(Player.STATE_ENDED, run.player.playbackState)
            assertEquals(C.ENCODING_PCM_24BIT, run.sink.inputFormat?.pcmEncoding)
            assertArrayEquals(source(48_000, 24, 2, 14_400), run.sink.pcm.toByteArray())
        } finally {
            run.player.release()
        }
    }

    @Test fun onceOnTheNextAlacFileGoesStraightToPrismsDecoder() {
        brokenPhoneDecoder("c2.test.alac.broken")
        play("stereo16.m4a", phoneCodecs("c2.test.alac.broken")).player.release()
        val run = play("mono16.m4a", phoneCodecs("c2.test.alac.broken"))
        try {
            assertEquals(listOf(AlacDecoder.NAME), run.decoders)
            assertTrue(run.errors.isEmpty())
            assertArrayEquals(source(44_100, 16, 1, 9_000), run.sink.pcm.toByteArray())
        } finally {
            run.player.release()
        }
    }

    // ---- (c) a FLAC file never touches it -----------------------------------------------------------------------------

    @Test fun aFlacFileNeverTouchesPrismsDecoder() {
        brokenPhoneDecoder("c2.test.flac.broken")
        val run = play("tone.flac", phoneCodecs("c2.test.flac.broken"))
        try {
            // The phone's FLAC decoder fails and that's the end of it: no retry, nothing for Prism's ALAC decoder.
            assertEquals(listOf("c2.test.flac.broken"), run.decoders)
            assertEquals(MimeTypes.AUDIO_FLAC, (run.errors.single() as ExoPlaybackException).rendererFormat?.sampleMimeType)
            assertFalse(AlacFallback.active)
        } finally {
            run.player.release()
        }
    }

    @Test fun withTheFallbackOnFlacStillGoesToThePhonesDecoder() {
        AlacFallback.takeOver(alacFailure("MediaCodecAudioRenderer"))
        assertTrue(AlacFallback.active)
        val flac = Format.Builder().setSampleMimeType(MimeTypes.AUDIO_FLAC).setChannelCount(2).setSampleRate(44_100).build()
        val (phone, prism) = renderers(phoneCodecs("c2.test.flac"))
        // (The test's phone decoder has no capabilities listed, so Media3 rates it "exceeds", still the pick.)
        assertEquals(C.FORMAT_EXCEEDS_CAPABILITIES, RendererCapabilities.getFormatSupport(phone.supportsFormat(flac)))
        assertEquals(C.FORMAT_UNSUPPORTED_TYPE, RendererCapabilities.getFormatSupport(prism.supportsFormat(flac)))
    }

    // ---- (d) not before a failure ---------------------------------------------------------------------------------------

    /** The two audio renderers [FlacFloatGuardRenderer.install] leaves, in order. */
    private fun renderers(selector: MediaCodecSelector): Pair<RendererCapabilities, RendererCapabilities> {
        val sink = DefaultAudioSink.Builder(context).build()
        val handler = Handler(Looper.getMainLooper())
        val listener = object : AudioRendererEventListener {}
        val out = ArrayList<Renderer>()
        out += MediaCodecAudioRenderer(context, selector, handler, listener, sink)
        FlacFloatGuardRenderer.install(out, context, selector, false, sink, handler, listener)
        assertEquals(2, out.size)
        assertTrue(out[0] is FlacFloatGuardRenderer)
        assertTrue(out[1] is AlacFallbackRenderer)
        return out[0].capabilities to out[1].capabilities
    }

    private val stereo16 by lazy { readMp4(fixture("stereo16.m4a")).format }

    @Test fun beforeAFailureThePhonesDecoderTakesAlacAndPrismsDeclines() {
        val (phone, prism) = renderers(phoneCodecs("c2.test.alac"))
        // The phone's is rated above Prism's, so the track selector gives it the file.
        assertEquals(C.FORMAT_EXCEEDS_CAPABILITIES, RendererCapabilities.getFormatSupport(phone.supportsFormat(stereo16)))
        assertEquals(C.FORMAT_UNSUPPORTED_SUBTYPE, RendererCapabilities.getFormatSupport(prism.supportsFormat(stereo16)))
    }

    @Test fun afterAFailureThePhonesDecoderLeavesAlacToPrisms() {
        assertTrue(AlacFallback.takeOver(alacFailure("MediaCodecAudioRenderer")))
        val (phone, prism) = renderers(phoneCodecs("c2.test.alac"))
        assertEquals(C.FORMAT_UNSUPPORTED_SUBTYPE, RendererCapabilities.getFormatSupport(phone.supportsFormat(stereo16)))
        assertEquals(C.FORMAT_HANDLED, RendererCapabilities.getFormatSupport(prism.supportsFormat(stereo16)))
    }

    @Test fun aWorkingPhoneDecoderKeepsTheFallbackOff() {
        // A phone decoder that plays (here it hands its input on as sound): no error, so Prism's never starts.
        ShadowMediaCodec.addDecoder("c2.test.alac.ok", ShadowMediaCodec.CodecConfig(64 * 1024, 64 * 1024) { input, output -> output.put(input) })
        val run = play("stereo16.m4a", phoneCodecs("c2.test.alac.ok"))
        try {
            assertEquals(listOf("c2.test.alac.ok"), run.decoders)
            assertTrue(run.errors.isEmpty())
            assertFalse(AlacFallback.active)
        } finally {
            run.player.release()
        }
    }

    // ---- which failures turn it on ------------------------------------------------------------------------------------

    private fun alacFailure(renderer: String, format: Format = stereo16): ExoPlaybackException =
        ExoPlaybackException.createForRenderer(IllegalStateException("decode"), renderer, 1, format, C.FORMAT_HANDLED, false, PlaybackException.ERROR_CODE_DECODING_FAILED)

    @Test fun onlyThePhonesFailureOnPlayableAlacTurnsItOn() {
        // Prism's own decoder failing: nothing more to fall back on.
        assertFalse(AlacFallback.takeOver(alacFailure(AlacFallbackRenderer.NAME)))
        // ALAC Prism's decoder can't play either (six channels).
        val six = stereo16.buildUpon().setInitializationData(listOf(stereo16.initializationData[0].copyOf().also { it[9] = 6 })).build()
        assertFalse(AlacFallback.takeOver(alacFailure("MediaCodecAudioRenderer", six)))
        // Not a decoder's failure at all.
        assertFalse(AlacFallback.takeOver(ExoPlaybackException.createForSource(java.io.IOException("gone"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)))
        assertFalse(AlacFallback.active)
        assertTrue(AlacFallback.takeOver(alacFailure("MediaCodecAudioRenderer")))
        assertTrue(AlacFallback.active)
    }
}
