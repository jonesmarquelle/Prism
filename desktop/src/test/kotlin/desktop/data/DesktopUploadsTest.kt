package desktop.data

import android.content.FilePrefs
import com.prism.music.data.innertube.Parser
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody
import okio.Buffer
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Uploads on the desktop (B9) against a made-up account's uploads: never YouTube Music. */
class DesktopUploadsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun song(n: Int, album: String? = null) =
        Song("up$n", "Made-up upload $n", listOf(ArtistRef("Me, Myself", "artistMe")), album?.let { AlbumRef(it, "MPREb_$it") }, durationSec = 180)

    private class FakeRemote : UploadsRemote {
        var pages = mutableListOf<List<Song>>()
        var failSongs = false
        var albumsAnswer: Parser.UploadRows<AlbumItem>? = Parser.UploadRows(emptyList(), 0, null)
        val deleted = mutableListOf<String>()
        val uploaded = mutableListOf<Pair<String, Long>>()
        var uploadedBytes = byteArrayOf()
        var songCalls = 0

        override suspend fun songsPage(token: String?): Parser.UploadRows<Song> {
            songCalls++
            if (failSongs) throw IOException("made-up failure")
            val i = token?.toInt() ?: 0
            val items = pages.getOrElse(i) { emptyList() }
            return Parser.UploadRows(items, items.size, if (i + 1 < pages.size) "${i + 1}" else null, items.associate { it.id to "entity-${it.id}" })
        }
        override suspend fun albums() = albumsAnswer ?: throw IOException("no albums (test)")
        override suspend fun artists() = Parser.UploadRows<ArtistItem>(emptyList(), 0, null)
        override suspend fun delete(entityId: String) { deleted += entityId }
        override suspend fun upload(fileName: String, size: Long, body: RequestBody) {
            uploaded += fileName to size
            uploadedBytes = Buffer().also { body.writeTo(it) }.readByteArray()
        }
    }

    private var account: String? = "1|made-up-sync-id"
    private var now = 1_800_000_000_000L
    private val remote = FakeRemote()
    private fun uploads(onFirstFound: () -> Unit = {}) =
        DesktopUploads(remote, FilePrefs(File(tmp.root, "prefs/uploads.json")), File(tmp.root, "uploads.json"), { account }, { now }, onFirstFound = onFirstFound)

    @Test fun theTileShowsOnlyForAnAccountWithUploadsAndIsLookedForEveryFewHours() = runBlocking<Unit> {
        val u = uploads()
        u.check()
        assertFalse(u.has.value)
        assertEquals(1, remote.songCalls)
        remote.pages = mutableListOf(listOf(song(1)))
        now += 60_000
        u.check()
        assertEquals(1, remote.songCalls, "within the hours: not asked again")
        assertFalse(u.has.value)
        now += DesktopUploads.CHECK_EVERY_MS
        u.check()
        assertTrue(u.has.value)
        // Remembered across starts; signed out, nothing.
        assertTrue(uploads().also { it.check() }.has.value)
        account = null
        val out = uploads()
        out.check()
        assertFalse(out.has.value)
    }

    @Test fun allPagesAreListedWithAlbumsAndArtistsReadFromTheSongsAndKept() = runBlocking<Unit> {
        remote.pages = mutableListOf(listOf(song(1, "a"), song(2, "a")), listOf(song(3, "b")))
        val u = uploads()
        u.load()
        assertEquals(DesktopUploads.State.Ready(more = false), u.state.value)
        assertEquals(listOf("up1", "up2", "up3"), u.lists.value.songs.map { it.id })
        // YouTube listed no albums: they come from the songs, most songs first.
        assertEquals(listOf("MPREb_a", "MPREb_b"), u.lists.value.albums.map { it.id })
        assertEquals(listOf("artistMe"), u.lists.value.artists.map { it.id })
        assertTrue(u.has.value)
        // Offline at the next start: the kept lists show.
        remote.failSongs = true
        val later = uploads()
        later.load()
        assertEquals(DesktopUploads.State.Ready(more = false), later.state.value)
        assertEquals(3, later.lists.value.songs.size)
        assertEquals(2, later.lists.value.albums.size)
    }

    @Test fun nothingKeptAndYouTubeNotAnsweringSaysSo() = runBlocking<Unit> {
        remote.failSongs = true
        val u = uploads()
        u.load()
        assertTrue(u.state.value is DesktopUploads.State.Failed)
        assertTrue(u.lists.value.songs.isEmpty())
    }

    @Test fun anotherAccountsKeptListsAreNotShown() = runBlocking<Unit> {
        remote.pages = mutableListOf(listOf(song(1)))
        uploads().load()
        account = "2|another-made-up-id"
        remote.failSongs = true
        val u = uploads()
        u.load()
        assertTrue(u.lists.value.songs.isEmpty())
        assertTrue(u.state.value is DesktopUploads.State.Failed)
    }

    @Test fun deletingUsesTheRowsEntityIdAndTakesItOffTheList() = runBlocking<Unit> {
        remote.pages = mutableListOf(listOf(song(1), song(2)))
        val u = uploads()
        u.load()
        assertTrue(u.delete(song(1)).isSuccess)
        assertEquals(listOf("entity-up1"), remote.deleted)
        assertEquals(listOf("up2"), u.lists.value.songs.map { it.id })
        // An upload YouTube no longer lists can't be deleted: said, nothing sent.
        val gone = u.delete(song(9))
        assertTrue(gone.isFailure)
        assertEquals(1, remote.deleted.size)
    }

    @Test fun onlyFilesYouTubeMusicTakesAreUploaded() = runBlocking<Unit> {
        val u = uploads()
        val ok = File(tmp.root, "made-up song.mp3").apply { writeBytes(ByteArray(2048) { (it % 7).toByte() }) }
        assertEquals("made-up song.mp3", u.upload(ok).getOrNull())
        assertEquals(listOf("made-up song.mp3" to 2048L), remote.uploaded)
        assertEquals(2048, remote.uploadedBytes.size)
        assertNull(u.uploading.value)
        val wrong = File(tmp.root, "notes.txt").apply { writeText("not music") }
        assertTrue(u.upload(wrong).isFailure)
        val empty = File(tmp.root, "empty.flac").apply { writeBytes(ByteArray(0)) }
        assertTrue(u.upload(empty).isFailure)
        assertEquals(1, remote.uploaded.size)
        assertNotNull(DesktopUploads.uploadable("x.wav", 10))
        assertNull(DesktopUploads.uploadable("x.OGG", 10))
        assertNotNull(DesktopUploads.uploadable("x.mp3", DesktopUploads.UPLOAD_MAX_BYTES))
    }

    @Test fun signingOutForgetsTheKeptLists() = runBlocking<Unit> {
        remote.pages = mutableListOf(listOf(song(1)))
        val u = uploads()
        u.load()
        u.forget()
        assertFalse(File(tmp.root, "uploads.json").exists())
        assertTrue(u.lists.value.songs.isEmpty())
        assertFalse(u.has.value)
    }

    @Test fun onFirstFoundRunsOnceEver() = runBlocking<Unit> {
        var added = 0
        val u = uploads(onFirstFound = { added++ })
        // No uploads yet -> does not fire.
        u.check(force = true)
        assertEquals(0, added)
        // First time uploads are found -> fires once.
        remote.pages = mutableListOf(listOf(song(1)))
        u.check(force = true)
        assertEquals(1, added)
        // Subsequent checks and another account -> never fires again.
        u.check(force = true)
        account = "2|other"
        u.check(force = true)
        assertEquals(1, added)
    }

    @Test fun forgetDuringInFlightLoadPreventsStaleAccountWrite() = runBlocking<Unit> {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slowRemote = object : UploadsRemote {
            override suspend fun songsPage(token: String?): com.prism.music.data.innertube.Parser.UploadRows<Song> {
                started.complete(Unit)
                gate.await()
                return com.prism.music.data.innertube.Parser.UploadRows(listOf(song(1)), 1, null, mapOf("u1" to "ent1"))
            }
            override suspend fun albums() = com.prism.music.data.innertube.Parser.UploadRows<com.prism.music.data.model.AlbumItem>(emptyList(), 0, null)
            override suspend fun artists() = com.prism.music.data.innertube.Parser.UploadRows<com.prism.music.data.model.ArtistItem>(emptyList(), 0, null)
            override suspend fun delete(entityId: String) {}
            override suspend fun upload(name: String, size: Long, body: okhttp3.RequestBody) {}
        }
        val u = DesktopUploads(slowRemote, android.content.FilePrefs(File(tmp.root, "prefs/uploads_race.json")), File(tmp.root, "uploads_race.json"), { account })
        val job = async(kotlinx.coroutines.Dispatchers.IO) { u.load() }
        started.await()
        account = null
        u.forget()
        gate.complete(Unit)
        job.await()
        assertTrue(u.lists.value.songs.isEmpty())
        assertEquals(DesktopUploads.State.Idle, u.state.value)
        assertFalse(u.has.value)
        assertFalse(File(tmp.root, "uploads_race.json").exists())
    }

    @Test fun concurrentUploadsAndSignedOutUploadsAreRejected() = runBlocking<Unit> {
        val f = File(tmp.root, "track.mp3").apply { writeBytes(ByteArray(32)) }
        account = null
        val signedOut = uploads()
        assertTrue(signedOut.upload(f).isFailure)

        account = "0|a"
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slowRemote = object : UploadsRemote {
            override suspend fun songsPage(token: String?) = com.prism.music.data.innertube.Parser.UploadRows<Song>(emptyList(), 0, null)
            override suspend fun albums() = com.prism.music.data.innertube.Parser.UploadRows<com.prism.music.data.model.AlbumItem>(emptyList(), 0, null)
            override suspend fun artists() = com.prism.music.data.innertube.Parser.UploadRows<com.prism.music.data.model.ArtistItem>(emptyList(), 0, null)
            override suspend fun delete(entityId: String) {}
            override suspend fun upload(name: String, size: Long, body: okhttp3.RequestBody) {
                started.complete(Unit)
                gate.await()
            }
        }
        val u = DesktopUploads(slowRemote, android.content.FilePrefs(File(tmp.root, "prefs/uploads_up.json")), File(tmp.root, "uploads_up.json"), { account })
        val first = async(kotlinx.coroutines.Dispatchers.IO) { u.upload(f) }
        started.await()
        val second = u.upload(File(tmp.root, "second.mp3").apply { writeBytes(ByteArray(32)) })
        assertTrue(second.isFailure)
        assertEquals("track.mp3", u.uploading.value)
        gate.complete(Unit)
        assertTrue(first.await().isSuccess)
        assertNull(u.uploading.value)
    }

    /** A delete while the list is still loading (songs on show, albums not yet): the song stays gone and the albums come. */
    @Test fun aDeleteDuringALoadKeepsBothTheDeleteAndTheAlbums() = runBlocking<Unit> {
        val albumsGate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val songsShown = kotlinx.coroutines.CompletableDeferred<Unit>()
        val deleted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val slowRemote = object : UploadsRemote {
            override suspend fun songsPage(token: String?) =
                Parser.UploadRows(listOf(song(1, "a"), song(2, "a")), 2, null, mapOf("up1" to "entity-up1", "up2" to "entity-up2"))
            override suspend fun albums(): Parser.UploadRows<AlbumItem> {
                songsShown.complete(Unit)
                albumsGate.await()
                return Parser.UploadRows(listOf(AlbumItem("MPREb_a", "a", "Me, Myself", null)), 1, null)
            }
            override suspend fun artists() = Parser.UploadRows<ArtistItem>(emptyList(), 0, null)
            override suspend fun delete(entityId: String) { deleted.complete(Unit) }
            override suspend fun upload(name: String, size: Long, body: RequestBody) {}
        }
        val u = DesktopUploads(slowRemote, FilePrefs(File(tmp.root, "prefs/uploads_del.json")), File(tmp.root, "uploads_del.json"), { account })
        val load = async(kotlinx.coroutines.Dispatchers.IO) { u.load() }
        songsShown.await()
        kotlinx.coroutines.withTimeout(5_000) { while (u.lists.value.songs.isEmpty()) kotlinx.coroutines.delay(5) }
        val delete = async(kotlinx.coroutines.Dispatchers.IO) { u.delete(song(1)) }
        deleted.await()
        albumsGate.complete(Unit)
        load.await()
        assertTrue(delete.await().isSuccess)
        assertEquals(listOf("up2"), u.lists.value.songs.map { it.id })
        assertEquals(listOf("MPREb_a"), u.lists.value.albums.map { it.id })
    }
}
