package desktop.player

import desktop.video.Ffmpeg
import desktop.video.FfmpegInputs
import org.bytedeco.ffmpeg.avcodec.AVCodec
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOInterruptCB
import org.bytedeco.ffmpeg.avutil.AVChannelLayout
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.AVDISCARD_ALL
import org.bytedeco.ffmpeg.global.avcodec.AV_PROFILE_AAC_LOW
import org.bytedeco.ffmpeg.global.avcodec.av_packet_alloc
import org.bytedeco.ffmpeg.global.avcodec.av_packet_free
import org.bytedeco.ffmpeg.global.avcodec.av_packet_unref
import org.bytedeco.ffmpeg.global.avcodec.avcodec_alloc_context3
import org.bytedeco.ffmpeg.global.avcodec.avcodec_find_decoder
import org.bytedeco.ffmpeg.global.avcodec.avcodec_flush_buffers
import org.bytedeco.ffmpeg.global.avcodec.avcodec_free_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_get_name
import org.bytedeco.ffmpeg.global.avcodec.avcodec_open2
import org.bytedeco.ffmpeg.global.avcodec.avcodec_parameters_to_context
import org.bytedeco.ffmpeg.global.avcodec.avcodec_receive_frame
import org.bytedeco.ffmpeg.global.avcodec.avcodec_send_packet
import org.bytedeco.ffmpeg.global.avformat.AVSEEK_FLAG_BACKWARD
import org.bytedeco.ffmpeg.global.avformat.av_read_frame
import org.bytedeco.ffmpeg.global.avformat.av_seek_frame
import org.bytedeco.ffmpeg.global.avformat.avformat_alloc_context
import org.bytedeco.ffmpeg.global.avformat.avformat_close_input
import org.bytedeco.ffmpeg.global.avformat.avformat_find_stream_info
import org.bytedeco.ffmpeg.global.avformat.avformat_open_input
import org.bytedeco.ffmpeg.global.avutil.AVERROR_EOF
import org.bytedeco.ffmpeg.global.avutil.AVMEDIA_TYPE_AUDIO
import org.bytedeco.ffmpeg.global.avutil.AV_NOPTS_VALUE
import org.bytedeco.ffmpeg.global.avutil.AV_SAMPLE_FMT_FLT
import org.bytedeco.ffmpeg.global.avutil.AV_TIME_BASE
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_default
import org.bytedeco.ffmpeg.global.avutil.av_channel_layout_uninit
import org.bytedeco.ffmpeg.global.avutil.av_dict_free
import org.bytedeco.ffmpeg.global.avutil.av_dict_set
import org.bytedeco.ffmpeg.global.avutil.av_rescale
import org.bytedeco.ffmpeg.global.avutil.av_frame_alloc
import org.bytedeco.ffmpeg.global.avutil.av_frame_free
import org.bytedeco.ffmpeg.global.avutil.av_frame_unref
import org.bytedeco.ffmpeg.global.swresample.swr_alloc_set_opts2
import org.bytedeco.ffmpeg.global.swresample.swr_convert
import org.bytedeco.ffmpeg.global.swresample.swr_free
import org.bytedeco.ffmpeg.global.swresample.swr_init
import org.bytedeco.ffmpeg.swresample.SwrContext
import org.bytedeco.javacpp.FloatPointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.PointerPointer
import java.io.IOException

/**
 * Sound through FFmpeg (B43): what Prism's own pure-Java readers don't take, first of all a live station's HLS (a 24/7
 * radio, YouTube Music's live streams). FFmpeg opens [url] itself (an HLS playlist fetches its segments one by one);
 * where the playlist offers several sound renditions the AAC-LC one plays over HE-AAC (the phone's BestLiveAudio rule),
 * and pictures are never fetched. Out as the player's other decoders give it: stereo float at the source's rate.
 *
 * A live stream has no length ([durationFrames] 0) and its frames count from where listening began.
 */
