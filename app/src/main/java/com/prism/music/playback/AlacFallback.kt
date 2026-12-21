package com.prism.music.playback

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import com.beatofthedrum.alacdecoder.AlacDecodeUtils
import com.beatofthedrum.alacdecoder.AlacFile
import java.nio.ByteOrder

/**
 * I85 (#657): Prism's own Apple Lossless decoder, for phones whose decoder fails on ALAC. A vivo V30e's
 * `c2.qti.alac.sw.decoder` starts, then throws on the first frame, and 16-bit / 44.1 kHz files of the listener's own
 * wouldn't play at all. The decoder is Peter McQuillan's Java port of David Hammerton's (BSD 3-Clause, vendored in
 * `com.beatofthedrum.alacdecoder`, no native code); Media3's MP4 reader hands it one ALAC frame at a time.
 *
 * It is only a fallback. Until a phone's own decoder fails on an ALAC file, [AlacFallbackRenderer] declines every
 * format and nothing changes. When one fails ([takeOver], from the player's error), the fallback is on for this run:
 * the phone's renderer ([FlacFloatGuardRenderer]) declines the ALAC it takes, this renderer takes it, and the song is
 * tried again where it stopped. It sits after the phone's renderer in every player Prism builds (the main one and Mix's
 * second player, its skip-blends and previews: [FlacFloatGuardRenderer.install]) and writes to the same sink, so the
 * effects, Lossless mode's float output and the visualizer ([VisualizerSink]) treat its sound as any file's: 16-bit
 * files come out as 16-bit PCM, 24-bit ones as 24-bit (float with Lossless on, as a 24-bit FLAC's would).
 *
 * Not kept between runs: a system update can mend the phone's decoder, and the first failure costs one frame.
 */
@UnstableApi
object AlacFallback {
    /** On after the phone's own decoder failed on an ALAC file this run ([takeOver]). */
    @Volatile var active = false
        private set

    /** Whether the platform lists an ALAC decoder at all; a lookup the tests replace. */
    internal var platformLookup: () -> Boolean = { realLookup() }

    private fun realLookup(): Boolean =
        try {
            MediaCodecUtil.getDecoderInfos(MimeTypes.AUDIO_ALAC, false, false).isNotEmpty()
        } catch (e: MediaCodecUtil.DecoderQueryException) {
            true // Couldn't ask: leave ALAC to the phone, as before.
        }

    /** The answer of [platformLookup], kept for the run (a system update needs a restart anyway). */
    @Volatile private var platformHasDecoder: Boolean? = null

    /** A phone with no ALAC decoder at all (#135): Prism's plays ALAC from the first frame, with no failure to wait for. */
    private fun noPlatformDecoder(): Boolean = !(platformHasDecoder ?: platformLookup().also { platformHasDecoder = it })

    /** Whether Prism's decoder is the one for ALAC now: the phone's failed on it, or the phone has none. */
    fun wanted(): Boolean = active || noPlatformDecoder()

    /** The renderer errors that mean the decoder couldn't do the job. Not a lost output (a Bluetooth or USB disconnect) and not a reclaimed codec, which the player handles by playing on. */
    private val decoderErrors = setOf(
        PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
        PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FAILED,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
        PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    )

    /**
     * After [error], whether the song should be tried again through Prism's decoder: the phone's decoder failed on an
     * ALAC file this decoder can play. The fallback is then on. A failure of Prism's own decoder, or of a file it can't
     * play (more than two channels, 20 or 32 bits), isn't one: the caller's usual handling follows.
     */
    fun takeOver(error: PlaybackException): Boolean {
        val e = error as? ExoPlaybackException ?: return false
        if (e.type != ExoPlaybackException.TYPE_RENDERER || e.rendererName == AlacFallbackRenderer.NAME) return false
        if (e.errorCode !in decoderErrors) return false
        if (AlacConfig.of(e.rendererFormat ?: return false) == null) return false
        active = true
        return true
    }

