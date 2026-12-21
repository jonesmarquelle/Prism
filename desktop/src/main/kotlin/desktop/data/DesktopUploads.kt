package desktop.data

import android.content.SharedPreferences
import com.prism.music.R
import com.prism.music.data.innertube.Parser
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.BrowseItem
import com.prism.music.data.model.Song
import com.prism.music.data.model.songCount
import com.prism.music.tr
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import okio.source
import java.io.File
import java.io.IOException

/** What the listener's uploads are read from: YouTube Music's library calls ([YouTubeUploads]), or a test's. */
interface UploadsRemote {
    suspend fun songsPage(token: String? = null): Parser.UploadRows<Song>
    suspend fun albums(): Parser.UploadRows<AlbumItem>
    suspend fun artists(): Parser.UploadRows<ArtistItem>
    suspend fun delete(entityId: String)
    suspend fun upload(fileName: String, size: Long, body: RequestBody)
}

/** The account's uploads through the phone's own calls (shared YouTubeMusic: ytmusicapi's browse ids). */
class YouTubeUploads(private val ytm: YouTubeMusic) : UploadsRemote {
    override suspend fun songsPage(token: String?) = ytm.uploadedSongsPage(token)
    override suspend fun albums() = ytm.uploadedAlbums()
    override suspend fun artists() = ytm.uploadedArtists()
    override suspend fun delete(entityId: String) = ytm.deleteUpload(entityId)
    override suspend fun upload(fileName: String, size: Long, body: RequestBody) { ytm.uploadSong(fileName, size, body) }
}

/**
 * The music the listener uploaded to YouTube Music, for Library → Uploads (B9; the phone's data/Uploads.kt, #332, #101),
 * with the phone's rules and numbers: one look every few hours whether the account has any (the tile shows only then),
 * the songs a page at a time with the albums and artists beside them, what was listed kept for offline starts
 * (`uploads.json`), a song deleted only on the listener's confirmed click, a file uploaded only when they pick one.
 * Signed in only ([account]: the account's key, null signed out). Anything YouTube answers that Prism can't read means an
 * empty list and a line in the log, never a broken page.
 */
