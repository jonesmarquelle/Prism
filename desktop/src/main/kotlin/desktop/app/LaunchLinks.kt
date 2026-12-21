package desktop.app

import desktop.ui.state.Route
import java.net.URI
import java.net.URLDecoder
import java.nio.file.Path

/**
 * Parsed launch targets for B49 (Links and files): YouTube / YouTube Music links, `prism://` deep links,
 * and local audio files passed via CLI args, single-instance handoff, paste-into-search, or drag-and-drop.
 */
sealed interface LaunchTarget {
    data class Song(val videoId: String) : LaunchTarget
    data class Playlist(val listId: String, val autoPlay: Boolean = false) : LaunchTarget
    data class Album(val browseId: String) : LaunchTarget
    data class Podcast(val browseId: String) : LaunchTarget
    data class Artist(val channelId: String) : LaunchTarget
    data class PrismRoute(
        val route: Route?,
        val openPlayer: Boolean = false,
        val replayLink: String? = null,
    ) : LaunchTarget
    data class Files(val paths: List<Path>) : LaunchTarget
}

/** Supported music file extensions registered by the Windows installer and accepted by drag-and-drop / CLI. */
val SUPPORTED_AUDIO_EXTENSIONS: Set<String> = setOf(
    "mp3", "flac", "m4a", "aac", "ogg", "opus", "wav", "wma", "webm",
)

