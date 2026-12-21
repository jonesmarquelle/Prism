package desktop.data

import com.prism.music.data.LikeWaiting
import com.prism.music.data.WaitingLike
import com.prism.music.data.db.toEntity
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/** Outcome of a library edit action (like, playlist add/remove/create/rename/delete). */
sealed interface LibraryActionResult {
    data class Done(val message: String? = null) : LibraryActionResult
    data class Created(val playlistId: String, val message: String? = null) : LibraryActionResult
    data object SignInRequired : LibraryActionResult
    data class Failed(val message: String) : LibraryActionResult
}

/**
 * Write endpoints on YouTube Music used by [YouTubeLibraryActions].
 * Split into an interface so unit tests can drive the real optimistic-update / rollback logic
 * against a fake remote without touching the network.
 */
interface LibraryRemote {
    suspend fun like(videoId: String, liked: Boolean)
    /** The account's liked songs, newest first, and whether the list was read to its end. */
    suspend fun likedSongs(): YouTubeMusic.LikedRead = YouTubeMusic.LikedRead(emptyList(), complete = false)
    suspend fun addToPlaylist(playlistId: String, videoId: String): Boolean
    suspend fun createPlaylist(title: String, videoIds: List<String>): String?
    suspend fun editPlaylist(playlistId: String, title: String)
    suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?)
    suspend fun deletePlaylist(playlistId: String)
}

/** Live [LibraryRemote] backed by Prism's shared [YouTubeMusic] InnerTube client. */
class YouTubeLibraryRemote(private val ytm: YouTubeMusic) : LibraryRemote {
    override suspend fun like(videoId: String, liked: Boolean) = ytm.like(videoId, liked)
    override suspend fun likedSongs(): YouTubeMusic.LikedRead = ytm.likedSongs()
    override suspend fun addToPlaylist(playlistId: String, videoId: String): Boolean = ytm.addToPlaylist(playlistId, videoId)
    override suspend fun createPlaylist(title: String, videoIds: List<String>): String? = ytm.createPlaylist(title, videoIds)
    override suspend fun editPlaylist(playlistId: String, title: String) = ytm.editPlaylist(playlistId, title = title)
    override suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?) =
        ytm.removeFromPlaylist(playlistId, videoId, setVideoId)
    override suspend fun deletePlaylist(playlistId: String) = ytm.deletePlaylist(playlistId)
}

/**
 * Desktop library editing contract: likes and playlists backed by YouTube Music as shared truth
 * and the local Room database for instant live liked state.
 */
interface LibraryActions {
    /** Live set of liked song IDs (from the local database). */
    val likedIds: StateFlow<Set<String>>

    /** Increments whenever a playlist is created, renamed, or deleted so sidebar and Library refresh. */
    val playlistsVersion: StateFlow<Int>

    suspend fun setLiked(song: Song, liked: Boolean): LibraryActionResult
    suspend fun toggleLike(song: Song): LibraryActionResult = setLiked(song, song.id !in likedIds.value)
    suspend fun addToPlaylist(playlistId: String, song: Song): LibraryActionResult
    suspend fun createPlaylist(title: String, firstSong: Song? = null): LibraryActionResult
    suspend fun removeFromPlaylist(playlistId: String, song: Song, setVideoId: String?): LibraryActionResult
    suspend fun renamePlaylist(playlistId: String, title: String): LibraryActionResult
    suspend fun deletePlaylist(playlistId: String): LibraryActionResult

    /**
     * Brings likes in line with the account (signed in only), the phone's way: the account's likes come in, likes it no
     * longer has go, except likes and unlikes made here that haven't landed yet (sent again, three times at most).
     * Returns a line for the listener when some never landed, else null.
     */
    suspend fun syncLiked(): String? = null

    /**
     * Signed out (the phone's LibraryRepository.forgetAccount): likes waiting to land were the last account's, so they
     * are never sent to, or kept against, the next one. The likes themselves stay here.
     */
    fun forgetAccount() {}

    /**
     * Signed in to another account straight from this one (the phone's switchAccount): the last account's likes go
     * (files' likes are Prism's own and stay) and its waiting likes with them; the next [syncLiked] brings the new
     * account's.
     */
    fun switchAccount() {}
}

