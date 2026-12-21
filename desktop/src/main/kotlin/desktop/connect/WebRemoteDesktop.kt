package desktop.connect

import com.prism.music.R
import com.prism.music.connect.RemoteApi
import com.prism.music.connect.RemoteAuth
import com.prism.music.connect.RemoteServer
import com.prism.music.data.lyrics.Lyrics
import com.prism.music.data.model.Song
import com.prism.music.data.model.hiRes
import com.prism.music.playback.together.fromPeer
import com.prism.music.tr
import desktop.player.PlayerController
import desktop.player.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File

// The page's JSON, field for field as the phone's WebRemote writes it (app/src/main/assets/remote/remote.js reads it).
@Serializable
private data class RSong(val title: String, val artist: String, val album: String? = null, val art: String? = null, val durationMs: Long, val s: Song)

@Serializable
private data class RItem(val index: Int, val song: RSong, val at: String)

@Serializable
private data class RState(
    val song: RSong?, val positionMs: Long, val durationMs: Long, val playing: Boolean, val buffering: Boolean,
    val shuffle: Boolean, val smart: Boolean, val repeat: Int, val volume: Int, val output: String, val source: String,
    val lyricShift: Long, val canNext: Boolean, val canPrevious: Boolean, val queue: List<RItem>,
)

@Serializable
private data class RWord(val t: Long, val e: Long, val w: String)

@Serializable
private data class RLine(val t: Long, val e: Long, val x: String, val w: List<RWord> = emptyList(), val bg: List<RWord> = emptyList(), val gap: Boolean = false, val end: Boolean = false)

@Serializable
private data class RLyrics(val id: String?, val synced: Boolean, val source: String? = null, val lines: List<RLine>)

/**
 * The web remote's paired browsers, kept as the phone keeps them (only each key's hash, with a name and two dates), in
 * `connect-remote.json` in the data folder.
 */
class RemoteBrowsersFile(private val file: File) : RemoteAuth.Store {
    private val json = Json { ignoreUnknownKeys = true }
    private val map: MutableMap<String, String> = runCatching {
        json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), file.readText())
    }.getOrNull().orEmpty().toMutableMap()

    @Synchronized override fun all(): Map<String, String> = map.toMap()
    @Synchronized override fun put(key: String, value: String) { map[key] = value; write() }
    @Synchronized override fun remove(key: String) { if (map.remove(key) != null) write() }

    private fun write() {
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(json.encodeToString(MapSerializer(String.serializer(), String.serializer()), map))
            java.nio.file.Files.move(tmp.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
    }
}

/**
 * B38: Prism on this computer played from a browser on the home network (a phone's, a tablet's), with the phone's own
 * web remote: its server, pairing and page ([RemoteServer], [RemoteAuth], assets/remote) as they are, and this side the
 * desktop's player ([player]), search and lyrics. Off until "Control from a browser" is switched on (the phone's
 * `web_remote`, off by default); only browsers paired with the code shown in Settings get in. Its server listens on the
 * home network card only ([com.prism.music.connect.DesktopBind], set by [DesktopConnect]).
 */
