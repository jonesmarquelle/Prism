package com.prism.music

import android.content.Context
import androidx.room.Room
import com.prism.music.data.PrismLibrary
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.looks.LookStore
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.sync.Change
import com.prism.music.sync.DataKind
import com.prism.music.sync.DbKinds
import com.prism.music.sync.HeldReason
import com.prism.music.sync.ItemKey
import com.prism.music.sync.LibraryKinds
import com.prism.music.sync.LookKinds
import com.prism.music.sync.Member
import com.prism.music.sync.MemorySyncStorage
import com.prism.music.sync.PrefsKinds
import com.prism.music.sync.RoomSyncDb
import com.prism.music.sync.Stamp
import com.prism.music.sync.SyncBatch
import com.prism.music.sync.SyncEngine
import com.prism.music.sync.SyncKinds
import com.prism.music.sync.SyncStore
import com.prism.music.sync.UserLyricsKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/**
 * Review S-1: a value another device sent that this build can't read is refused (the kind throws), never skipped. A
 * skipped one is marked delivered, and the next scan reads it as deleted here and deletes it on every device; a refused
 * one waits in the sync store (APP_REFUSED) until a build that reads it comes. Every kind with rows is checked, and a
 * value that reads still lands.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class SyncAdaptersRefuseTest {
    private val app = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val dir = File(app.filesDir, "refuse").apply { deleteRecursively(); mkdirs() }
    private val dbs = ArrayList<PrismDatabase>()

    @After fun end() {
        scope.cancel()
        dbs.forEach { it.close() }
        dir.deleteRecursively()
    }

    private fun song(id: String) = Song(id, "Made-up $id", listOf(ArtistRef("Made-up Artist", "UCmadeup")), durationSec = 200)
    private fun songJson(id: String) = LibraryKinds.memberOf(song(id))!!.value

    private fun refuses(what: String, block: () -> Unit) {
        try { block() } catch (e: Exception) { return }
        fail("$what: taken quietly instead of refused")
    }

    private fun prefs(name: String) = app.getSharedPreferences("refuse-$name", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    // ---------------------------------------------------------------- The library file's kinds

    @Test
    fun albumsKindRefusesAnAlbumItCantReadAndTheEngineHoldsIt() {
        val lib = PrismLibrary(File(dir, "library"))
        val albums = LibraryKinds.Albums(lib)
        refuses("a title that's a number") { albums.applyIncoming(mapOf("x" to """{"id":"x","title":5}""")) }
        refuses("another album's id") { albums.applyIncoming(mapOf("x" to """{"id":"y","title":"Y","subtitle":"","savedAt":1}""")) }
        assertTrue(lib.albums.value.isEmpty())
        albums.applyIncoming(mapOf("MPREb_ok" to """{"id":"MPREb_ok","title":"Made-up","subtitle":"Album","savedAt":1}"""))
        assertEquals(listOf("MPREb_ok"), lib.albums.value.map { it.id })

        // Through the engine: held as the app's refusal, and the scan sends no deletion for it.
        val store = SyncStore.open(MemorySyncStorage(), { "this" }, { 1_800_000_000_000L })
        val engine = SyncEngine(store, listOf<DataKind>(albums))
        engine.scan()
        val h = store.hello("other")
        val bad = Change(1, SyncKinds.ALBUM, "MPREb_bad", Stamp(1_800_000_000_000L, 0, "other"), """{"id":"MPREb_bad","title":5}""")
        val good = Change(2, SyncKinds.ALBUM, "MPREb_two", Stamp(1_800_000_000_000L, 1, "other"), """{"id":"MPREb_two","title":"Two","subtitle":"Album","savedAt":2}""")
        engine.receive(SyncBatch("other", listOf(bad, good), mapOf("other" to 2L), answers = h.fingerprint()), "other")
        assertTrue("the album that reads lands", lib.isSaved("MPREb_two"))
        val scanned = engine.scan()
        assertTrue("no deletion for the album this build can't read: $scanned", scanned.none { it.id == "MPREb_bad" })
        assertEquals(HeldReason.APP_REFUSED, engine.heldItems()[ItemKey(SyncKinds.ALBUM, "MPREb_bad")]?.reason)
        assertTrue(store.value(SyncKinds.ALBUM, "MPREb_bad") != null)
    }

    @Test
    fun libraryKindsRefuseWhatTheyCantRead() {
        val lib = PrismLibrary(File(dir, "library"))
        val id = lib.create("Made-up list", listOf(song("aaaaaaaaaaa")))
        val before = lib.lists.value
        refuses("playlist details") { LibraryKinds.Playlists(lib).applyIncoming(mapOf(id to """{"title":7}""")) }
        refuses("a folder") { LibraryKinds.Folders(lib).applyIncoming(mapOf("folder:x" to """{"name":{}}""")) }
        refuses("a saved playlist") { LibraryKinds.SavedPlaylists(lib).applyIncoming(mapOf("PLx" to """{"id":"PLx","title":3}""")) }
        refuses("a saved playlist under another id") {
            LibraryKinds.SavedPlaylists(lib).applyIncoming(mapOf("PLx" to """{"id":"PLy","title":"Y","subtitle":"","savedAt":1}"""))
        }
        val songs = LibraryKinds.PlaylistSongs(lib)
        refuses("one song of the list that doesn't read") {
            songs.applyIncoming(mapOf(id to listOf(Member("bbbbbbbbbbb", songJson("bbbbbbbbbbb")), Member("ccccccccccc", "{not json"))))
        }
        refuses("a song under another id") {
            songs.applyIncoming(mapOf(id to listOf(Member("bbbbbbbbbbb", songJson("ccccccccccc")))))
        }
        assertEquals("nothing changed", before, lib.lists.value)
        assertTrue(lib.folders.value.isEmpty() && lib.savedPlaylists().isEmpty())
        // What reads still lands.
        songs.applyIncoming(mapOf(id to listOf(Member("bbbbbbbbbbb", songJson("bbbbbbbbbbb")))))
        assertEquals(listOf("bbbbbbbbbbb"), lib.list(id)!!.songs.map { it.id })
        LibraryKinds.Folders(lib).applyIncoming(mapOf("folder:x" to """{"name":"Made-up","createdAt":1}"""))
        assertEquals(listOf("folder:x"), lib.folders.value.map { it.id })
    }

    // ---------------------------------------------------------------- Prefs files, lyrics, Looks, settings, the database

    @Test
    fun prefsKindsRefuseWhatTheyCantRead() {
        val best = prefs("best")
        refuses("a best part that isn't a number") { PrefsKinds.BestParts({ best }).applyIncoming(mapOf("aaaaaaaaaaa" to "soon")) }
        val offsets = prefs("offsets")
        refuses("an offset out of range") { PrefsKinds.LyricOffsets({ offsets }).applyIncoming(mapOf("aaaaaaaaaaa" to "99999999")) }
        val versions = prefs("versions")
        refuses("a version pick without a song") { PrefsKinds.SongVersions({ versions }).applyIncoming(mapOf("aaaaaaaaaaa" to "nothing")) }
        val dislikes = prefs("dislikes")
        refuses("a dislike that isn't \"1\"") { PrefsKinds.Dislikes({ dislikes }).applyIncoming(mapOf("aaaaaaaaaaa" to "2")) }
        val exclusions = prefs("exclusions")
        refuses("an exclusion") { PrefsKinds.Exclusions({ exclusions }).applyIncoming(mapOf("songs/aaaaaaaaaaa" to "{}")) }
        val artists = prefs("artists")
        refuses("a starred artist") { PrefsKinds.FavoriteArtists({ artists }).applyIncoming(mapOf("UCx" to """{"id":"UCy","name":"Y"}""")) }
        for (p in listOf(best, offsets, versions, dislikes, exclusions, artists)) assertTrue("nothing written", p.all.isEmpty())
        // What reads still lands, in the same call as nothing else.
        PrefsKinds.BestParts({ best }).applyIncoming(mapOf("aaaaaaaaaaa" to "42000"))
        assertEquals(42_000L, best.getLong("aaaaaaaaaaa", 0))
        PrefsKinds.Dislikes({ dislikes }).applyIncoming(mapOf("aaaaaaaaaaa" to "1"))
        assertEquals(setOf("aaaaaaaaaaa"), dislikes.getStringSet("ids", null))

        val kept = HashMap<String, String>()
        val book = object : PrefsKinds.CoverBook {
            override fun kept() = HashMap(kept)
            override fun applySynced(changed: Map<String, String?>) { for ((k, v) in changed) if (v == null) kept.remove(k) else kept[k] = v }
        }
        refuses("a cover that isn't a web address") { PrefsKinds.Covers(book).applyIncoming(mapOf("song:aaaaaaaaaaa" to "own:photo.jpg")) }
        assertTrue(kept.isEmpty())
        PrefsKinds.Covers(book).applyIncoming(mapOf("song:aaaaaaaaaaa" to "https://lh3.googleusercontent.com/made-up"))
        assertEquals(1, kept.size)

        val settings = SettingsRepository(app, scope)
        refuses("a kept playlist that isn't \"1\"") { PrefsKinds.KeptPlaylists(settings).applyIncoming(mapOf("PLmadeup" to "yes")) }
    }

    @Test
    fun lyricsLooksAndSettingsRefuseWhatTheyCantRead() {
        val lyrics = UserLyricsStore(File(dir, "lyrics"))
        refuses("lyrics without line times") { UserLyricsKind { lyrics }.applyIncoming(mapOf("aaaaaaaaaaa" to "made-up words, no times")) }
        assertTrue(lyrics.all().isEmpty())
        UserLyricsKind { lyrics }.applyIncoming(mapOf("aaaaaaaaaaa" to "[00:01.00]made-up line"))
        assertEquals(setOf("aaaaaaaaaaa"), lyrics.all().keys)

        val settings = SettingsRepository(app, scope)
        val looks = LookStore(app, settings, scope)
        refuses("a Look that doesn't read") { LookKinds.Looks({ looks }, { true }).applyIncoming(mapOf("my-made-up" to "{\"name\":")) }
        assertTrue(looks.syncedLooks().isEmpty())
        val name = LookKinds.SYNCED.first()
        refuses("a setting whose value doesn't read") { LookKinds.Settings(settings, { true }).applyIncoming(mapOf(name to "i:not a number")) }
        refuses("a setting of no known type") { LookKinds.Settings(settings, { true }).applyIncoming(mapOf(name to "zz")) }
    }

    /** A Look that reads but can't be saved (a full disk) is refused too: taken quietly, it would read as deleted here. */
    @Test
    fun aLookThatCantBeSavedIsRefused() {
        val looks = LookStore(app, SettingsRepository(app, scope), scope)
        val value = """{"id":"my-made-up","name":"Made-up"}"""
        // A folder where the Look's file goes: the write fails.
        val blocked = File(app.filesDir, "looks/my-made-up.json").apply { mkdirs() }
        refuses("a Look that can't be saved") { LookKinds.Looks({ looks }, { true }).applyIncoming(mapOf("my-made-up" to value)) }
        assertTrue(looks.syncedLooks().isEmpty())
        blocked.delete()
        LookKinds.Looks({ looks }, { true }).applyIncoming(mapOf("my-made-up" to value))
        assertEquals(setOf("my-made-up"), looks.syncedLooks().keys)
    }

    @Test
    fun databaseKindsRefuseWhatTheyCantRead() {
        val db = Room.inMemoryDatabaseBuilder(app, PrismDatabase::class.java).allowMainThreadQueries().build().also { dbs += it }
        val sdb = RoomSyncDb(db)
        val store: () -> SyncStore? = { null }
        refuses("a like that doesn't read") { DbKinds.LikesKind(sdb, store).applyIncoming(mapOf("aaaaaaaaaaa" to "{\"at\":\"when\"}")) }
        refuses("a like for a song unknown here that brings none") { DbKinds.LikesKind(sdb, store).applyIncoming(mapOf("aaaaaaaaaaa" to "{\"at\":5}")) }
        refuses("a tag that doesn't read") { DbKinds.TagsKind(sdb, store).applyIncoming(mapOf("chill/aaaaaaaaaaa" to "[]")) }
        assertTrue(DbKinds.LikesKind(sdb, store).rows()!!.isEmpty())
        assertTrue(DbKinds.TagsKind(sdb, store).rows().isEmpty())
        // A like that brings its song lands.
        val like = LibraryKinds.json.encodeToString(DbKinds.SyncLike.serializer(), DbKinds.SyncLike(5, song("aaaaaaaaaaa")))
        DbKinds.LikesKind(sdb, store).applyIncoming(mapOf("aaaaaaaaaaa" to like))
        assertEquals(setOf("aaaaaaaaaaa"), DbKinds.LikesKind(sdb, store).rows()!!.keys)
    }

}
