package com.prism.music

import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import com.prism.music.data.PrismLibrary
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.toEntity
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.sync.LookKinds
import com.prism.music.sync.PhoneSync
import com.prism.music.sync.SyncKinds
import com.prism.music.sync.SyncTransport
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncPeer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Phone/desktop sync on the phone's own stores (PhoneSync): two phones' worth of stores in one test (each its own library,
 * prefs files, database and lyrics; the settings store is the process's one, so only the phone's side is read for it).
 * Every kind goes across and back, the play and history hooks record, and the per-device settings never go.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class PhoneSyncTest {
    private val app = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val settings by lazy { SettingsRepository(app, scope) }
    private val dbs = ArrayList<PrismDatabase>()

    @After fun end() {
        scope.cancel()
        dbs.forEach { it.close() }
    }

    private val phonePeer = SyncPeer("phone", "Made-up Phone")
    private val otherPeer = SyncPeer("other", "Made-up Tablet")

    private fun song(id: String) = Song(id, "Made-up $id", listOf(ArtistRef("Made-up Artist", "UCmadeup")), durationSec = 200)

    /** A prefs file that can stop taking writes (a full disk): what's handed in then throws and waits in the engine. */
    class Breakable(val real: SharedPreferences) : SharedPreferences by real {
        @Volatile var broken = false
        override fun edit(): SharedPreferences.Editor { check(!broken) { "made-up full disk" }; return real.edit() }
    }

    inner class Device(val name: String, val me: SyncPeer, other: SyncPeer) {
        val dir = File(app.filesDir, "dev-$name").apply { deleteRecursively(); mkdirs() }
        val library = PrismLibrary(File(dir, "library"))
        private val wrapped = HashMap<String, Breakable>()
        val prefs = { n: String -> synchronized(wrapped) { wrapped.getOrPut(n) { Breakable(app.getSharedPreferences("$name-$n", Context.MODE_PRIVATE)) } } }
        val db: PrismDatabase = Room.inMemoryDatabaseBuilder(app, PrismDatabase::class.java).allowMainThreadQueries().build().also { dbs += it }
        val lyrics = UserLyricsStore(File(dir, "lyrics"))
        val pairings = MemorySyncPairings().apply { pair(other.id, "made-up-key"); mark(other) }
        val sync = PhoneSync(dir, PhoneSync.Parts(library, settings, prefs, db, null, { null }, { lyrics }), pairings, scope, debounceMs = 100, log = {})
        val runner get() = sync.runner
    }

    private fun pair(a: Device, b: Device) {
        a.runner.transport = SyncTransport { _, bytes -> b.runner.serve(a.me, bytes) }
        b.runner.transport = SyncTransport { _, bytes -> a.runner.serve(b.me, bytes) }
    }

    private fun devices(): Pair<Device, Device> {
        val phone = Device("phone", phonePeer, otherPeer)
        val other = Device("other", otherPeer, phonePeer)
        pair(phone, other)
        return phone to other
    }

    /**
     * A like that came over home sync is noted as another device's, and the Liked songs playlist (which writes to the
     * account) leaves it out, also once signed in with an account read that stopped short (the like stays here, not on
     * the account). One liked here, or seen on the account, is the listener's own again.
     */
    @Test
    fun aLikeFromAnotherDeviceNeverGoesInTheLikedSongsPlaylist() = runBlocking {
        val (phone, other) = devices()
        other.db.songs().upsert(song("vid_cccccc3").toEntity().copy(liked = true, likedAt = 1_000))
        assertEquals(1, phone.runner.syncAll())
        assertEquals(1, phone.runner.syncAll())
        assertTrue(phone.db.songs().get("vid_cccccc3")!!.liked)
        val received = phone.prefs(PhoneSync.RECEIVED_LIKES)
        assertEquals(setOf("vid_cccccc3"), PhoneSync.receivedLikes(received))
        // Signed in afterwards; the account's read stopped short, so the like stays here. The playlist leaves it out.
        val liked = phone.db.songs().liked().map { it.id }
        assertEquals(listOf("vid_aaaaaa1"), com.prism.music.data.LikedPlaylist.mirrorIds(listOf("vid_aaaaaa1") + liked, liked.toSet(), PhoneSync.receivedLikes(received)))
        // Liked here (or read from the account): the listener's own, so it goes in.
        PhoneSync.noteReceivedLikes(received, remove = listOf("vid_cccccc3"))
        assertEquals(listOf("vid_aaaaaa1", "vid_cccccc3"), com.prism.music.data.LikedPlaylist.mirrorIds(listOf("vid_aaaaaa1") + liked, liked.toSet(), PhoneSync.receivedLikes(received)))
    }

    @Test
    fun everyPhoneKindGoesAcrossAndBack() = runBlocking {
        val (phone, other) = devices()
        val list = phone.library.create("Made-up road trip", listOf(song("vid_aaaaaa1"), song("vid_bbbbbb2")))
        phone.prefs(PhoneSync.BEST_PARTS).edit().putLong("vid_aaaaaa1", 42_000).commit()
        phone.prefs(PhoneSync.LYRIC_OFFSETS).edit().putLong("vid_aaaaaa1", -300).commit()
        phone.prefs(PhoneSync.DISLIKES).edit().putStringSet("ids", setOf("vid_cccccc3")).commit()
        phone.lyrics.put("vid_aaaaaa1", "[00:01.00]A made-up line")
        phone.db.songs().upsert(song("vid_aaaaaa1").toEntity())
        val play = PlayEventEntity(songId = "vid_aaaaaa1", timestamp = 1_700_000_000_000, playedMs = 90_000)
        phone.db.plays().insert(play)

        assertEquals(1, phone.runner.runFirstSync(otherPeer).let { if (it) 1 else 0 })
        assertEquals(listOf("vid_aaaaaa1", "vid_bbbbbb2"), other.library.list(list)!!.songs.map { it.id })
        assertEquals(42_000L, other.prefs(PhoneSync.BEST_PARTS).getLong("vid_aaaaaa1", -1))
        assertEquals(-300L, other.prefs(PhoneSync.LYRIC_OFFSETS).getLong("vid_aaaaaa1", 0))
        assertEquals(setOf("vid_cccccc3"), other.prefs(PhoneSync.DISLIKES).getStringSet("ids", null))
        assertEquals("[00:01.00]A made-up line", other.lyrics.get("vid_aaaaaa1"))
        assertEquals(1, other.db.plays().events(0, Long.MAX_VALUE).size)

        // Back the other way, and a removal.
        other.library.add(list, listOf(song("vid_dddddd4")))
        other.prefs(PhoneSync.LYRIC_OFFSETS).edit().putLong("vid_aaaaaa1", 250).commit()
        assertEquals(1, other.runner.syncAll())
        assertEquals(listOf("vid_aaaaaa1", "vid_bbbbbb2", "vid_dddddd4"), phone.library.list(list)!!.songs.map { it.id })
        assertEquals(250L, phone.prefs(PhoneSync.LYRIC_OFFSETS).getLong("vid_aaaaaa1", 0))
        phone.library.delete(list)
        assertEquals(1, phone.runner.syncAll())
        assertNull(other.library.list(list))
    }

    @Test
    fun playsAndRemovalsFromTheHooksGoAcrossWithoutDoubles() = runBlocking {
        val (phone, other) = devices()
        phone.runner.runFirstSync(otherPeer)
        val e = PlayEventEntity(songId = "vid_eeeeee5", timestamp = 1_700_000_100_000, playedMs = 120_000)
        phone.db.songs().upsert(song("vid_eeeeee5").toEntity())
        phone.db.plays().insert(e)
        phone.sync.recordPlay(e, phone.db.songs().get("vid_eeeeee5"))?.join()
        phone.runner.syncAll()
        phone.runner.syncAll()
        other.runner.syncAll()
        assertEquals(1, other.db.plays().events(0, Long.MAX_VALUE).count { it.songId == "vid_eeeeee5" })
        assertTrue("the song came with its play", other.db.songs().get("vid_eeeeee5") != null)
        // "Remove from history" on the phone: gone on the other too.
        val stored = phone.db.plays().events(0, Long.MAX_VALUE).filter { it.songId == "vid_eeeeee5" }
        phone.sync.playsRemoved(stored)?.join()
        phone.runner.syncAll()
        assertEquals(0, other.db.plays().events(0, Long.MAX_VALUE).count { it.songId == "vid_eeeeee5" })
    }

    @Test
    fun perDeviceSettingsAndLibraryLayoutNeverLeaveAndTheSwitchGatesLooks() = runBlocking {
        val (phone, _) = devices()
        settings.editNow { }
        settings.setSyncLookSettings(true)
        settings.editNow { }
        val engine = phone.runner.engine()!!
        engine.scan()
        val sent = engine.store.live(SyncKinds.SETTING).keys
        // Nothing per device goes, the switch itself included, nor the library's layout (decision 6).
        for (name in LookKinds.PER_DEVICE) assertFalse(name, name in sent)
        assertFalse("sync_look_settings" in sent)
        assertFalse("library_view" in sent)
        assertTrue(sent.all { it in LookKinds.SYNCED })
        // Switched off, the Looks and settings kinds read nothing at all (never "all deleted").
        settings.setSyncLookSettings(false)
        settings.editNow { }
        val gated = phone.sync.kinds.first { it.name == SyncKinds.SETTING } as com.prism.music.sync.RegisterKind
        assertNull(gated.rows())
        settings.setSyncLookSettings(true)
        settings.editNow { }
    }

    @Test
    fun localFilesNeverLeaveAndAnEmptyBatchWipesNothing() = runBlocking {
        val (phone, other) = devices()
        val list = phone.library.create("Made-up mixed", listOf(song("vid_ffffff6"), Song("local:42", "My own file")))
        phone.runner.runFirstSync(otherPeer)
        assertEquals(listOf("vid_ffffff6"), other.library.list(list)!!.songs.map { it.id })
        // The phone keeps its own file where it was.
        assertEquals(listOf("vid_ffffff6", "local:42"), phone.library.list(list)!!.songs.map { it.id })
        // An empty batch for every kind changes nothing.
        for (k in phone.sync.kinds) when (k) {
            is com.prism.music.sync.RegisterKind -> k.applyIncoming(emptyMap())
            is com.prism.music.sync.ListKind -> k.applyIncoming(emptyMap())
        }
        assertEquals(listOf("vid_ffffff6", "local:42"), phone.library.list(list)!!.songs.map { it.id })
    }

    /** Every kind takes the same changes twice (the engine retries item by item after a failure) and ends the same. */
    @Test
    fun everyPhoneKindTakesTheSameChangesTwiceAndEndsTheSame() = runBlocking {
        val (phone, other) = devices()
        val list = phone.library.create("Made-up twice", listOf(song("vid_aaaaaa1"), song("vid_bbbbbb2")))
        phone.library.createFolder("Made-up folder", list)
        phone.library.saveAlbum(com.prism.music.data.SavedAlbum("MPREb_madeup1", "Made-up Album", "Made-up Artist", "https://lh3.googleusercontent.com/x", savedAt = 5))
        phone.library.savePlaylist(com.prism.music.data.SavedPlaylist("VLPLmadeup1", "Made-up Playlist", "Someone", savedAt = 6))
        phone.prefs(PhoneSync.BEST_PARTS).edit().putLong("vid_aaaaaa1", 42_000).commit()
        phone.prefs(PhoneSync.LYRIC_OFFSETS).edit().putLong("vid_aaaaaa1", -300).commit()
        phone.prefs(PhoneSync.VERSIONS).edit().putString("vid_aaaaaa1", "vid_cccccc3\tMade-up live\t").commit()
        phone.prefs(PhoneSync.DISLIKES).edit().putStringSet("ids", setOf("vid_cccccc3")).commit()
        phone.prefs(PhoneSync.ARTIST_PREFS).edit().putString("favorites", """[{"id":"UCstar","name":"Made-up Star","at":7}]""").commit()
        phone.lyrics.put("vid_aaaaaa1", "[00:01.00]A made-up line")
        phone.db.songs().upsert(song("vid_aaaaaa1").toEntity())
        phone.db.tags().add(listOf(com.prism.music.data.db.SongTagEntity("gym", "vid_aaaaaa1", 10)))
        phone.db.plays().insert(PlayEventEntity(songId = "vid_aaaaaa1", timestamp = 1_700_000_000_000, playedMs = 90_000))
        val engine = phone.runner.engine()!!
        engine.scan()
        val tried = ArrayList<String>()
        val deletions = ArrayList<() -> Unit>()
        for (k in other.sync.kinds) {
            when (k) {
                is com.prism.music.sync.RegisterKind -> {
                    val mine = phone.sync.kinds.first { it.name == k.name } as com.prism.music.sync.RegisterKind
                    val incoming: Map<String, String?> = mine.rows() ?: engine.store.live(k.name)
                    if (incoming.isEmpty()) continue
                    tried += k.name
                    val read = { if (k.name == SyncKinds.PLAY) runBlocking { other.db.plays().events(0, Long.MAX_VALUE).map { it.songId to it.timestamp } }.toString() else { if (k.name == SyncKinds.SETTING || k.name == SyncKinds.LOOK) runBlocking { settings.editNow { } }; k.rows().toString() } }
                    k.applyIncoming(incoming)
                    val once = read()
                    k.applyIncoming(incoming)
                    assertEquals("${k.name} twice", once, read())
                    // Deletions after every kind's additions, lists before their owners.
                    deletions += {
                        val gone = mapOf(incoming.keys.first() to null)
                        k.applyIncoming(gone)
                        val deleted = read()
                        k.applyIncoming(gone)
                        assertEquals("${k.name} deleted twice", deleted, read())
                    }
                }
                is com.prism.music.sync.ListKind -> {
                    val incoming = (phone.sync.kinds.first { it.name == k.name } as com.prism.music.sync.ListKind).lists()!!
                    tried += k.name
                    k.applyIncoming(incoming)
                    val once = k.lists()
                    k.applyIncoming(incoming)
                    assertEquals("${k.name} twice", once, k.lists())
                }
            }
        }
        deletions.reversed().forEach { it() }
        for (name in listOf(SyncKinds.PLAYLIST, SyncKinds.PLAYLIST_SONG, SyncKinds.FOLDER, SyncKinds.ALBUM, SyncKinds.SAVED_PLAYLIST, SyncKinds.BEST_PART,
            SyncKinds.LYRIC_OFFSET, SyncKinds.SONG_VERSION, SyncKinds.DISLIKE, SyncKinds.FAVORITE_ARTIST, SyncKinds.TAG, SyncKinds.PLAY, SyncKinds.USER_LYRICS)) {
            assertTrue("$name was tried", name in tried)
        }
    }

    /**
     * A change that can't be saved yet waits (the engine's quarantine) while the app's value is still read; an edit made
     * on the phone meanwhile is the newer one and wins on both devices once saving works again.
     */
    @Test
    fun aLocalEditMadeWhileAChangeWaitsIsKept() = runBlocking {
        val (phone, other) = devices()
        other.prefs(PhoneSync.LYRIC_OFFSETS).edit().putLong("vid_aaaaaa1", 100).commit()
        assertTrue(other.runner.runFirstSync(phonePeer))
        assertEquals(100L, phone.prefs(PhoneSync.LYRIC_OFFSETS).getLong("vid_aaaaaa1", 0))
        val offsets = phone.prefs(PhoneSync.LYRIC_OFFSETS)
        offsets.broken = true
        Thread.sleep(5)
        other.prefs(PhoneSync.LYRIC_OFFSETS).edit().putLong("vid_aaaaaa1", 200).commit()
        assertEquals(1, other.runner.syncAll())
        assertEquals(100L, offsets.getLong("vid_aaaaaa1", 0))
        assertTrue(phone.runner.engine()!!.quarantined().any { it.kind == SyncKinds.LYRIC_OFFSET })
        // Meanwhile the listener nudges the offset on the phone (the player writes it straight to the file).
        Thread.sleep(5)
        offsets.real.edit().putLong("vid_aaaaaa1", 300).commit()
        offsets.broken = false
        assertEquals(1, phone.runner.syncAll())
        assertEquals(300L, offsets.getLong("vid_aaaaaa1", 0))
        assertEquals(300L, other.prefs(PhoneSync.LYRIC_OFFSETS).getLong("vid_aaaaaa1", 0))
        assertTrue(phone.runner.engine()!!.quarantined().isEmpty())
    }
}
