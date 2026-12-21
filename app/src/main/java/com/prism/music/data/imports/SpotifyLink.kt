package com.prism.music.data.imports

import com.prism.music.data.spotify.SpotifyTrack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Reads a public Spotify playlist from its share link without a Spotify sign-in or API key.
 *
 * Spotify's public embed page (`open.spotify.com/embed/playlist/<id>`) carries the playlist's title, cover and its first
 * [EMBED_CAP] tracks. That is all a signed-out link import reads: Prism never takes the anonymous token the page also
 * carries, because Prism talks to Spotify only through the listener's own sign-in. Past [EMBED_CAP] songs the result is
 * marked [Outcome.Loaded.truncated]; when the listener is signed in to Spotify in Prism, the caller passes [fetch]'s
 * `fullRead`, which reads the whole playlist with their own session instead. Nothing is written to Spotify and no
 * third-party service is contacted.
 */
object SpotifyLink {
    const val EMBED_CAP = 100
    // The browser agent Prism's other web reads (lyrics, canvas) already send; it names nothing of Prism.
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    private val ID = Regex("^[A-Za-z0-9]{15,32}$")
    private val URL_IN_TEXT = Regex("https?://\\S+")
    private val URI_IN_TEXT = Regex("spotify:(?:user:[^:\\s]+:)?playlist:([A-Za-z0-9]{15,32})")
    private val NEXT_DATA = Regex(
        """<script\s+id="__NEXT_DATA__"\s+type="application/json"[^>]*>(.*?)</script>""",
        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
    )
    private val PLAY_HOSTS = setOf("open.spotify.com", "play.spotify.com")
    private val SHORT_HOSTS = setOf("spotify.link", "spoti.fi")
    private val json = Json { ignoreUnknownKeys = true }

    data class Ref(val id: String, val privateToken: Boolean = false)

    sealed class Outcome {
        data class Loaded(
            val playlist: LibraryPlaylist,
            val tracks: List<SpotifyTrack>,
            val coverUrl: String?,
            /** True when the playlist is longer than the [EMBED_CAP] songs the link's page lists, and was not read in full. */
            val truncated: Boolean = false,
        ) : Outcome()

        sealed class Error : Outcome() {
            data object BadLink : Error()
            data class NotFoundOrPrivate(val hadPrivateToken: Boolean = false) : Error()
            data object Empty : Error()
            data class Network(val detail: String) : Error()
        }
    }

    internal data class Embed(
        val name: String,
        val coverUrl: String?,
        val tracks: List<SpotifyTrack>,
    )

    /**
     * Parses a Spotify playlist URL (`open.spotify.com/playlist/…`, including `/intl-xx/`, `/embed/`, `/user/name/`,
     * and query parameters) or URI (`spotify:playlist:…`). Returns null for other links or short links (use [isShortLink]).
     */
    fun parse(input: String?): Ref? {
        val trimmed = input?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        URI_IN_TEXT.find(trimmed)?.let { return Ref(it.groupValues[1]) }
        val candidates = URL_IN_TEXT.findAll(trimmed)
            .map { it.value.trimEnd('.', ',', ')', '"', '\'', '>', ';') }
            .toList()
            .ifEmpty { listOf(if ("://" in trimmed) trimmed else "https://$trimmed") }
        for (raw in candidates) {
            val url = raw.toHttpUrlOrNull() ?: continue
            if (url.host.lowercase() !in PLAY_HOSTS) continue
            val segs = url.pathSegments.filter { it.isNotBlank() }
            val idx = segs.indexOf("playlist")
            if (idx < 0 || idx + 1 >= segs.size) continue
            val id = segs[idx + 1]
            if (!ID.matches(id)) continue
            val pt = !url.queryParameter("pt").isNullOrBlank()
            return Ref(id, privateToken = pt)
        }
        return null
    }

    /** True when [raw] is a Spotify short share URL (`spotify.link/…` or `spoti.fi/…`). */
    fun isShortLink(raw: String?): Boolean {
        val url = raw?.trim()?.trimEnd('.', ',', ')', '"', '\'', '>', ';')?.toHttpUrlOrNull() ?: return false
        return url.host.lowercase() in SHORT_HOSTS && url.pathSegments.any { it.isNotBlank() }
    }

    /**
     * First Spotify playlist link, URI, or Spotify short link inside [text] (e.g. from Android's Share sheet).
     */
    fun findIn(text: String?): String? {
        if (text.isNullOrBlank()) return null
        URI_IN_TEXT.find(text)?.let { return it.value }
        return URL_IN_TEXT.findAll(text)
            .map { it.value.trimEnd('.', ',', ')', '"', '\'', '>', ';') }
            .firstOrNull { parse(it) != null || isShortLink(it) }
    }

    /**
     * The Spotify playlist link an incoming intent carries (#800): a share (`ACTION_SEND`, any text holding a playlist
     * link, URI or short link) or a link opened with Prism (`ACTION_VIEW` of an `open.spotify.com` playlist). Track and
     * album links, and everything else, give null and are handled as before.
     */
    fun inIntent(action: String?, sharedText: String?, data: String?): String? = when (action) {
        "android.intent.action.SEND" -> findIn(sharedText)
        "android.intent.action.VIEW" -> data?.takeIf { parse(it) != null }
        else -> null
    }