class WebRemoteDesktop(
    private val player: PlayerController,
    store: RemoteAuth.Store,
    /** This computer's name, as the page shows it. */
    private val name: () -> String,
    /** Songs for a search (YouTube Music's songs); empty when there's nothing or no answer. */
    private val searchSongs: suspend (String) -> List<Song>,
    /** A song's lyrics, or null. */
    private val lyricsOf: suspend (Song) -> Lyrics? = { null },
    /** What's playing came from (the queue's name), for the page. */
    private val sourceTitle: () -> String = { "" },
    /** Where the music plays, when not here (a speaker this computer casts to). */
    /** The speaker or TV casting is playing on, if any (shown as where the music plays); set once casting exists. */
    @Volatile var castingTo: () -> String? = { null },
    private val assets: (String) -> ByteArray? = ::pageFile,
    port: Int = RemoteServer.PORT,
    wrongDelayMs: Long = 700,
) : RemoteApi {
    val auth = RemoteAuth(store)
    private val server = RemoteServer(auth, this, assets, port, wrongDelayMs)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()
    private var watch: Job? = null

    /** The port it listens on, or -1. */
    val port: Int get() = server.port

    /** Starts the server (once); false when it couldn't listen. */
    @Synchronized fun start(): Boolean {
        if (server.running) return true
        if (!server.start()) return false
        _running.value = true
        watch = scope.launch {
            // What the page shows: the song, playing, the queue, shuffle and repeat, the volume (not the playhead's every tick).
            player.state.map { s -> listOf(s.current?.id, s.playing, s.buffering, s.queue.size, s.index, s.shuffle, s.repeat, s.volume, s.playKey) }
                .distinctUntilChanged().collect { bump() }
        }
        return true
    }

    @Synchronized fun stop() {
        watch?.cancel()
        watch = null
        server.stop()
        _running.value = false
    }

    // ------------------------------------------------------------ Changes

    private val lock = Object()
    private var version = 0L

    private fun bump() = synchronized(lock) { version++; lock.notifyAll() }

    override fun awaitChange(seen: Long, timeoutMs: Long): Long = synchronized(lock) {
        if (version == seen && timeoutMs > 0) lock.wait(timeoutMs)
        version
    }

    // ------------------------------------------------------------ What the page sees

    override fun phoneName(): String = name()

    private fun rsong(s: Song) = RSong(
        title = s.title, artist = s.artistText, album = s.album?.title,
        // Covers from YouTube only (a local file's cover isn't served from here yet).
        art = s.thumbnail?.takeIf { it.startsWith("https://") }?.let { hiRes(it, 544) ?: it },
        durationMs = s.durationSec * 1000L, s = s,
    )

    override fun state(): String {
        val s = player.state.value
        val queue = s.queue
        val idx = s.index
        val current = s.current
        val items = ArrayList<RItem>()
        if (idx > 0) (maxOf(0, idx - 20) until idx).forEach { i -> items += RItem(i, rsong(queue[i]), "played") }
        if (current != null) items += RItem(idx, rsong(current), "now")
        if (idx >= 0) (idx + 1 until minOf(queue.size, idx + 151)).forEach { i -> items += RItem(i, rsong(queue[i]), "next") }
        return json.encodeToString(RState.serializer(), RState(
            song = current?.let(::rsong),
            positionMs = player.positionNow(),
            durationMs = s.durationMs,
            playing = s.playing,
            buffering = s.buffering,
            shuffle = s.shuffle,
            smart = s.smartShuffle,
            repeat = repeatOf(s.repeat),
            volume = (s.volume * 100).toInt().coerceIn(0, 100),
            output = castingTo() ?: tr(R.string.d_this_computer),
            source = sourceTitle(),
            lyricShift = 0,
            canNext = s.songsLeft > 1 || s.repeat != RepeatMode.OFF,
            canPrevious = current != null,
            queue = items,
        ))
    }

    override fun control(action: String, value: Long?): Boolean {
        val s = player.state.value
        when (action) {
            "play" -> player.play()
            "pause" -> player.pause()
            "toggle" -> player.togglePlay()
            "next" -> player.next()
            "previous" -> player.previous()
            "seek" -> player.seekTo((value ?: return false).coerceAtLeast(0))
            "shuffle" -> player.toggleShuffle()
            "repeat" -> player.setRepeat(nextRepeat(s.repeat))
            // The app's own volume (never the computer's): what the player bar's slider sets.
            "volume" -> player.setVolume((value ?: return false).toInt().coerceIn(0, 100) / 100f)
            else -> return false
        }
        bump()
        return true
    }

    override fun queue(action: String, index: Int, to: Int): Boolean {
        val s = player.state.value
        if (index !in s.queue.indices) return false
        when (action) {
            "jump" -> player.skipTo(index)
            "remove" -> { if (index == s.index) return false; player.removeAt(index) }
            "move" -> { if (to !in s.queue.indices) return false; player.move(index, to) }
            else -> return false
        }
        bump()
        return true
    }

    override fun search(query: String): String {
        if (query.isBlank()) return """{"songs":[]}"""
        val songs = runCatching { runBlocking(Dispatchers.IO) { withTimeoutOrNull(15_000) { searchSongs(query) } } }.getOrNull()
            ?: return """{"songs":[],"error":${RemoteServer.q(tr(R.string.d_remote_search_no_answer))}}"""
        return """{"songs":${json.encodeToString(ListSerializer(RSong.serializer()), songs.take(25).map(::rsong))}}"""
    }

    override fun play(song: JsonObject, mode: String): Boolean {
        val raw = song["s"] ?: song
        val s = runCatching { json.decodeFromJsonElement(Song.serializer(), raw) }.getOrNull()?.fromPeer() ?: return false
        when (mode) {
            "next" -> if (player.state.value.queue.isEmpty()) player.playQueue(listOf(s)) else player.playNext(listOf(s))
            "later" -> if (player.state.value.queue.isEmpty()) player.playQueue(listOf(s)) else player.addToQueue(listOf(s))
            else -> player.playQueue(listOf(s))
        }
        bump()
        return true
    }

    private var lyricsFor: String? = null
    private var lyricsJson: String? = null

    override fun lyrics(): String {
        val song = player.state.value.current ?: return """{"id":null,"synced":false,"lines":[]}"""
        synchronized(this) { if (lyricsFor == song.id) lyricsJson?.let { return it } }
        val l = if (song.isEpisode || song.isLive) null else runCatching { runBlocking(Dispatchers.IO) { withTimeoutOrNull(20_000) { lyricsOf(song) } } }.getOrNull()
        val out = json.encodeToString(RLyrics.serializer(), RLyrics(
            id = song.id, synced = l?.synced == true, source = l?.source?.label,
            lines = l?.lines.orEmpty().map { line ->
                RLine(
                    t = line.timeMs, e = line.endMs, x = line.text,
                    w = line.words.map { RWord(it.startMs, it.endMs, it.text) },
                    bg = line.background.map { RWord(it.startMs, it.endMs, it.text) },
                    gap = line.isGap, end = line.alignEnd,
                )
            },
        ))
        if (l != null) synchronized(this) { lyricsFor = song.id; lyricsJson = out }
        return out
    }

    override fun art(id: String): Pair<String, ByteArray>? = null

    companion object {
        /** The phone's repeat numbers (Media3: off 0, one 1, all 2), which the page reads. */
        fun repeatOf(m: RepeatMode): Int = when (m) { RepeatMode.OFF -> 0; RepeatMode.ONE -> 1; RepeatMode.ALL -> 2 }

        /** The phone's cycle: off, all, one. */
        fun nextRepeat(m: RepeatMode): RepeatMode = when (m) { RepeatMode.OFF -> RepeatMode.ALL; RepeatMode.ALL -> RepeatMode.ONE; RepeatMode.ONE -> RepeatMode.OFF }

        /** The page's files (resources remote/), and Prism's Outfit font as the phone serves it. */
        fun pageFile(name: String): ByteArray? = runCatching {
            val path = if (name == "outfit.ttf") "/fonts/outfit.ttf" else "/remote/$name"
            WebRemoteDesktop::class.java.getResourceAsStream(path)?.use { it.readBytes() }
        }.getOrNull()
    }
}
