package desktop.offline

import com.prism.music.data.model.Song
import com.prism.music.download.PlaylistDownloads
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** A download as lists show it (the phone's DownloadInfo, with the desktop's states). */
data class DownloadInfo(
    val song: Song,
    val state: DownloadState,
    val percent: Float,
    val bytes: Long,
    val addedAt: Long,
    val failure: String? = null,
    val smart: Boolean = false,
)

/**
 * Downloads on this computer (B22): songs, a whole list's songs, their covers and lyrics. The phone's
 * DownloadRepository rules, with a queue and file store of Prism's own in place of Media3's DownloadManager:
 *
 * - A song is fetched through [source] (the player's stream resolver, so the same stream and Premium quality) and
 *   [fetcher] (Prism's HTTP client with the stream interceptor), [workers] at a time, in the order asked for.
 * - Its bytes go to a part file and become the finished file in one rename ([FileFetcher]); the list ([DownloadIndex])
 *   is written before a part exists and after the rename, so a crash at any moment is mended by [recover].
 * - Asked for, its song goes in the songs table (the phone's `upsert(song.toEntity(...))`), and once it's here
 *   [whenDone] keeps its cover and lyrics.
 * - Files go to [folder] (Downloads & data → where downloads go); a finished file stays where it was made when the
 *   folder changes.
 * - Failed downloads keep why ([DownloadFailureText]); those that failed for want of a network try again by
 *   themselves when it's back ([onlineAgain]).
 *
 * The song cache (B23) lives in the same list as [KeptKind.CACHE] entries: never listed here, evicted by [SongCache].
 */
