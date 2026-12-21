package desktop.offline

import android.content.FilePrefs
import com.prism.music.data.local.LocalLossless
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.Decoders
import desktop.player.FileSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.ClosedWatchServiceException
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardWatchEventKinds
import java.nio.file.WatchEvent
import java.nio.file.WatchKey
import java.nio.file.WatchService
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level
import java.util.logging.Logger

/** One of the listener's own song files, as last read (its tags, its sound). */
@Serializable
data class LocalTrack(
    val path: String,
    val size: Long,
    val modified: Long,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val albumArtist: String = "",
    val durationMs: Long = 0,
    val track: Int = 0,
    val year: String = "",
    val mime: String,
    val sampleRate: Int = 0,
    val bits: Int = 0,
    val kbps: Int = 0,
    val lossless: Boolean = false,
    /** Its cover, taken out of its tags, kept in <data>\local_art (null: none). */
    val art: String? = null,
) {
    val id: String get() = LocalLibrary.idOf(path)

    val song: Song
        get() = Song(
            id = id, title = title,
            artists = artist.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { ArtistRef(it, null) },
            album = album.takeIf { it.isNotBlank() }?.let { AlbumRef(it, null) },
            durationSec = (durationMs / 1000).toInt(),
            thumbnail = art?.let { File(it).toURI().toString() },
        )

    /** The shared matcher's description of the file ([com.prism.music.data.local.OwnFiles]). */
    val forMatching: LocalLossless.Track
        get() = LocalLossless.Track(path, title, artist, durationMs, mime, size, File(path).name, modified / 1000, kbps, sampleRate)
}

/**
 * Local files (B25): the music folders the listener picks, read with Jaudiotagger (LGPL-2.1) for their tags and with
 * Prism's own decoders for anything it can't read; kept in <data>\local_files.json so a start doesn't read them all
 * again (a file is read again when its size or time changes). The folders are watched while Prism runs: a song added,
 * changed or deleted shows within seconds. Ids are `local:` and a hash of the path, so they stay put across starts.
 *
 * Big libraries (desktop/offline review, finding 5): the kept list is read off the UI thread ([start]); folders are
 * walked without following links or junctions (no loops, no other trees); on Windows one watch covers a whole folder
 * tree (one handle, however many subfolders).
 */