/**
 * Real [LibraryActions], with the phone's rules (LibraryRepository):
 * - A like is Prism's first: it is kept in the database at once, signed in or not, and waits ([LikeWaiting]) until a
 *   sync sees it on the account. Signed in, it is sent at once; signed out, the first sync after signing in sends it
 *   (rather than taking it away). If YouTube doesn't take it, it stays liked here and the next [syncLiked] sends it
 *   again. The listener is told the sync failed.
 * - Playlist edits need sign-in ([LibraryActionResult.SignInRequired]); create/rename/delete bump [playlistsVersion].
 * - Liked ids are read through [DesktopDatabase.live], so they follow a phone library brought in; writes go through
 *   [DesktopDatabase.write] and queries through [DesktopDatabase.read], so a library being swapped in never closes the
 *   database under them.
 */
class YouTubeLibraryActions(
    private val remote: LibraryRemote,
    private val database: DesktopDatabase?,
    private val isSignedIn: () -> Boolean,
    scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val now: () -> Long = System::currentTimeMillis,
    /** Likes sent that no sync has seen land yet (the phone keeps them in "like_waiting"). */
    private val waitingFile: File? = database?.let { File(DesktopPaths.dataDir, "like-waiting.json") },
    /** "Download liked songs automatically" (the phone's download_likes). */
    private val downloadLikes: () -> Boolean = { false },
    /** Asks for a download (desktop.offline.DesktopDownloads.download). */
    private val download: (Song) -> Unit = {},
    /**
     * Called before the account's likes come in or the last account's go (they drop likes that aren't the account's):
     * home sync stops carrying likes first (desktop.sync.DesktopSync.likesOff), so none is sent as an unlike.
     */
    private val likesOff: () -> Unit = {},
) : LibraryActions {

    override val likedIds: StateFlow<Set<String>> =
        (database?.live { it.songs().likedIdsFlow() }?.map { it.toSet() } ?: MutableStateFlow(emptyList<String>()).map { emptySet() })
            .stateIn(scope, SharingStarted.Eagerly, emptySet())

    private val _playlistsVersion = MutableStateFlow(0)
    override val playlistsVersion: StateFlow<Int> = _playlistsVersion.asStateFlow()

    /**
     * Marks that this account's likes were read here at least once; until then a sync downloads none of them, so the whole
     * list never comes down at once (a new install, a sign-in after signing out, another account). Gone with the account.
     */
    private val likesReadFile: File? = waitingFile?.let { File(it.parentFile, "likes-read") }

    /** Guards the waiting file and [account]. */
    private val waitingLock = Any()
    private val waitingJson = Json { ignoreUnknownKeys = true }
    private val waitingSerializer = MapSerializer(String.serializer(), WaitingLike.serializer())
    /** One sync at a time; one asked for while another runs is left out. */
    private val syncing = Mutex()
    /** Goes up when the account goes ([forgetAccount], [switchAccount]): a sync started before then keeps nothing. */
    private var account = 0

    internal fun waitingLikes(): Map<String, WaitingLike> = synchronized(waitingLock) {
        val f = waitingFile ?: return emptyMap()
        if (!f.exists()) return emptyMap()
        runCatching { waitingJson.decodeFromString(waitingSerializer, f.readText()) }.getOrDefault(emptyMap())
    }

    /** Changes the waiting likes and returns them as they are now. */
    private fun changeWaiting(change: (Map<String, WaitingLike>) -> Map<String, WaitingLike>): Map<String, WaitingLike> = synchronized(waitingLock) {
        val f = waitingFile ?: return emptyMap()
        val next = change(waitingLikes())
        writeWhole(f, waitingJson.encodeToString(waitingSerializer, next))
        next
    }

    override suspend fun setLiked(song: Song, liked: Boolean): LibraryActionResult {
        // An episode from a feed: nothing Liked songs or the account could do anything with.
        if (song.isRss) return LibraryActionResult.Done()
        // A file on this computer is liked in Prism only. Anything else waits to land on the account, signed in or not
        // (signed out, the first sync after signing in sends it). Kept before the database has it, so a sync running
        // meanwhile never takes it away.
        val forAccount = !song.isLocal
        val signedIn = isSignedIn()
        if (forAccount) changeWaiting { it + (song.id to WaitingLike(liked, now(), tries = if (signedIn) 1 else 0)) }
        withContext(Dispatchers.IO) {
            database?.write { db ->
                val dao = db.songs()
                dao.upsert(song.toEntity(dao.get(song.id)).copy(liked = liked, likedAt = if (liked) now() else 0L))
            }
        }
        // Home sync carries it in a few seconds (signed out; signed in, the like kind stays out of sync).
        com.prism.music.sync.SyncSignal.changed()
        if (downloadsOnLike(liked, downloadLikes(), song)) runCatching { download(song) }
        if (!forAccount || !signedIn) return LibraryActionResult.Done()
        return try {
            withContext(Dispatchers.IO) { remote.like(song.id, liked) }
            LibraryActionResult.Done()
        } catch (e: Exception) {
            LibraryActionResult.Failed(LibraryStrings.COULDNT_SYNC_LIKE.format(e.message ?: e.javaClass.simpleName))
        }
    }

    override suspend fun syncLiked(): String? = withContext(Dispatchers.IO) {
        val database = database ?: return@withContext null
        if (!isSignedIn() || !syncing.tryLock()) return@withContext null
        runCatching(likesOff)
        try {
            val startedFor = synchronized(waitingLock) { account }
            // The network first, with no database part held (a phone's library may be swapped in meanwhile).
            val read = remote.likedSongs()
            val fetched = read.songs
            val fetchedIds = fetched.mapTo(HashSet()) { it.id }
            val t = now()
            val asked = waitingLikes()
            val settled = LikeWaiting.settle(asked, fetchedIds, t, read.complete)
            var toDownload = emptyList<Song>()
            val kept = database.write { db ->
                // A like or unlike made while this sync ran is kept as it was made; signed out or switched meanwhile,
                // this sync was the last account's and keeps nothing.
                // Whether this is the account's first read here, marked under the same lock that signing out takes.
                var firstRead: Boolean? = null
                val waiting = synchronized(waitingLock) {
                    if (account != startedFor) null
                    else {
                        likesReadFile?.let { f -> firstRead = !f.exists(); if (!f.exists()) runCatching { writeWhole(f, "1") } }
                        changeWaiting { current -> settled.still + current.filter { (id, w) -> asked[id] != w } }
                    }
                } ?: return@write false
                val dao = db.songs()
                val before = dao.liked().mapTo(HashSet()) { it.id }
                val unlikedHere = LikeWaiting.keepUnliked(waiting)
                val remoteSongs = fetched.filter { it.id !in unlikedHere }
                val existing = remoteSongs.map { it.id }.chunked(500).flatMap { dao.getAll(it) }.associateBy { it.id }
                // YouTube's order, newest like first.
                dao.upsertAll(remoteSongs.mapIndexed { i, s -> s.toEntity(existing[s.id]).copy(liked = true, likedAt = t - i) })
                toDownload = likesToDownload(downloadLikes(), firstRead ?: before.isEmpty(), before, remoteSongs)
                if (fetched.isNotEmpty()) {
                    likesToDrop(before, fetchedIds, LikeWaiting.keepLiked(waiting), read.complete).forEach { dao.setLiked(it, false, 0) }
                }
                true
            }
            if (!kept) return@withContext null
            // Not for an account that went while this sync ran.
            if (synchronized(waitingLock) { account == startedFor }) toDownload.forEach { runCatching { download(it) } }
            settled.resend.forEach { (id, liked) -> runCatching { remote.like(id, liked) } }
            if (settled.givenUp.isNotEmpty()) LibraryStrings.notOnYouTube(settled.givenUp.size) else null
        } finally {
            syncing.unlock()
        }
    }

    override fun forgetAccount() {
        synchronized(waitingLock) {
            account++
            changeWaiting { emptyMap() }
            likesReadFile?.delete()
        }
    }

    override fun switchAccount() {
        forgetAccount()
        runCatching(likesOff)
        database?.write { db ->
            val dao = db.songs()
            dao.liked().filterNot { it.id.startsWith(Song.LOCAL_PREFIX) }.forEach { dao.setLiked(it.id, false, 0) }
        }
    }

    companion object {
        /**
         * Likes a sync takes away: liked here before, not on the account, and not kept (waiting to land, or a file on this
         * computer). Nothing when the account's list wasn't read to its end. The phone's rule (LibraryRepository).
         */
        internal fun likesToDrop(before: Set<String>, remote: Set<String>, kept: Set<String>, complete: Boolean = true): List<String> =
            if (!complete) emptyList() else (before - remote).filterNot { it.startsWith(Song.LOCAL_PREFIX) || it in kept }

        /**
         * Likes a sync downloads with "Download liked songs automatically": the account's likes this computer didn't have
         * yet. None on the account's first read here ([firstRead]), so the whole list never downloads at once. The phone's
         * rule (LibraryRepository.likesToDownload), with the first read kept per account rather than read from the likes.
         */
        internal fun likesToDownload(on: Boolean, firstRead: Boolean, before: Set<String>, remote: List<Song>): List<Song> =
            if (!on || firstRead) emptyList() else remote.filter { it.id !in before }

        /** A song liked here downloads with the switch on (the phone's downloadsOnLike); a file on this computer is here already. */
        internal fun downloadsOnLike(liked: Boolean, on: Boolean, song: Song): Boolean = liked && on && !song.isLocal && !song.isRss
    }

    override suspend fun addToPlaylist(playlistId: String, song: Song): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        return try {
            val added = withContext(Dispatchers.IO) { remote.addToPlaylist(playlistId, song.id) }
            LibraryActionResult.Done(if (added) LibraryStrings.ADDED_TO_PLAYLIST else LibraryStrings.ALREADY_IN_PLAYLIST)
        } catch (e: Exception) {
            LibraryActionResult.Failed(LibraryStrings.COULDNT_ADD_TO_PLAYLIST)
        }
    }

    override suspend fun createPlaylist(title: String, firstSong: Song?): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LibraryActionResult.Failed(LibraryStrings.ENTER_PLAYLIST_NAME)
        return try {
            val ids = listOfNotNull(firstSong?.id)
            val createdId = withContext(Dispatchers.IO) { remote.createPlaylist(trimmed, ids) }
            if (createdId.isNullOrBlank()) {
                LibraryActionResult.Failed(LibraryStrings.COULDNT_CREATE_PLAYLIST)
            } else {
                _playlistsVersion.update { it + 1 }
                LibraryActionResult.Created(createdId, LibraryStrings.PLAYLIST_CREATED)
            }
        } catch (e: Exception) {
            LibraryActionResult.Failed(LibraryStrings.COULDNT_CREATE_PLAYLIST)
        }
    }

    override suspend fun removeFromPlaylist(playlistId: String, song: Song, setVideoId: String?): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        return try {
            withContext(Dispatchers.IO) { remote.removeFromPlaylist(playlistId, song.id, setVideoId) }
            LibraryActionResult.Done(LibraryStrings.REMOVED_FROM_PLAYLIST)
        } catch (e: Exception) {
            LibraryActionResult.Failed(LibraryStrings.COULDNT_REMOVE_FROM_PLAYLIST)
        }
    }

    override suspend fun renamePlaylist(playlistId: String, title: String): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LibraryActionResult.Failed(LibraryStrings.ENTER_PLAYLIST_NAME)
        return try {
            withContext(Dispatchers.IO) { remote.editPlaylist(playlistId, trimmed) }
            _playlistsVersion.update { it + 1 }
            LibraryActionResult.Done(LibraryStrings.PLAYLIST_RENAMED)
        } catch (e: Exception) {
            LibraryActionResult.Failed(LibraryStrings.COULDNT_RENAME_PLAYLIST)
        }
    }

    override suspend fun deletePlaylist(playlistId: String): LibraryActionResult {
        if (!isSignedIn()) return LibraryActionResult.SignInRequired
        return try {
            withContext(Dispatchers.IO) { remote.deletePlaylist(playlistId) }
            _playlistsVersion.update { it + 1 }
            LibraryActionResult.Done(LibraryStrings.PLAYLIST_DELETED)
        } catch (e: Exception) {
            LibraryActionResult.Failed(LibraryStrings.COULDNT_DELETE_PLAYLIST)
        }
    }
}