    /** Whether the phone's renderer should leave [format] to Prism's decoder: the fallback is on and can play it. */
    fun takes(format: Format): Boolean = wanted() && AlacConfig.of(format) != null

    /** Tests only: back to the start of a run. */
    internal fun resetForTest() { active = false; platformHasDecoder = null; platformLookup = { realLookup() } }
}

/**
 * An ALAC track's setup, from the 24-byte `ALACSpecificConfig` Media3's MP4 reader keeps as the format's first
 * initialization data (frame length, then version, bit depth, three Rice parameters, channels, ..., sample rate).
 */
@UnstableApi
class AlacConfig private constructor(val bytes: ByteArray) {
    val frameLength: Int get() = int(0)
    val bitDepth: Int get() = bytes[5].toInt() and 0xff
    val channels: Int get() = bytes[9].toInt() and 0xff
    val sampleRate: Int get() = int(20)
    val encoding: Int get() = if (bitDepth == 24) C.ENCODING_PCM_24BIT else C.ENCODING_PCM_16BIT

    /** What the decoder hands the sink. */
    fun pcmFormat(): Format = Util.getPcmFormat(encoding, channels, sampleRate)

    private fun int(at: Int) = (bytes[at].toInt() and 0xff shl 24) or (bytes[at + 1].toInt() and 0xff shl 16) or
        (bytes[at + 2].toInt() and 0xff shl 8) or (bytes[at + 3].toInt() and 0xff)

    companion object {
        /** The longest frame the decoder's buffers hold (the usual is 4096). */
        const val MAX_FRAME = 16_384

        /** [format]'s setup when Prism's decoder can play it: ALAC, mono or stereo, 16 or 24-bit; null otherwise. */
        fun of(format: Format): AlacConfig? {
            if (!MimeTypes.AUDIO_ALAC.equals(format.sampleMimeType, ignoreCase = true)) return null
            val bytes = format.initializationData.firstOrNull()?.takeIf { it.size >= 24 } ?: return null
            return AlacConfig(bytes).takeIf { it.bitDepth in setOf(16, 24) && it.channels in 1..2 && it.frameLength in 1..MAX_FRAME && it.sampleRate > 0 }
        }
    }
}

@UnstableApi
class AlacDecoderException(message: String, cause: Throwable? = null) : DecoderException(message, cause)

