package desktop.player

import android.content.Context
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.data.stream.StreamResolver
import desktop.net.StreamHttp
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.lang.management.ManagementFactory

/**
 * Plays a real song through the whole desktop player and prints its position and numbers once a second, for checks
 * without a window (and without listening: the volume is 0 unless asked otherwise).
 *
 * gradlew -p desktop spike -Pmain=desktop.player.PlayCliKt -Pargs="Daft Punk Get Lucky"
 * Options (before the query): --seconds N (30), --seek-at S (10) --seek-to S (120), --itag 140 (that format through
 * NewPipe instead of Prism's pick), --volume V (0: silence; a person checking by ear may raise it).
 */
fun main(args: Array<String>) {
    android.util.Log.quiet = System.getenv("PRISM_LOG") == null
    val opts = HashMap<String, String>()
    val words = ArrayList<String>()
    var i = 0
    while (i < args.size) { if (args[i].startsWith("--")) { opts[args[i].removePrefix("--")] = args.getOrElse(i + 1) { "" }; i += 2 } else words += args[i++] }
    val query = words.joinToString(" ").ifBlank { "Daft Punk Get Lucky" }
    val seconds = opts["seconds"]?.toInt() ?: 30
    val seekAt = opts["seek-at"]?.toInt() ?: 10
    val seekTo = opts["seek-to"]?.toLong() ?: 120
    val volume = opts["volume"]?.toFloat() ?: 0f

    val net = StreamHttp()
    // Prism's defaults, in a folder of its own (never the app's settings, which a running Prism holds open).
    val settings = desktop.data.DesktopSettings.open(java.nio.file.Files.createTempDirectory("prism-cli").toFile())
    val inner = InnerTube(net.http, { settings.current })
    val resolver = StreamResolver(Context(), net.http, settings, inner).also { net.resolver = it }
    val t0 = System.nanoTime()
    val song = runBlocking { YouTubeMusic(inner).search(query, SearchFilter.SONGS).items.filterIsInstance<SongItem>().first().song }
    println("song: ${song.title} / ${song.artistText} (${song.id}, ${song.durationSec} s); search ${(System.nanoTime() - t0) / 1_000_000} ms")

    val base: TrackOpener = opts["itag"]?.toInt()?.let { NewPipeOpener(net.streamHttp, it) } ?: StreamTrackOpener(resolver, net.streamHttp)
    val timing = TimingOpener(base)
    val player = DesktopPlayer(timing, JavaSoundOutput(), initialVolume = volume)
    val cpu = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
    val start = System.nanoTime()
    val cpuStart = cpu.processCpuTime
    var peakHeap = 0L; var peakRss = 0L
    player.playQueue(listOf(song))
    var seekAsked = false
    var lastCpu = cpu.processCpuTime
    var lastWall = System.nanoTime()
    val steady = ArrayList<Double>()
    for (s in 1..seconds) {
        // On the second (the memory probe below takes a while itself).
        val due = start + s * 1_000_000_000L
        while (System.nanoTime() < due) Thread.sleep(maxOf(1L, (due - System.nanoTime()) / 1_000_000))
        if (s == seekAt && !seekAsked) { seekAsked = true; player.seekTo(seekTo * 1000); println("  seek to $seekTo s") }
        val st = player.state.value
        val rt = Runtime.getRuntime()
        val heap = (rt.totalMemory() - rt.freeMemory()) / 1_048_576
        val rss = rssMb()
        peakHeap = maxOf(peakHeap, heap); peakRss = maxOf(peakRss, rss)
        val nowCpu = cpu.processCpuTime; val nowWall = System.nanoTime()
        val load = (nowCpu - lastCpu).toDouble() / (nowWall - lastWall) * 100 // % of one core
        lastCpu = nowCpu; lastWall = nowWall
        if (s > 5 && s != seekAt && s != seekAt + 1) steady += load
        val stats = player.stats()
        println("%3d s  pos %7.2f s / %.0f s  %s%s  frames %d  heap %d MB  rss %d MB  cpu %.1f%% of a core%s".format(
            s, player.positionNow() / 1000.0, st.durationMs / 1000.0, if (st.playing) "playing" else "paused",
            if (st.buffering) " (buffering)" else "", stats.framesRendered, heap, rss, load, st.error?.let { "  error: $it" } ?: "",
        ))
    }
    val wall = (System.nanoTime() - start) / 1e9
    val cpuPct = (cpu.processCpuTime - cpuStart) / 1e9 / wall * 100
    val st = player.stats()
    println("format: ${player.state.value.format}")
    println("open (resolve + headers): ${timing.lastOpenMs} ms; first sound after play: ${st.timeToFirstSoundMs?.let { "%.0f".format(it) }} ms (incl. output latency %.0f ms)".format(st.outputLatencyMs))
    println("seek: ${st.lastSeekMs?.let { "%.0f".format(it) }} ms; underruns ${st.underruns}; output reopens ${st.outputReopens}")
    println("cpu: %.1f%% of one core over the whole run (start included), %.1f%% while playing steadily; peak heap $peakHeap MB, peak rss $peakRss MB".format(cpuPct, steady.average()))
    player.log.forEach { println("  log: $it") }
    player.close()
    kotlin.system.exitProcess(0)
}

