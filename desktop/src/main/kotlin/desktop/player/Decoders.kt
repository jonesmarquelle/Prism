package desktop.player

import io.github.jaredmdobson.concentus.OpusDecoder as Concentus
import net.sourceforge.jaad.aac.Decoder as Jaad
import net.sourceforge.jaad.aac.Receiver
import java.io.Closeable

/**
 * Decoded sound: [frames] stereo frames, interleaved floats in -1..1 (mono is copied to both sides), the first of
 * them at content frame [startFrame] of the song (frames at the decoder's own [Decoder.sampleRate], counted from the
 * song's first real sample, priming already dropped).
 */
class PcmChunk(val data: FloatArray, val frames: Int, val startFrame: Long)

/**
 * One song's decoder, behind one door for every format (WebM/Opus, MP4/AAC and podcasts' MP3; FFmpeg later as the fallback).
 * Output is always stereo float at [sampleRate]; the encoder's priming at the start and its padding at the end are
 * cut off, so a song is exactly its real length and two songs join with no gap and no overlap.
 */
interface Decoder : Closeable {
    val sampleRate: Int
    /** The source's channel count (output is always stereo). */
    val channels: Int
    /** The song's real length in frames at [sampleRate], 0 when unknown. */
    val durationFrames: Long
    /** For Stats for nerds: "opus", "aac". */
    val codec: String
    /** Accurate seek: the next [read] starts exactly at content frame [frame] (or the end, past it). */
    fun seek(frame: Long)
    /** The next decoded chunk, or null at the song's end. Blocks while the bytes are fetched. */
    fun read(): PcmChunk?

    val durationUs: Long get() = durationFrames * 1_000_000L / sampleRate
}

object Decoders {
    // FLAC, OGG (Vorbis, Opus) and WAV: the listener's own files and lossless (desktop/offline, B25 and B26).
    enum class Container { WEBM, MP4, MP3, FLAC, OGG, WAV }

    /**
     * From a stream's mime type ("audio/webm; codecs=opus", "audio/mp4; codecs=mp4a.40.2"), or the file's first bytes
     * (a podcast's link says nothing: WebM's magic, an MP3's ID3 tag or frame sync, else MP4).
     */
    fun containerOf(mime: String?, src: ByteSource): Container = when {
        mime?.contains("webm", true) == true -> Container.WEBM
        mime?.contains("mp4", true) == true -> Container.MP4
        mime?.contains("mpeg", true) == true -> Container.MP3
        else -> {
            val head = src.readFully(0, minOf(12L, src.length).toInt().coerceAtLeast(8))
            when {
                head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() -> Container.WEBM
                magic(head, 0, "fLaC") || (magic(head, 0, "ID3") && looksLikeFlacAfterId3(src)) -> Container.FLAC
                magic(head, 0, "OggS") -> Container.OGG
                (magic(head, 0, "RIFF") || magic(head, 0, "RF64")) && head.size >= 12 && magic(head, 8, "WAVE") -> Container.WAV
                Mp3Decoder.looksLikeMp3(head) -> Container.MP3
                else -> Container.MP4
            }
        }
    }

    private fun magic(b: ByteArray, at: Int, m: String) = b.size >= at + m.length && m.indices.all { b[at + it] == m[it].code.toByte() }

    /** An ID3v2 tag in front of "fLaC" (some taggers write one before a FLAC stream). */
    private fun looksLikeFlacAfterId3(src: ByteSource): Boolean = runCatching {
        val h = src.readFully(0, 10)
        val size = ((h[6].toInt() and 0x7F) shl 21) or ((h[7].toInt() and 0x7F) shl 14) or ((h[8].toInt() and 0x7F) shl 7) or (h[9].toInt() and 0x7F)
        val at = 10L + size + if (h[5].toInt() and 0x10 != 0) 10 else 0
        String(src.readFully(at, 4), Charsets.ISO_8859_1) == "fLaC"
    }.getOrDefault(false)