class DesktopDownloads(
    private val dataDir: File,
    private val fetcher: FileFetcher,
    private val scope: CoroutineScope,
    /** Called on a worker thread when a song is asked for (the songs table) and when it's done (cover, lyrics). */
    private val asked: suspend (Song, smart: Boolean) -> Unit = { _, _ -> },
    private val whenDone: suspend (Song) -> Unit = {},
    /** Smart Downloads' flag back off for songs taken out (the songs table's `smartDownload`). */
    private val unmarked: suspend (Collection<String>) -> Unit = {},
    workers: Int = 3,
    private val now: () -> Long = System::currentTimeMillis,
    /** A song Prism knows by id (the songs table), to take finished files back when the list was unreadable. */
    private val known: (String) -> Song? = { null },
    /**
     * The list is read and put right ([recover]) on a thread of its own (the app: it is made on the UI thread);
     * else here and now (tests). Downloads wait for it either way.
     */
    background: Boolean = false,
    /** A download that failed (the network check looks again when it was for want of a network). */
    private val failed: (Throwable) -> Unit = {},
) : AutoCloseable {
    val index = DownloadIndex(File(dataDir, "downloads.json"))
    private val prefs = android.content.FilePrefs(File(File(dataDir, "prefs"), "$PREFS.json"))
    private val skipPrefs = android.content.FilePrefs(File(File(dataDir, "prefs"), "download_skips.json"))

    private val pool: ExecutorService = Executors.newFixedThreadPool(workers) { r -> Thread(r, "prism-download").apply { isDaemon = true } }
    /** Each queued or running download's stop switch. */
    private val running = ConcurrentHashMap<String, AtomicBoolean>()
    /** Live progress (bytes so far, whole length) of what is coming down now. */
    private val live = ConcurrentHashMap<String, Pair<Long, Long>>()
    @Volatile private var closed = false

    private val _downloads = MutableStateFlow<Map<String, DownloadInfo>>(emptyMap())
    /** The listener's downloads (their own and Smart Downloads' picks), by song id. */
    val downloads: StateFlow<Map<String, DownloadInfo>> = _downloads

    private val _cached = MutableStateFlow<Set<String>>(emptySet())
    /** Songs in the song cache, whole (B23): they play from it, offline too. */
    val cached: StateFlow<Set<String>> = _cached

    private val _skips = MutableStateFlow(skipPrefs.all.keys.toSet())
    /** Songs marked to skip when a whole list downloads (#221), the phone's "download_skips". */
    val skips: StateFlow<Set<String>> = _skips

    /** The folder new downloads go to: the one picked, else `<data>\downloads`. */
    val folder: File
        get() = prefs.getString(KEY_FOLDER, null)?.let(::File)?.takeIf { it.isDirectory || it.mkdirs() } ?: defaultFolder

    val defaultFolder: File get() = File(dataDir, "downloads")

    private val _folderPath = MutableStateFlow(folder.path)
    val folderPath: StateFlow<String> = _folderPath

    /** New downloads go to [dir] from now on (null: back to the data folder's). Downloads already here stay where they are. */
    fun setFolder(dir: File?) {
        val used = prefs.getStringSet(KEY_USED, emptySet()).orEmpty() + listOfNotNull(dir?.absolutePath)
        prefs.edit().apply { if (dir == null) remove(KEY_FOLDER) else putString(KEY_FOLDER, dir.absolutePath) }
            .putStringSet(KEY_USED, used).apply()
        _folderPath.value = folder.path
    }

    // ------------------------------------------------------------------ Whose files these are

    /**
     * The folders Prism downloads into (the data folder's, every one picked since), real paths with links resolved.
     * Only files directly in them are ever deleted, renamed or cleaned up: the folder picked may be the listener's own
     * Downloads, shared with every other program.
     */
    private fun roots(): Set<java.nio.file.Path> =
        (listOf(defaultFolder, folder) + prefs.getStringSet(KEY_USED, emptySet()).orEmpty().map(::File))
            .mapNotNull { d -> runCatching { d.toPath().toRealPath() }.getOrNull() }.toSet()

    /**
     * [f] when it's one of Prism's own: directly in a download folder (reached without links), and not a link itself.
     * Null for anything else, which is then left alone, whatever the list says.
     */
    internal fun ownFile(
        f: File?,
        roots: Set<java.nio.file.Path> = roots(),
        /** Folders' real paths found so far in one pass over the list (thousands of files share a few folders). */
        realOf: MutableMap<java.nio.file.Path, java.nio.file.Path>? = null,
    ): File? {
        if (f == null) return null
        return runCatching {
            val p = f.toPath().toAbsolutePath().normalize()
            val dir = p.parent ?: return null
            val parent = realOf?.get(dir) ?: dir.toRealPath().also { realOf?.put(dir, it) }
            if (parent !in roots) return null
            if (java.nio.file.Files.isSymbolicLink(p)) return null
            parent.resolve(p.fileName).toFile()
        }.getOrNull()
    }

    private fun deleteOwn(f: File?, roots: Set<java.nio.file.Path> = roots()) { ownFile(f, roots)?.delete() }

    /** Open once the list is read and put right: no download runs before (it would race the clean-up of parts). */
    private val ready = java.util.concurrent.CountDownLatch(1)

    init {
        val prepare = Runnable {
            try {
                recover()
                publish()
            } catch (e: Exception) {
                System.err.println("downloads: couldn't put the list right: $e")
            } finally {
                ready.countDown()
            }
        }
        if (background) Thread(prepare, "prism-downloads-start").apply { isDaemon = true }.start() else prepare.run()
    }

    /** Waits until the list is read and put right (true), at most [ms]. */
    fun awaitReady(ms: Long = 30_000): Boolean = ready.await(ms, java.util.concurrent.TimeUnit.MILLISECONDS)

    // ------------------------------------------------------------------ Asking

    /**
     * Downloads [song] (the phone's `download`): nothing for a file on this computer, a feed's episode or a live
     * stream, or one that's here or on its way. One in the song cache already becomes a download without a new fetch.
     */
    fun download(song: Song, smart: Boolean = false) {
        if (closed || !canDownload(song)) return
        // Downloaded again: wanted after all, on every kept list (the phone's KeptPlaylists.forgive).
        if (!smart) onAsked?.invoke(setOf(song.id))
        val had = index[song.id]
        if (had != null && had.kind == KeptKind.DOWNLOAD && had.state != DownloadState.FAILED) return
        if (had != null && had.kind == KeptKind.CACHE && had.state != DownloadState.FAILED) {
            // In the song cache (whole, or still coming down): it becomes a download in place, in one change of the
            // list, so a worker writing its file and format meanwhile is never overwritten.
            val now = index.update(song.id) { it.copy(kind = KeptKind.DOWNLOAD, smart = smart, addedAt = now(), song = song) }
            publish()
            if (now?.state == DownloadState.DONE) scope.launch(Dispatchers.IO) { runCatching { asked(song, smart); whenDone(song) } }
            else {
                scope.launch(Dispatchers.IO) { runCatching { asked(song, smart) } }
                start(song.id)
            }
            return
        }
        val e = (had ?: DownloadEntry(song.id, song, DownloadState.QUEUED, addedAt = now()))
            .copy(song = song, state = DownloadState.QUEUED, kind = KeptKind.DOWNLOAD, failure = null, smart = smart)
        index.put(e)
        publish()
        scope.launch(Dispatchers.IO) { runCatching { asked(song, smart) } }
        start(song.id)
    }

    /** A list's download: everything on it but the songs marked to skip (#221), one after another. */
    fun downloadAll(songs: List<Song>) = PlaylistDownloads.wanted(songs, _skips.value, emptyMap()).forEach { download(it) }

    /** Keeps [song] in the song cache (Load ahead, B23); nothing when it's here in any way already. */
    fun cache(song: Song) {
        if (closed || !canDownload(song) || index[song.id] != null) return
        index.put(DownloadEntry(song.id, song, DownloadState.QUEUED, kind = KeptKind.CACHE, addedAt = now(), lastPlayed = now()))
        start(song.id)
    }

    /** Marks a song to skip in lists' downloads, or takes that back; one still to come stops there (the phone's rule). */
    fun setSkipped(id: String, skip: Boolean) {
        if (skip) skipPrefs.edit().putBoolean(id, true).apply() else skipPrefs.edit().remove(id).apply()
        _skips.value = if (skip) _skips.value + id else _skips.value - id
        if (skip && index[id]?.let { it.kind == KeptKind.DOWNLOAD && it.state != DownloadState.DONE } == true) removeMany(listOf(id))
    }

    /** Starts failed downloads again: all of them, or those in [only]. */
    fun retryFailed(only: Set<String>? = null) {
        val failed = index.all().filter { it.state == DownloadState.FAILED && (only == null || it.id in only) }
        index.putAll(failed.map { it.copy(state = DownloadState.QUEUED, failure = null) })
        publish()
        failed.forEach { start(it.id) }
    }

    /** The network is back: downloads that failed for want of it try again (the phone's retry on reconnect). */
    fun onlineAgain() {
        val offline = index.all().filter { it.state == DownloadState.FAILED && it.failure == offlineWords() }.map { it.id }.toSet()
        if (offline.isNotEmpty()) retryFailed(offline)
    }

    private fun offlineWords() = com.prism.music.tr(com.prism.music.R.string.d_offline_was_offline)

    // ------------------------------------------------------------------ Taking away

    /** Deletes [id]'s download (finished or not): its file, its part and its place in the list. */
    fun remove(id: String) = removeMany(listOf(id))

    /**
     * Deletes these downloads. [byListener]: their choice, so a kept playlist doesn't fetch them back (Smart Downloads
     * tidying up, or the song cache making room, isn't that).
     */
    fun removeMany(ids: Collection<String>, byListener: Boolean = true) {
        if (ids.isEmpty()) return
        if (byListener) onDeletedByListener?.invoke(ids.toSet())
        // Stopped, not forgotten: the worker leaves the running list itself once its part is closed and gone.
        ids.forEach { running[it]?.set(true) }
        val gone = index.remove(ids)
        gone.forEach(::deleteFiles)
        publish()
        val smart = gone.filter { it.smart }.map { it.id }
        if (smart.isNotEmpty()) scope.launch(Dispatchers.IO) { runCatching { unmarked(smart) } }
    }

    /** Every download deleted (the song cache stays: Smart Downloads' space keeps it). */
    fun removeAll() = removeMany(index.all().filter { it.kind == KeptKind.DOWNLOAD }.map { it.id })

    /** Song cache entries taken out ([SongCache]'s eviction). */
    internal fun evict(ids: Collection<String>) = removeMany(ids.filter { index[it]?.kind == KeptKind.CACHE }, byListener = false)

    private fun deleteFiles(e: DownloadEntry) {
        val f = e.file?.let(::File) ?: return
        val roots = roots()
        deleteOwn(f, roots)
        deleteOwn(fetcher.partOf(f), roots)
    }

    // ------------------------------------------------------------------ Reading

    fun isDownloaded(id: String) = _downloads.value[id]?.state == DownloadState.DONE

    /** The finished file [id] plays from (a download or the song cache), or null. */
    fun fileOf(id: String): File? = index[id]?.takeIf { it.state == DownloadState.DONE }?.file?.let(::File)?.takeIf { it.isFile }

    /** Whether [id] plays from a file here (download or cache). */
    fun hasFile(id: String): Boolean = fileOf(id) != null

    /** It played: the song cache keeps the most recently played longest. */
    fun played(id: String) {
        val e = index[id] ?: return
        if (e.kind == KeptKind.CACHE && now() - e.lastPlayed > 60_000) index.update(id) { it.copy(lastPlayed = now()) }
    }

    /** Newest first, finished only (the phone's completedSongs, #77). */
    fun completedSongs(): List<Song> = _downloads.value.values.filter { it.state == DownloadState.DONE }.sortedByDescending { it.addedAt }.map { it.song }

    /** Bytes the downloads take (the song cache not counted). */
    val totalBytes: Long get() = index.all().filter { it.kind == KeptKind.DOWNLOAD }.sumOf { it.bytes }

    // ------------------------------------------------------------------ The queue

    private fun start(id: String) {
        if (closed) return
        val stop = AtomicBoolean(false)
        if (running.putIfAbsent(id, stop) != null) return
        try {
            pool.execute {
                try { run(id, stop) } finally {
                    running.remove(id, stop); live.remove(id)
                    // Asked for again while this run was stopping: it starts now.
                    if (stop.get() && !closed && index[id]?.state == DownloadState.QUEUED) start(id)
                }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            running.remove(id, stop)
        }
    }

    private fun run(id: String, stop: AtomicBoolean) {
        ready.await()
        if (stop.get()) return
        val e = index[id] ?: return
        if (e.state == DownloadState.DONE) return
        // A part already made goes on only where Prism keeps its downloads; a list naming anywhere else starts over.
        val made = ownFile(e.file?.let(::File))
        var current = made
        var lastPublish = 0L
        try {
            index.update(id) { it.copy(state = DownloadState.DOWNLOADING) }
            publish()
            val done = fetcher.fetch(
                e.song,
                // A part already made keeps its folder; the name's extension is the format's.
                targetFor = { audio -> File(made?.parentFile ?: folder, FileFetcher.fileName(id, audio.mime)) },
                resumeItag = if (made != null) e.itag else 0,
                stop = stop,
                progress = { bytes, length ->
                    live[id] = bytes to length
                    val t = System.nanoTime()
                    if (t - lastPublish > 250_000_000L) { lastPublish = t; publish() }
                },
                started = { audio, file ->
                    current = file
                    index.update(id) { it.copy(file = file.path, mime = audio.mime, itag = audio.itag, bitrate = audio.bitrate, length = audio.length) }
                },
            )
            if (stop.get() && index[id] == null) { deleteOwn(done.file); return }
            val after = index.update(id) {
                it.copy(state = DownloadState.DONE, file = done.file.path, bytes = done.bytes, length = done.bytes, failure = null,
                    mime = done.audio.mime, itag = done.audio.itag, bitrate = done.audio.bitrate)
            }
            if (after == null) { deleteOwn(done.file); return }
            live.remove(id)
            publish()
            if (after.kind == KeptKind.DOWNLOAD) scope.launch(Dispatchers.IO) { runCatching { whenDone(after.song) } }
            if (after.kind == KeptKind.CACHE) onCached?.invoke()
        } catch (_: FetchStoppedException) {
            // Deleted, or Prism quitting: a deleted one is gone from the list (its part goes now that it's closed); a
            // quit leaves it queued with its part.
            if (index[id] != null) index.update(id) { it.copy(state = DownloadState.QUEUED) }
            else deleteOwn(current?.let(fetcher::partOf))
        } catch (t: Throwable) {
            System.err.println("download $id failed: $t")
            runCatching { failed(t) }
            val entry = index[id]
            when {
                // Deleted while it failed: nothing of it stays.
                entry == null -> deleteOwn(current?.let(fetcher::partOf))
                entry.kind == KeptKind.CACHE -> evict(listOf(id))
                else -> {
                    val why = runCatching { DownloadFailureText.describe(t) }.getOrNull()
                    index.update(id) { it.copy(state = DownloadState.FAILED, failure = why) }
                }
            }
        } finally {
            // However it ended, the screens hear of it (never left showing a download that stopped).
            live.remove(id)
            publish()
        }
    }

    /** Told of downloads the listener deleted, and songs asked for again ([KeptPlaylists]). */
    @Volatile var onDeletedByListener: ((Set<String>) -> Unit)? = null
    @Volatile var onAsked: ((Set<String>) -> Unit)? = null

    /** Every id with a download of any kind (finished, on its way or failed), the cache's left out. */
    fun knownIds(): Set<String> = index.all().filter { it.kind == KeptKind.DOWNLOAD }.map { it.id }.toSet()

    /** The song cache's entries, for its space ([CacheRoom]): a finished one's size, or the size on its way. */
    internal fun cacheItems(): List<CacheRoom.Item> = index.all().filter { it.kind == KeptKind.CACHE }.map {
        CacheRoom.Item(it.id, if (it.state == DownloadState.DONE) it.bytes else maxOf(it.length, it.bytes, 0L), it.lastPlayed)
    }

    /** Smart Downloads' picks (finished or on their way) and the space the finished ones take. */
    fun smartIds(): Set<String> = index.all().filter { it.kind == KeptKind.DOWNLOAD && it.smart }.map { it.id }.toSet()
    fun smartBytes(): Long = index.all().filter { it.kind == KeptKind.DOWNLOAD && it.smart }.sumOf { it.bytes }

    /** A download's state (the song cache's left out), or null. */
    fun stateOf(id: String): DownloadState? = index[id]?.takeIf { it.kind == KeptKind.DOWNLOAD }?.state

    /** A finished download's size, or null. */
    fun bytesOf(id: String): Long? = index[id]?.takeIf { it.state == DownloadState.DONE }?.bytes

    /** Smart Downloads tidying up, or the song cache cleared: not the listener's choice, so kept lists don't hear of it. */
    internal fun removeQuietly(ids: Collection<String>) = removeMany(ids, byListener = false)

    /** Clear Smart Downloads: its picks and the song cache go; downloads you asked for stay (the phone's rule). */
    fun clearSmart() = removeQuietly(smartIds() + index.all().filter { it.kind == KeptKind.CACHE }.map { it.id })

    /** Ids of failed downloads. */
    fun failedIds(): Set<String> = index.all().filter { it.state == DownloadState.FAILED }.map { it.id }.toSet()

    /** Told when a cached song is whole (the song cache then checks its space). */
    @Volatile internal var onCached: (() -> Unit)? = null

    /**
     * After a crash or a quit, the list and the files agree again: a finished file the list didn't hear of yet (a crash
     * between the rename and the list's write) counts as done when it is whole; a finished one whose file is gone is
     * dropped; anything not finished is queued again from its part; part files nothing names are deleted. Then the
     * queue starts again.
     */
    fun recover() {
        val roots = roots()
        val realOf = HashMap<java.nio.file.Path, java.nio.file.Path>()
        if (index.wasUnreadable) refind(roots)
        val all = index.all()
        val fixed = ArrayList<DownloadEntry>()
        val gone = ArrayList<String>()
        for (e in all) {
            val f = e.file?.let(::File)
            when (e.state) {
                DownloadState.DONE -> if (f == null || !f.isFile) gone += e.id
                DownloadState.QUEUED, DownloadState.DOWNLOADING -> {
                    if (f != null && f.isFile && e.length > 0 && f.length() == e.length && !fetcher.partOf(f).exists()) {
                        fixed += e.copy(state = DownloadState.DONE, bytes = f.length(), failure = null)
                    } else {
                        if (f != null && f.isFile) deleteOwn(f, roots) // not whole: a finished name only ever holds a whole file
                        if (e.state == DownloadState.DOWNLOADING) fixed += e.copy(state = DownloadState.QUEUED)
                    }
                }
                DownloadState.FAILED -> Unit
            }
        }
        index.putAll(fixed)
        index.remove(gone)
        // Prism's own part files the list doesn't name (a download deleted while a worker still wrote it), in Prism's
        // download folders only. Another program's .part files are never touched.
        val named = index.all().mapNotNull { it.file?.let { p -> ownFile(fetcher.partOf(File(p)), roots, realOf)?.path } }.toSet()
        roots.forEach { dir ->
            dir.toFile().listFiles { f -> f.name.endsWith(FileFetcher.PART_SUFFIX) }?.forEach { part ->
                val own = ownFile(part, roots, realOf)
                if (own != null && own.path !in named) own.delete()
            }
        }
        index.all().filter { it.state == DownloadState.QUEUED }.forEach { start(it.id) }
    }

    /**
     * The list was unreadable: finished files in Prism's download folders whose song Prism knows ([known]) come back
     * as downloads (a finished name only ever holds a whole file). Nothing is deleted for it.
     */
    private fun refind(roots: Set<java.nio.file.Path>) {
        val found = ArrayList<DownloadEntry>()
        roots.forEach { dir ->
            dir.toFile().listFiles()?.forEach { f ->
                val own = ownFile(f, roots) ?: return@forEach
                if (!own.isFile || FileFetcher.mimeOfExtension(own.extension) == null) return@forEach
                val id = own.nameWithoutExtension
                if (index[id] != null || found.any { it.id == id }) return@forEach
                val song = runCatching { known(id) }.getOrNull() ?: return@forEach
                found += DownloadEntry(
                    id, song, DownloadState.DONE, file = own.path, mime = FileFetcher.mimeOfExtension(own.extension),
                    length = own.length(), bytes = own.length(), addedAt = own.lastModified(),
                )
            }
        }
        index.putAll(found)
    }

    private fun publish() {
        val list = index.all()
        _downloads.value = list.filter { it.kind == KeptKind.DOWNLOAD }.associate { e ->
            val (bytes, length) = live[e.id] ?: (e.bytes to e.length)
            val pct = when {
                e.state == DownloadState.DONE -> 100f
                length > 0 -> (bytes * 100f / length).coerceIn(0f, 100f)
                else -> 0f
            }
            e.id to DownloadInfo(e.song, e.state, pct, if (e.state == DownloadState.DONE) e.bytes else bytes, e.addedAt, e.failure, e.smart)
        }
        _cached.value = list.filter { it.kind == KeptKind.CACHE && it.state == DownloadState.DONE }.map { it.id }.toSet()
    }

    /** Stops the workers; what was coming down stays as parts, queued for the next start. */
    override fun close() {
        closed = true
        running.values.forEach { it.set(true) }
        pool.shutdownNow()
        runCatching { pool.awaitTermination(3, TimeUnit.SECONDS) }
    }

    /** Waits for the queue to empty (tests). */
    internal fun awaitIdle(timeoutMs: Long = 20_000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (running.isNotEmpty() && System.currentTimeMillis() < end) Thread.sleep(20)
        return running.isEmpty()
    }

    companion object {
        const val PREFS = "download_place"
        private const val KEY_FOLDER = "folder"
        /** Every folder picked for downloads (files may still be there): where Prism may tidy its own files. */
        private const val KEY_USED = "folders_used"

        /** The phone's rule: a file on this computer is offline already; episodes from a feed and live streams don't download. */
        fun canDownload(song: Song) = !song.isLocal && !song.isRss && !song.isLive
    }
}