object LaunchLinks {
    /**
     * Parses a single pasted or dropped link (`music.youtube.com`, `youtube.com`, `youtu.be`, or `prism://`).
     * Returns null for plain search queries or unsupported URLs.
     */
    fun parseLink(raw: String?): LaunchTarget? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val url = extractUrl(trimmed) ?: return null
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        return when (scheme) {
            "prism" -> parsePrismUri(uri, url)
            "http", "https" -> parseYouTubeUri(uri)
            else -> null
        }
    }

    /**
     * Parses command-line arguments (or single-instance handoff arguments) into [LaunchTarget]s.
     * Local audio files are grouped into a single [LaunchTarget.Files] entry.
     */
    fun parseArgs(args: List<String>): List<LaunchTarget> {
        val targets = mutableListOf<LaunchTarget>()
        val files = mutableListOf<Path>()
        for (raw in args) {
            val arg = raw.trim().trim('"')
            if (arg.isEmpty()) continue
            val link = parseLink(arg)
            if (link != null) {
                targets += link
                continue
            }
            if (arg.startsWith("-")) continue
            val path = parseAudioPath(arg)
            if (path != null) {
                files.add(path)
            }
        }
        if (files.isNotEmpty()) {
            targets += LaunchTarget.Files(files)
        }
        return targets
    }

    /** Returns a [Path] if [arg] is a `file://` URI or local path with a supported audio extension. */
    fun parseAudioPath(arg: String): Path? {
        val candidate = if (arg.startsWith("file:", ignoreCase = true)) {
            runCatching { Path.of(URI(arg)) }.getOrNull() ?: return null
        } else {
            runCatching { Path.of(arg) }.getOrNull() ?: return null
        }
        val name = candidate.fileName?.toString() ?: return null
        val ext = name.substringAfterLast('.', "").lowercase()
        return if (ext in SUPPORTED_AUDIO_EXTENSIONS) candidate else null
    }

    /** Filters a list of arbitrary paths (e.g. from drag-and-drop) to supported audio files. */
    fun filterAudioPaths(paths: List<Path>): List<Path> =
        paths.filter { p ->
            val ext = p.fileName?.toString()?.substringAfterLast('.', "")?.lowercase().orEmpty()
            ext in SUPPORTED_AUDIO_EXTENSIONS
        }

    private fun extractUrl(text: String): String? {
        if (text.startsWith("prism://", ignoreCase = true)) return text.substringBefore(' ')
        val m = Regex("https?://\\S+", RegexOption.IGNORE_CASE).find(text) ?: return null
        return m.value.trimEnd('.', ',', ')', '"', '\'')
    }

    private fun queryMap(uri: URI): Map<String, String> =
        uri.rawQuery.orEmpty().split('&').mapNotNull { part ->
            val eq = part.indexOf('=')
            val key = if (eq >= 0) part.substring(0, eq) else part
            if (key.isBlank()) null
            else key to runCatching { URLDecoder.decode(if (eq >= 0) part.substring(eq + 1) else "", "UTF-8") }.getOrDefault("")
        }.toMap()

    private fun pathSegments(uri: URI): List<String> =
        uri.path.orEmpty().split('/').filter { it.isNotBlank() }

    private fun parseYouTubeUri(uri: URI): LaunchTarget? {
        val host = uri.host?.lowercase() ?: return null
        val isYtm = host == "music.youtube.com"
        val isYt = host == "youtube.com" || host == "www.youtube.com" || host == "m.youtube.com"
        val isShort = host == "youtu.be"
        if (!isYtm && !isYt && !isShort) return null

        val path = pathSegments(uri)
        val q = queryMap(uri)
        val v = q["v"]?.takeIf { it.isNotBlank() }
        val list = q["list"]?.takeIf { it.isNotBlank() }

        return when {
            isShort -> path.firstOrNull()?.takeIf { it.isNotBlank() }?.let(LaunchTarget::Song)
            v != null -> LaunchTarget.Song(v)
            path.firstOrNull() == "shorts" && path.size > 1 -> LaunchTarget.Song(path[1])
            list != null -> LaunchTarget.Playlist(list)
            path.firstOrNull() == "browse" && path.size > 1 -> {
                val id = path[1]
                when {
                    id.startsWith("MPRE") -> LaunchTarget.Album(id)
                    id.startsWith("MPSP") -> LaunchTarget.Podcast(id)
                    id.startsWith("VL") -> LaunchTarget.Playlist(id.removePrefix("VL"))
                    else -> null
                }
            }
            path.firstOrNull() == "channel" && path.size > 1 -> LaunchTarget.Artist(path[1])
            else -> null
        }
    }

    private fun parsePrismUri(uri: URI, raw: String): LaunchTarget? {
        val host = uri.host?.lowercase().orEmpty()
        val path = pathSegments(uri)
        val q = queryMap(uri)
        return when (host) {
            "watch" -> q["v"]?.takeIf { it.isNotBlank() }?.let(LaunchTarget::Song)
            "play" -> q["list"]?.takeIf { it.isNotBlank() }?.let { LaunchTarget.Playlist(it, autoPlay = true) }
                ?: q["v"]?.takeIf { it.isNotBlank() }?.let(LaunchTarget::Song)
            "player" -> LaunchTarget.PrismRoute(route = null, openPlayer = true)
            "search" -> LaunchTarget.PrismRoute(Route.Search(q["q"].orEmpty()))
            "liked" -> LaunchTarget.PrismRoute(Route.PlaylistPage("LM"))
            "replay", "rewind", "recap" -> LaunchTarget.PrismRoute(Route.Replay, replayLink = raw)
            "releases", "home" -> LaunchTarget.PrismRoute(Route.Home)
            "explore" -> LaunchTarget.PrismRoute(Route.Explore)
            "library" -> LaunchTarget.PrismRoute(Route.Library)
            "podcasts" -> LaunchTarget.PrismRoute(Route.Podcasts)
            "looks" -> LaunchTarget.PrismRoute(Route.Settings("looks"))
            "bring", "connect", "spotify", "lastfm" -> LaunchTarget.PrismRoute(Route.Settings("accounts_sharing"))
            "settings" -> LaunchTarget.PrismRoute(Route.Settings(path.firstOrNull()))
            "mix" -> path.firstOrNull()?.let { LaunchTarget.PrismRoute(Route.Mix(it)) }
            "blends" -> LaunchTarget.PrismRoute(Route.Blend)
            "blend" -> path.firstOrNull()?.let { LaunchTarget.PrismRoute(Route.BlendDetail(it)) } ?: LaunchTarget.PrismRoute(Route.Blend)
            else -> null
        }
    }
}