    /** "flac 24-bit 96 kHz", "opus 48 kHz": what a file plays as, for Stats for nerds. */
    fun describe(d: Decoder): String {
        val bits = (d as? HiResInfo)?.bitsPerSample?.takeIf { it > 0 }?.let { "$it-bit " }.orEmpty()
        return "${d.codec} $bits${d.sampleRate / 1000.0}".removeSuffix(".0") + " kHz" + (if (d.channels == 1) " mono" else "")
    }

    /** Opens [src] and positions it at [startFrame] (content frames at the decoder's rate). */
    fun open(src: ByteSource, mime: String? = null, startFrame: Long = 0): Decoder {
        val d = when (containerOf(mime, src)) {
            Container.WEBM -> WebmOpusDecoder(src)
            // A file's MP4 may be Apple Lossless (streams always say they're AAC).
            Container.MP4 -> if (mime == null && Mp4Demuxer(src).codec == "alac") AlacFileDecoder(src) else Mp4AacDecoder(src)
            Container.MP3 -> Mp3Decoder(src)
            Container.FLAC -> FlacDecoder(src)
            Container.OGG -> OggDecoder(src)
            Container.WAV -> WavDecoder(src)
        }
        if (startFrame > 0) d.seek(startFrame)
        return d
    }
}

/** WebM/Opus: [WebmDemuxer] + Concentus (a pure-Java port of libopus, BSD-3). Always 48 kHz. */
class WebmOpusDecoder(private val src: ByteSource) : Decoder {
    private val dmx = WebmDemuxer(src)
    override val sampleRate = 48000
    override val channels = dmx.channels.coerceIn(1, 2)
    override val codec = "opus"
    private val dec = Concentus(48000, channels)
    private val pcm = ShortArray(5760 * 2)

    /** Samples at the start that aren't the song (Opus pre-skip / Matroska CodecDelay). */
    val delay: Long = if (dmx.codecDelayNs > 0) Math.round(dmx.codecDelayNs * 48000.0 / 1e9) else dmx.opusHeadPreSkip.toLong()
    /** 80 ms of pre-roll before a seek target, so the decoder has settled (Matroska's SeekPreRoll, or Opus' advice). */
    private val preRoll: Long = if (dmx.seekPreRollNs > 0) Math.round(dmx.seekPreRollNs * 48000.0 / 1e9) else 3840

    /** Where the song ends: Info's duration (presentation time). DiscardPadding, where present, cuts the same. */
    override val durationFrames: Long = if (dmx.durationNs > 0) Math.round(dmx.durationNs * 48000.0 / 1e9) else 0

    /** Content frame of the next decoded sample; unknown (MIN) until a frame with a time comes after a seek. */
    private var next = Long.MIN_VALUE
    /** The end padding was given (DiscardPadding), so the end was cut exactly (known once the end is reached). */
    @Volatile var sawDiscardPadding = false; private set
    private var dropUntil = 0L
    private var ended = false

    init { require(dmx.codecId == "A_OPUS") { "codec ${dmx.codecId}, not Opus" } }

    override fun seek(frame: Long) {
        val target = frame.coerceAtLeast(0)
        val from = (target - preRoll).coerceAtLeast(0) + delay
        dmx.seek(from * 1_000_000_000L / 48000)
        dec.resetState()
        next = Long.MIN_VALUE
        dropUntil = target
        ended = false
    }

    override fun read(): PcmChunk? {
        while (!ended) {
            val f = dmx.nextFrame() ?: run { ended = true; return null }
            // Within a run, time follows the decoded samples (blocks' times are rounded to the timecode scale); only
            // the first frame after a seek takes its block's time.
            if (next == Long.MIN_VALUE) {
                if (f.timeNs < 0) continue
                next = Math.round(f.timeNs * 48000.0 / 1e9) - delay
            }
            val n = dec.decode(f.data, 0, f.data.size, pcm, 0, 5760, false)
            val start = next
            next += n
            val keepFrom = DecoderLimits.dropped(dropUntil, start, n)
            var keepTo = n
            if (f.discardPaddingNs > 0) { sawDiscardPadding = true; keepTo -= Math.round(f.discardPaddingNs * 48000.0 / 1e9).toInt().coerceIn(0, n) }
            if (durationFrames > 0 && start + keepTo > durationFrames) keepTo = (durationFrames - start).toInt().coerceAtLeast(0)
            if (durationFrames > 0 && start >= durationFrames) { ended = true; return null }
            if (keepTo <= keepFrom) continue
            val frames = keepTo - keepFrom
            val out = FloatArray(frames * 2)
            for (i in 0 until frames) {
                val k = keepFrom + i
                val l = pcm[k * channels] / 32768f
                out[2 * i] = l
                out[2 * i + 1] = if (channels == 2) pcm[k * 2 + 1] / 32768f else l
            }
            dropUntil = 0 // from now on only what comes before the song (priming) is dropped
            return PcmChunk(out, frames, start + keepFrom)
        }
        return null
    }

