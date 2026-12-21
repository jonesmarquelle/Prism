package spike

import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVIOContext
import org.bytedeco.ffmpeg.avformat.Read_packet_Pointer_BytePointer_int
import org.bytedeco.ffmpeg.avformat.Seek_Pointer_long_int
import org.bytedeco.ffmpeg.avformat.Write_packet_Pointer_BytePointer_int
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avformat.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.FloatPointer
import org.bytedeco.javacpp.Pointer
import org.bytedeco.javacpp.ShortPointer

/**
 * Candidate B: FFmpeg (libavformat + libavcodec) through bytedeco's JavaCPP presets.
 * [ownIo] = true: FFmpeg reads through our [RangedSource] (custom AVIOContext), so every HTTP request is a bounded
 * Range we control (what googlevideo needs). false: FFmpeg's own http protocol opens the URL itself.
 */
class FfmpegEngine(private val url: String, private val ownIo: Boolean = true) : Engine {
    override val name = if (ownIo) "ffmpeg (bytedeco, own ranged IO)" else "ffmpeg (bytedeco, ffmpeg's own http)"
    val src: RangedSource? = if (ownIo) RangedSource(url) else null
    private var pos = 0L
    private val tmp = ByteArray(64 * 1024)
    private val readCb = object : Read_packet_Pointer_BytePointer_int() {
        override fun call(opaque: Pointer?, buf: BytePointer, size: Int): Int {
            val n = src!!.read(pos, tmp, 0, minOf(size, tmp.size))
            if (n <= 0) return AVERROR_EOF
            buf.position(0).put(tmp, 0, n); pos += n
            return n
        }
    }
    private val seekCb = object : Seek_Pointer_long_int() {
        override fun call(opaque: Pointer?, offset: Long, whence: Int): Long {
            val s = src!!
            when (whence and AVSEEK_FORCE.inv()) {
                AVSEEK_SIZE -> return s.length
                0 -> pos = offset
                1 -> pos += offset
                2 -> pos = s.length + offset
                else -> return -1
            }
            return pos
        }
    }
    private val fmt: AVFormatContext = avformat_alloc_context()
    private var avio: AVIOContext? = null
    private val stream: Int
    private val ctx: AVCodecContext
    private val pkt: AVPacket = av_packet_alloc()
    private val frame: AVFrame = av_frame_alloc()
    private val tb: Double
    override val sampleRate: Int
    override val channels = 2
    override val durationSec: Double
    private var dropUntil = 0.0
    private val queue = ArrayDeque<Pcm>()
    private var eof = false

    init {
        if (ownIo) {
            val size = 64 * 1024
            avio = avio_alloc_context(BytePointer(av_malloc(size.toLong())), size, 0, null, readCb, null as Write_packet_Pointer_BytePointer_int?, seekCb)
            fmt.pb(avio)
        }
        check(avformat_open_input(fmt, if (ownIo) null else url, null, null as AVDictionary?) >= 0) { "avformat_open_input failed" }
        check(avformat_find_stream_info(fmt, null as AVDictionary?) >= 0)
        stream = av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, -1, null as org.bytedeco.ffmpeg.avcodec.AVCodec?, 0)
        check(stream >= 0) { "no audio stream" }
        val st = fmt.streams(stream)
        val codec = avcodec_find_decoder(st.codecpar().codec_id())
        ctx = avcodec_alloc_context3(codec)
        avcodec_parameters_to_context(ctx, st.codecpar())
        check(avcodec_open2(ctx, codec, null as AVDictionary?) >= 0)
        tb = st.time_base().num().toDouble() / st.time_base().den()
        sampleRate = ctx.sample_rate()
        durationSec = if (fmt.duration() > 0) fmt.duration() / 1e6 else st.duration() * tb
    }

    val codecName: String get() = avcodec_get_name(ctx.codec_id()).string

    override fun seek(sec: Double) {
        val ts = ((sec - 0.1).coerceAtLeast(0.0) / tb).toLong()
        av_seek_frame(fmt, stream, ts, AVSEEK_FLAG_BACKWARD)
        avcodec_flush_buffers(ctx)
        queue.clear(); eof = false; dropUntil = sec
    }

    override fun next(): Pcm? {
        while (queue.isEmpty()) {
            if (eof) return null
            if (av_read_frame(fmt, pkt) < 0) { avcodec_send_packet(ctx, null); eof = true } else {
                if (pkt.stream_index() != stream) { av_packet_unref(pkt); continue }
                avcodec_send_packet(ctx, pkt); av_packet_unref(pkt)
            }
            while (avcodec_receive_frame(ctx, frame) == 0) { convert()?.let { queue += it } }
        }
        return queue.removeFirst()
    }

    private fun convert(): Pcm? {
        val n = frame.nb_samples()
        val ch = frame.ch_layout().nb_channels()
        val bets = frame.best_effort_timestamp()
        val t = if (bets == AV_NOPTS_VALUE) Double.NaN else bets * tb
        if (!t.isNaN() && t + n.toDouble() / sampleRate <= maxOf(dropUntil, 0.0)) return null
        val skip = if (t.isNaN()) 0 else ((maxOf(dropUntil, 0.0) - t) * sampleRate).toInt().coerceIn(0, n)
        val frames = n - skip
        val out = FloatArray(frames * 2)
        val planes = Array(minOf(ch, 2)) { FloatArray(n) }
        when (frame.format()) {
            AV_SAMPLE_FMT_FLTP -> for (c in planes.indices) FloatPointer(frame.extended_data(c)).get(planes[c], 0, n)
            AV_SAMPLE_FMT_FLT -> { val all = FloatArray(n * ch); FloatPointer(frame.extended_data(0)).get(all, 0, n * ch)
                for (i in 0 until n) for (c in planes.indices) planes[c][i] = all[i * ch + c] }
            AV_SAMPLE_FMT_S16P -> for (c in planes.indices) { val s = ShortArray(n); ShortPointer(frame.extended_data(c)).get(s, 0, n); for (i in 0 until n) planes[c][i] = s[i] / 32768f }
            else -> error("sample format ${frame.format()} not handled in the spike")
        }
        val r = if (planes.size > 1) planes[1] else planes[0]
        for (i in 0 until frames) { out[2 * i] = planes[0][skip + i]; out[2 * i + 1] = r[skip + i] }
        dropUntil = Double.NEGATIVE_INFINITY
        return Pcm(out, frames, if (t.isNaN()) Double.NaN else t + skip.toDouble() / sampleRate)
    }

    override fun close() {
        av_frame_free(frame); av_packet_free(pkt)
        avcodec_free_context(ctx)
        avformat_close_input(fmt)
        avio?.let { av_free(it.buffer()); avio_context_free(it) }
    }
}