/** One ALAC track's decoder: one frame in, its PCM out (little-endian, interleaved). */
@UnstableApi
@Suppress("UNCHECKED_CAST") // Empty arrays SimpleDecoder fills itself, as Media3's own decoders pass them.
class AlacDecoder(val config: AlacConfig, maxInputSize: Int) :
    SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, AlacDecoderException>(
        arrayOfNulls<DecoderInputBuffer>(BUFFERS) as Array<DecoderInputBuffer>,
        arrayOfNulls<SimpleDecoderOutputBuffer>(BUFFERS) as Array<SimpleDecoderOutputBuffer>,
    ) {
    private val alac: AlacFile = AlacDecodeUtils.create_alac(config.bitDepth, config.channels).also {
        // Its reader skips the 24 bytes of atom headers that came before the config in a whole `alac` atom.
        AlacDecodeUtils.alac_set_info(it, IntArray(24) + IntArray(24) { i -> config.bytes[i].toInt() and 0xff })
    }

    /** The frame read, with room past its end: the bit reader looks up to three bytes ahead. */
    private var frame = ByteArray(maxOf(maxInputSize, 0) + PAD)

    /** How much of [frame] the last frame filled, so the next one clears what it left behind. */
    private var dirtyEnd = 0

    /** The decoded frame: 16-bit samples one per entry, 24-bit ones one byte per entry, with room for the mono case's extra writes. */
    private val samples = IntArray(config.frameLength * config.channels * (config.bitDepth / 8) + 8)

    init {
        if (maxInputSize > 0) setInitialInputBufferSize(maxInputSize)
    }

    override fun getName(): String = NAME

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    override fun createOutputBuffer() = SimpleDecoderOutputBuffer { releaseOutputBuffer(it) }

    override fun createUnexpectedDecodeException(error: Throwable) = AlacDecoderException("Unexpected decode error", error)

    override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: SimpleDecoderOutputBuffer, reset: Boolean): AlacDecoderException? {
        val data = inputBuffer.data ?: return AlacDecoderException("No frame")
        val size = data.remaining()
        if (size == 0) return AlacDecoderException("Empty frame")
        if (frame.size < size + PAD) frame = ByteArray(size + PAD)
        data.get(frame, 0, size)
        // Nothing of an earlier, longer frame stays past this one's end: a cut or damaged frame reads zeros, never old bytes.
        frame.fill(0, size, minOf(frame.size, maxOf(size + PAD, dirtyEnd)))
        dirtyEnd = size
        // The frame's first element: 0 a mono one, 1 a stereo pair. Anything else would leave the last frame's samples.
        val element = (frame[0].toInt() and 0xff) ushr 5
        if (element > 1 || element + 1 > config.channels) return AlacDecoderException("Unsupported ALAC element $element for ${config.channels} channels")
        val bytes = try {
            AlacDecodeUtils.decode_frame(alac, frame, samples, 0)
        } catch (e: RuntimeException) {
            // A damaged frame reads past its buffers; a prediction type or depth the decoder doesn't know throws.
            return AlacDecoderException("Couldn't decode an ALAC frame", e)
        }
        // The bit reader looks ahead into the padding: a frame that read past its own end was cut or damaged.
        if (AlacDecodeUtils.bitsRead(alac) > size * 8L) return AlacDecoderException("An ALAC frame ran past its end")
        val entries = if (config.bitDepth == 16) bytes / 2 else bytes
        if (bytes <= 0 || entries > samples.size) return AlacDecoderException("Bad ALAC frame size $bytes")
        val out = outputBuffer.init(inputBuffer.timeUs, bytes).order(ByteOrder.LITTLE_ENDIAN)
        if (config.bitDepth == 16) for (i in 0 until entries) out.putShort(samples[i].toShort())
        else for (i in 0 until entries) out.put(samples[i].toByte())
        out.position(0)
        out.limit(bytes)
        return null
    }

    companion object {
        const val NAME = "prism.alac.java"
        private const val BUFFERS = 16
        private const val PAD = 8
    }
}

/**
 * The renderer for Prism's ALAC decoder, after the phone's own in every player ([FlacFloatGuardRenderer.install]),
 * on the same sink. It takes nothing until [AlacFallback] is on.
 */
@UnstableApi
class AlacFallbackRenderer(handler: Handler?, listener: AudioRendererEventListener?, sink: AudioSink) :
    DecoderAudioRenderer<AlacDecoder>(handler, listener, sink) {

    override fun getName(): String = NAME

    override fun supportsFormatInternal(format: Format): Int {
        if (!MimeTypes.AUDIO_ALAC.equals(format.sampleMimeType, ignoreCase = true)) return C.FORMAT_UNSUPPORTED_TYPE
        val config = AlacConfig.of(format) ?: return C.FORMAT_UNSUPPORTED_SUBTYPE
        return when {
            !AlacFallback.wanted() -> C.FORMAT_UNSUPPORTED_SUBTYPE
            format.cryptoType != C.CRYPTO_TYPE_NONE -> C.FORMAT_UNSUPPORTED_DRM
            !sinkSupportsFormat(config.pcmFormat()) -> C.FORMAT_UNSUPPORTED_SUBTYPE
            else -> C.FORMAT_HANDLED
        }
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): AlacDecoder =
        AlacDecoder(AlacConfig.of(format) ?: throw AlacDecoderException("Not an ALAC track Prism's decoder plays: ${format.sampleMimeType}"), format.maxInputSize)

    override fun getOutputFormat(decoder: AlacDecoder): Format = decoder.config.pcmFormat()

    companion object {
        const val NAME = "AlacFallbackRenderer"
    }
}
