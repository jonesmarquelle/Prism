package desktop.video

import androidx.compose.runtime.staticCompositionLocalOf
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.stream.ResolvedStream
import com.prism.music.data.stream.StreamResolver
import desktop.player.LinkSource
import desktop.player.StreamLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Music videos on the desktop (B28). Unlike the phone, which swaps the song for its video (sound and picture), the
 * sound here always stays the player's: the video is a picture only, drawn by the player's clock plus the video's lag
 * ([DesktopVideoSync]). So switching to the video never stops or reloads the song, and switching back costs nothing.
 *
 * Which video: the song itself when it is one, else the phone's own matching ([YouTubeMusic.findMusicVideo]: YouTube's
 * pairing, then a search). [mode] is the Song/Video switch ("Next song stays on video" keeps it for the next song);
 * [where] says where the picture shows: in the player, filling the player's window, or in a small window kept on top.
 */
class MusicVideos(
    private val ytm: YouTubeMusic?,
    private val resolver: () -> StreamResolver?,
    private val streamHttp: OkHttpClient,
    http: OkHttpClient,
    dir: File,
    private val scope: CoroutineScope,
    private val settings: () -> AppSettings,
) {
    val sync = DesktopVideoSync(http, resolver, File(dir.apply { mkdirs() }, "video_sync.json"), scope)

    /** Where the video shows while [mode] is on. */
    enum class Where { PLAYER, FULL_WINDOW, SMALL_WINDOW }

    private val _mode = MutableStateFlow(false)
    /** The Song/Video switch: on, the playing song's video shows. */
    val mode: StateFlow<Boolean> = _mode.asStateFlow()

    private val _where = MutableStateFlow(Where.PLAYER)
    val where: StateFlow<Where> = _where.asStateFlow()

    /** The playing song's video, once known (null: none, or not looked up yet). */
    private val _video = MutableStateFlow<Found?>(null)
    val video: StateFlow<Found?> = _video.asStateFlow()

    /** A song's video and how far it runs ahead of the song ([lagMs] 0 until measured, or when they don't line up). */
    data class Found(val songId: String, val videoId: String, val lagMs: Long, val measured: Boolean)

    private val _missing = MutableStateFlow<String?>(null)
    /** The song (its id) found to have no video while the switch was on: the player says so. */
    val missing: StateFlow<String?> = _missing.asStateFlow()

    private val videos = ConcurrentHashMap<String, String>()
    private val none = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var following: Song? = null

    fun setMode(on: Boolean) {
        _mode.value = on
        if (!on) _where.value = Where.PLAYER
        else following?.let { look(it) }
    }

    fun show(where: Where) { _where.value = where; if (!_mode.value) setMode(true) }

    /** The song playing changed: its video is looked up while the switch is on; off for the next song unless it stays. */
    fun follow(song: Song?) {
        if (song?.id == following?.id) return
        following = song
        _video.value = null
        if (song == null || song.isLive || song.isEpisode || song.isRss || song.isLocal || song.isUpload) {
            if (_mode.value && song != null) setMode(false)
            return
        }
        if (_mode.value && !settings().videoContinues) setMode(false)
        if (_mode.value) look(song)
    }

    private fun look(song: Song) {
        scope.launch {
            val id = videoOf(song) ?: run { if (following?.id == song.id) { _video.value = null; _missing.value = song.id }; return@launch }
            val known = sync.cached(song.id, id)
            if (following?.id != song.id) return@launch
            _video.value = Found(song.id, id, known ?: 0L, measured = known != null)
            if (known == null) {
                val lag = runCatching { sync.lagMs(song.id, id) }.getOrNull()
                if (following?.id == song.id && _video.value?.videoId == id) _video.value = Found(song.id, id, lag ?: 0L, measured = true)
            }
        }
    }

    /** The song's music video: itself when it is one, else the phone's matching (remembered for the session). */
    suspend fun videoOf(song: Song): String? {
        if (song.isVideo) return song.id
        videos[song.id]?.let { return it }
        if (song.id in none) return null
        val found = withContext(Dispatchers.IO) { runCatching { ytm?.findMusicVideo(song) }.getOrNull() }
        if (found == null) none += song.id else videos[song.id] = found
        return found
    }

    /** Whether the song may have a video (not a station, an episode, a file or an upload): the switch shows for it. */
    fun mayHaveVideo(song: Song?): Boolean =
        song != null && !song.isLive && !song.isEpisode && !song.isRss && !song.isLocal && !song.isUpload && song.id !in none

    /** Tests: where a video's picture comes from instead (a made-up clip). */
    internal var opener: ((String) -> VideoSource)? = null

    /** Windows' video decoder for the picture (the measure compares it with FFmpeg's own). */
    internal var hardware = true

    /** The video's picture stream (Prism's own ranged reader over the resolver's video-only link). */
    fun source(videoId: String): VideoSource = opener?.invoke(videoId) ?: VideoSource.Reader("video $videoId") {
        val r = resolver() ?: throw java.io.IOException("no resolver")
        VideoHttpSource(streamHttp, VideoLinks(r, videoId, r.resolve(videoId, withVideo = true)))
    }

    /** Keeps the videos on the song [player] plays. Runs until cancelled. */
    suspend fun followPlayer(player: desktop.player.PlayerController) {
        player.state.map { it.current }.distinctUntilChanged { a, b -> a?.id == b?.id }.collect { follow(it) }
    }
}

/** A video's picture link from the resolver; a refusal forgets it there and looks the video up again. */
class VideoLinks(private val resolver: StreamResolver, private val videoId: String, first: ResolvedStream) : LinkSource {
    @Volatile private var now = first
    override fun current() = link(now)
    override fun refresh(code: Int): StreamLink {
        resolver.invalidate(videoId, refused = code == 403, unavailable = code in 500..599)
        now = resolver.resolve(videoId, withVideo = true)
        return link(now)
    }
    private fun link(s: ResolvedStream) =
        StreamLink(s.videoUrl ?: throw java.io.IOException("no picture stream for $videoId"), -1, file = "video ${s.videoHeight}p ${s.videoCodec}")
}

/** The app's music videos (null in tests and screens without them). */
val LocalMusicVideos = staticCompositionLocalOf<MusicVideos?> { null }
