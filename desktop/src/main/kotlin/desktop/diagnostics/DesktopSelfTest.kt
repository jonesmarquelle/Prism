package desktop.diagnostics

import com.prism.music.data.SelfTestCheck
import com.prism.music.data.SelfTestChecks
import com.prism.music.data.innertube.InnerTube
import com.prism.music.data.innertube.YouTubeSeen
import com.prism.music.data.innertube.str
import com.prism.music.data.lyrics.LyricsRepository
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.LyricsSource
import com.prism.music.data.stream.PlayerJsSolver
import com.prism.music.data.stream.StreamResolver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.NetworkInterface

/**
 * "Is playback working?" on the desktop (milestone 4, B47): the phone's checks ([SelfTestChecks], shared as they are)
 * on this computer's pieces. The phone's two checks about Android itself (running in the background, notifications in
 * the shade) have no meaning on a computer and are left out ([PHONE_ONLY]); every other check, its order, timeouts and
 * fixes are the phone's.
 */
object DesktopSelfTest {
    /** The phone's checks about Android's battery rules and notification permission. */
    val PHONE_ONLY = setOf(SelfTestChecks.BATTERY, SelfTestChecks.NOTIFICATIONS)

    fun checks(p: SelfTestChecks.Probe): List<SelfTestCheck> = SelfTestChecks.checks(p).filterNot { it.key in PHONE_ONLY }
}

/**
 * The self-test's real probe on the desktop: the pieces playback itself uses, asked once (the phone's LiveProbe). It
 * goes only where playing a song goes (YouTube Music, youtube.com's player script, googlevideo for the song's first
 * second, LRCLIB for its lyrics) and sends nothing of the listener's but what those requests always carry.
 */
class DesktopProbe(
    private val settings: () -> AppSettings,
    private val inner: InnerTube,
    /** The player's own resolver (null with the silent stand-in player: the stream checks then fail plainly). */
    private val resolver: () -> StreamResolver?,
    private val http: OkHttpClient,
    private val streamHttp: OkHttpClient,
    private val lyricsRepo: () -> LyricsRepository,
    /** The sound device playing, in words, and whether Prism's own volume is at zero. */
    private val output: () -> SelfTestChecks.Output,
) : SelfTestChecks.Probe {
    override fun online(): Boolean = networkUp()

    override suspend fun youtube() {
        // What Explore asks, without the account.
        inner.postAnonymous("browse", buildJsonObject { put("browseId", "FEmusic_explore") })
    }

    override fun signedIn() = settings().isLoggedIn

    override fun signedInAt(): Long? = settings().behavior.accountSavedAt.takeIf { it > 0 }

    override suspend fun accountSeen(): YouTubeSeen = YouTubeSeen.of(inner.post("browse", buildJsonObject { put("browseId", "FEmusic_home") }))

    override suspend fun streamLink(): SelfTestChecks.StreamLink = withContext(Dispatchers.IO) {
        val r = resolver() ?: error("no player")
        // Asked afresh, as a song not played for a while would be.
        r.invalidate(SelfTestChecks.SONG_ID)
        val s = r.resolve(SelfTestChecks.SONG_ID)
        SelfTestChecks.StreamLink(s.audioUrl, s.itag, s.bitrate, s.client)
    }

    override suspend fun readStart(link: SelfTestChecks.StreamLink): SelfTestChecks.Read = withContext(Dispatchers.IO) {
        // About a second of sound (at least 16 kB), read through the player's own client.
        val bytes = maxOf(16_384, link.kbps * 125)
        val req = Request.Builder().url(link.url).header("Range", "bytes=0-${bytes - 1}").build()
        streamHttp.newCall(req).execute().use { r ->
            val got = if (r.isSuccessful) r.body.byteStream().use { s -> countUpTo(s, bytes) } else 0
            SelfTestChecks.Read(r.code, got)
        }
    }

    override suspend fun solver() = withContext(Dispatchers.IO) {
        // A solver of its own, let go at once: the player's is left as it is.
        val solver = PlayerJsSolver(android.content.Context(), http)
        try {
            val (id, _) = try {
                solver.currentPlayer()
            } catch (e: Exception) {
                throw SelfTestChecks.SolverException(SelfTestChecks.SolverFailure.DOWNLOAD, e.message ?: e.javaClass.simpleName, e)
            }
            val sig = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz".repeat(2)
            val (solved, _) = try {
                solver.solve(id, sig, "AbCdEfGhIjKlMnOp")
            } catch (e: Exception) {
                throw SelfTestChecks.SolverException(SelfTestChecks.SolverFailure.NO_SANDBOX, e.message ?: e.javaClass.simpleName, e)
            }
            if (solved.isNullOrEmpty() || solved == sig) {
                throw SelfTestChecks.SolverException(SelfTestChecks.SolverFailure.NO_SIGNATURE, "player $id gave no signature")
            }
        } finally {
            solver.close()
        }
    }

    override suspend fun botAsked(): Boolean = withContext(Dispatchers.IO) {
        val res = inner.visionOsPlayer(SelfTestChecks.SONG_ID)
        res.str("playabilityStatus", "status") == "LOGIN_REQUIRED" &&
            res.str("playabilityStatus", "reason")?.contains("bot", ignoreCase = true) == true
    }

    override fun premium(): SelfTestChecks.Premium {
        val s = settings()
        val r = resolver()
        if (!s.isLoggedIn || !s.premiumStream) return SelfTestChecks.Premium.NOT_ASKED
        if (r == null || !r.premiumStateIsCurrent()) return SelfTestChecks.Premium.NOT_KNOWN
        return when (r.premiumState.value) {
            StreamResolver.PremiumState.GETTING -> SelfTestChecks.Premium.GETTING
            StreamResolver.PremiumState.MISSING -> SelfTestChecks.Premium.MISSING
            StreamResolver.PremiumState.NOT_KNOWN -> SelfTestChecks.Premium.NOT_KNOWN
        }
    }

    override suspend fun lyrics(): Boolean {
        val song = Song(
            SelfTestChecks.SONG_ID, SelfTestChecks.SONG_TITLE, listOf(ArtistRef(SelfTestChecks.SONG_ARTIST)),
            AlbumRef(SelfTestChecks.SONG_ALBUM), SelfTestChecks.SONG_SECONDS,
        )
        return lyricsRepo().fetch(song, LyricsSource.LRCLIB, force = true)?.lines?.any { !it.isGap } == true
    }

    override fun output(): SelfTestChecks.Output = output.invoke()

    // Not asked on the desktop (DesktopSelfTest.PHONE_ONLY): a computer runs Prism while it is open.
    override fun backgroundAllowed(): Boolean = true
    override fun notificationsAllowed(): Boolean = true

    private fun countUpTo(s: java.io.InputStream, max: Int): Int {
        val buf = ByteArray(8192)
        var n = 0
        while (n < max) {
            val read = s.read(buf, 0, minOf(buf.size, max - n))
            if (read < 0) break
            n += read
        }
        return n
    }

    companion object {
        /** Whether this computer has a network that is up (not only the loopback). */
        fun networkUp(): Boolean = runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().any { n ->
                n.isUp && !n.isLoopback && n.inetAddresses.toList().isNotEmpty()
            }
        }.getOrDefault(true)
    }
}