/** Words for library edits, resolved from `desktop_strings.xml`. */
object LibraryStrings {
    val COULDNT_SYNC_LIKE: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_couldnt_sync_like)
    /** "3 likes still aren't on YouTube Music…", in the right plural for [n]. */
    fun notOnYouTube(n: Int): String = com.prism.music.trp(com.prism.music.R.plurals.d_lib_not_on_youtube, n)
    val ADDED_TO_PLAYLIST: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_added_to_playlist)
    val ALREADY_IN_PLAYLIST: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_already_in_playlist)
    val COULDNT_ADD_TO_PLAYLIST: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_couldnt_add_to_playlist)
    val ENTER_PLAYLIST_NAME: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_enter_playlist_name)
    val PLAYLIST_CREATED: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_playlist_created)
    val COULDNT_CREATE_PLAYLIST: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_couldnt_create_playlist)
    val REMOVED_FROM_PLAYLIST: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_removed_from_playlist)
    val COULDNT_REMOVE_FROM_PLAYLIST: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_couldnt_remove_from_playlist)
    val PLAYLIST_RENAMED: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_playlist_renamed)
    val COULDNT_RENAME_PLAYLIST: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_couldnt_rename_playlist)
    val PLAYLIST_DELETED: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_playlist_deleted)
    val COULDNT_DELETE_PLAYLIST: String get() = com.prism.music.tr(com.prism.music.R.string.d_lib_couldnt_delete_playlist)
}