@OptIn(FlowPreview::class)
class LocalLibrary(
    private val dataDir: File,
    private val scope: CoroutineScope,
    /** Watch the folders for changes (tests of the settling turn it off and report changes themselves). */
    private val watch: Boolean = true,
) : AutoCloseable {
    private val indexFile = File(dataDir, "local_files.json")
    private val artDir = File(dataDir, "local_art")
    private val prefs = FilePrefs(File(File(dataDir, "prefs"), "$PREFS.json"))
    private val json = Json { ignoreUnknownKeys = true }

    private val _folders = MutableStateFlow(prefs.getStringSet(KEY_FOLDERS, emptySet()).orEmpty().sorted())
    val folders: StateFlow<List<String>> = _folders

    /** Empty until the kept list is read ([start], or the first look-up). */
    private val _tracks = MutableStateFlow<List<LocalTrack>>(emptyList())
    val tracks: StateFlow<List<LocalTrack>> = _tracks
    /** The tracks by id: a look-up per song stays quick with tens of thousands. */
    @Volatile private var byId: Map<String, LocalTrack> = emptyMap()
    private val loadLock = Any()
    @Volatile private var loaded = false
    /** The thread the kept list was read on (a test checks it isn't the one that made the library). */
    @Volatile internal var indexReadOn: String? = null
        private set
    /** Scans run so far (the settling's test counts them). */
    internal val scans = AtomicInteger()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning

    /** Files opened from outside (Open with, a drop): playable by id, not part of the folders. */
    private val opened = ConcurrentHashMap<String, LocalTrack>()

    private val watchLock = Any()
    private var watcher: WatchService? = null
    private var watchJob: Job? = null
    private val keys = ConcurrentHashMap<WatchKey, Path>()
    @Volatile private var closed = false
    /** A change seen in the folders; they're read again once changes stop for [WATCH_SETTLE_MS]. */
    private val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    init {
        Logger.getLogger("org.jaudiotagger").level = Level.OFF
        // Changes come in bursts (a copy of an album, a tag editor's save): one read once things go quiet (a trailing
        // wait, so a long copy is read once, at its end).
        scope.launch(Dispatchers.IO) { changes.debounce(WATCH_SETTLE_MS).collect { if (!closed) runCatching { scan() } } }
    }

    /** Reads the kept list once, on the thread that first needs it (the app's: [start]'s, never the UI's). */
    private fun ensureLoaded() {
        if (loaded) return
        synchronized(loadLock) {
            if (loaded) return
            indexReadOn = Thread.currentThread().name
            setTracks(readIndex())
            loaded = true
        }
    }

    private fun setTracks(list: List<LocalTrack>) {
        byId = list.associateBy { it.id }
        _tracks.value = list
    }

    fun addFolder(dir: File) {
        val path = dir.absoluteFile.path
        if (path in _folders.value) return
        setFolders(_folders.value + path)
    }

    fun removeFolder(path: String) = setFolders(_folders.value - path)

    private fun setFolders(list: List<String>) {
        _folders.value = list.distinct().sorted()
        prefs.edit().putStringSet(KEY_FOLDERS, _folders.value.toSet()).apply()
        scope.launch(Dispatchers.IO) { scan(); rewatch() }
    }

    /** Reads the kept list, then starts the watch and a first look at the folders (all off the calling thread). */
    fun start() {
        scope.launch(Dispatchers.IO) { ensureLoaded(); scan(); rewatch() }
    }

    fun trackOf(id: String): LocalTrack? { ensureLoaded(); return byId[id] ?: opened[id] }

    fun fileOf(id: String): File? = trackOf(id)?.let { File(it.path) }?.takeIf { it.isFile }

    /**
     * Reads every folder: new and changed files are read, gone ones dropped, the rest kept as they were. One scan at a
     * time; a scan asked for meanwhile runs after it.
     */
    @Synchronized
    fun scan() {
        ensureLoaded()
        scans.incrementAndGet()
        _scanning.value = true
        try {
            val before = _tracks.value.associateBy { it.path }
            val found = ArrayList<LocalTrack>()
            for (folder in _folders.value) {
                val root = File(folder)
                if (!root.isDirectory) continue
                walkFolder(root.toPath()) { p ->
                    val f = p.toFile()
                    if (!isAudio(f)) return@walkFolder
                    val old = before[f.path]
                    found += if (old != null && old.size == f.length() && old.modified == f.lastModified()) old else (read(f) ?: return@walkFolder)
                }
            }
            val list = found.distinctBy { it.path }.sortedWith(compareBy({ it.albumArtist.ifBlank { it.artist }.lowercase() }, { it.album.lowercase() }, { it.track }, { it.title.lowercase() }))
            setTracks(list)
            writeIndex(list)
            // Covers of files no longer here go.
            val arts = list.mapNotNull { it.art }.toSet()
            artDir.listFiles()?.filter { it.path !in arts }?.forEach { it.delete() }
        } finally {
            _scanning.value = false
        }
    }

    /** A file given from outside (Open with), read now and playable by its id. */
    fun open(file: File): LocalTrack? {
        val f = file.absoluteFile
        trackOf(idOf(f.path))?.let { return it }
        return read(f)?.also { opened[it.id] = it }
    }

    /** Reads one file: its tags (Jaudiotagger), else its sound alone (Prism's decoders) with its name for a title. */
    fun read(f: File): LocalTrack? {
        val ext = f.extension.lowercase()
        val base = LocalTrack(f.path, f.length(), f.lastModified(), f.nameWithoutExtension, mime = mimeOf(ext))
        val tagged = runCatching { readTags(f, base) }.getOrNull()
        if (tagged != null && tagged.durationMs > 0) return tagged
        // No tags this library knows (Opus, a broken header): the decoder says how long it is.
        return runCatching {
            FileSource(f).use { src ->
                val d = Decoders.open(src, null)
                val ms = if (d.durationFrames > 0) d.durationFrames * 1000 / d.sampleRate else 0
                (tagged ?: base).copy(durationMs = ms, sampleRate = d.sampleRate, bits = (d as? desktop.player.HiResInfo)?.bitsPerSample ?: 0)
            }
        }.getOrElse { if (tagged != null) tagged else null }
    }

    private fun readTags(f: File, base: LocalTrack): LocalTrack {
        val af = org.jaudiotagger.audio.AudioFileIO.read(f)
        val h = af.audioHeader
        val tag = af.tag
        fun field(k: org.jaudiotagger.tag.FieldKey) = runCatching { tag?.getFirst(k).orEmpty().trim() }.getOrDefault("")
        val encoding = runCatching { h.encodingType.orEmpty() }.getOrDefault("")
        val alac = encoding.contains("alac", true) || encoding.contains("apple lossless", true)
        val art = runCatching { tag?.firstArtwork?.binaryData }.getOrNull()?.takeIf { it.isNotEmpty() && it.size < 8 * 1024 * 1024 }?.let { saveArt(base.path, it) }
        return base.copy(
            title = field(org.jaudiotagger.tag.FieldKey.TITLE).ifBlank { base.title },
            artist = field(org.jaudiotagger.tag.FieldKey.ARTIST),
            album = field(org.jaudiotagger.tag.FieldKey.ALBUM),
            albumArtist = field(org.jaudiotagger.tag.FieldKey.ALBUM_ARTIST),
            track = field(org.jaudiotagger.tag.FieldKey.TRACK).substringBefore('/').toIntOrNull() ?: 0,
            year = field(org.jaudiotagger.tag.FieldKey.YEAR),
            durationMs = (runCatching { h.preciseTrackLength }.getOrDefault(0.0) * 1000).toLong(),
            sampleRate = runCatching { h.sampleRateAsNumber }.getOrDefault(0),
            bits = runCatching { h.bitsPerSample }.getOrDefault(0),
            kbps = runCatching { h.bitRateAsNumber.toInt() }.getOrDefault(0),
            lossless = alac || runCatching { h.isLossless }.getOrDefault(false),
            mime = if (alac) "audio/alac" else base.mime,
            art = art,
        )
    }

    private fun saveArt(path: String, bytes: ByteArray): String? = runCatching {
        artDir.mkdirs()
        val f = File(artDir, idOf(path).removePrefix(Song.LOCAL_PREFIX) + ".img")
        if (!f.isFile || f.length() != bytes.size.toLong()) {
            val tmp = File.createTempFile(f.name + ".", ".tmp", artDir)
            try { tmp.writeBytes(bytes); desktop.data.moveIntoPlace(tmp, f) } finally { tmp.delete() }
        }
        f.path
    }.getOrNull()

    // ------------------------------------------------------------------ Watching the folders

    /**
     * Watches the folders again (their list changed). One at a time. On Windows each folder is one watch over its
     * whole tree; elsewhere each subfolder is registered, found by the same link-free walk as the scan.
     */
    private fun rewatch() = synchronized(watchLock) {
        watchJob?.cancel()
        runCatching { watcher?.close() }
        keys.clear()
        if (!watch || closed || _folders.value.isEmpty()) return@synchronized
        val w = FileSystems.getDefault().newWatchService().also { watcher = it }
        for (folder in _folders.value) {
            val root = File(folder).toPath()
            if (!Files.isDirectory(root)) continue
            if (TREE_WATCH) register(w, root, tree = true) else walkFolder(root, onFolder = { register(w, it, tree = false) }) {}
        }
        watchJob = scope.launch(Dispatchers.IO) {
            try {
                while (true) {
                    val key = w.take()
                    val dir = keys[key]
                    for (event in key.pollEvents()) {
                        noted(event)
                        // A new subfolder (elsewhere than Windows, whose tree watch has it already) is watched too.
                        val child = (event.context() as? Path)?.let { dir?.resolve(it) }
                        if (!TREE_WATCH && event.kind() == StandardWatchEventKinds.ENTRY_CREATE && child != null &&
                            Files.isDirectory(child, LinkOption.NOFOLLOW_LINKS)
                        ) walkFolder(child, onFolder = { register(w, it, tree = false) }) {}
                    }
                    if (!key.reset()) keys.remove(key)
                }
            } catch (_: ClosedWatchServiceException) {
            } catch (_: InterruptedException) {
            }
        }
    }

    /**
     * One event from the watch. Every kind counts, OVERFLOW included (events were lost: anything may have changed);
     * the folders are read once they go quiet.
     */
    internal fun noted(event: WatchEvent<*>) {
        changes.tryEmit(Unit)
    }

    private fun register(w: WatchService, dir: Path, tree: Boolean) {
        runCatching {
            val kinds = arrayOf(StandardWatchEventKinds.ENTRY_CREATE, StandardWatchEventKinds.ENTRY_DELETE, StandardWatchEventKinds.ENTRY_MODIFY)
            val key = if (tree) dir.register(w, kinds, com.sun.nio.file.ExtendedWatchEventModifier.FILE_TREE) else dir.register(w, *kinds)
            keys[key] = dir
        }
    }

    override fun close() {
        closed = true
        synchronized(watchLock) {
            watchJob?.cancel()
            runCatching { watcher?.close() }
        }
    }

    // ------------------------------------------------------------------ The kept list

    private fun readIndex(): List<LocalTrack> =
        runCatching { json.decodeFromString(ListSerializer(LocalTrack.serializer()), indexFile.readText()) }.getOrDefault(emptyList())

    private fun writeIndex(list: List<LocalTrack>) {
        runCatching { desktop.data.writeWhole(indexFile, json.encodeToString(ListSerializer(LocalTrack.serializer()), list)) }
    }

    companion object {
        const val PREFS = "local_folders"
        private const val KEY_FOLDERS = "folders"
        const val WATCH_SETTLE_MS = 1_500L

        /** Windows watches a whole folder tree with one handle (ExtendedWatchEventModifier.FILE_TREE). */
        private val TREE_WATCH = System.getProperty("os.name").orEmpty().startsWith("Windows")

        /**
         * Every file under [root] ([onFile]) and every folder ([onFolder], [root] first), hidden folders skipped. Links
         * and junctions are never followed (a folder that is really somewhere else is passed over), and no folder is
         * read twice: a loop in the folders can't make the walk endless, nor bring the same songs in again.
         */
        internal fun walkFolder(root: Path, onFolder: (Path) -> Unit = {}, onFile: (Path) -> Unit) {
            val top = runCatching { root.toRealPath() }.getOrNull() ?: return
            val seen = HashSet<Path>()
            val stack = ArrayDeque<Pair<Path, Path>>().apply { add(root to top) }
            while (stack.isNotEmpty()) {
                val (dir, real) = stack.removeLast()
                if (!seen.add(real)) continue
                onFolder(dir)
                val children = runCatching { Files.newDirectoryStream(dir).use { it.toList() } }.getOrNull() ?: continue
                for (c in children) {
                    val a = runCatching { Files.readAttributes(c, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull() ?: continue
                    when {
                        a.isSymbolicLink -> Unit
                        a.isDirectory -> {
                            if (c.toFile().isHidden) continue
                            // A junction's real place is elsewhere: not followed. (Cloud folders, OneDrive's, are
                            // where they are, so they are.)
                            val r = runCatching { c.toRealPath() }.getOrNull() ?: continue
                            if (r == real.resolve(c.fileName)) stack.add(c to r)
                        }
                        else -> onFile(c)
                    }
                }
            }
        }

        /** The kinds of file read: what Prism's decoders play. */
        val EXTENSIONS = setOf("mp3", "m4a", "mp4", "flac", "wav", "ogg", "oga", "opus")

        fun isAudio(f: File) = f.extension.lowercase() in EXTENSIONS

        fun mimeOf(ext: String): String = when (ext.lowercase()) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4" -> "audio/mp4"
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "opus" -> "audio/opus"
            else -> "audio/ogg"
        }

        fun idOf(path: String): String {
            val d = MessageDigest.getInstance("SHA-1").digest(File(path).absoluteFile.path.lowercase().toByteArray())
            return Song.LOCAL_PREFIX + d.take(10).joinToString("") { "%02x".format(it) }
        }
    }
}