/** Measures how long each open (resolve, first bytes, headers) takes. */
class TimingOpener(private val inner: TrackOpener) : TrackOpener {
    @Volatile var lastOpenMs = 0L; private set
    override fun open(song: Song, startMs: Long, key: Long): Track {
        val t = System.nanoTime()
        return inner.open(song, startMs, key).also { lastOpenMs = (System.nanoTime() - t) / 1_000_000 }
    }
    override fun forget(song: Song, refused: Boolean, unavailable: Boolean) = inner.forget(song, refused, unavailable)
}

/**
 * A given format ([itag]) of a song through NewPipe, fetched through [streamHttp] like every stream: for checking a
 * format Prism's own pick wouldn't take (its pick prefers Opus), such as AAC 140. NewPipe must be set up (a
 * [StreamResolver] does that).
 */
class NewPipeOpener(private val streamHttp: OkHttpClient, private val itag: Int) : TrackOpener {
    companion object {
        /** [id]'s link for [itag], as NewPipe gives it. */
        fun linkFor(id: String, itag: Int): StreamLink {
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")
            val a = info.audioStreams.firstOrNull { it.itag == itag && it.isUrl } ?: error("no itag $itag for $id (has ${info.audioStreams.map { it.itag }})")
            return StreamLink(a.content, a.itagItem?.contentLength ?: -1, "itag $itag")
        }
    }

    private fun link(id: String) = linkFor(id, itag)

    override fun open(song: Song, startMs: Long, key: Long): Track {
        val first = link(song.id)
        val src = HttpSource(streamHttp, object : LinkSource {
            override fun current() = first
            override fun refresh(code: Int) = link(song.id)
        }, name = song.id)
        try {
            val dec = Decoders.open(src, if (itag in setOf(249, 250, 251, 774)) "audio/webm" else "audio/mp4")
            if (startMs > 0) dec.seek(startMs * dec.sampleRate / 1000)
            return Track(key, dec, "itag $itag ${dec.codec} ${dec.sampleRate / 1000.0} kHz (NewPipe)") { src.close() }
        } catch (e: Exception) { src.close(); throw e }
    }
}

/** This process's working set in MB (Windows' tasklist), 0 when it can't be read. */
fun rssMb(): Long = try {
    val pid = ProcessHandle.current().pid()
    val p = ProcessBuilder("tasklist", "/FI", "PID eq $pid", "/FO", "CSV", "/NH").redirectErrorStream(true).start()
    val line = p.inputStream.bufferedReader().readText().trim()
    (Regex(""""([\d.,\s ]+) K"""").find(line)?.groupValues?.get(1)?.replace(Regex("[^0-9]"), "")?.toLong() ?: 0) / 1024
} catch (_: Exception) { 0 }
