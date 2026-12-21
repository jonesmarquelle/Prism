package desktop.spike

import android.content.Context
import com.prism.music.data.db.MemoryLyricsDao
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.model.SongItem
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.stream.PlayerJsSolver
import com.prism.music.data.stream.StreamResolver
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.concurrent.TimeUnit

/**
 * The desktop spike's checks, on Prism's real engine code: search, resolve a song's audio (direct, NewPipe, and the
 * player-JS solver on V8), lyrics from a word-synced and a line-synced source. Prints measurements only, never
 * lyrics text. Run: gradlew -p desktop spike -Pargs="search|resolve|solver|newpipe|lyrics|all <query or id>"
 */
fun main(args: Array<String>) {
    android.util.Log.quiet = System.getenv("PRISM_LOG") == null
    val what = args.firstOrNull() ?: "all"
    val arg = args.drop(1).joinToString(" ").ifBlank { "Daft Punk Get Lucky" }
    val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    // Prism's defaults, in a folder of its own (never the app's settings, which a running Prism holds open).
    val settings = desktop.data.DesktopSettings.open(java.nio.file.Files.createTempDirectory("prism-cli").toFile())
    val inner = InnerTube(http, { settings.current })
    val ytm = YouTubeMusic(inner)
    val ctx = Context()
    fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000
    fun mem(): String { val r = Runtime.getRuntime(); System.gc(); return "heap used ${(r.totalMemory() - r.freeMemory()) / 1_048_576} MB" }

    val song = runBlocking {
        val t0 = System.nanoTime()
        val found = ytm.search(arg, SearchFilter.SONGS).items.filterIsInstance<SongItem>()
        println("SEARCH '$arg': ${found.size} songs in ${ms(t0)} ms; first: ${found.firstOrNull()?.let { "${it.song.title} / ${it.song.artistText} (${it.song.id}, ${it.song.durationSec}s)" }}")
        found.firstOrNull()?.song
    } ?: error("No song found")

    if (what == "resolve" || what == "all") {
        val t0 = System.nanoTime()
        val resolver = StreamResolver(ctx, http, settings, inner)
        println("RESOLVER init ${ms(t0)} ms")
        repeat(2) { i ->
            val t1 = System.nanoTime()
            val r = runCatching { resolver.resolve(song.id) }
            r.onSuccess { s ->
                println("RESOLVE #${i + 1} ${song.id}: ${ms(t1)} ms, itag ${s.itag} ${s.mimeType} ${s.codec} ${s.bitrate} kbps ${s.sampleRate} Hz, ${s.contentLength} bytes, client ${s.client}")
                val ok = http.newCall(okhttp3.Request.Builder().url(s.audioUrl).header("Range", "bytes=0-65535").build()).execute().use { it.code to it.body.bytes().size }
                println("  GET range 0-64K -> HTTP ${ok.first}, ${ok.second} bytes")
                if (i == 0) java.io.File("build/last-resolved.txt").writeText("${s.itag} ${s.mimeType}\n${s.audioUrl}\n")
            }.onFailure { println("RESOLVE #${i + 1} failed after ${ms(t1)} ms: $it") }
        }
        println("  ${mem()}")
    }

    if (what == "newpipe" || what == "all") {
        // NewPipe was initialised by StreamResolver (or here).
        if (what == "newpipe") StreamResolver(ctx, http, settings, inner)
        val t0 = System.nanoTime()
        val r = runCatching { StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=${song.id}") }
        r.onSuccess { info ->
            val a = info.audioStreams.maxByOrNull { it.averageBitrate }
            println("NEWPIPE ${song.id}: ${ms(t0)} ms, ${info.audioStreams.size} audio streams, best itag ${a?.itag} ${a?.format} ${a?.averageBitrate} kbps")
            a?.content?.let { u ->
                val code = http.newCall(okhttp3.Request.Builder().url(u).header("Range", "bytes=0-65535").build()).execute().use { it.code }
                println("  GET range 0-64K -> HTTP $code")
            }
        }.onFailure { println("NEWPIPE failed after ${ms(t0)} ms: $it") }
    }

    if (what == "solver" || what == "all") {
        val solver = PlayerJsSolver(ctx, http)
        val t0 = System.nanoTime()
        val (id, sts) = solver.currentPlayer()
        println("PLAYER JS $id sts $sts fetched in ${ms(t0)} ms")
        val t1 = System.nanoTime()
        val r = runCatching { solver.solve(id, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA", "ZdZIqFPQK-Ty8wId") }
        r.onSuccess { (sig, n) -> println("SOLVE (V8): total ${ms(t1)} ms (EJS load, player prepare and solve); sig ${sig?.length} chars, n '$n'") }
            .onFailure { println("SOLVE failed after ${ms(t1)} ms: ${it.message?.take(600)}") }
        val t2 = System.nanoTime()
        runCatching { solver.solve(id, null, "abcdefghijklmnop") }.onSuccess { println("  second solve ${ms(t2)} ms -> n '${it.second}'") }
        println("  ${mem()}")
        solver.close()
    }

    if (what == "lyrics" || what == "all") runBlocking {
        val repo = LyricsRepository(http, MemoryLyricsDao(), ytm, { settings.current })
        for (src in listOf(LyricsSource.APPLE, LyricsSource.LYRICSPLUS, LyricsSource.LRCLIB, LyricsSource.NETEASE)) {
            val t0 = System.nanoTime()
            val l = runCatching { repo.fetch(song, src) }
            l.onSuccess { x ->
                if (x == null) println("LYRICS $src: none (${ms(t0)} ms)")
                else println("LYRICS $src: ${x.lines.size} lines, synced=${x.synced}, wordSynced=${x.wordSynced}, words=${x.lines.sumOf { it.words.size }} (${ms(t0)} ms)")
            }.onFailure { println("LYRICS $src failed (${ms(t0)} ms): $it") }
        }
    }
    System.exit(0)
}