    /** Parses the embed page's `__NEXT_DATA__` JSON into the playlist's title, cover and first tracks. Its token is never read. */
    internal fun parseEmbed(html: String, id: String): Embed? {
        val raw = NEXT_DATA.find(html)?.groupValues?.get(1) ?: return null
        val root = runCatching { json.parseToJsonElement(raw) as? JsonObject }.getOrNull() ?: return null
        val state = root.o("props")?.o("pageProps")?.o("state") ?: return null
        val entity = state.o("data")?.o("entity") ?: return null
        val type = entity.str("type")
        if (type != null && !type.equals("playlist", ignoreCase = true)) return null
        val name = entity.str("name")?.takeIf { it.isNotBlank() }
            ?: entity.str("title")?.takeIf { it.isNotBlank() }
            ?: id
        val cover = entity.o("coverArt")?.arr("sources")?.let(::pickImage)
        val tracks = entity.arr("trackList").mapNotNull { t ->
            val uri = t.str("uri")?.takeIf { it.startsWith("spotify:track:") } ?: return@mapNotNull null
            val title = t.str("title")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            // Spotify's embed joins multiple artists with ",\u00a0" (comma + NBSP), keeping commas inside names intact.
            val rawArtists = t.str("subtitle").orEmpty()
            val artists = rawArtists.split(",\u00a0")
                .map { it.replace('\u00a0', ' ').trim() }
                .filter { it.isNotBlank() }
            if (artists.isEmpty()) return@mapNotNull null
            SpotifyTrack(
                uri = uri,
                title = title,
                artists = artists,
                album = null,
                durationMs = t.long("duration") ?: 0L,
            )
        }
        return Embed(name = name, coverUrl = cover, tracks = tracks)
    }

    /**
     * Fetches a public Spotify playlist from [rawInput] (a playlist URL, `spotify:playlist:` URI, or short link): the
     * embed page's songs, up to [EMBED_CAP]. When there may be more and [fullRead] is given (the listener is signed in
     * to Spotify in Prism), it is asked for the whole playlist with their own session; if it fails or returns nothing
     * better, the embed's songs stay and [Outcome.Loaded.truncated] says so.
     */
    suspend fun fetch(
        rawInput: String,
        http: OkHttpClient,
        fullRead: (suspend (id: String) -> List<SpotifyTrack>?)? = null,
    ): Outcome = withContext(Dispatchers.IO) {
        val ref = resolveRef(rawInput, http) ?: return@withContext Outcome.Error.BadLink
        val embedReq = Request.Builder()
            .url("https://open.spotify.com/embed/playlist/${ref.id}")
            .header("User-Agent", USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml")
            .build()
        val embedHtml = try {
            http.newCall(embedReq).execute().use { r ->
                when (r.code) {
                    in 200..299 -> r.body.string()
                    403, 404 -> return@withContext Outcome.Error.NotFoundOrPrivate(ref.privateToken)
                    else -> return@withContext Outcome.Error.Network("HTTP ${r.code}")
                }
            }
        } catch (e: Exception) {
            return@withContext Outcome.Error.Network(e.message ?: e.javaClass.simpleName)
        }
        val embed = parseEmbed(embedHtml, ref.id)
            ?: return@withContext Outcome.Error.NotFoundOrPrivate(ref.privateToken)

        var tracks = embed.tracks
        var truncated = embed.tracks.size >= EMBED_CAP
        if (truncated && fullRead != null) {
            val whole = runCatching { fullRead(ref.id) }.getOrNull()
            if (whole != null && whole.size > tracks.size) {
                tracks = whole
                truncated = false
            }
        }

        val clean = tracks.filter { it.title.isNotBlank() && it.artist.isNotBlank() }
        if (clean.isEmpty()) return@withContext Outcome.Error.Empty
        val playlist = LibraryPlaylist(
            name = embed.name,
            tracks = clean.map { LibraryTrack(it.title, it.artist, it.album, it.uri) },
            uri = "spotify:playlist:${ref.id}",
        )
        Outcome.Loaded(playlist = playlist, tracks = clean, coverUrl = embed.coverUrl, truncated = truncated)
    }

    private fun resolveRef(rawInput: String, http: OkHttpClient): Ref? {
        parse(rawInput)?.let { return it }
        val short = findIn(rawInput)?.takeIf(::isShortLink) ?: return null
        val req = Request.Builder().url(short).header("User-Agent", USER_AGENT).build()
        return runCatching {
            http.newCall(req).execute().use { r -> parse(r.request.url.toString()) }
        }.getOrNull()
    }

    private fun pickImage(sources: List<JsonObject>): String? {
        val sized = sources.filter { it.str("url") != null }
        return (sized.filter { (it.int("width") ?: 0) >= 300 }.minByOrNull { it.int("width") ?: 0 }
            ?: sized.maxByOrNull { it.int("width") ?: 0 })?.str("url")
    }

    private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.o(k: String) = this[k]?.takeIf { it !is JsonNull } as? JsonObject
    private fun JsonObject.arr(k: String) = (this[k] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
    private fun JsonObject.int(k: String) = (this[k] as? JsonPrimitive)?.intOrNull
    private fun JsonObject.long(k: String) = (this[k] as? JsonPrimitive)?.longOrNull
}