    override fun close() = src.close()
}

/**
 * MP4/AAC: [Mp4Demuxer] + JAAD (Apache-2.0). JAAD is a port of FAAD and hands out floats on the 16-bit scale
 * (±32768; its own getAudioFormat() says 16-bit and nothing in it normalizes), always, so they're scaled by 1/32768.
 * The spike guessed the scale from the first frame, and a quiet intro guessed wrong.
 */
class Mp4AacDecoder(private val src: ByteSource) : Decoder {
    companion object { const val SCALE = 1f / 32768f }

    private val dmx = Mp4Demuxer(src)
    private var dec = Jaad.create(dmx.asc)
    override val sampleRate: Int = dec.config.outputFrequency.frequency
    override val channels = dec.config.channelCount.coerceIn(1, 2)
    override val codec = "aac"
    /** Output frames per track tick (2 for HE-AAC, whose track counts in the core rate; else 1). */
    private val ratio = sampleRate.toDouble() / dmx.timescale

    private fun toFrames(ticks: Long) = Math.round(ticks * ratio)
    /** The encoder's priming cut at the start (the edit list's media time); 0 when the file has no edit list. */
    val priming = toFrames(dmx.editMediaTime)
    /** Whether the file says where the song really ends (an edit list), so its end padding is cut exactly. */
    val exactEnd: Boolean get() = dmx.editDurationTicks > 0
    override val durationFrames: Long = when {
        dmx.editDurationTicks > 0 -> toFrames(dmx.editDurationTicks)
        dmx.durationTicks > 0 -> toFrames(dmx.durationTicks) - priming
        else -> 0
    }

    private var dropUntil = 0L
    private var got: List<FloatArray> = emptyList()
    private var gotLen = 0
    private val rx = Receiver { chans, len, _ -> got = chans; gotLen = len }

    init { dmx.start() }

    override fun seek(frame: Long) {
        val target = frame.coerceAtLeast(0)
        // A few frames before: AAC's overlap needs the frame before the target's decoded first (4096 output frames
        // covers two AAC-LC frames, or one HE-AAC frame and its SBR delay).
        val back = (target + priming - 4096).coerceAtLeast(0)
        dmx.seek((back / ratio).toLong())
        dec = Jaad.create(dmx.asc)
        dropUntil = target
    }

    override fun read(): PcmChunk? {
        while (true) {
            val (s, data) = dmx.nextSample() ?: return null
            gotLen = 0
            dec.decodeFrame(data, rx)
            val n = gotLen
            if (n == 0) continue
            val start = toFrames(s.dts) - priming
            if (durationFrames > 0 && start >= durationFrames) return null
            val keepFrom = DecoderLimits.dropped(dropUntil, start, n)
            var keepTo = n
            if (durationFrames > 0 && start + keepTo > durationFrames) keepTo = (durationFrames - start).toInt()
            if (keepTo <= keepFrom) continue
            val frames = keepTo - keepFrom
            val l = got[0]; val r = if (got.size > 1) got[1] else got[0]
            val out = FloatArray(frames * 2)
            for (i in 0 until frames) { out[2 * i] = l[keepFrom + i] * SCALE; out[2 * i + 1] = r[keepFrom + i] * SCALE }
            dropUntil = 0 // from now on only what comes before the song (priming) is dropped
            return PcmChunk(out, frames, start + keepFrom)
        }
    }

    override fun close() = src.close()
}
