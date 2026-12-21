package spike

import java.io.File

/** Starts the strict Range server, runs every engine x file in its own JVM, and writes results/bench.md. */
object Bench {
    private val files = listOf("chirp.webm", "chirp_plain.m4a", "chirp_faststart.m4a", "chirp_frag.m4a", "chirp_dash.m4a")

    fun run(args: List<String>) {
        val engines = args.filter { !it.startsWith("--") }.ifEmpty { listOf("tone", "jvm", "ffmpeg", "lava") }
        val decodeOnly = args.contains("--decode")
        val server = RangeServer(File("media"), strict = !args.contains("--lenient")).start()
        val javaExe = ProcessHandle.current().info().command().get()
        val cp = System.getProperty("java.class.path")
        val real = File("REAL_URLS.txt").takeIf { it.isFile }?.readLines()?.map { it.trim() }?.filter { it.startsWith("http") }.orEmpty()
        val targets = files.map { it to server.url(it) } + real.mapIndexed { i, u -> "real#${i + 1} itag=${Regex("""itag=(\d+)""").find(u)?.groupValues?.get(1)}" to u }
        val rows = ArrayList<String>()
        File("results").mkdirs()
        for (e in engines) for ((label, url) in targets) {
            if (e == "tone" && label != files.first()) continue
            if (e == "ffmpeg-url" && label.startsWith("real")) continue
            val before = server.requests.get(); val refusedBefore = server.refused.get()
            val cmd = listOf(javaExe, "-Xmx256m", "-XX:+UseSerialGC", "-cp", cp, "spike.MainKt", if (decodeOnly) "decode" else "play", e, url)
            val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val text = p.inputStream.bufferedReader().readText()
            val ok = p.waitFor(300, java.util.concurrent.TimeUnit.SECONDS)
            val result = text.lines().firstOrNull { it.startsWith("RESULT ") }?.removePrefix("RESULT ")
            val srv = if (label.startsWith("real")) "" else ",\"serverRequests\":${server.requests.get() - before},\"serverRefused403\":${server.refused.get() - refusedBefore}"
            val row = "| $e | $label | " + (result?.let { it.dropLast(1) + srv + "}" } ?: ("FAILED: " + text.lines().filter { it.isNotBlank() }.take(6).joinToString(" / ").take(400))) + " |"
            println(row); rows += row
            File("results/${if (decodeOnly) "decode" else "play"}-$e-${label.replace(Regex("[^A-Za-z0-9.#=-]"), "_")}.log").writeText(text)
            if (!ok) p.destroyForcibly()
        }
        File("results/${if (decodeOnly) "decode" else "bench"}.md").writeText("| engine | media | result |\n|---|---|---|\n" + rows.joinToString("\n") + "\n")
        server.stop()
    }
}
