package desktop.data

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

private class RecordingLibraryRemote : LibraryRemote {
    val likes = mutableListOf<Pair<String, Boolean>>()
    val adds = mutableListOf<Pair<String, String>>()
    val creates = mutableListOf<Pair<String, List<String>>>()
    val edits = mutableListOf<Pair<String, String>>()
    val removes = mutableListOf<Triple<String, String, String?>>()
    val deletes = mutableListOf<String>()

    var onLike: suspend (String, Boolean) -> Unit = { _, _ -> }
    var onAdd: suspend (String, String) -> Boolean = { _, _ -> true }
    var onCreate: suspend (String, List<String>) -> String? = { _, _ -> "PL_NEW_1" }
    var onEdit: suspend (String, String) -> Unit = { _, _ -> }
    var onRemove: suspend (String, String, String?) -> Unit = { _, _, _ -> }
    var onDelete: suspend (String) -> Unit = { _ -> }
    var account = com.prism.music.data.innertube.YouTubeMusic.LikedRead(emptyList(), complete = true)

    override suspend fun likedSongs() = account

    override suspend fun like(videoId: String, liked: Boolean) {
        likes += videoId to liked
        onLike(videoId, liked)
    }

    override suspend fun addToPlaylist(playlistId: String, videoId: String): Boolean {
        adds += playlistId to videoId
        return onAdd(playlistId, videoId)
    }

    override suspend fun createPlaylist(title: String, videoIds: List<String>): String? {
        creates += title to videoIds
        return onCreate(title, videoIds)
    }

    override suspend fun editPlaylist(playlistId: String, title: String) {
        edits += playlistId to title
        onEdit(playlistId, title)
    }

    override suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?) {
        removes += Triple(playlistId, videoId, setVideoId)
        onRemove(playlistId, videoId, setVideoId)
    }

    override suspend fun deletePlaylist(playlistId: String) {
        deletes += playlistId
        onDelete(playlistId)
    }
}

class LibraryActionsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val song1 = Song("vid_1", "Signal Drift", listOf(ArtistRef("Lumen Bay")), durationSec = 204)
    private val song2 = Song("vid_2", "Night Harbor", listOf(ArtistRef("Coastline")), durationSec = 188)

    private fun openDb(): DesktopDatabase = DesktopDatabase.open(File(tmp.newFolder("db"), "prism.db"))

    private fun actions(remote: LibraryRemote, db: DesktopDatabase?, signedIn: Boolean = true, scope: CoroutineScope, now: Long = 10_000L) =
        YouTubeLibraryActions(remote, db, isSignedIn = { signedIn }, scope = scope, now = { now }, waitingFile = File(tmp.root, "like-waiting.json"))

    private fun <T> withDb(block: suspend (DesktopDatabase, CoroutineScope) -> T): T = runBlocking {
        val db = openDb()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try { block(db, scope) } finally { scope.cancel(); db.close() }
    }

    private suspend fun YouTubeLibraryActions.likedSoon(want: (Set<String>) -> Boolean) = withTimeout(5_000) { likedIds.first(want) }

    @Test
    fun aLikeIsKeptAtOnceBeforeYouTubeAnswers() = withDb { db, scope ->
        val remote = RecordingLibraryRemote()
        val started = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        remote.onLike = { _, _ -> started.complete(Unit); finish.await() }
        val a = actions(remote, db, scope = scope)
        val job = scope.async { a.setLiked(song1, true) }
        started.await()
        assertTrue(db.db.songs().get(song1.id)?.liked == true)
        a.likedSoon { song1.id in it }
        finish.complete(Unit)
        assertTrue(job.await() is LibraryActionResult.Done)
        assertEquals(listOf(song1.id to true), remote.likes)
    }

    @Test
    fun aLikeYouTubeDidntTakeStaysAndWaitsAsOnThePhone() = withDb { db, scope ->
        val remote = RecordingLibraryRemote().apply { onLike = { _, _ -> throw IOException("made-up refusal") } }
        val a = actions(remote, db, scope = scope)
        val result = a.setLiked(song1, true)
        assertEquals(LibraryActionResult.Failed("Couldn't sync like: made-up refusal"), result)
        assertTrue("kept here", db.db.songs().get(song1.id)?.liked == true)
        assertEquals(setOf(song1.id), a.waitingLikes().keys)
        // The next sync doesn't take it away (the account doesn't have it yet): it is sent again.
        remote.onLike = { _, _ -> }
        remote.account = com.prism.music.data.innertube.YouTubeMusic.LikedRead(listOf(song2), complete = true)
        a.syncLiked()
        assertTrue(db.db.songs().get(song1.id)?.liked == true)
        assertEquals(song1.id to true, remote.likes.last())
    }

    @Test
    fun signedOutALikeIsKeptHereAndPlaylistEditsAskForSignIn() = withDb { db, scope ->
        val remote = RecordingLibraryRemote()
        val a = actions(remote, db, signedIn = false, scope = scope)
        assertEquals(LibraryActionResult.Done(), a.setLiked(song1, true))
        assertTrue(db.db.songs().get(song1.id)?.liked == true)
        assertTrue("nothing sent", remote.likes.isEmpty())
        assertEquals(LibraryActionResult.SignInRequired, a.addToPlaylist("PL_1", song1))
        assertEquals(LibraryActionResult.SignInRequired, a.createPlaylist("Mix", song1))
        assertEquals(LibraryActionResult.SignInRequired, a.removeFromPlaylist("PL_1", song1, "SET_1"))
        assertEquals(LibraryActionResult.SignInRequired, a.renamePlaylist("PL_1", "Renamed"))
        assertEquals(LibraryActionResult.SignInRequired, a.deletePlaylist("PL_1"))
        assertTrue(remote.adds.isEmpty() && remote.creates.isEmpty() && remote.removes.isEmpty() && remote.edits.isEmpty() && remote.deletes.isEmpty())
        assertEquals(0, a.playlistsVersion.value)
        assertEquals("signed out, a sync does nothing", null, a.syncLiked())
    }

    @Test
    fun aSyncBringsTheAccountsLikesAndDropsOnesItNoLongerHas() = withDb { db, scope ->
        val remote = RecordingLibraryRemote()
        val a = actions(remote, db, scope = scope, now = 50_000L)
        remote.account = com.prism.music.data.innertube.YouTubeMusic.LikedRead(listOf(song1, song2), complete = true)
        a.syncLiked()
        assertEquals(setOf(song1.id, song2.id), a.likedSoon { it.size == 2 })
        // Newest like first, YouTube's order.
        assertTrue(db.db.songs().get(song1.id)!!.likedAt > db.db.songs().get(song2.id)!!.likedAt)
        // Unliked on the phone: the next sync takes it away here too.
        remote.account = com.prism.music.data.innertube.YouTubeMusic.LikedRead(listOf(song1), complete = true)
        a.syncLiked()
        assertEquals(setOf(song1.id), a.likedSoon { it == setOf(song1.id) })
        // A list not read to its end takes nothing away.
        remote.account = com.prism.music.data.innertube.YouTubeMusic.LikedRead(listOf(song2), complete = false)
        a.syncLiked()
        assertTrue(db.db.songs().get(song1.id)?.liked == true)
    }

    @Test
    fun aLikeOnlyOnThisComputerIsNeverTakenAwayBySync() {
        assertEquals(listOf("vid_9"), YouTubeLibraryActions.likesToDrop(setOf("vid_9", "local:abc", "vid_8"), setOf("vid_1"), setOf("vid_8")))
        assertEquals(emptyList<String>(), YouTubeLibraryActions.likesToDrop(setOf("vid_9"), setOf("vid_1"), emptySet(), complete = false))
    }

    @Test
    fun likedIdsFollowAPhonesLibraryBroughtIn() = withDb { db, scope ->
        val a = actions(RecordingLibraryRemote(), db, scope = scope)
        a.setLiked(song1, true)
        a.likedSoon { song1.id in it }
        // A phone's library (one liked song, vid_2) takes the database's place.
        val phone = File(tmp.newFolder("phone"), "prism.db")
        DesktopDatabase.open(phone).use { p -> p.db.songs().upsert(song2.toEntityForTest(liked = true)) }
        DesktopDatabase.foldLog(phone)
        db.replaceWith(phone, File(tmp.root, "kept"))
        assertEquals(setOf(song2.id), a.likedSoon { it == setOf(song2.id) })
    }

    private fun Song.toEntityForTest(liked: Boolean) = com.prism.music.data.db.SongEntity(
        id, title, artists.firstOrNull()?.name ?: "", null, null, null, durationSec ?: 0, null, liked = liked, likedAt = if (liked) 1 else 0,
    )

    @Test
    fun removeFromPlaylistUsesSetVideoId() = runBlocking {
        val remote = RecordingLibraryRemote()
        val a = YouTubeLibraryActions(remote, null, isSignedIn = { true })
        assertTrue(a.removeFromPlaylist("PL_MINE", song1, "SET_SLOT_99") is LibraryActionResult.Done)
        assertEquals(listOf(Triple("PL_MINE", song1.id, "SET_SLOT_99")), remote.removes)
    }

    @Test
    fun createPlaylistReturnsNewIdAndRefreshesList() = runBlocking {
        val remote = RecordingLibraryRemote().apply { onCreate = { _, _ -> "PL_CREATED_42" } }
        val a = YouTubeLibraryActions(remote, null, isSignedIn = { true })
        val result = a.createPlaylist("  Road Trip  ", firstSong = song1)
        assertEquals("PL_CREATED_42", (result as LibraryActionResult.Created).playlistId)
        assertEquals(listOf("Road Trip" to listOf(song1.id)), remote.creates)
        assertEquals(1, a.playlistsVersion.value)
    }

    @Test
    fun renameAndDeletePlaylistBumpPlaylistsVersion() = runBlocking {
        val remote = RecordingLibraryRemote()
        val a = YouTubeLibraryActions(remote, null, isSignedIn = { true })
        assertTrue(a.renamePlaylist("PL_1", "Late Drive") is LibraryActionResult.Done)
        assertEquals(1, a.playlistsVersion.value)
        assertEquals(listOf("PL_1" to "Late Drive"), remote.edits)
        assertTrue(a.deletePlaylist("PL_1") is LibraryActionResult.Done)
        assertEquals(2, a.playlistsVersion.value)
        assertEquals(listOf("PL_1"), remote.deletes)
    }
}
