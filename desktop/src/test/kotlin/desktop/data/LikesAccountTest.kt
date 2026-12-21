package desktop.data

import com.prism.music.data.db.LyricsEntity
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.signin.AccountChange
import desktop.signin.SignIn
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicReference

/** Likes and the account: made signed out, signing out, switching accounts, and a library swapped in under them. */
class LikesAccountTest {
    @get:Rule val tmp = TemporaryFolder()

    private val song1 = Song("vid_1", "Made-up Drift", listOf(ArtistRef("Lumen Bay")), durationSec = 204)
    private val song2 = Song("vid_2", "Made-up Harbor", listOf(ArtistRef("Coastline")), durationSec = 188)
    private val local = Song("${Song.LOCAL_PREFIX}file-1", "Made-up file", listOf(ArtistRef("Me")), durationSec = 100)

    private class Remote : LibraryRemote {
        val likes = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Boolean>>())
        @Volatile var account = YouTubeMusic.LikedRead(emptyList(), complete = true)
        var beforeRead: suspend () -> Unit = {}
        override suspend fun like(videoId: String, liked: Boolean) { likes += videoId to liked }
        override suspend fun likedSongs(): YouTubeMusic.LikedRead { beforeRead(); return account }
        override suspend fun addToPlaylist(playlistId: String, videoId: String) = true
        override suspend fun createPlaylist(title: String, videoIds: List<String>): String? = null
        override suspend fun editPlaylist(playlistId: String, title: String) {}
        override suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?) {}
        override suspend fun deletePlaylist(playlistId: String) {}
    }

    @Volatile private var signedIn = false

    @Volatile private var downloadLikes = false
    private val downloaded = java.util.Collections.synchronizedList(mutableListOf<String>())

    private fun <T> withActions(block: suspend CoroutineScope.(YouTubeLibraryActions, Remote, DesktopDatabase) -> T): T = runBlocking {
        val db = DesktopDatabase.open(File(tmp.newFolder("db"), "prism.db"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val remote = Remote()
        val a = YouTubeLibraryActions(
            remote, db, isSignedIn = { signedIn }, scope = scope, now = { 50_000L }, waitingFile = File(tmp.root, "like-waiting.json"),
            downloadLikes = { downloadLikes }, download = { downloaded += it.id },
        )
        try { block(a, remote, db) } finally { scope.cancel(); db.close() }
    }

    private fun liked(db: DesktopDatabase, id: String) = runBlocking { db.db.songs().get(id)?.liked == true }

    /** #1: a like made signed out isn't wiped by the first sync after signing in: it waits, and is sent to the account. */
    @Test
    fun aLikeMadeSignedOutReachesTheAccountAtTheFirstSync() = withActions { a, remote, db ->
        signedIn = false
        assertEquals(LibraryActionResult.Done(), a.setLiked(song1, true))
        assertTrue("nothing sent while signed out", remote.likes.isEmpty())
        signedIn = true
        // The account has other likes, read to the end: song1 isn't one of them yet.
        remote.account = YouTubeMusic.LikedRead(listOf(song2), complete = true)
        a.syncLiked()
        assertTrue("still liked here", liked(db, song1.id))
        assertTrue(liked(db, song2.id))
        assertEquals("sent to the account", listOf(song1.id to true), remote.likes)
        // Once the account has it, it stops waiting.
        remote.account = YouTubeMusic.LikedRead(listOf(song1, song2), complete = true)
        a.syncLiked()
        assertEquals(emptySet<String>(), a.waitingLikes().keys)
    }

    /** A file's like is Prism's own: it never waits for the account. */
    @Test
    fun aFilesLikeNeverWaits() = withActions { a, remote, _ ->
        signedIn = true
        a.setLiked(local, true)
        assertTrue(a.waitingLikes().isEmpty())
        assertTrue(remote.likes.isEmpty())
    }

    /** #2: signing out forgets the waiting likes (the last account's); the likes stay here. */
    @Test
    fun signingOutForgetsTheWaitingLikes() = withActions { a, remote, db ->
        signedIn = true
        remote.account = YouTubeMusic.LikedRead(emptyList(), complete = true)
        a.setLiked(song1, true)
        assertEquals(setOf(song1.id), a.waitingLikes().keys)
        a.forgetAccount()
        assertTrue(a.waitingLikes().isEmpty())
        assertTrue(liked(db, song1.id))
    }

    /** #2: another account straight from the last: the last one's likes go (a file's stay), and so do its waiting likes. */
    @Test
    fun switchingAccountsTakesTheLastOnesLikesButNotFiles() = withActions { a, remote, db ->
        signedIn = true
        remote.account = YouTubeMusic.LikedRead(listOf(song2), complete = true)
        a.syncLiked()
        a.setLiked(song1, true)
        a.setLiked(local, true)
        a.switchAccount()
        assertFalse(liked(db, song1.id))
        assertFalse(liked(db, song2.id))
        assertTrue("a file's like is Prism's own", liked(db, local.id))
        assertTrue(a.waitingLikes().isEmpty())
        // The new account's likes come with its first sync; nothing of the last one's is sent to it.
        remote.likes.clear()
        remote.account = YouTubeMusic.LikedRead(listOf(song2), complete = true)
        a.syncLiked()
        assertTrue(liked(db, song2.id))
        assertFalse(liked(db, song1.id))
        assertTrue(remote.likes.isEmpty())
    }

    /**
     * #2 with #1: signed out, then a like, then another account. The sign-out forgets the last account's waiting likes,
     * the like made after it waits for the next account and reaches it.
     */
    @Test
    fun aLikeMadeAfterSigningOutSurvivesIntoTheNextSignIn() = withActions { a, remote, db ->
        val first = SignIn(cookie = "SAPISID=a", accountEmail = "first@example.com")
        val second = SignIn(cookie = "SAPISID=b", accountEmail = "second@example.com")
        fun change(from: SignIn?, to: SignIn?) {
            signedIn = to != null
            when (AccountChange.of(from, to)) {
                AccountChange.SIGNED_OUT -> a.forgetAccount()
                AccountChange.SWITCHED -> a.switchAccount()
                else -> Unit
            }
        }
        change(null, first)
        a.setLiked(song2, true) // the first account's, never landed
        change(first, null)
        a.setLiked(song1, true) // signed out
        change(null, second)
        remote.likes.clear()
        remote.account = YouTubeMusic.LikedRead(emptyList(), complete = true)
        a.syncLiked()
        assertTrue(liked(db, song1.id))
        assertEquals("only the like made signed out reaches the new account", listOf(song1.id to true), remote.likes)
    }

    /** #2: a sync that started before a sign-out keeps nothing of what it read (it was the last account's). */
    @Test
    fun aSyncCutBySigningOutKeepsNothing() = withActions { a, remote, db ->
        signedIn = true
        val reading = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        remote.beforeRead = { reading.complete(Unit); goOn.await() }
        remote.account = YouTubeMusic.LikedRead(listOf(song2), complete = true)
        val sync = async(Dispatchers.IO) { a.syncLiked() }
        reading.await()
        a.forgetAccount()
        goOn.complete(Unit)
        sync.await()
        assertFalse("the last account's likes didn't land after it went", liked(db, song2.id))
    }

    /** The kinds of change: filling in the same sign-in isn't a switch; another account (or channel) is. */
    @Test
    fun whatAChangeOfSignInIs() {
        val a = SignIn(cookie = "SAPISID=a", authUser = 0)
        assertEquals(AccountChange.SIGNED_IN, AccountChange.of(null, a))
        assertEquals(AccountChange.SIGNED_OUT, AccountChange.of(a, null))
        assertEquals(AccountChange.NONE, AccountChange.of(null, null))
        // The same session filled in (name, email, ids from YouTube's page).
        assertEquals(AccountChange.NONE, AccountChange.of(a, a.copy(accountName = "Made-up", accountEmail = "a@example.com", dataSyncId = "123||")))
        // Another channel on the same session.
        assertEquals(AccountChange.SWITCHED, AccountChange.of(a, a.copy(authUser = 1)))
        assertEquals(AccountChange.SWITCHED, AccountChange.of(a.copy(dataSyncId = "1||"), a.copy(dataSyncId = "2||")))
        // A fresh cookie for the same account; another account; not knowing.
        val withEmail = a.copy(accountEmail = "a@example.com")
        assertEquals(AccountChange.NONE, AccountChange.of(withEmail, withEmail.copy(cookie = "SAPISID=a2")))
        assertEquals(AccountChange.SWITCHED, AccountChange.of(withEmail, SignIn(cookie = "SAPISID=b", accountEmail = "b@example.com")))
        assertEquals(AccountChange.SWITCHED, AccountChange.of(a, SignIn(cookie = "SAPISID=b")))
    }

    /** #4: a like (and a lyric) made while a phone's library is being swapped in lands in the new database. */
    @Test
    fun aLikeMadeDuringASwapLandsInTheNewDatabase() = withActions { a, _, db ->
        signedIn = false
        val prepared = TestDatabases.phoneBuilt(File(tmp.newFolder("phone"), "prism.db"))
        val likeResult = AtomicReference<Any?>()
        val lyricResult = AtomicReference<Any?>()
        var threads = emptyList<Thread>()
        db.onStep = { step ->
            if (step == ReplaceStep.CLOSED) {
                threads = listOf(
                    Thread { likeResult.set(runCatching { runBlocking { a.setLiked(song1, true) } }) },
                    Thread {
                        lyricResult.set(runCatching { runBlocking { db.lyrics.put(LyricsEntity(song1.id, "made-up", synced = true, content = "[00:01.00] A made-up line", fetchedAt = 1L)) } })
                    },
                ).onEach { it.start() }
                // Both are under way while the old database is closed.
                Thread.sleep(300)
            }
        }
        db.replaceWith(prepared, tmp.newFolder("kept"))
        db.onStep = {}
        threads.forEach { it.join(10_000) }
        assertEquals(Result.success(LibraryActionResult.Done()), likeResult.get())
        assertTrue("the lyric was kept: ${lyricResult.get()}", (lyricResult.get() as Result<*>).isSuccess)
        assertTrue("in the new database", liked(db, song1.id))
        assertTrue("the phone's song is there too", runBlocking { db.db.songs().get("base") } != null)
        assertTrue(runBlocking { db.lyrics.get(song1.id, "made-up") } != null)
    }

    /**
     * #5: an unlike made while a sync runs is never undone by it. Many tries, since the moment it has to hit is short;
     * covered partly (a run that never hits the moment passes either way).
     */
    @Test
    fun anUnlikeDuringASyncIsKept() = withActions { a, remote, db ->
        signedIn = true
        remote.account = YouTubeMusic.LikedRead(listOf(song2), complete = true)
        repeat(60) {
            a.setLiked(song2, true)
            val sync = async(Dispatchers.IO) { a.syncLiked() }
            val unlike = async(Dispatchers.IO) { a.setLiked(song2, false) }
            unlike.await(); sync.await()
            assertFalse("unliked during sync $it", liked(db, song2.id))
            assertNull(a.waitingLikes()[song2.id]?.takeIf { w -> w.liked })
        }
    }
    /**
     * "Download liked songs automatically" (owner 2026-12-14: on, as on the phone): a like made here downloads; a sync
     * downloads only the likes this computer didn't have, and the first sync downloads none, so the whole list never
     * comes down at once. A file on this computer, or the switch off, downloads nothing.
     */
    @Test
    fun likedSongsDownloadThePhonesWay() = withActions { a, remote, _ ->
        signedIn = true
        downloadLikes = true
        remote.account = YouTubeMusic.LikedRead(listOf(song2), complete = true)
        a.syncLiked()
        assertEquals("the first sync downloads nothing", emptyList<String>(), downloaded.toList())
        a.setLiked(song1, true)
        a.setLiked(local, true)
        assertEquals("a like made here", listOf(song1.id), downloaded.toList())
        val song3 = Song("vid_3", "Made-up Lantern", listOf(ArtistRef("Coastline")), durationSec = 150)
        remote.account = YouTubeMusic.LikedRead(listOf(song3, song1, song2), complete = true)
        a.syncLiked()
        assertEquals("a like from another device", listOf(song1.id, song3.id), downloaded.toList())
        downloadLikes = false
        val song4 = Song("vid_4", "Made-up Ember", listOf(ArtistRef("Lumen Bay")), durationSec = 170)
        a.setLiked(song4, true)
        remote.account = YouTubeMusic.LikedRead(listOf(song4, song3, song1, song2, Song("vid_5", "Made-up Tide", listOf(ArtistRef("Me")))), complete = true)
        a.syncLiked()
        assertEquals("switched off", listOf(song1.id, song3.id), downloaded.toList())
        a.setLiked(song1, false)
        assertEquals("an unlike downloads nothing", 2, downloaded.size)
    }

    /**
     * Neon's review (14 Dec): the first read is kept per account, not read from the likes here. A like made signed out,
     * a file's like, or the last account's likes left here never make a sign-in download the whole list.
     */
    @Test
    fun aSignInNeverDownloadsTheWholeList() = withActions { a, remote, _ ->
        downloadLikes = true
        signedIn = false
        a.setLiked(local, true)
        val song3 = Song("vid_3", "Made-up Lantern", listOf(ArtistRef("Coastline")), durationSec = 150)
        signedIn = true
        remote.account = YouTubeMusic.LikedRead(listOf(song2, song3), complete = true)
        a.syncLiked()
        assertEquals("first read with a file liked here", emptyList<String>(), downloaded.toList())
        // Signed out and in again (another account, or the same): its first read downloads nothing either.
        a.forgetAccount()
        remote.account = YouTubeMusic.LikedRead(listOf(song1, song2, song3), complete = true)
        a.syncLiked()
        assertEquals("first read after signing in again", emptyList<String>(), downloaded.toList())
        val song4 = Song("vid_4", "Made-up Ember", listOf(ArtistRef("Lumen Bay")), durationSec = 170)
        remote.account = YouTubeMusic.LikedRead(listOf(song4, song1, song2, song3), complete = true)
        a.syncLiked()
        assertEquals("then new likes do", listOf(song4.id), downloaded.toList())
    }

    /** A16 retest of 7bfa0534: a like or an unlike starts home sync (a scan in a few seconds), as a dislike or a tag does. */
    @Test
    fun aLikeOrAnUnlikeSignalsHomeSync() = withActions { a, _, _ ->
        val signals = java.util.concurrent.atomic.AtomicInteger()
        val before = com.prism.music.sync.SyncSignal.listener
        com.prism.music.sync.SyncSignal.listener = { signals.incrementAndGet() }
        try {
            a.setLiked(song1, true)
            assertEquals(1, signals.get())
            a.setLiked(song1, false)
            assertEquals(2, signals.get())
        } finally {
            com.prism.music.sync.SyncSignal.listener = before
        }
    }
}