/**
 * In-memory fake [LibraryActions] for UI tests and previews. Never touches the network.
 */
class FakeLibraryActions(
    var signedIn: Boolean = true,
    initialLikedIds: Set<String> = emptySet(),
    var failMessage: String? = null,
    private val onCreated: ((id: String, title: String, firstSong: Song?) -> Unit)? = null,
    private val onRenamed: ((id: String, title: String) -> Unit)? = null,
    private val onDeleted: ((id: String) -> Unit)? = null,
) : LibraryActions {

    private val _likedIds = MutableStateFlow(initialLikedIds)
    override val likedIds: StateFlow<Set<String>> = _likedIds.asStateFlow()

    private val _playlistsVersion = MutableStateFlow(0)
    override val playlistsVersion: StateFlow<Int> = _playlistsVersion.asStateFlow()

    val likeCalls = mutableListOf<Pair<String, Boolean>>()
    val addCalls = mutableListOf<Pair<String, String>>()
    val createCalls = mutableListOf<Pair<String, String?>>()
    val removeCalls = mutableListOf<Triple<String, String, String?>>()
    val renameCalls = mutableListOf<Pair<String, String>>()
    val deleteCalls = mutableListOf<String>()

    private var nextPlaylistNum = 1

    fun setExternalLikedIds(ids: Set<String>) {
        _likedIds.value = ids
    }

    override suspend fun setLiked(song: Song, liked: Boolean): LibraryActionResult {
        failMessage?.let { return LibraryActionResult.Failed(it) }
        likeCalls += song.id to liked
        _likedIds.update { if (liked) it + song.id else it - song.id }
        return LibraryActionResult.Done()
    }

    override suspend fun addToPlaylist(playlistId: String, song: Song): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        failMessage?.let { return LibraryActionResult.Failed(it) }
        addCalls += playlistId to song.id
        return LibraryActionResult.Done("Added to playlist")
    }

    override suspend fun createPlaylist(title: String, firstSong: Song?): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LibraryActionResult.Failed("Enter a playlist name")
        failMessage?.let { return LibraryActionResult.Failed(it) }
        val id = "PL_FAKE_${nextPlaylistNum++}"
        createCalls += trimmed to firstSong?.id
        onCreated?.invoke(id, trimmed, firstSong)
        _playlistsVersion.update { it + 1 }
        return LibraryActionResult.Created(id, "Playlist created")
    }

    override suspend fun removeFromPlaylist(playlistId: String, song: Song, setVideoId: String?): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        failMessage?.let { return LibraryActionResult.Failed(it) }
        removeCalls += Triple(playlistId, song.id, setVideoId)
        return LibraryActionResult.Done("Removed from playlist")
    }

    override suspend fun renamePlaylist(playlistId: String, title: String): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        val trimmed = title.trim()
        if (trimmed.isEmpty()) return LibraryActionResult.Failed("Enter a playlist name")
        failMessage?.let { return LibraryActionResult.Failed(it) }
        renameCalls += playlistId to trimmed
        onRenamed?.invoke(playlistId, trimmed)
        _playlistsVersion.update { it + 1 }
        return LibraryActionResult.Done("Playlist renamed")
    }

    override suspend fun deletePlaylist(playlistId: String): LibraryActionResult {
        if (!signedIn) return LibraryActionResult.SignInRequired
        failMessage?.let { return LibraryActionResult.Failed(it) }
        deleteCalls += playlistId
        onDeleted?.invoke(playlistId)
        _playlistsVersion.update { it + 1 }
        return LibraryActionResult.Done("Playlist deleted")
    }
}
