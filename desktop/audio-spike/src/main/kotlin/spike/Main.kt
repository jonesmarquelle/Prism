package spike

import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.sin

fun isWebm(url: String) = url.contains(".webm") || url.contains("mime=audio%2Fwebm") || Regex("""[?&]itag=(249|250|251|774)\b""").containsMatchIn(url)

fun makeEngine(kind: String, url: String): Engine = when (kind) {
    "jvm" -> if (isWebm(url)) WebmOpusEngine(url) else Mp4AacEngine(url)
    "ffmpeg" -> FfmpegEngine(url, ownIo = true)
    "ffmpeg-url" -> FfmpegEngine(url, ownIo = false)
    "lava" -> LavaEngine(url)
    "tone" -> ToneEngine()
    else -> error("engine? $kind")
}

/** Baseline: the same chirp made in Java, to measure the floor (JVM + line + our loop) with no decoding at all. */
class ToneEngine : Engine {
    override val name = "baseline (generated tone, no decoder)"
    override val sampleRate = 48000
    override val channels = 2
    override val durationSec = 180.0
    private var frame = 0L
    override fun seek(sec: Double) { frame = (sec * sampleRate).toLong() }
    override fun next(): Pcm? {
        if (frame >= durationSec * sampleRate) return null
        val n = 960; val out = FloatArray(n * 2); val t0 = frame.toDouble() / sampleRate
        for (i in 0 until n) { val t = (frame + i).toDouble() / sampleRate; val v = (0.5 * sin(2 * PI * (200 * t + 2.5 * t * t))).toFloat(); out[2 * i] = v; out[2 * i + 1] = v }
        frame += n; return Pcm(out, n, t0)
    }
    override fun close() {}
}

/** Samples this process's working set (tasklist) every second; keeps the peak. */
class RssSampler : Thread("rss") {
    @Volatile var peakKb = 0L
    @Volatile var lastKb = 0L
    init { isDaemon = true }
    fun sample(): Long = try {
        val pid = ProcessHandle.current().pid()
        val p = ProcessBuilder("tasklist", "/FI", "PID eq $pid", "/FO", "CSV", "/NH").redirectErrorStream(true).start()
        val line = p.inputStream.bufferedReader().readText().trim()
        val kb = Regex(""""([\d.,\s ]+) K"""").find(line)?.groupValues?.get(1)?.replace(Regex("[^0-9]"), "")?.toLong() ?: 0
        lastKb = kb; if (kb > peakKb) peakKb = kb; kb
    } catch (_: Exception) { 0 }
    override fun run() { while (true) { sample(); sleep(1000) } }
}

fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "serve" -> { val s = RangeServer(File(args.getOrElse(1) { "media" }), strict = args.contains("--strict")).start()
            println("serving ${File(args.getOrElse(1) { "media" }).absolutePath} on http://127.0.0.1:${s.port}/ (strict=${args.contains("--strict")})"); Thread.currentThread().join() }
        "play" -> play(args[1], args[2], nullLine = args.contains("--null"))
        "decode" -> decodeAll(args[1], args[2])
        "bench" -> Bench.run(args.drop(1))
        else -> println("usage: serve [dir] [--strict] | play <jvm|ffmpeg|ffmpeg-url|lava|tone> <url> [--null] | decode <engine> <url> | bench [engines...]")
    }
}

private val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
private fun ms(fromNanos: Long) = (System.nanoTime() - fromNanos) / 1_000_000

/**
 * The scenario: open + play from 0 (time to first audio), steady play to 8 s (CPU), pause 1 s (position must hold),
 * seek to 120 s (seek latency; content check), play 5 s, seek to 175 s, play to the end (end-of-track event).
 * Volume is the player's own software volume, fixed at 0.0: only silence reaches the device.
 */