class DesktopUploads(
    private val remote: UploadsRemote,
    private val prefs: SharedPreferences,
    /** Where the lists are kept between starts. */
    private val keptFile: File,
    /** The signed-in account's key (`authUser|dataSyncId`), or null when signed out. */
    private val account: () -> String?,
    private val now: () -> Long = System::currentTimeMillis,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    /**
     * The first time any account is found with uploads: Library's Uploads tile goes in the listener's tiles, once ever
     * (the phone's rule), so an account with none sees no change and a listener who takes it out keeps it out.
     */
    private val onFirstFound: () -> Unit = {},
) {
    data class Lists(val songs: List<Song> = emptyList(), val albums: List<AlbumItem> = emptyList(), val artists: List<ArtistItem> = emptyList())

    sealed interface State {
        data object Idle : State
        /** Nothing to show yet. */
        data object Loading : State
        /** What's in [lists]; [more]: the rest is still coming, or was left off or didn't come, so the next look asks again. */
        data class Ready(val more: Boolean) : State
        data class Failed(val message: String) : State
    }

    private val _has = MutableStateFlow(false)
    /** This account has uploads, as far as last checked: whether Library offers the tile. */
    val has: StateFlow<Boolean> = _has.asStateFlow()

    private val _lists = MutableStateFlow(Lists())
    val lists: StateFlow<Lists> = _lists.asStateFlow()
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _uploading = MutableStateFlow<String?>(null)
    /** The file being uploaded (its name), or null. */
    val uploading: StateFlow<String?> = _uploading.asStateFlow()

    /** Each listed song's id to delete it by, as its row gave it. */
    private val entities = java.util.concurrent.ConcurrentHashMap<String, String>()
    private val loading = Mutex()
    @Volatile private var listedFor: String? = null
    private val epoch = java.util.concurrent.atomic.AtomicLong(0L)
    private fun current(gen: Long, acc: String): Boolean = epoch.get() == gen && account() == acc

    /**
     * Looks once in a while (one request) whether the account has uploads. Signed out, or since the last look within
     * [CHECK_EVERY_MS], what was found then stands.
     */
    suspend fun check(force: Boolean = false): Unit = withContext(io) {
        val gen = epoch.get()
        val account = account() ?: run { _has.value = false; return@withContext }
        _has.value = prefs.getBoolean("has:$account", false)
        val t = now()
        if (!force && t - prefs.getLong("checked:$account", 0) < CHECK_EVERY_MS) return@withContext
        val page = try { remote.songsPage() } catch (e: Exception) {
            if (e is CancellationException) throw e
            log("check failed: ${e.javaClass.simpleName}")
            return@withContext
        }
        if (!current(gen, account)) return@withContext
        prefs.edit().putLong("checked:$account", t).apply()
        noted("check", page.rows, page.items.size)
        found(account, page.items.isNotEmpty())
    }

    private fun found(account: String, any: Boolean) {
        _has.value = any
        prefs.edit().putBoolean("has:$account", any).apply()
        if (!any || prefs.getBoolean("tile_added", false)) return
        prefs.edit().putBoolean("tile_added", true).apply()
        onFirstFound()
    }

    /**
     * Lists everything, the first songs as soon as they're in and the rest behind them. When asking fails, the lists as
     * last kept. Albums and artists YouTube won't list are read from the songs. A list that stopped on a failure isn't
     * kept: it would replace a fuller copy.
     */
    suspend fun load(force: Boolean = false): Unit = withContext(io) {
        val gen = epoch.get()
        val account = account() ?: run { _state.value = State.Idle; _lists.value = Lists(); return@withContext }
        if (force) { if (!loading.tryLock()) return@withContext } else loading.lock()
        try {
            if (!current(gen, account)) return@withContext
            // Another account's lists don't stay on show.
            if (listedFor != account) { _lists.value = Lists(); _state.value = State.Idle }
            if (!force && (_state.value as? State.Ready)?.more == false) return@withContext
            listedFor = account
            val kept = readKept(account)
            if (kept != null) _lists.value = kept
            fun fallback(message: String) {
                if (!current(gen, account)) return
                _state.value = if (kept != null) State.Ready(false) else State.Failed(message)
            }
            if (kept == null) _state.value = State.Loading
            coroutineScope {
                val albums = async { runCatching { remote.albums() }.onSuccess { noted("albums", it.rows, it.items.size) }.onFailure { failedLine("albums", it) }.getOrNull() }
                val artists = async { runCatching { remote.artists() }.onSuccess { noted("artists", it.rows, it.items.size) }.onFailure { failedLine("artists", it) }.getOrNull() }
                var page = try { remote.songsPage() } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    failedLine("songs", e)
                    albums.cancel(); artists.cancel()
                    return@coroutineScope fallback(tr(R.string.uploads_couldn_t_load))
                }
                if (!current(gen, account)) { albums.cancel(); artists.cancel(); return@coroutineScope }
                noted("songs", page.rows, page.items.size)
                entities.putAll(page.entities)
                val songs = page.items.toMutableList()
                _lists.value = Lists(songs.toList(), kept?.albums.orEmpty(), kept?.artists.orEmpty())
                _state.value = State.Ready(true)
                var pages = 1
                var stopped = false
                while (page.next != null && songs.size < MAX_UPLOADS && pages++ < MAX_PAGES) {
                    page = try { remote.songsPage(page.next) } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        log("songs stopped at ${songs.size}: ${e.javaClass.simpleName}")
                        stopped = true
                        break
                    }
                    if (!current(gen, account)) { albums.cancel(); artists.cancel(); return@coroutineScope }
                    songs += page.items
                    entities.putAll(page.entities)
                    _lists.value = _lists.value.copy(songs = songs.distinctBy { it.id })
                }
                val all = songs.distinctBy { it.id }
                val albumRows = albums.await()
                val artistRows = artists.await()
                if (!current(gen, account)) return@coroutineScope
                val final = Lists(
                    // What was kept that this look didn't reach stays on show until one does.
                    if (stopped) (all + kept?.songs.orEmpty()).distinctBy { it.id } else all,
                    settled(albumRows, kept?.albums) { albumsFrom(all) },
                    settled(artistRows, kept?.artists) { artistsFrom(all) },
                )
                val whole = !stopped && albumRows?.next == null && artistRows?.next == null
                _lists.value = final
                _state.value = State.Ready(!whole)
                found(account, all.isNotEmpty())
                if (whole) saveKept(account, final)
                log("listed ${final.songs.size} songs, ${final.albums.size} albums, ${final.artists.size} artists" + if (whole) "" else ", not all of it")
            }
        } finally {
            loading.unlock()
        }
    }

    /**
     * Deletes [song] from the account's uploads for good, only on the listener's confirmed click. Its delete id comes
     * from the list; if the list was read from what was kept, it's asked afresh first.
     */
    suspend fun delete(song: Song): Result<Unit> = withContext(io) {
        runCatching {
            val gen = epoch.get()
            val acc = account() ?: throw IOException(tr(R.string.uploads_couldn_t_find_it))
            var id = entities[song.id]
            if (id == null) {
                // If a load is already running, wait for it before forcing a fresh one so we don't skip it via tryLock.
                loading.withLock {}
                id = entities[song.id]
                if (id == null) {
                    load(force = true)
                    id = entities[song.id]
                }
            }
            if (!current(gen, acc) || id == null) throw IOException(tr(R.string.uploads_couldn_t_find_it))
            remote.delete(id)
            // After a load that is still listing: its last write would bring the song back, or this one would drop the
            // albums and artists it was still reading.
            loading.withLock {
                if (!current(gen, acc)) return@runCatching Unit
                entities.remove(song.id)
                val next = _lists.updateAndGet { it.copy(songs = it.songs.filterNot { s -> s.id == song.id }) }
                saveKept(acc, next)
            }
            log("deleted a song")
            Unit
        }.onFailure { if (it is CancellationException) throw it; failedLine("delete", it) }
    }

    /**
     * Uploads [file] to the account, only when the listener picked or dropped it. YouTube Music takes it in the
     * background: it's listed after a few minutes. The result is its name, or why it couldn't go, in the listener's words.
     */
    suspend fun upload(file: File): Result<String> = withContext(io) {
        val name = file.name
        val size = if (file.isFile) file.length() else -1L
        if (account() == null) return@withContext Result.failure(IOException(tr(R.string.uploads_sign_in_body)))
        if (!_uploading.compareAndSet(null, name)) return@withContext Result.failure(IOException(tr(R.string.uploading_s, _uploading.value ?: name)))
        try {
            runCatching {
                uploadable(name, size)?.let { why -> throw IOException(why) }
                val type = "application/x-www-form-urlencoded;charset=utf-8".toMediaType()
                val body = object : RequestBody() {
                    override fun contentType() = type
                    override fun contentLength() = size
                    override fun writeTo(sink: BufferedSink) { file.inputStream().use { sink.writeAll(it.source()) } }
                }
                remote.upload(name, size, body)
                log("uploaded a ${name.substringAfterLast('.', "").lowercase()} file of ${size / 1_048_576} MB")
                name
            }.onFailure { if (it is CancellationException) throw it; failedLine("upload", it) }
        } finally { _uploading.compareAndSet(name, null) }
    }

    private fun failedLine(what: String, e: Throwable) = log("$what failed: ${e.javaClass.simpleName}")

    /** Rows came but none could be read: YouTube's answer isn't the shape Prism was written from. */
    private fun noted(what: String, rows: Int, read: Int) {
        log("$what: $rows rows, $read read" + if (rows > 0 && read == 0) " (the answer's shape isn't the expected one)" else "")
    }

    private fun log(message: String) = System.err.println("uploads: $message")

    // ---- Kept between starts (the phone's OfflineLibrary.saveUploads)

    @Serializable private class KeptItem(val id: String, val title: String, val subtitle: String, val thumbnail: String? = null)
    @Serializable private class Kept(val account: String, val songs: List<Song>, val albums: List<KeptItem>, val artists: List<KeptItem>)

    private val json = Json { ignoreUnknownKeys = true }

    private fun readKept(account: String): Lists? = runCatching {
        if (!keptFile.isFile) return null
        val k = json.decodeFromString(Kept.serializer(), keptFile.readText())
        if (k.account != account) return null
        Lists(
            k.songs.distinctBy { it.id },
            k.albums.distinctBy { it.id }.map { AlbumItem(it.id, it.title, it.subtitle, it.thumbnail) },
            k.artists.distinctBy { it.id }.map { ArtistItem(it.id, it.title, it.subtitle, it.thumbnail) },
        )
    }.getOrNull()

    private fun saveKept(account: String, l: Lists) {
        fun BrowseItem.kept() = KeptItem(id, title, subtitle, thumbnail)
        runCatching {
            keptFile.parentFile?.mkdirs()
            writeWhole(keptFile, json.encodeToString(Kept.serializer(), Kept(
                account, l.songs.take(MAX_UPLOADS), l.albums.take(MAX_UPLOADS).map { it.kept() }, l.artists.take(MAX_UPLOADS).map { it.kept() },
            )))
        }.onFailure { log("couldn't keep the lists: ${it.javaClass.simpleName}") }
    }

    /** The kept lists go (signed out: they were that account's). */
    fun forget() {
        epoch.incrementAndGet()
        keptFile.delete()
        _lists.value = Lists()
        _state.value = State.Idle
        _has.value = false
        listedFor = null
        entities.clear()
    }

    companion object {
        const val PREFS = "uploads"
        const val CHECK_EVERY_MS = 6 * 3_600_000L
        /** 25 songs a page, as YouTube sends them. */
        const val MAX_PAGES = 200
        const val MAX_UPLOADS = 5_000

        /** What YouTube Music takes (ytmusicapi's list) and how big: 300 MB, less a byte (the phone's numbers). */
        val UPLOAD_TYPES = setOf("mp3", "m4a", "wma", "flac", "ogg")
        const val UPLOAD_MAX_BYTES = 314_572_800L

        /** Null when YouTube Music takes a file of this name and size; else why not, in the listener's words. */
        fun uploadable(name: String, size: Long): String? = when {
            name.substringAfterLast('.', "").lowercase() !in UPLOAD_TYPES || size !in 1 until UPLOAD_MAX_BYTES -> tr(R.string.youtube_music_takes_mp3_m4a)
            else -> null
        }

        /** A list as it came: read from the songs when YouTube lists none; what was kept, if asking failed or stopped partway. */
        internal fun <T : BrowseItem> settled(rows: Parser.UploadRows<T>?, kept: List<T>?, fromSongs: () -> List<T>): List<T> = when {
            rows == null -> kept.orEmpty().ifEmpty(fromSongs)
            rows.next != null -> rows.items + kept.orEmpty()
            else -> rows.items.ifEmpty(fromSongs)
        }.distinctBy { it.id }

        /** Albums of the songs, most songs first (the phone's LibraryRepository.albumsFrom). */
        fun albumsFrom(songs: List<Song>): List<AlbumItem> = songs
            .filter { it.album?.id != null && !it.isVideo }
            .groupBy { it.album!!.id!! }
            .map { (id, list) ->
                val first = list.first()
                AlbumItem(id, first.album!!.title, first.primaryArtist + " • " + songCount(list.size), first.thumbnail) to list.size
            }
            .sortedByDescending { it.second }
            .map { it.first }

        /** Artists of the songs, most songs first (the phone's LibraryRepository.artistsFrom). */
        fun artistsFrom(songs: List<Song>): List<ArtistItem> = songs
            .flatMap { s -> s.artists.filter { it.id != null }.map { it to s } }
            .groupBy { it.first.id!! }
            .map { (id, pairs) -> ArtistItem(id, pairs.first().first.name, songCount(pairs.size), null) to pairs.size }
            .sortedByDescending { it.second }
            .map { it.first }
    }
}
