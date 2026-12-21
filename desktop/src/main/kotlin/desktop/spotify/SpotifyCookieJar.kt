package desktop.spotify

import desktop.signin.Protector
import desktop.signin.SealedFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File

/** One of Spotify's cookies as the browser gave it. [toString] never shows the value. */
@Serializable
data class WebCookie(
    val name: String,
    val value: String,
    val domain: String,
    val path: String = "/",
    val secure: Boolean = true,
    val httpOnly: Boolean = false,
    /** Seconds since 1970; negative for a cookie that lasts only as long as the browser does. */
    val expires: Double = -1.0,
    val sameSite: String? = null,
) {
    override fun toString() = "WebCookie($name, ${value.length} chars, $domain)"

    /** True when a browser would send it to [url]. */
    fun sentTo(url: String): Boolean {
        val u = url.toHttpUrlOrNull() ?: return false
        val d = domain.trimStart('.').lowercase()
        val hostOk = u.host == d || u.host.endsWith(".$d")
        return hostOk && u.encodedPath.startsWith(path.ifBlank { "/" }) && (!secure || u.isHttps)
    }
}

/**
 * The Spotify sign-in's cookies on this computer (B7): the web player's session (`sp_dc` and the cookies that go with
 * it), sealed for this Windows user with DPAPI the way the other accounts are ([SealedFile], `accounts\spotify_web.bin`).
 * Only cookies of Spotify's own sites are kept. Never in the settings file, a backup or a log; [wipe] takes them away
 * (Disconnect, a sign-in that didn't finish).
 */
class SpotifyCookieJar(file: File, protector: Protector) {
    private val sealed = SealedFile(file, MAGIC, protector)

    /** The cookies kept, or null when there are none (or the file can't be opened: another Windows user's). */
    @Synchronized
    fun load(): List<WebCookie>? = runCatching {
        sealed.read()?.let { JSON.decodeFromString(SERIALIZER, it.decodeToString()) }?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    /** Keeps [cookies] (Spotify's only), replacing what was kept. False when there was no session cookie among them. */
    @Synchronized
    fun save(cookies: List<WebCookie>): Boolean {
        val spotify = cookies.filter { isSpotify(it.domain) }
        if (!hasSession(spotify)) return false
        sealed.write(JSON.encodeToString(SERIALIZER, spotify).encodeToByteArray())
        return true
    }

    @Synchronized
    fun wipe() { sealed.delete() }

    val held: Boolean get() = load()?.let(::hasSession) == true

    companion object {
        private const val MAGIC = "PRISMSW"
        const val FILE = "spotify_web.bin"
        /** The web player's session cookie: present once the listener has signed in. */
        const val SESSION = "sp_dc"
        private val JSON = Json { ignoreUnknownKeys = true }
        private val SERIALIZER = ListSerializer(WebCookie.serializer())

        fun isSpotify(domain: String): Boolean {
            val d = domain.trimStart('.').lowercase()
            return d == "spotify.com" || d.endsWith(".spotify.com")
        }

        fun hasSession(cookies: List<WebCookie>): Boolean = cookies.any { it.name == SESSION && it.value.isNotBlank() && isSpotify(it.domain) }

        /** The Cookie header a browser would send to [url]. */
        fun header(cookies: List<WebCookie>, url: String): String =
            cookies.filter { it.sentTo(url) }.sortedByDescending { it.path.length }.joinToString("; ") { "${it.name}=${it.value}" }
    }
}
