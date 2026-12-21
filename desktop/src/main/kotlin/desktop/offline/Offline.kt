package desktop.offline

import androidx.compose.runtime.staticCompositionLocalOf
import com.prism.music.R
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.data.DesktopDatabase
import desktop.player.PlayerController
import desktop.player.TrackOpener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest

/** Offline and your files for the screens (null where this run has none: tests, or no data folder). */
val LocalOffline = staticCompositionLocalOf<Offline?> { null }

/** How far into the queue the player is followed for Load ahead (its largest choice is 3). */
private const val UP_NEXT = 3

/**
 * Offline and your files (milestone 6, B22-B27), put together once in Main: the downloads, the network check, and what
 * the player plays a song from when a file of it is here. The screens reach it through [LocalOffline]; the player
 * through [opener].
 */
class Offline(
    val downloads: DesktopDownloads,
    val network: DesktopNetwork,
    val covers: OfflineCovers,
    /** Playlists kept downloaded (B23); null without the settings to keep them in. */
    val kept: KeptPlaylists? = null,
    private val scope: CoroutineScope? = null,
    /** Load ahead and the song cache's space (B23); null without the settings. */
    val songCache: SongCache? = null,
    /** Smart Downloads (B23); null without a database or the settings. */
    val smart: DesktopSmartDownloads? = null,
    /** The data folder (pages kept for offline live in <data>\offline). */
    private val dataDir: File = File(System.getProperty("java.io.tmpdir"), "prism-offline"),
    /** Your music folders (B25); null in tests that don't need them. */
    val local: LocalLibrary? = null,
    /** Your files in place of streams (B25). */
    private val ownFiles: OwnFileMatcher? = null,
    /** The lyrics (B27: saved into files from there). */
    private val lyrics: () -> com.prism.music.data.lyrics.LyricsRepository? = { null },
    private val settings: () -> com.prism.music.data.prefs.AppSettings? = { null },
) : AutoCloseable {
    @Volatile private var player: PlayerController? = null

    /** The liked songs, newest first (set in Main from the database). */
    @Volatile var likedSongs: () -> List<Song> = { emptyList() }

    /**
     * "Download liked songs automatically" turned on: every song liked so far downloads, as on the phone. From then on a
     * new like downloads by itself (desktop.data.YouTubeLibraryActions).
     */
    fun likesSwitchedOn() {
        val all = { downloads.downloadAll(likedSongs()) }
        scope?.launch(Dispatchers.IO) { runCatching(all) } ?: runCatching(all)
    }

    private val _notices = kotlinx.coroutines.flow.MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** Short words for the listener (the window's status line): a lyrics save, files that won't open. */
    val notices: kotlinx.coroutines.flow.SharedFlow<String> = _notices

    fun notice(words: String) { _notices.tryEmit(words) }

    /** Download on a playlist's page: it stays downloaded (its new songs come down by themselves), or stops. */
    fun keepPlaylist(id: String, keep: Boolean) {
        val k = kept ?: return
        if (!com.prism.music.download.PlaylistDownloads.canKeep(id)) return
        k.set(id, keep)
        if (keep) scope?.launch(Dispatchers.IO) { runCatching { k.sync(com.prism.music.download.PlaylistDownloads.keepKey(id), force = true) } }
    }

    /** The file [song] plays from on this computer, or null for the stream. */
    fun playFile(song: Song): PlayFile? {
        // A file from your folders (or opened from outside) plays as it is: its decoder is found from its first bytes.
        if (song.isLocal) return local?.fileOf(song.id)?.let { PlayFile(it, null, com.prism.music.data.local.OwnFiles.SOURCE) }
        // Your own file of a streamed song, when its switch is on and it beats the stream (the phone's PlaySourceRule).
        ownFiles?.fileFor(song)?.let { t ->
            val f = File(t.path)
            if (f.isFile) return PlayFile(f, null, com.prism.music.data.local.OwnFiles.source(t.forMatching))
        }
        downloads.fileOf(song.id)?.let { f -> return PlayFile(f, FileFetcher.mimeOfExtension(f.extension), tr(R.string.downloaded)) }
        return null
    }

    /** The file of yours whose tags hold [song]'s lyrics (B27): one in your folders, or your own file of it. */
    fun lyricsFileOf(song: Song): File? =
        if (song.isLocal) local?.fileOf(song.id) else ownFiles?.fileFor(song)?.let { File(it.path) }?.takeIf { it.isFile }

    /** The lyrics stored in [song]'s file, when Lyrics & Sing's "Lyrics in your files" source is on (the phone's hook). */
    fun lyricsInFile(song: Song): String? =
        if (settings()?.behavior?.embeddedLyrics == true) lyricsFileOf(song)?.let(FileLyrics::read) else null

    /** Saves [song]'s lyrics (the ones Prism shows) into [file] (B27), off the caller's thread; a word said when it can't. */
    fun saveLyricsIntoFile(song: Song, file: File) {
        val repo = lyrics() ?: return
        scope?.launch(Dispatchers.IO) {
            val l = runCatching { repo.best(song, fetch = network.isOnline()) }.getOrNull()
                ?.takeIf { it.lines.any { line -> !line.isGap && line.text.isNotBlank() } }
            val ok = l != null && FileLyrics.write(file, l, words = settings()?.lyrics?.fileWords == true)
            notice(if (ok) com.prism.music.trp(R.plurals.lyrics_saved_into_n_files, 1, 1) else tr(R.string.d_offline_lyrics_not_saved))
        }
    }

    /** Reads your music folders again (Local files → Scan again). */
    fun rescanLocal() {
        val lib = local ?: return
        scope?.launch(Dispatchers.IO) { runCatching { lib.scan() } }
    }

    /** Every song that plays here: downloads first, then your files. */
    fun songsHere(): List<Song> = downloads.completedSongs() + local?.tracks?.value.orEmpty().map { it.song }

    /**
     * Plays files given from outside Prism (Open with, a drop on the window, B25): folders are opened to the songs in
     * them, files Prism can't play are left out, and what's left plays from the first. Off the caller's thread.
     */
    fun openFiles(paths: List<java.nio.file.Path>, onNothing: () -> Unit = {}) {
        val lib = local ?: return
        val p = player ?: return
        val s = scope ?: return
        s.launch(Dispatchers.IO) {
            val files = paths.map { it.toFile() }.flatMap { f ->
                if (f.isDirectory) ArrayList<File>().also { out ->
                    // The same walk as your folders': never through a link or junction, so a loop can't make it endless.
                    LocalLibrary.walkFolder(f.toPath()) { p -> p.toFile().takeIf(LocalLibrary::isAudio)?.let(out::add) }
                }.sortedBy { it.path.lowercase() }
                else listOf(f).filter { it.isFile }
            }
            val songs = files.mapNotNull { runCatching { lib.open(it) }.getOrNull()?.song }
            if (songs.isNotEmpty()) p.playQueue(songs, 0) else onNothing()
        }
    }

    /** Whether [song] plays without a network (the phone's availableOffline). */
    fun availableOffline(song: Song): Boolean = playFile(song) != null

    /** The player's opener with this computer's files first. */
    fun opener(inner: TrackOpener): TrackOpener = OfflineTrackOpener(inner, ::playFile, { !network.isOnline() }, failed = network::failed)

    /** The network as the player asks about it, to wait for it when a stream drops. */
    fun playerNetwork(): desktop.player.PlayerNetwork = object : desktop.player.PlayerNetwork {
        override fun online() = network.isOnline()
        override fun lookNow() = network.lookNow()
        override fun lookAgain() = network.recheck()
        override fun noNetwork(e: Throwable) = DesktopNetwork.noNetwork(e)
        override fun here(song: Song) = availableOffline(song)
    }

    /** Pages kept for offline (B24): the phone's OfflineLibrary, in <data>\offline. */
    val pages: com.prism.music.data.OfflineLibrary by lazy { com.prism.music.data.OfflineLibrary(android.content.Context(dataDir)) }

    /** [inner] with offline mode (B24): kept pages and pages made from the downloads when there's no network. */
    fun musicSource(inner: desktop.data.MusicSource, signedIn: () -> Boolean = { true }, liked: () -> List<Song> = { emptyList() }): desktop.data.MusicSource =
        OfflineMusicSource(inner, pages, ::songsHere, network::isOnline, liked, failed = network::failed, signedIn = signedIn)

    /**
     * Follows the player: a played song counts as played for the song cache, and the songs coming up are loaded ahead
     * (in queue order; with Shuffle on the player doesn't say what's next, so nothing is loaded ahead then).
     */
    fun watch(player: PlayerController, scope: CoroutineScope) {
        this.player = player
        scope.launch(Dispatchers.Default) {
            player.state.map { it.current?.id to it.playKey }.distinctUntilChanged().collect { (id, _) ->
                if (id != null) downloads.played(id)
            }
        }
        val cache = songCache ?: return
        scope.launch(Dispatchers.IO) {
            player.state.map { st ->
                st.current to (if (st.shuffle || st.index < 0) emptyList() else st.queue.drop(st.index + 1).take(UP_NEXT))
            }.distinctUntilChanged().collect { (current, next) -> runCatching { cache.follow(current, next) } }
        }
    }

    /** Smart Downloads switched or its space changed (the phone's setSmart / setSpace). */
    fun smartChanged(on: Boolean) {
        scope?.launch(Dispatchers.IO) {
            if (on) runCatching { smart?.run(force = true) } else songCache?.trim()
        }
    }

    fun spaceChanged() {
        scope?.launch(Dispatchers.IO) {
            songCache?.trim()
            runCatching { smart?.run(force = true) }
        }
    }

    override fun close() {
        smart?.close()
        local?.close()
        downloads.close()
        network.close()
    }

    companion object {
        /**
         * Everything, for this run: downloads kept in [dataDir] (the list) and the folder picked (the files), fetched
         * through [streamHttp] with the player's resolver ([resolver], set once the player exists), recorded in the
         * songs table of [database], with covers kept in `<data>\covers` and lyrics through [lyrics].
         */
        fun create(
            dataDir: File,
            streamHttp: OkHttpClient,
            http: OkHttpClient,
            resolver: () -> com.prism.music.data.stream.StreamResolver?,
            database: DesktopDatabase?,
            lyrics: () -> com.prism.music.data.lyrics.LyricsRepository?,
            scope: CoroutineScope,
            settings: com.prism.music.data.prefs.SettingsRepository? = null,
            /** A playlist's songs, and whether that's all of it (YouTube Music's playlistAll); null when unreadable. */
            readPlaylist: (suspend (String) -> Pair<List<Song>, Boolean>?)? = null,
            /** Radio from a song, for Smart Downloads' candidates; null when it can't be read. */
            radio: (suspend (Song) -> List<Song>?)? = null,
            /** The liked songs' ids (the song cache keeps them longer). */
            likedIds: () -> Set<String> = { emptySet() },
        ): Offline {
            val covers = OfflineCovers(File(dataDir, "covers"), http)
            OfflineCovers.installed = covers
            val network = DesktopNetwork(scope, probe = {
                DesktopNetwork.cardsUp() && (DesktopNetwork.reachable("music.youtube.com", 443, 3_000) || DesktopNetwork.throughClient(http))
            }).also { it.start() }
            val lyricGate = Semaphore(2)
            val downloads = DesktopDownloads(
                dataDir,
                FileFetcher(streamHttp, ResolverSongSource(resolver)),
                scope,
                // The phone's: the song goes in the songs table when it's asked for (a Smart pick flagged so).
                asked = { song, smart ->
                    database?.write { db ->
                        val old = db.songs().get(song.id)
                        db.songs().upsert(song.toEntity(old).copy(smartDownload = smart || old?.smartDownload == true))
                    }
                },
                // Its cover and its lyrics come with it, so both are there offline (the phone's saveCover, ensureLyrics).
                whenDone = { song ->
                    covers.save(song.thumbnail)
                    if (network.isOnline()) lyricGate.withPermit { runCatching { lyrics()?.download(song) } }
                },
                unmarked = { ids -> database?.write { db -> ids.forEach { db.songs().setSmart(it, false) } } },
                // An unreadable list: finished files come back for the songs the songs table knows.
                known = { id -> database?.read { db -> db.songs().get(id) }?.toSong() },
                // Made on the UI thread at start: the list is read and put right off it.
                background = true,
                // A download that failed for want of a network has the network check look again.
                failed = network::failed,
            )
            // Downloads that failed for want of a network try again when it's back; covers missed then come now.
            // Covers are fetched and written: IO's threads, not the ones for work on the CPU.
            scope.launch(Dispatchers.IO) {
                network.online.collect { on ->
                    if (on) {
                        downloads.onlineAgain()
                        downloads.completedSongs().forEach { covers.save(it.thumbnail) }
                    }
                }
            }
            val kept = if (settings != null && readPlaylist != null) KeptPlaylists(
                reads = android.content.FilePrefs(File(File(dataDir, "prefs"), "${KeptPlaylists.PREFS}.json")),
                kept = { settings.current.behavior.keptPlaylists },
                setKept = settings::setKeptPlaylist,
                downloads = downloads,
                readList = readPlaylist,
                mayFetch = network::isOnline,
            ) else null
            // Kept playlists are looked at a little after start, then every quarter hour (each read at most hourly).
            if (kept != null) scope.launch(Dispatchers.IO) {
                kotlinx.coroutines.delay(20_000)
                while (true) {
                    runCatching { kept.syncAll() }
                    kotlinx.coroutines.delay(15 * 60_000L)
                }
            }
            val songCache = settings?.let { st ->
                SongCache(
                    downloads,
                    aheadCount = { st.current.preload.songs },
                    spaceBytes = { (st.current.offlineGb * CacheRoom.GB).toLong() },
                    liked = likedIds,
                    mayFetch = network::isOnline,
                )
            }
            val smart = if (settings != null && database != null && radio != null) {
                val exclusions = com.prism.music.data.foryou.Exclusions(android.content.FilePrefsContext.shared(File(dataDir, "prefs")))
                DesktopSmartDownloads(
                    database, downloads, { settings.current }, radio, exclusions::blocks,
                    android.content.FilePrefs(File(File(dataDir, "prefs"), "${DesktopSmartDownloads.PREFS}.json")),
                    mayFetch = network::isOnline,
                ).also { it.start(scope) }
            } else null
            val local = LocalLibrary(dataDir, scope).also { it.start() }
            val own = OwnFileMatcher({ local.tracks.value }, { settings?.current })
            return Offline(downloads, network, covers, kept, scope, songCache, smart, dataDir, local, own, lyrics, { settings?.current })
                .also { off -> lyrics()?.fileLyrics = off::lyricsInFile }
        }
    }
}

/**
 * Downloaded songs' covers, kept on this computer so they show offline (the phone's ArtworkStore for downloads, #54):
 * one file per cover link, named by the link's hash, read by the image loader before it asks the network
 * ([installed]).
 */
class OfflineCovers(private val dir: File, private val http: OkHttpClient) {
    fun fileFor(url: String?): File? = when {
        url == null -> null
        // Your files' covers (B25), taken out of their tags and kept in <data>\local_art.
        url.startsWith("file:") -> runCatching { File(java.net.URI(url)) }.getOrNull()?.takeIf { it.isFile }
        url.startsWith("http") -> File(dir, nameOf(url)).takeIf { it.isFile }
        else -> null
    }

    /** Keeps [url]'s picture (nothing when it's kept already or can't be fetched). Blocking. */
    fun save(url: String?) {
        if (url == null || !url.startsWith("http") || fileFor(url) != null) return
        runCatching {
            http.newCall(Request.Builder().url(url).build()).execute().use { r ->
                if (!r.isSuccessful) return
                val bytes = r.body.source().let { src -> src.request(MAX + 1); if (src.buffer.size > MAX) return; src.readByteArray() }
                dir.mkdirs()
                val tmp = File.createTempFile("cover", ".tmp", dir)
                try {
                    tmp.writeBytes(bytes)
                    java.nio.file.Files.move(tmp.toPath(), File(dir, nameOf(url)).toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                } finally { tmp.delete() }
            }
        }
    }

    companion object {
        private const val MAX = 4L shl 20

        /** The covers of this run, for the image loader (desktop.ui.components.DesktopImageLoader); none in tests. */
        @Volatile var installed: OfflineCovers? = null

        fun nameOf(url: String): String =
            MessageDigest.getInstance("SHA-1").digest(url.toByteArray()).joinToString("") { "%02x".format(it) } + ".img"
    }
}
