package desktop.player

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A live station's master playlist, read before FFmpeg sees it (B43): YouTube's lists the sound as two renditions of
 * its own (HE-AAC at ~48 kbps, itag 233; AAC-LC at 128 kbps, itag 234) beside the picture's variants. Given the master,
 * FFmpeg probed every one of them before the first sound (8-10 s on a real station); given the AAC-LC rendition alone,
 * it reads one small playlist. The phone keeps the same rendition (BestLiveAudioParserFactory).
 */
object LiveHls {
    private val attr = Regex("""([A-Z0-9-]+)=("[^"]*"|[^,]*)""")

    private fun attrs(line: String): Map<String, String> =
        attr.findAll(line.substringAfter(':')).associate { it.groupValues[1] to it.groupValues[2].trim('"') }

    /**
     * The playlist to play from [master] (its text, read from [baseUrl]): the AAC-LC sound rendition, else any sound
     * rendition, else the smallest variant that carries AAC-LC, else the smallest variant; null when [master] is a
     * media playlist already (or nothing fits), so the caller plays [baseUrl] itself.
     */
    fun soundPlaylist(master: String, baseUrl: String): String? {
        val lines = master.lines().map { it.trim() }
        if (lines.none { it.startsWith("#EXT-X-STREAM-INF") || it.startsWith("#EXT-X-MEDIA:") }) return null
        val audio = lines.filter { it.startsWith("#EXT-X-MEDIA:") }.map(::attrs).filter { it["TYPE"] == "AUDIO" && !it["URI"].isNullOrBlank() }
        data class Variant(val bandwidth: Long, val codecs: String, val audioGroup: String?, val uri: String)
        val variants = lines.indices.filter { lines[it].startsWith("#EXT-X-STREAM-INF") }.mapNotNull { i ->
            val a = attrs(lines[i])
            val uri = lines.drop(i + 1).firstOrNull { it.isNotBlank() && !it.startsWith("#") } ?: return@mapNotNull null
            Variant(a["BANDWIDTH"]?.toLongOrNull() ?: Long.MAX_VALUE, a["CODECS"].orEmpty(), a["AUDIO"], uri)
        }
        val lcGroups = variants.filter { "mp4a.40.2" in it.codecs }.mapNotNull { it.audioGroup }.toSet()
        fun isLc(r: Map<String, String>) = r["GROUP-ID"] in lcGroups || r["URI"]!!.contains("/itag/234/")
        // In that order of preference, the first that is a web link (a playlist may name anything: file:, concat:...).
        val picks = audio.filter(::isLc).map { it["URI"]!! } + audio.map { it["URI"]!! } +
            variants.filter { "mp4a.40.2" in it.codecs }.sortedBy { it.bandwidth }.map { it.uri } + variants.sortedBy { it.bandwidth }.map { it.uri }
        return picks.firstNotNullOfOrNull { resolve(baseUrl, it) }
    }

    /** [ref] against [base], only ever as an http(s) link (FFmpeg is never handed a file or another protocol). */
    private fun resolve(base: String, ref: String): String? =
        base.toHttpUrlOrNull()?.resolve(ref)?.takeIf { it.scheme == "https" || it.scheme == "http" }?.toString()

    /** A master playlist is a few KB: anything over this isn't read. */
    private const val MAX_PLAYLIST_BYTES = 1L shl 20

    /** Reads [url] and picks its sound playlist ([soundPlaylist]); [url] itself when it can't be read or has none. */
    fun soundUrl(http: OkHttpClient, url: String): String = runCatching {
        val text = http.newCall(Request.Builder().url(url).build()).execute().use { r ->
            if (!r.isSuccessful) return@use null
            val src = r.body.source()
            if (src.request(MAX_PLAYLIST_BYTES + 1)) null else src.buffer.readUtf8()
        }
        text?.let { soundPlaylist(it, url) }
    }.getOrNull() ?: url
}