/**
 * [outRate], when lower than the stream's own, has FFmpeg resample down to it (the music videos' lag measure, B28:
 * the song and its video then give fingerprint frames of one length); 0 keeps the stream's rate, as the player wants.
 *
 * [close] never waits: it raises the flag FFmpeg's interrupt callback reads, and FFmpeg's memory is freed by whoever
 * holds it last (the deck's thread once its read returns, or [close] itself when nothing is reading). A stalled live
 * station can't hold up the thread that closes it.
 */
class FfmpegAudioDecoder(
    private val url: String,
    private val name: String = url.substringBefore('?'),
    private val outRate: Int = 0,
) : Decoder {
    @Volatile private var closed = false
    /** FFmpeg's state is in use ([read], [seek]) or being freed: one at a time, and [close] only tries it. */
    private val use = java.util.concurrent.locks.ReentrantLock()
    private var freed = false
    // FFmpeg's memory: none of it is made before FFmpeg is loaded (its natives unpack into Prism's folder, not ~/.javacpp).
    private var handle: org.bytedeco.javacpp.LongPointer? = null
    private var fmtOrNull: AVFormatContext? = null
    private var ctxOrNull: AVCodecContext? = null
    private var swrOrNull: SwrContext? = null
    private var outLayout: AVChannelLayout? = null
    private var pktOrNull: AVPacket? = null
    private var frameOrNull: AVFrame? = null
    private var out: FloatPointer? = null
    private var outCapacity = 0
    private var outPtrs: PointerPointer<FloatPointer>? = null
    private val fmt get() = fmtOrNull!!
    private val ctx get() = ctxOrNull!!
    private val swr get() = swrOrNull!!
    private val pkt get() = pktOrNull!!
    private val frame get() = frameOrNull!!
    private var streamIndex = -1
    private var tbNum = 1
    private var tbDen = 1
    /** The time frames count from: a finished playlist's start, or a live one's first frame heard. */
    private var basePts: Long? = null
    private var streamStart = AV_NOPTS_VALUE
    /** The next decoded frame's time is to be read from its timestamp (at the start, and after a seek). */
    private var needTime = true
    /** The next chunk's first frame (content frames from the start of listening, or of the file). */
    private var next = 0L
    private var dropUntil = 0L
    private var draining = false

    override val sampleRate: Int
    override val channels: Int
    override val durationFrames: Long
    override val codec: String
    /** The rendition's bit rate (kbps), for Stats for nerds; 0 when the stream doesn't say. */
    val kbps: Int

    init {
        try {
            val remote = FfmpegInputs.check(url)
            Ffmpeg.require()
            handle = desktop.video.FfmpegCallbacks.handle(desktop.video.FfmpegCallbacks.Interruptible { closed })
            outLayout = AVChannelLayout()
            pktOrNull = av_packet_alloc()
            frameOrNull = av_frame_alloc()
            out = FloatPointer(4096L * 2); outCapacity = 4096
            outPtrs = PointerPointer<FloatPointer>(1)
            fmtOrNull = avformat_alloc_context()
            fmt.interrupt_callback().callback(desktop.video.FfmpegCallbacks.interrupt)
            fmt.interrupt_callback().opaque(handle)
            val opts = AVDictionary(null as Pointer?)
            FfmpegInputs.limit(opts, remote)
            av_dict_set(opts, "rw_timeout", "15000000", 0)
            // A live playlist is read again as it grows; a dropped connection is tried again rather than ending the station.
            av_dict_set(opts, "reconnect", "1", 0)
            av_dict_set(opts, "reconnect_streamed", "1", 0)
            av_dict_set(opts, "reconnect_delay_max", "5", 0)
            // One sound stream to learn about: a short look is enough (FFmpeg's default reads seconds of a live station first).
            av_dict_set(opts, "analyzeduration", "1000000", 0)
            av_dict_set(opts, "probesize", "65536", 0)
            try {
                val r = avformat_open_input(fmt, url, null, opts)
                // A failed open frees the context itself.
                if (r < 0) { fmtOrNull = null; throw IOException("open $name: ${Ffmpeg.error(r)}") }
            } finally {
                av_dict_free(opts)
            }
            val ok = avformat_find_stream_info(fmt, null as PointerPointer<*>?)
            if (ok < 0) throw IOException("stream info: ${Ffmpeg.error(ok)}")
            streamIndex = pickStream(fmt)
            if (streamIndex < 0) throw IOException("no sound in $name")
            for (i in 0 until fmt.nb_streams()) if (i != streamIndex) fmt.streams(i).discard(AVDISCARD_ALL)
            val st = fmt.streams(streamIndex)
            tbNum = st.time_base().num(); tbDen = st.time_base().den()
            if (tbNum <= 0 || tbDen <= 0) throw IOException("no time base in $name")
            streamStart = st.start_time()
            val par = st.codecpar()
            val dec: AVCodec = avcodec_find_decoder(par.codec_id()) ?: throw IOException("no decoder")
            ctxOrNull = avcodec_alloc_context3(dec)
            avcodec_parameters_to_context(ctx, par)
            val opened = avcodec_open2(ctx, dec, null as AVDictionary?)
            if (opened < 0) throw IOException("decoder: ${Ffmpeg.error(opened)}")
            val own = ctx.sample_rate()
            if (own <= 0 || own > 768_000) throw IOException("sample rate $own in $name")
            sampleRate = if (outRate in 1 until own) outRate else own
            channels = ctx.ch_layout().nb_channels().coerceIn(1, 2)
            codec = avcodec_get_name(par.codec_id()).string
            kbps = (par.bit_rate() / 1000).toInt()
            // A live playlist has no end, so no length; a finished one (a test's, a past broadcast) has one.
            durationFrames = if (fmt.duration() > 0 && fmt.duration() != AV_NOPTS_VALUE) av_rescale(fmt.duration(), sampleRate.toLong(), AV_TIME_BASE.toLong()) else 0
            av_channel_layout_default(outLayout, 2)
            swrOrNull = SwrContext(null as Pointer?)
            if (swr_alloc_set_opts2(swr, outLayout, AV_SAMPLE_FMT_FLT, sampleRate, ctx.ch_layout(), ctx.sample_fmt(), own, 0, null) < 0 || swr_init(swr) < 0) {
                throw IOException("resampler")
            }
        } catch (e: Throwable) {
            // Whatever of it was made goes back (and its handle), then the caller hears why.
            use.lock()
            try { free() } finally { use.unlock() }
            throw e
        }
    }

    override fun seek(frame: Long) {
        // A live station plays from now: there's nothing to seek in.
        if (durationFrames <= 0) return
        held {
            val target = frame.coerceAtLeast(0)
            av_seek_frame(fmt, -1, av_rescale(target, AV_TIME_BASE.toLong(), sampleRate.toLong()) + startUs(), AVSEEK_FLAG_BACKWARD)
            avcodec_flush_buffers(ctx)
            draining = false
            needTime = true
            dropUntil = target
        }
    }

    private fun startUs(): Long = fmt.start_time().takeIf { it != AV_NOPTS_VALUE } ?: 0

    override fun read(): PcmChunk? = held { readLocked() }

    /**
     * Runs [block] on FFmpeg's state unless the decoder is closed (then null). On the way out, a [close] that came
     * meanwhile is finished here: the memory is freed by this thread, which no longer uses it.
     */
    private inline fun <T> held(block: () -> T): T? {
        use.lock()
        try {
            if (closed) return null
            return block()
        } finally {
            use.unlock()
            if (closed) freeIfIdle()
        }
    }

    private fun readLocked(): PcmChunk? {
        while (!closed) {
            val got = avcodec_receive_frame(ctx, frame)
            if (got == 0) {
                val chunk = convert()
                av_frame_unref(frame)
                if (chunk != null) return chunk
                continue
            }
            if (got == AVERROR_EOF) return null
            if (got != desktop.video.VideoStream.AVERROR_EAGAIN) throw IOException("decode $name: ${Ffmpeg.error(got)}")
            if (draining) return null
            val r = av_read_frame(fmt, pkt)
            if (r < 0) {
                if (closed) return null
                // The end of a finished playlist; a live one only ends when YouTube ends the broadcast.
                draining = true
                avcodec_send_packet(ctx, null as AVPacket?)
                continue
            }
            if (pkt.stream_index() == streamIndex) avcodec_send_packet(ctx, pkt)
            av_packet_unref(pkt)
        }
        return null
    }

    private fun convert(): PcmChunk? {
        val n = frame.nb_samples()
        // A frame of sound is a few thousand samples; a stream claiming more is broken (or hostile): skipped.
        if (n <= 0 || n > MAX_FRAME_SAMPLES) return null
        if (needTime) {
            needTime = false
            val pts = frame.best_effort_timestamp()
            next = if (pts == AV_NOPTS_VALUE) dropUntil else {
                val base = basePts ?: (if (durationFrames > 0 && streamStart != AV_NOPTS_VALUE) streamStart else pts).also { basePts = it }
                av_rescale(pts - base, tbNum.toLong() * sampleRate, tbDen.toLong())
            }
        }
        // Resampling down gives fewer frames than came in; the resampler may hold back a few more for the next call.
        val room = n + 256
        if (room > outCapacity) { out?.close(); out = FloatPointer(room.toLong() * 2); outCapacity = room }
        val o = out!!
        outPtrs!!.put(0L, o)
        val got = swr_convert(swr, outPtrs, outCapacity, frame.extended_data(), n)
        if (got <= 0) return null
        val start = next
        next += got
        val keepFrom = maxOf(0L, dropUntil - start).coerceAtMost(got.toLong()).toInt()
        if (keepFrom >= got) return null
        dropUntil = 0
        val frames = got - keepFrom
        val data = FloatArray(frames * 2)
        o.position(keepFrom * 2L).get(data, 0, frames * 2)
        o.position(0)
        return PcmChunk(data, frames, start + keepFrom)
    }

    /**
     * Never waits. FFmpeg's waits stop at once (its interrupt callback reads [closed]); the memory is freed now if no
     * thread is inside FFmpeg, else by that thread as it leaves ([held]).
     */
    override fun close() {
        closed = true
        freeIfIdle()
    }

    private fun freeIfIdle() {
        if (!use.tryLock()) return
        try { free() } finally { use.unlock() }
    }

    /** Frees what was made, once (under [use]). */
    private fun free() {
        if (freed) return
        freed = true
        swrOrNull?.let { runCatching { swr_free(it) } }
        ctxOrNull?.let { runCatching { avcodec_free_context(it) } }
        fmtOrNull?.let { runCatching { avformat_close_input(it) } }
        pktOrNull?.let { runCatching { av_packet_free(it) } }
        frameOrNull?.let { runCatching { av_frame_free(it) } }
        outLayout?.let { runCatching { av_channel_layout_uninit(it); it.close() } }
        runCatching { out?.close(); outPtrs?.close() }
        swrOrNull = null; ctxOrNull = null; fmtOrNull = null; pktOrNull = null; frameOrNull = null; outLayout = null; out = null; outPtrs = null
        handle?.let { desktop.video.FfmpegCallbacks.release(it) }
        handle = null
    }

    companion object {
        /** The most samples one decoded frame of sound may carry (a real one has 1024-8192). */
        private const val MAX_FRAME_SAMPLES = 65_536

        /**
         * The sound stream to play: of several, the AAC-LC one (YouTube's live playlists offer HE-AAC at ~48 kbps and
         * AAC-LC at 128 kbps, both marked default: the phone's BestLiveAudioParserFactory keeps the second), else the
         * highest bit rate.
         */
        internal fun pickStream(fmt: AVFormatContext): Int {
            val audio = (0 until fmt.nb_streams()).filter { fmt.streams(it).codecpar().codec_type() == AVMEDIA_TYPE_AUDIO }
            if (audio.isEmpty()) return -1
            return audio.maxWithOrNull(compareBy<Int> { if (fmt.streams(it).codecpar().profile() == AV_PROFILE_AAC_LOW) 1 else 0 }
                .thenBy { fmt.streams(it).codecpar().bit_rate() }) ?: -1
        }
    }
}