fun play(kind: String, url: String, nullLine: Boolean) {
    val rss = RssSampler().apply { sample(); start() }
    val jvmBaseKb = rss.lastKb
    val r = linkedMapOf<String, Any?>()
    if (kind.startsWith("ffmpeg")) { // one-off: JavaCPP unpacks (first run only) and loads the FFmpeg DLLs
        val tn = System.nanoTime(); org.bytedeco.ffmpeg.global.avformat.avformat_version(); org.bytedeco.ffmpeg.global.avcodec.avcodec_version()
        r["nativeLoadMs"] = ms(tn)
    }
    val t0 = System.nanoTime()
    val eng = makeEngine(kind, url)
    r["engine"] = eng.name
    r["openMs"] = ms(t0)
    val tl = System.nanoTime()
    val out = PcmOut(eng.sampleRate, 2, volume = 0f, nullLine = nullLine)
    val lineMs = ms(tl)
    r["lineOpenMs"] = lineMs
    var last: Pcm? = null
    fun writeNext(): Boolean { val p = eng.next() ?: return false; out.write(p); last = p; return true }
    writeNext()
    r["firstWriteMs"] = ms(t0) - lineMs
    while (out.devicePlayedFrames() == 0L && writeNext()) {}
    r["firstAudioMs"] = ms(t0) - lineMs // time to first audio, not counting the one-off device open
    r["rate"] = eng.sampleRate
    r["durationS"] = "%.2f".format(eng.durationSec)
    var cpuStart = 0L; var wallStart = 0L
    while (writeNext()) {
        val t = last!!.timeSec
        if (cpuStart == 0L && t >= 2.0) { cpuStart = os.processCpuTime; wallStart = System.nanoTime() }
        if (t >= 8.0) break
    }
    r["cpuPctOneCore"] = "%.1f".format(100.0 * (os.processCpuTime - cpuStart) / (System.nanoTime() - wallStart))
    rss.sample()
    val heap = ManagementFactory.getMemoryMXBean().heapMemoryUsage.used / 1024 / 1024
    // pause
    Thread.sleep(300)
    out.pause(); val p0 = out.positionSec(); Thread.sleep(1000); val p1 = out.positionSec(); out.resume()
    r["pauseHeld"] = kotlin.math.abs(p1 - p0) < 0.02
    r["posAtPause"] = "%.2f".format(p0)
    // seek mid-track
    val ts = System.nanoTime()
    eng.seek(120.0); out.flush(120.0); writeNext()
    r["seekMs"] = ms(ts)
    r["seekLandedS"] = "%.3f".format(last!!.timeSec)
    while (writeNext()) if (last!!.timeSec >= 125.0) break
    Thread.sleep(150)
    r["posAfterSeekPlay"] = "%.2f".format(out.positionSec())
    // seek near the end and play out
    eng.seek(175.0); out.flush(175.0)
    var endT = 0.0
    while (writeNext()) endT = last!!.timeSec + last!!.frames.toDouble() / eng.sampleRate
    out.drain()
    r["endEvent"] = true
    r["lastContentS"] = "%.3f".format(endT)
    r["framesWritten"] = out.framesWritten
    r["chirpMaxErrS"] = "%.3f".format(out.maxTimeError())
    r["chirpWindows"] = out.probes.size
    if (System.getenv("SPIKE_PROBES") != null) out.probes.sortedByDescending { kotlin.math.abs(it.first - it.second) }.take(6).forEach { System.err.println("probe claimed=%.3f measured=%.3f".format(it.first, it.second)) }
    r["peak"] = "%.2f".format(out.peak)
    rss.sample()
    r["rssPeakMB"] = rss.peakKb / 1024
    r["rssJvmStartMB"] = jvmBaseKb / 1024
    r["heapUsedMB"] = heap
    (eng as? WebmOpusEngine)?.src?.let { r["httpRequests"] = it.requests; r["httpMB"] = "%.1f".format(it.fetched / 1e6) }
    (eng as? Mp4AacEngine)?.src?.let { r["httpRequests"] = it.requests; r["httpMB"] = "%.1f".format(it.fetched / 1e6) }
    (eng as? FfmpegEngine)?.let { e -> r["codec"] = e.codecName; e.src?.let { r["httpRequests"] = it.requests; r["httpMB"] = "%.1f".format(it.fetched / 1e6) } }
    out.close(); eng.close()
    println("RESULT " + r.entries.joinToString(",", "{", "}") { "\"${it.key}\":" + (if (it.value is String) "\"${it.value}\"" else "${it.value}") })
    System.exit(0)
}

/** Decodes the whole file as fast as possible: speed (x realtime) and CPU per minute of audio. */
fun decodeAll(kind: String, url: String) {
    val t0 = System.nanoTime(); val c0 = os.processCpuTime
    val eng = makeEngine(kind, url)
    var frames = 0L
    while (true) { val p = eng.next() ?: break; frames += p.frames }
    val wall = (System.nanoTime() - t0) / 1e9; val cpu = (os.processCpuTime - c0) / 1e9
    val audio = frames.toDouble() / eng.sampleRate
    println("RESULT {\"engine\":\"${eng.name}\",\"audioS\":${"%.1f".format(audio)},\"wallS\":${"%.2f".format(wall)},\"xRealtime\":${"%.0f".format(audio / wall)},\"cpuMsPerAudioMin\":${"%.0f".format(cpu * 1000 / (audio / 60))}}")
    eng.close(); System.exit(0)
}
