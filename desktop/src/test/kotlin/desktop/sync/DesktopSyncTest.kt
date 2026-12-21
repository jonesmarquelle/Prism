package desktop.sync

import android.content.FilePrefsContext
import android.content.SharedPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.prism.music.data.PrismLibrary
import com.prism.music.data.SavedAlbum
import com.prism.music.data.SavedPlaylist
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.SongEntity
import com.prism.music.data.db.SongTagEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.foryou.Excluded
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookStore
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.sync.DbKinds
import com.prism.music.sync.ListKind
import com.prism.music.sync.Plays
import com.prism.music.sync.PrefsKinds
import com.prism.music.sync.RegisterKind
import com.prism.music.sync.SyncKinds
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.SyncStore
import com.prism.music.sync.SyncLimits
import com.prism.music.sync.SyncFailure
import com.prism.music.sync.SyncStatus
import com.prism.music.sync.control.SyncState
import com.prism.music.sync.SyncTransport
import com.prism.music.sync.FileSyncStorage
import desktop.data.DesktopDatabase
import desktop.data.DesktopPaths
import desktop.data.DesktopSettings
import desktop.data.backup.BackupKit
import desktop.data.backup.DesktopBackup
import desktop.data.backup.PhoneParts
import desktop.data.extras.OwnBestParts
import desktop.data.extras.OwnCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipFile

/**
 * Sync between a phone and this computer, on the real stores: the desktop's wiring ([DesktopSync.kinds]) on one side, and
 * the same shared kinds on a phone-shaped side on the other (its prefs kept typed, as Android keeps them: a best part a
 * Long, dislikes a set). The transport is a fake that hands each request to the other side's runner. Made-up data only.
 */
class DesktopSyncTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val opened = ArrayList<AutoCloseable>()

    @After fun end() {
        scope.cancel()
        opened.reversed().forEach { runCatching { it.close() } }
    }

    /** Android's saved preferences, in memory: each value of its own kind (a Long, a set), as the phone reads them. */
    class TypedPrefs : SharedPreferences {
        val map = java.util.concurrent.ConcurrentHashMap<String, Any>()
        /** A store that fails to write (a full disk): what's handed in throws, and waits in the engine. */
        @Volatile var broken = false
        override fun getString(key: String, def: String?) = map[key] as? String ?: def
        override val all: Map<String, *> get() = HashMap(map)
        override fun getLong(key: String, def: Long) = map[key] as? Long ?: def
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, def: Set<String>?) = map[key] as? Set<String> ?: def
        override fun contains(key: String) = map.containsKey(key)
        override fun edit() = object : SharedPreferences.Editor {
            val puts = LinkedHashMap<String, Any?>()
            override fun putString(key: String, value: String?) = apply { puts[key] = value }
            override fun putLong(key: String, value: Long) = apply { puts[key] = value }
            override fun putInt(key: String, value: Int) = apply { puts[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
            override fun putStringSet(key: String, value: Set<String>?) = apply { puts[key] = value?.toSet() }
            override fun remove(key: String) = apply { puts[key] = null }
            override fun clear() = apply { map.clear() }
            override fun apply() { commit() }
            override fun commit(): Boolean { check(!broken) { "made-up full disk" }; puts.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }; return true }
        }
    }

    /** One device: its stores, its kinds and its runner. [phone]: prefs kept typed (Android's way) instead of the desktop's files. */
    inner class Device(name: String, val me: SyncPeer, other: SyncPeer, phone: Boolean, limits: SyncLimits = SyncLimits.DESKTOP) {
        val dir: File = Files.createTempDirectory(DesktopPaths.dataDir.toPath(), "$name-").toFile()
        val library = PrismLibrary(File(dir, "library"))
        val settings: SettingsRepository = DesktopSettings.open(dir, scope)
        private val typed = HashMap<String, TypedPrefs>()
        /** The phone-shaped side's own prefs file [n] (to break it, or edit it underneath). */
        fun typed(n: String): TypedPrefs = synchronized(typed) { typed.getOrPut(n) { TypedPrefs() } }
        private val files = FilePrefsContext(File(dir, "prefs"))
        val prefs: (String) -> SharedPreferences = if (phone) { n -> synchronized(typed) { typed.getOrPut(n) { TypedPrefs() } } } else { n -> files.getSharedPreferences(n, 0) }
        val db: DesktopDatabase = DesktopDatabase.open(File(dir, "prism.db")).also { opened += it }
        val covers = OwnCovers(File(dir, "covers"))
        val bestParts = OwnBestParts(prefs(DesktopSync.BEST_PARTS))
        val looks = LookStore(FilePrefsContext(File(dir, "looks")), settings, scope)
        val lyrics = UserLyricsStore(File(dir, UserLyricsStore.DIR))
        val peers = MemorySyncPairings().apply { pair(other.id, "made-up-key"); mark(other) }
        /** Signed in to YouTube: likes go only through the account then, not over home sync. */
        @Volatile var signedIn = false
        /** What the runner logged. */
        val logs: MutableList<String> = java.util.Collections.synchronizedList(ArrayList())
        val sync = DesktopSync(
            dir, DesktopSync.Parts(library, settings, prefs, db, { covers }, { bestParts }, { looks }, { lyrics }), scope, peers, debounceMs = 100, firstSyncYields = !phone, log = { logs += it }, limits = limits,
            signedIn = { signedIn },
        )
        val runner get() = sync.runner

        fun register(kind: String) = sync.kinds.first { it.name == kind } as RegisterKind
        fun list(kind: String) = sync.kinds.first { it.name == kind } as ListKind
        fun setting(name: String) = settings.prefsNow.value.asMap().entries.firstOrNull { it.key.name == name }?.value

        /** Waits for the settings writer, so what was set is read back. */
        fun settled() = runBlocking { settings.editNow { } }

        fun play(songId: String, at: Long, ms: Long = 60_000) {
            val e = PlayEventEntity(songId = songId, timestamp = at, playedMs = ms)
            db.write { d ->
                if (d.songs().get(songId) == null) d.songs().upsert(song(songId).toEntity())
                d.plays().insert(e)
            }
            runBlocking { sync.recordPlay(e, db.read { d -> d.songs().get(songId) })?.join() }
        }

        fun plays(): List<Pair<String, Long>> = db.read { d -> d.plays().events(0, Long.MAX_VALUE) }.map { it.songId to it.timestamp }.sortedBy { it.second }

        /** A like in this device's own database (as the library writes one), at [at]. */
        fun like(songId: String, at: Long) = db.write { d ->
            d.songs().upsert(song(songId).toEntity(d.songs().get(songId)).copy(liked = true, likedAt = at))
        }

        fun unlike(songId: String) = db.write { d -> d.songs().setLiked(songId, false, 0) }

        fun liked(): Map<String, Long> = db.read { d -> d.songs().liked() }.associate { it.id to it.likedAt }
    }

    private val phonePeer = SyncPeer("phone", "Phone")
    private val pcPeer = SyncPeer("pc", "PC")

    private fun pair(): Pair<Device, Device> {
        val phone = Device("phone", phonePeer, pcPeer, phone = true)
        val pc = Device("pc", pcPeer, phonePeer, phone = false)
        phone.runner.transport = SyncTransport { _, b -> pc.runner.serve(phonePeer, b) }
        pc.runner.transport = SyncTransport { _, b -> phone.runner.serve(pcPeer, b) }
        return phone to pc
    }

    companion object {
        fun song(id: String, title: String = "Made-up $id") = Song(id, title, listOf(ArtistRef("Made-up Artist", "UCmadeup")), durationSec = 200)
        const val A = "aaaaaaaaaaa"
        const val B = "bbbbbbbbbbb"
        const val C = "ccccccccccc"
        const val LOCAL = "local:42"
    }

    /**
     * A16 retest on d5598115 (B): a scan right after settings came in read the settings as they were a moment before
     * (prefsNow follows a write), took them as gone and held "a lot went missing". What a delivery wrote is read by the
     * next scan at once, settings and kept playlists alike.
     */
    @Test
    fun whatJustCameInIsReadByTheNextScanAtOnce() = runBlocking {
        val (_, pc) = pair()
        val settingsKind = pc.register(SyncKinds.SETTING)
        val kept = pc.register(SyncKinds.KEPT_PLAYLIST)
        repeat(40) { i ->
            settingsKind.applyIncoming(mapOf("accent" to "i:${100 + i}"))
            assertEquals("round $i", "i:${100 + i}", settingsKind.rows()!!["accent"])
            kept.applyIncoming(mapOf("PLmadeup$i" to "1"))
            assertEquals("round $i", "1", kept.rows()!!["PLmadeup$i"])
        }
    }

    /** The same, through the runners: the computer's scan right after the phone's settings came in sends nothing back. */
    @Test
    fun aScanRightAfterADeliveryRevertsNothing() = runBlocking {
        val (phone, pc) = pair()
        assertEquals(1, phone.runner.syncAll())
        phone.settings.editNow { it[intPreferencesKey("accent")] = 321 }
        phone.settings.setKeptPlaylist("PLmadeup9", true)
        phone.settled()
        assertEquals(1, phone.runner.syncAll())
        // At once, before anything settles: the computer's own exchange (its scan first).
        assertEquals(1, pc.runner.syncAll())
        assertTrue("${pc.runner.status.value}", pc.runner.status.value is com.prism.music.sync.SyncStatus.Done)
        phone.settled()
        assertEquals(321, phone.setting("accent"))
        assertTrue(phone.register(SyncKinds.KEPT_PLAYLIST).rows()!!.containsKey("PLmadeup9"))
        assertEquals(321, pc.setting("accent"))
    }

    // ------------------------------------------------------------------------------------------------ Likes

    /** Two devices signed out of YouTube: a like on the phone reaches the computer, an unlike there reaches the phone. */
    @Test
    fun likesGoBothWaysBetweenTwoSignedOutDevices() = runBlocking {
        val (phone, pc) = pair()
        assertEquals(1, phone.runner.syncAll())
        phone.like(A, 1_000)
        pc.like(B, 2_000)
        assertEquals(1, phone.runner.syncAll())
        assertEquals(mapOf(A to 1_000L, B to 2_000L), pc.liked())
        assertEquals(mapOf(A to 1_000L, B to 2_000L), phone.liked())
        // The song came with its like: the computer shows it though it had never seen it.
        assertEquals("Made-up $A", pc.db.read { d -> d.songs().get(A) }!!.title)
        pc.unlike(A)
        assertEquals(1, pc.runner.syncAll())
        assertEquals(mapOf(B to 2_000L), phone.liked())
        assertEquals(mapOf(B to 2_000L), pc.liked())
        // Liked again later on the phone: last change wins.
        phone.like(A, 3_000)
        assertEquals(1, phone.runner.syncAll())
        assertEquals(mapOf(A to 3_000L, B to 2_000L), pc.liked())
        assertTrue("${pc.runner.status.value}", pc.runner.status.value !is SyncStatus.Failed)
    }

    /**
     * One side signed in: no like goes either way. The signed-in phone sends none of its likes (the account has them),
     * takes none of the computer's, and shows nothing for them: no failure, nothing held or stuck.
     */
    @Test
    fun aSignedInDeviceNeitherSendsNorTakesLikes() = runBlocking {
        val (phone, pc) = pair()
        phone.signedIn = true
        assertEquals(1, phone.runner.syncAll())
        phone.like(A, 1_000)
        pc.like(B, 2_000)
        assertEquals(1, phone.runner.syncAll())
        assertEquals(1, pc.runner.syncAll())
        assertEquals(1, phone.runner.syncAll())
        assertEquals(mapOf(A to 1_000L), phone.liked())
        assertEquals(mapOf(B to 2_000L), pc.liked())
        for (d in listOf(phone, pc)) {
            val status = d.runner.status.value
            assertTrue("$status", status is SyncStatus.Done)
            assertTrue(d.runner.engine()!!.heldItems().toString(), d.runner.engine()!!.heldItems().isEmpty())
        }
        // The phone wrote nothing of its likes for the other devices; the computer's waits unseen.
        val phoneStore = phone.runner.engine()!!.store
        assertEquals(setOf(B), phoneStore.live(SyncKinds.LIKE).keys)
        assertEquals(null, phoneStore.get(SyncKinds.LIKE, A))
        assertTrue(pc.runner.engine()!!.store.live(SyncKinds.LIKE).keys == setOf(B))
    }

    /**
     * Signed in partway: likes stop both ways from then on. Signed out again, they start again: what came in meanwhile
     * lands, the phone's own likes go, and nothing the sign-in's account pull dropped here is read as unliked.
     */
    @Test
    fun aSignInPartwayStopsLikesAndSigningOutStartsThemAgain() = runBlocking {
        val (phone, pc) = pair()
        assertEquals(1, phone.runner.syncAll())
        phone.like(A, 1_000)
        assertEquals(1, phone.runner.syncAll())
        assertEquals(setOf(A), pc.liked().keys)
        phone.signedIn = true
        // The account's pull at the sign-in: A isn't on the account (dropped here), C is.
        phone.unlike(A)
        phone.like(C, 3_000)
        pc.like(B, 2_000)
        assertEquals(1, phone.runner.syncAll())
        assertEquals(1, pc.runner.syncAll())
        assertEquals(setOf(A, B), pc.liked().keys)
        assertEquals(setOf(C), phone.liked().keys)
        assertTrue("${phone.runner.status.value}", phone.runner.status.value is SyncStatus.Done)
        // Signed out: likes travel again, and A is still liked on both.
        phone.signedIn = false
        assertEquals(1, phone.runner.syncAll())
        assertEquals(1, pc.runner.syncAll())
        assertEquals(setOf(A, B, C), phone.liked().keys)
        assertEquals(setOf(A, B, C), pc.liked().keys)
        assertTrue("${phone.runner.status.value}", phone.runner.status.value is SyncStatus.Done)
        assertTrue("${pc.runner.status.value}", pc.runner.status.value is SyncStatus.Done)
    }

    /**
     * Review of 7bfa0534 (1): signed in and out again with no exchange in between. The sign-in's account pull (the
     * computer's real one) drops the likes that aren't the account's; once signed out, none of them goes out as an
     * unlike, and they're back here.
     */
    @Test
    fun aSignInAndOutWithNoExchangeBetweenSendsNoUnlikes() = runBlocking {
        val (phone, pc) = pair()
        assertEquals(1, phone.runner.syncAll())
        phone.like(A, 1_000)
        phone.like(B, 2_000)
        assertEquals(1, phone.runner.syncAll())
        assertEquals(setOf(A, B), pc.liked().keys)
        // The computer signs in; its account has only C. Nothing of sync runs meanwhile.
        pc.signedIn = true
        val account = object : desktop.data.LibraryRemote {
            override suspend fun like(videoId: String, liked: Boolean) = error("nothing goes to the account here")
            override suspend fun likedSongs() = com.prism.music.data.innertube.YouTubeMusic.LikedRead(listOf(song(C)), complete = true)
            override suspend fun addToPlaylist(playlistId: String, videoId: String) = error("not here")
            override suspend fun createPlaylist(title: String, videoIds: List<String>): String? = error("not here")
            override suspend fun editPlaylist(playlistId: String, title: String) = error("not here")
            override suspend fun removeFromPlaylist(playlistId: String, videoId: String, setVideoId: String?) = error("not here")
            override suspend fun deletePlaylist(playlistId: String) = error("not here")
        }
        val likes = desktop.data.YouTubeLibraryActions(
            account, pc.db, isSignedIn = { pc.signedIn }, scope = scope, waitingFile = File(pc.dir, "like-waiting.json"),
            likesOff = { DesktopSync.likesOff(pc.dir, pc.sync) },
        )
        likes.syncLiked()
        assertEquals(setOf(C), pc.liked().keys)
        // Signed out again: the next exchange carries no unlike, and the computer has its likes back.
        pc.signedIn = false
        likes.forgetAccount()
        assertEquals(1, phone.runner.syncAll())
        assertEquals(setOf(A, B, C), phone.liked().keys)
        assertEquals(setOf(A, B, C), pc.liked().keys)
        assertTrue("${pc.runner.status.value}", pc.runner.status.value !is SyncStatus.Failed)
    }

    /**
     * Review of 7bfa0534 (2): a first exchange with a signed-in phone. Its seeding takes no like in (B, unliked here
     * last, stays unliked) and stamps none of its old ones again: the computer's later unlike of A stays the last word
     * in the phone's store (it waits there, not applied, while the phone is signed in).
     */
    @Test
    fun aFirstSyncWithASignedInPhoneTakesNoLikeInAndStampsNoneAgain() = runBlocking {
        val (phone, pc) = pair()
        // Before they ever met, each on its own: liked, then unliked later.
        pc.like(A, 1_000); pc.like(B, 2_000); pc.runner.engine()!!.scan()
        phone.like(A, 3_000); phone.like(B, 4_000); phone.runner.engine()!!.scan()
        phone.unlike(B); phone.runner.engine()!!.scan()
        pc.unlike(A); pc.runner.engine()!!.scan()
        val unlikeA = pc.runner.engine()!!.store.get(SyncKinds.LIKE, A)!!
        phone.signedIn = true
        assertEquals(1, phone.runner.syncAll())
        assertEquals(setOf(A), phone.liked().keys)
        assertEquals(unlikeA, phone.runner.engine()!!.store.get(SyncKinds.LIKE, A))
        assertTrue("${phone.runner.status.value}", phone.runner.status.value is SyncStatus.Done)
    }

    // ------------------------------------------------------------------------------------------------ Settings at a first sync

    /** A phone with many settings of its own, of every type, and a computer with a few others. */
    private suspend fun manySettings(phone: Device, pc: Device) {
        phone.settings.editNow {
            it[intPreferencesKey("accent")] = 0x112233
            it[booleanPreferencesKey("normalize")] = false
            it[booleanPreferencesKey("skip_silence")] = true
            it[stringPreferencesKey("audio_quality")] = "HIGH"
            it[floatPreferencesKey("music_speed")] = 1.25f
            it[booleanPreferencesKey("replay_hours")] = true
            it[booleanPreferencesKey("finish_lyric")] = true
            it[stringPreferencesKey("content_country")] = "DE"
            it[stringPreferencesKey("shuffle_button")] = "SMART"
            it[stringPreferencesKey("tap_song")] = "QUEUE"
            it[intPreferencesKey("sleep_fade")] = 12
            it[stringPreferencesKey("preload")] = "OFF"
            it[booleanPreferencesKey("canvas_lyrics")] = false
            it[booleanPreferencesKey("lyrics_blur")] = false
        }
        pc.settings.editNow { it[intPreferencesKey("accent")] = 0x445566; it[booleanPreferencesKey("lyrics_halo")] = true }
        phone.settled(); pc.settled()
    }

    /** Settings sync on by themselves after a first sync: a change on either side reaches the other, no "Sync now". */
    private suspend fun settingsStillGoBothWays(phone: Device, pc: Device) {
        pc.settings.editNow { it[intPreferencesKey("sleep_fade")] = 30 }
        pc.settled()
        assertEquals(1, pc.runner.syncAll())
        phone.settled()
        assertEquals(30, phone.setting("sleep_fade"))
        phone.settings.editNow { it[stringPreferencesKey("tap_song")] = "PLAY" }
        phone.settled()
        assertEquals(1, phone.runner.syncAll())
        pc.settled()
        assertEquals("PLAY", pc.setting("tap_song"))
        for (d in listOf(phone, pc)) assertTrue("${d.runner.status.value}", d.runner.status.value is SyncStatus.Done)
    }

    private fun assertNoMassHold(vararg devices: Device) {
        for (d in devices) assertTrue(d.logs.toString(), d.logs.none { "gone at once" in it })
    }

    /**
     * The A16 retest of 5c029aef: the computer's first sync, the phone's settings taken. Their delivery read the settings
     * on their way in as gone ("setting: 14 of 14 gone at once here"): the log, a skipped check, and on the computer's own
     * first sync a false "A lot went missing" until the next sync. Nothing was held after it.
     */
    @Test
    fun theComputersFirstSyncTakesThePhonesSettingsAndHoldsNothing() = runBlocking {
        val (phone, pc) = pair()
        manySettings(phone, pc)
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        pc.settled(); phone.settled()
        assertEquals(0x112233, pc.setting("accent"))
        assertEquals("DE", pc.setting("content_country"))
        // Before the fix the computer's own first sync ended on "A lot went missing at once ... tap Sync now".
        assertTrue("${pc.runner.status.value}", pc.runner.status.value is SyncStatus.Done)
        assertNoMassHold(phone, pc)
        settingsStillGoBothWays(phone, pc)
        assertNoMassHold(phone, pc)
    }

    /** The same, the phone's first sync with the computer (the QR scan on the phone). */
    @Test
    fun thePhonesFirstSyncGivesTheComputerItsSettingsAndHoldsNothing() = runBlocking {
        val (phone, pc) = pair()
        manySettings(phone, pc)
        assertTrue(phone.runner.runFirstSync(pcPeer, takeTheirs = false))
        pc.settled(); phone.settled()
        assertEquals(0x112233, pc.setting("accent"))
        assertNoMassHold(phone, pc)
        settingsStillGoBothWays(phone, pc)
        assertNoMassHold(phone, pc)
    }

    /** Every kind reads the same on both sides (what each would send). */
    private fun assertConverged(phone: Device, pc: Device) {
        for (k in phone.sync.kinds) {
            when (k) {
                is RegisterKind -> assertEquals("kind ${k.name}", k.rows(), pc.register(k.name).rows())
                is ListKind -> assertEquals("kind ${k.name}", k.lists(), pc.list(k.name).lists())
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ Every kind

    /** Every kind takes the same changes twice (the engine retries item by item after a failure) and ends the same. */
    @Test
    fun everyKindTakesTheSameChangesTwiceAndEndsTheSame() = runBlocking {
        val (phone, pc) = pair()
        val mix = phone.library.create("Made-up mix", listOf(song(A), song(B)))
        phone.library.createFolder("Made-up folder", mix)
        phone.library.saveAlbum(SavedAlbum("MPREb_madeup1", "Made-up Album", "Made-up Artist", "https://lh3.googleusercontent.com/x", savedAt = 5))
        phone.db.write { d -> d.songs().upsert(song(A).toEntity()); d.tags().add(listOf(SongTagEntity("gym", A, 10))) }
        phone.like(B, 11)
        phone.prefs(DesktopSync.BEST_PARTS).edit().putLong(A, 61_000).apply()
        phone.prefs(DesktopSync.LYRIC_OFFSETS).edit().putLong(A, -250).apply()
        phone.prefs(DesktopSync.VERSIONS).edit().putString(A, "$C\tMade-up live\t").apply()
        phone.prefs(DesktopSync.DISLIKES).edit().putStringSet("ids", setOf(C)).apply()
        phone.prefs(DesktopSync.EXCLUSIONS).edit().putString("artists", PrefsKinds.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Excluded.serializer()), listOf(Excluded("UCnope", "Made-up Nope")))).apply()
        phone.library.savePlaylist(SavedPlaylist("VLPLmadeup1", "Made-up Playlist", "Someone", savedAt = 6))
        phone.prefs(DesktopSync.ARTIST_PREFS).edit().putString("favorites", """[{"id":"UCstar","name":"Made-up Star","at":7}]""").apply()
        phone.covers.useImage("song:$A", "https://lh3.googleusercontent.com/made-up-cover")
        phone.settings.setKeptPlaylist("PLmadeup1", true)
        phone.lyrics.put(A, "[00:01.00]Made-up line")
        phone.play(A, 1_000)
        phone.looks.keep(Look("x", "Made-up Look", mapOf("accent" to "i:123")))
        phone.settings.editNow { it[intPreferencesKey("accent")] = 123 }
        phone.settled()
        val engine = phone.runner.engine()!!
        engine.scan()
        // Every kind's changes twice, owners before lists; then deletions twice, lists before their owners.
        val deletions = ArrayList<() -> Unit>()
        for (k in pc.sync.kinds) {
            when (k) {
                is RegisterKind -> {
                    val incoming: Map<String, String?> = k.let { phone.register(k.name).rows() } ?: engine.store.live(k.name)
                    assertTrue("made-up data for ${k.name}", incoming.isNotEmpty())
                    val read = { if (k.name == com.prism.music.sync.SyncKinds.PLAY) pc.plays().toString() else k.rows().toString() }
                    k.applyIncoming(incoming); pc.settled()
                    val once = read()
                    k.applyIncoming(incoming); pc.settled()
                    assertEquals("${k.name} twice", once, read())
                    deletions += {
                        val gone = mapOf(incoming.keys.first() to null)
                        k.applyIncoming(gone); pc.settled()
                        val deleted = read()
                        k.applyIncoming(gone); pc.settled()
                        assertEquals("${k.name} deleted twice", deleted, read())
                    }
                }
                is ListKind -> {
                    val incoming = phone.list(k.name).lists()!!
                    assertTrue(incoming.isNotEmpty())
                    k.applyIncoming(incoming)
                    val once = k.lists()
                    k.applyIncoming(incoming)
                    assertEquals("${k.name} twice", once, k.lists())
                }
            }
        }
        deletions.reversed().forEach { it() }
    }

    /**
     * A change that can't be saved yet waits (the engine's quarantine) while the app's value is still read; an edit made
     * here meanwhile is the newer one and wins on both devices once saving works again.
     */
    @Test
    fun aLocalEditMadeWhileAChangeWaitsIsKept() = runBlocking {
        val (phone, pc) = pair()
        pc.prefs(DesktopSync.LYRIC_OFFSETS).edit().putString(A, "100").apply()
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = false))
        assertEquals(100L, phone.typed(DesktopSync.LYRIC_OFFSETS).getLong(A, 0))
        // The phone's offsets file stops taking writes; the computer's newer offset waits there.
        phone.typed(DesktopSync.LYRIC_OFFSETS).broken = true
        Thread.sleep(5)
        pc.prefs(DesktopSync.LYRIC_OFFSETS).edit().putString(A, "200").apply()
        assertEquals(1, pc.runner.syncAll())
        assertEquals(100L, phone.typed(DesktopSync.LYRIC_OFFSETS).getLong(A, 0))
        assertTrue(phone.runner.engine()!!.quarantined().any { it.kind == com.prism.music.sync.SyncKinds.LYRIC_OFFSET })
        // Meanwhile the listener nudges the offset on the phone (written underneath the failing path).
        Thread.sleep(5)
        phone.typed(DesktopSync.LYRIC_OFFSETS).map[A] = 300L
        phone.typed(DesktopSync.LYRIC_OFFSETS).broken = false
        assertEquals(1, phone.runner.syncAll())
        assertEquals(300L, phone.typed(DesktopSync.LYRIC_OFFSETS).getLong(A, 0))
        assertEquals("300", pc.prefs(DesktopSync.LYRIC_OFFSETS).getString(A, null))
        assertTrue(phone.runner.engine()!!.quarantined().isEmpty())
    }

    @Test
    fun everyKindGoesAcrossAndEditsOnBothSidesConverge() = runBlocking {
        val (phone, pc) = pair()
        // The phone's Prism, of every kind; local files and per-device choices among them.
        val mix = phone.library.create("Made-up mix", listOf(song(A), song(B), Song(LOCAL, "My own file")))
        val folder = phone.library.createFolder("Made-up folder", mix)
        phone.library.saveAlbum(SavedAlbum("MPREb_madeup1", "Made-up Album", "Made-up Artist", "https://lh3.googleusercontent.com/x", savedAt = 5))
        phone.library.savePlaylist(SavedPlaylist("VLPLmadeup1", "Made-up Playlist", "Someone", savedAt = 6))
        phone.db.write { d ->
            d.songs().upsert(song(A).toEntity())
            d.tags().add(listOf(SongTagEntity("gym", A, 10), SongTagEntity("gym", LOCAL, 11)))
        }
        phone.like(A, 12)
        phone.db.write { d -> d.songs().upsert(Song(LOCAL, "My own file").toEntity().copy(liked = true, likedAt = 13)) }
        phone.prefs(DesktopSync.BEST_PARTS).edit().putLong(A, 61_000).putLong(LOCAL, 5).apply()
        phone.prefs(DesktopSync.LYRIC_OFFSETS).edit().putLong(A, -250).putLong("$B:video", 400).apply()
        phone.prefs(DesktopSync.VERSIONS).edit().putString(A, "$C\tMade-up live\t").putString(B, "$LOCAL\tMy file\t").apply()
        phone.prefs(DesktopSync.DISLIKES).edit().putStringSet("ids", setOf(C, LOCAL)).apply()
        phone.prefs(DesktopSync.EXCLUSIONS).edit().putString("artists", PrefsKinds.json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Excluded.serializer()), listOf(Excluded("UCnope", "Made-up Nope")))).apply()
        phone.prefs(DesktopSync.ARTIST_PREFS).edit().putString("favorites", """[{"id":"UCstar","name":"Made-up Star","at":7}]""").apply()
        phone.covers.useImage("song:$A", "https://lh3.googleusercontent.com/made-up-cover")
        phone.covers.useImage("artist:UCstar", "own:artist-photo.jpg")
        phone.settings.setKeptPlaylist("PLmadeup1", true)
        phone.lyrics.put(A, "[00:01.00]Made-up line")
        phone.lyrics.put(LOCAL, "[00:01.00]Only here")
        phone.play(A, 1_000)
        phone.play(LOCAL, 2_000)
        val look = phone.looks.keep(Look("x", "Made-up Look", mapOf("accent" to "i:123")))
        phone.settings.editNow { it[intPreferencesKey("accent")] = 123; it[booleanPreferencesKey("web_remote")] = true; it[floatPreferencesKey("app_volume")] = 0.4f; it[booleanPreferencesKey("haptics")] = false }

        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        pc.settled()

        val list = pc.library.list(mix)!!
        assertEquals("Made-up mix", list.title)
        assertEquals(listOf(A, B), list.songs.map { it.id })
        assertEquals(folder, pc.library.folderOf(mix)?.id)
        assertTrue(pc.library.isSaved("MPREb_madeup1"))
        assertTrue(pc.library.isPlaylistSaved("PLmadeup1"))
        assertEquals(listOf("gym" to A), pc.db.read { d -> d.tags().allRows() }.map { it.tag to it.songId })
        // Likes, both signed out: the phone's own file's like stays on the phone.
        assertEquals(mapOf(A to 12L), pc.liked())
        assertEquals("61000", pc.prefs(DesktopSync.BEST_PARTS).getString(A, null))
        assertEquals(61_000L, pc.bestParts.mine(A))
        assertEquals(mapOf(A to "-250", "$B:video" to "400"), pc.prefs(DesktopSync.LYRIC_OFFSETS).all)
        assertEquals(setOf(A), pc.prefs(DesktopSync.VERSIONS).all.keys)
        assertEquals(setOf(C), pc.prefs(DesktopSync.DISLIKES).getStringSet("ids", null))
        assertTrue(pc.prefs(DesktopSync.EXCLUSIONS).getString("artists", "")!!.contains("UCnope"))
        assertTrue(pc.prefs(DesktopSync.ARTIST_PREFS).getString("favorites", "")!!.contains("UCstar"))
        assertEquals("https://lh3.googleusercontent.com/made-up-cover", pc.covers.custom("song:$A"))
        assertNull("a photo kept on the phone isn't sent as a path", pc.covers.custom("artist:UCstar"))
        assertEquals(setOf("PLmadeup1"), pc.settings.current.behavior.keptPlaylists)
        assertEquals("[00:01.00]Made-up line", pc.lyrics.get(A))
        assertNull(pc.lyrics.get(LOCAL))
        assertEquals(listOf(A to 1_000L), pc.plays())
        assertEquals(setOf(look.id), pc.looks.mine.value.map { it.id }.toSet())
        assertEquals(123, pc.setting("accent"))
        // Per-device choices stay where they were made.
        assertNull(pc.setting("web_remote"))
        assertNull(pc.setting("app_volume"))
        assertNull(pc.setting("haptics"))

        // Edits on both sides.
        pc.library.rename(mix, "Made-up mix, renamed", "")
        pc.library.remove(mix, B)
        pc.library.unsaveAlbum("MPREb_madeup1")
        pc.bestParts.set(A, 90_000)
        pc.play(B, 3_000)
        pc.unlike(A)
        phone.like(B, 14)
        phone.library.add(mix, listOf(song(C)))
        phone.db.write { d -> d.tags().remove("gym", listOf(A)) }
        phone.prefs(DesktopSync.LYRIC_OFFSETS).edit().remove(A).apply()
        phone.lyrics.remove(A)
        phone.play(C, 4_000)
        phone.looks.applySynced(mapOf(look.id to null))
        assertEquals(1, phone.runner.syncAll())
        pc.settled(); phone.settled()

        assertEquals("Made-up mix, renamed", phone.library.list(mix)!!.title)
        assertEquals(listOf(A, C, LOCAL), phone.library.list(mix)!!.songs.map { it.id })
        assertEquals(listOf(A, C), pc.library.list(mix)!!.songs.map { it.id })
        assertFalse(phone.library.isSaved("MPREb_madeup1"))
        assertEquals(90_000L, phone.prefs(DesktopSync.BEST_PARTS).getLong(A, -1))
        assertTrue(pc.db.read { d -> d.tags().allRows() }.isEmpty())
        assertEquals(mapOf(B to 14L), pc.liked())
        assertEquals(mapOf(B to 14L, LOCAL to 13L), phone.liked())
        assertNull(pc.prefs(DesktopSync.LYRIC_OFFSETS).getString(A, null))
        assertNull(pc.lyrics.get(A))
        assertTrue(pc.looks.mine.value.isEmpty())
        assertEquals(listOf(A to 1_000L, B to 3_000L, C to 4_000L), pc.plays())
        assertEquals(listOf(A to 1_000L, LOCAL to 2_000L, B to 3_000L, C to 4_000L), phone.plays())
        assertConverged(phone, pc)
    }

    // ------------------------------------------------------------------------------------------------ Kept, never lost

    @Test
    fun lyricOffsetsTheDesktopDoesntUseYetGoBothWaysThreeTimesAndNoneIsLost() = runBlocking {
        val (phone, pc) = pair()
        val offsets = (1..12).associate { "song${it.toString().padStart(7, '0')}" to (it * 10L) }
        phone.prefs(DesktopSync.LYRIC_OFFSETS).edit().apply { offsets.forEach { (k, v) -> putLong(k, v) } }.apply()
        repeat(3) {
            assertTrue(phone.runner.exchangeWith(pcPeer))
            assertTrue(pc.runner.exchangeWith(phonePeer))
        }
        assertEquals(offsets, phone.prefs(DesktopSync.LYRIC_OFFSETS).all)
        assertEquals(offsets.mapValues { it.value.toString() }, pc.prefs(DesktopSync.LYRIC_OFFSETS).all)
        // Kept in the desktop's file under the phone's name.
        assertTrue(File(pc.dir, "prefs/${DesktopSync.LYRIC_OFFSETS}.json").readText().contains("song0000012"))
    }

    @Test
    fun aPlayOnBothSidesMergesWithNothingLostOrCountedTwice() = runBlocking {
        val (phone, pc) = pair()
        // The same play on both (brought over with Bring before sync), and plays of each side's own.
        phone.play(A, 1_000); pc.play(A, 1_000)
        phone.play(B, 2_000); pc.play(C, 3_000)
        phone.runner.runFirstSync(pcPeer)
        pc.runner.syncAll()
        phone.runner.syncAll()
        val all = listOf(A to 1_000L, B to 2_000L, C to 3_000L)
        assertEquals(all, phone.plays())
        assertEquals(all, pc.plays())
        // Taken out of history on one side: out on the other too.
        val e = phone.db.read { d -> d.plays().events(2_000, 2_000) }
        phone.db.write { d -> d.plays().deleteByIds(e.map { it.id }) }
        DbKinds.removePlays(phone.runner.engine()!!.store, e)
        phone.runner.syncAll()
        assertEquals(listOf(A to 1_000L, C to 3_000L), pc.plays())
    }

    @Test
    fun aFirstExchangeOnlyAddsASongOnlyOneSideHasIsKept() = runBlocking {
        val (phone, pc) = pair()
        // The same playlist on both, from Bring. The computer took a song out after the phone's was taken in, before
        // the two ever synced: its removal is the later change, yet a first exchange only adds.
        val id = phone.library.create("Made-up road trip", listOf(song(A), song(B), song(C)))
        phone.runner.engine()!!.scan()
        Thread.sleep(5)
        pc.library.syncLists(mapOf(id to phone.library.list(id)!!.copy(songs = emptyList())))
        pc.library.syncSongs(mapOf(id to listOf(song(A), song(B), song(C))))
        pc.runner.engine()!!.scan()
        pc.library.remove(id, C)
        pc.runner.engine()!!.scan()
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = false))
        Thread.sleep(500)
        phone.runner.syncAll()
        assertEquals(listOf(A, B, C), phone.library.list(id)!!.songs.map { it.id })
        assertEquals(listOf(A, B, C), pc.library.list(id)!!.songs.map { it.id })
        // The copy changed last keeps its title: an older copy on a third device, taken in before the phone's rename.
        val pc2 = Device("pc2", SyncPeer("pc2", "Second PC"), phonePeer, phone = false)
        pc2.library.syncLists(mapOf(id to pc.library.list(id)!!.copy(title = "Made-up road trip, old")))
        pc2.library.syncSongs(mapOf(id to listOf(song(A))))
        Thread.sleep(5)
        phone.library.rename(id, "Made-up road trip 2026", "")
        phone.peers.pair(pc2.me.id, "made-up-key"); phone.peers.mark(pc2.me)
        pc2.runner.transport = SyncTransport { _, b -> phone.runner.serve(pc2.me, b) }
        // The old copy was scanned last, yet the one changed last wins.
        phone.runner.engine()!!.scan()
        Thread.sleep(5)
        pc2.runner.engine()!!.scan()
        assertTrue(pc2.runner.runFirstSync(phonePeer, takeTheirs = false))
        assertEquals("Made-up road trip 2026", pc2.library.list(id)!!.title)
        assertEquals("Made-up road trip 2026", phone.library.list(id)!!.title)
        assertEquals(listOf(A, B, C), pc2.library.list(id)!!.songs.map { it.id })
    }

    // ------------------------------------------------------------------------------------------------ Look and settings

    @Test
    fun withKeepTheSameOffLooksAndSettingsStayApart() = runBlocking {
        val (phone, pc) = pair()
        pc.settings.setSyncLookSettings(false)
        withTimeout(5_000) { pc.settings.flow.first { !it.behavior.syncLookSettings } }
        phone.settings.editNow { it[intPreferencesKey("accent")] = 5 }
        phone.looks.keep(Look("x", "Made-up Look"))
        pc.settings.editNow { it[intPreferencesKey("accent")] = 9 }
        phone.library.create("Made-up list")
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = false))
        phone.runner.syncAll()
        pc.settled(); phone.settled()
        assertEquals(9, pc.setting("accent"))
        assertEquals(5, phone.setting("accent"))
        assertTrue(pc.looks.mine.value.isEmpty())
        // The rest still syncs, and the switch itself never leaves.
        assertEquals(1, pc.library.lists.value.size)
        assertEquals(true, phone.settings.current.behavior.syncLookSettings)
    }

    // ------------------------------------------------------------------------------------------------ Data safety

    @Test
    fun aBadOrEmptyBatchNeverWipesTheApp() = runBlocking {
        val (_, pc) = pair()
        val id = pc.library.create("Made-up keep", listOf(song(A), song(B)))
        pc.library.saveAlbum(SavedAlbum("MPREb_keep", "Kept", "Made-up", savedAt = 1))
        pc.prefs(DesktopSync.BEST_PARTS).edit().putString(A, "1000").apply()
        pc.prefs(DesktopSync.LYRIC_OFFSETS).edit().putString(A, "100").apply()
        pc.settings.editNow { it[intPreferencesKey("accent")] = 7 }
        fun now() = pc.sync.kinds.associate { k -> k.name to when (k) { is RegisterKind -> k.rows(); is ListKind -> k.lists() } }
        val before = now()
        val quiet = HashSet<String>()
        for (k in pc.sync.kinds) {
            when (k) {
                is RegisterKind -> {
                    k.applyIncoming(emptyMap())
                    // Values that don't read, for ids that exist and ids that don't: refused (they wait in the engine;
                    // taken quietly, the next scan would send them back as deletions, review S-1).
                    if (runCatching { k.applyIncoming(mapOf(id to "{not json", A to "nope", "MPREb_keep" to "]", "accent" to "x:1", "$A@1" to "{")) }.isSuccess) quiet += k.name
                }
                is ListKind -> {
                    k.applyIncoming(emptyMap())
                    // A list none of whose songs read: refused (it waits in the engine), never applied.
                    assertTrue(runCatching { k.applyIncoming(mapOf(id to listOf(com.prism.music.sync.Member(C, "{broken")))) }.isFailure)
                }
            }
        }
        // Only the kinds that are never scanned (songs, plays), or that none of these ids can belong to (a tag is
        // "tag/song", a Look "my-..."), or whose value is a folder that isn't here, pass them by.
        assertEquals(setOf(com.prism.music.sync.DbKinds.SONG, SyncKinds.PLAY, SyncKinds.TAG, SyncKinds.LOOK, SyncKinds.FOLDER_OF), quiet)
        pc.settled()
        assertEquals(before, now())
        assertEquals(listOf(A, B), pc.library.list(id)!!.songs.map { it.id })
    }

    @Test
    fun aLibraryFileThatDidntReadIsNeverScanned() {
        val dir = Files.createTempDirectory(DesktopPaths.dataDir.toPath(), "broken-").toFile()
        File(dir, "library").mkdirs()
        File(dir, "library/prism.json").writeText("{ this isn't a library")
        val broken = PrismLibrary(File(dir, "library"))
        assertFalse(broken.readable)
        for (k in com.prism.music.sync.LibraryKinds.all(broken)) {
            assertNull(k.name, when (k) { is RegisterKind -> k.rows(); is ListKind -> k.lists() })
        }
    }

    @Test
    fun nothingSyncsWhileNoDeviceIsPaired() = runBlocking {
        val (phone, pc) = pair()
        phone.runner.forget(pcPeer)
        phone.library.create("Made-up list")
        assertEquals(0, phone.runner.syncAll())
        assertTrue(pc.library.lists.value.isEmpty())
        assertFalse(File(phone.dir, "${DesktopSync.DIR}/sync.log").exists() && File(phone.dir, "${DesktopSync.DIR}/sync.log").length() > 0)
    }

    // ------------------------------------------------------------------------------------------------ Backups

    @Test
    fun theSyncFolderIsNeverBackedUpAndARestoreStartsItAfresh() = runBlocking {
        val (phone, pc) = pair()
        phone.library.create("Made-up list")
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = false))
        val oldId = pc.runner.engine()!!.store.device
        assertTrue(File(pc.dir, "${DesktopSync.DIR}/sync.snapshot").isFile)
        assertNull(PhoneParts.partOf("files/sync/sync.log"))

        val zip = File(pc.dir.parentFile, "${pc.dir.name}-backup.zip")
        DesktopBackup(pc.dir, pc.db, pc.settings, versionName = "1.9.0").export(zip, BackupKit.ALL)
        ZipFile(zip).use { z -> assertTrue(z.entries().toList().none { it.name.contains("sync/") || it.name.startsWith("sync") }) }

        val other = BackupKit.newDataDir("restored")
        val store = SyncStore.open(FileSyncStorage(File(other, DesktopSync.DIR)))
        val before = store.device
        store.put(SyncKinds.ALBUM, "MPREb_x", "{}")
        DesktopDatabase.open(File(other, "prism.db")).close()
        assertTrue(BackupKit.restore(zip, other) is desktop.data.backup.PendingRestore.Result.Done)
        assertFalse(File(other, DesktopSync.DIR).exists())
        val fresh = SyncStore.open(FileSyncStorage(File(other, DesktopSync.DIR)))
        assertNotEquals(before, fresh.device)
        assertNotEquals(oldId, fresh.device)
        assertEquals(0, fresh.size())
    }

    // ------------------------------------------------------------------------------------------------ Fix round 2

    /** The switch off on the computer, a Look made on the phone meanwhile, the switch back on: the Look is on both. */
    @Test
    fun turningTheLookSwitchBackOnKeepsWhatCameMeanwhile() = runBlocking {
        val (phone, pc) = pair()
        assertTrue(pc.runner.runFirstSync(phonePeer))
        pc.settings.setSyncLookSettings(false); pc.settled()
        val sunset = phone.looks.keep(Look("sunset", "Sunset", mapOf("accent" to "i:77")))
        phone.settings.editNow { it[intPreferencesKey("accent")] = 77 }; phone.settled()
        assertEquals(1, phone.runner.syncAll())
        // Off: nothing of it reaches the computer's Looks or settings, and nothing there is counted as delivered.
        assertTrue(pc.looks.mine.value.none { it.id == sunset.id })
        assertNull(pc.setting("accent"))
        pc.settings.setSyncLookSettings(true); pc.settled()
        pc.runner.syncAll()
        phone.runner.syncAll()
        pc.settled(); phone.settled()
        assertTrue("Sunset on the computer", pc.looks.mine.value.any { it.id == sunset.id })
        assertTrue("Sunset still on the phone", phone.looks.mine.value.any { it.id == sunset.id })
        assertEquals(77, pc.setting("accent"))
        assertEquals(77, phone.setting("accent"))
    }

    /** A phone's library put in place of this computer's: sync starts afresh, sends the new plays and deletes nothing. */
    @Test
    fun bringingAPhonesLibraryInStartsSyncAfresh() = runBlocking {
        val (phone, pc) = pair()
        phone.library.create("Made-up kept list", listOf(song(A)))
        pc.play(B, 5_000)
        assertTrue(pc.runner.runFirstSync(phonePeer))
        pc.sync.start()
        val old = pc.runner.deviceId
        val prepared = desktop.data.TestDatabases.phoneBuilt(File(Files.createTempDirectory(pc.dir.toPath(), "bring").toFile(), "prism.db"))
        pc.db.replaceWith(prepared, File(pc.dir, "kept"))
        kotlinx.coroutines.withTimeout(10_000) { while (pc.runner.deviceId == old) kotlinx.coroutines.delay(20) }
        assertTrue(!File(pc.dir, "${DesktopSync.DIR}/met-devices").exists() || File(pc.dir, "${DesktopSync.DIR}/met-devices").readText().isBlank())
        pc.runner.syncAll()
        // The brought-in play went to the phone; the computer's old play, gone from its new database, isn't deleted there.
        assertTrue(phone.plays().contains("base" to 1L))
        assertTrue(phone.plays().contains(B to 5_000L))
        assertEquals(listOf("Made-up kept list"), phone.library.lists.value.map { it.title })
    }

    /**
     * A sync right after a phone's library is brought in never reads the new library against the old sync store (review
     * item 5): the phone's request arrives just as the swap ends, and the computer's tag the new library lacks isn't sent
     * as deleted.
     */
    @Test
    fun aSyncRightAfterBringingAPhonesLibraryDeletesNothing() = runBlocking {
        val (phone, pc) = pair()
        pc.db.write { d -> d.songs().upsert(song(A).toEntity()); d.tags().add(listOf(SongTagEntity("gym", A, 10))) }
        pc.play(B, 5_000)
        assertTrue(pc.runner.runFirstSync(phonePeer))
        val tags = { d: Device -> d.db.read { db -> db.tags().allRows() }.map { it.tag to it.songId } }
        assertEquals(listOf("gym" to A), tags(phone))
        pc.sync.start()
        val prepared = desktop.data.TestDatabases.phoneBuilt(File(Files.createTempDirectory(pc.dir.toPath(), "bring").toFile(), "prism.db"))
        // The phone asks as the swap starts, and its request is on the computer while the new library goes in.
        var asking: kotlinx.coroutines.Deferred<Int>? = null
        pc.db.onStep = { step ->
            if (step == desktop.data.ReplaceStep.CLOSED) asking = scope.async(Dispatchers.IO) { phone.runner.syncAll() }
            if (step == desktop.data.ReplaceStep.MOVED) Thread.sleep(800)
        }
        pc.db.replaceWith(prepared, File(pc.dir, "kept"))
        pc.db.onStep = {}
        asking!!.await()
        pc.runner.syncAll()
        phone.runner.syncAll()
        assertEquals("the computer's tag stays on the phone", listOf("gym" to A), tags(phone))
        assertTrue(phone.plays().contains(B to 5_000L))
        assertTrue(phone.plays().contains("base" to 1L))
    }

    /** Sync never replaces or deletes a cover photo picked on this device, in a first sync or after. */
    @Test
    fun aCoverPhotoPickedHereIsNeverReplacedOrDeleted() = runBlocking {
        val (phone, pc) = pair()
        pc.covers.useImage("song:$A", "own:pc-photo.jpg")
        phone.covers.useImage("song:$A", "https://lh3.googleusercontent.com/made-up-web")
        assertTrue(pc.runner.runFirstSync(phonePeer))
        assertEquals("own:pc-photo.jpg", pc.covers.kept()["song:$A"])
        assertEquals("https://lh3.googleusercontent.com/made-up-web", phone.covers.kept()["song:$A"])
        phone.covers.useImage("song:$A", "https://lh3.googleusercontent.com/made-up-web-2")
        assertEquals(1, phone.runner.syncAll())
        assertEquals("own:pc-photo.jpg", pc.covers.kept()["song:$A"])
        phone.covers.reset("song:$A")
        assertEquals(1, phone.runner.syncAll())
        assertEquals("own:pc-photo.jpg", pc.covers.kept()["song:$A"])
        // The computer's own scans never turn its photo into a deletion on the phone.
        phone.covers.useImage("song:$A", "https://lh3.googleusercontent.com/made-up-web-3")
        phone.runner.syncAll(); pc.runner.syncAll(); phone.runner.syncAll()
        assertEquals("https://lh3.googleusercontent.com/made-up-web-3", phone.covers.kept()["song:$A"])
    }

    /** A library file that didn't read: the library kinds read nothing and take nothing, and the file isn't written. */
    @Test
    fun aDamagedLibraryFileIsNeitherReadNorWritten() {
        val dir = Files.createTempDirectory(DesktopPaths.dataDir.toPath(), "damaged-").toFile()
        val file = File(dir, "library/prism.json").apply { parentFile.mkdirs(); writeText("{ this isn't json") }
        val library = PrismLibrary(File(dir, "library"))
        assertFalse(library.readable)
        for (k in com.prism.music.sync.LibraryKinds.all(library)) {
            when (k) {
                is RegisterKind -> {
                    assertNull(k.name, k.rows())
                    assertTrue(k.name, runCatching { k.applyIncoming(mapOf("PLmadeup" to "{\"title\":\"x\"}")) }.isFailure)
                }
                is ListKind -> {
                    assertNull(k.name, k.lists())
                    assertTrue(k.name, runCatching { k.applyIncoming(mapOf("PLmadeup" to emptyList())) }.isFailure)
                }
            }
        }
        assertEquals("{ this isn't json", file.readText())
    }

    /**
     * An A16-sized history: 50,000 plays over 5,000 songs and 200 playlists of 25 songs, phone side. The store stays well
     * under the phone's 32 MB, and the first sync goes through (sizes and times printed for the report).
     */
    @Test
    fun aBigHistoryFitsThePhoneAndSyncsWhole() = runBlocking {
        val (phone, pc) = pair()
        val songs = (0 until 5_000).map { song("vid%07d".format(it), "Made-up song $it") }
        phone.db.write { d ->
            songs.forEach { d.songs().upsert(it.toEntity()) }
            for (i in 0 until 50_000) d.plays().insert(PlayEventEntity(songId = songs[i % songs.size].id, timestamp = 1_600_000_000_000 + i * 60_000L, playedMs = 180_000))
        }
        repeat(200) { n -> phone.library.create("Made-up list $n", (0 until 25).map { songs[(n * 25 + it) % songs.size] }) }
        val t0 = System.nanoTime()
        val engine = phone.runner.engine()!!
        engine.scan()
        val seedMs = (System.nanoTime() - t0) / 1_000_000
        val bytes = engine.store.bytes()
        assertEquals(50_000, engine.store.live(com.prism.music.sync.SyncKinds.PLAY).size)
        val t1 = System.nanoTime()
        assertTrue(phone.runner.runFirstSync(pcPeer))
        val syncMs = (System.nanoTime() - t1) / 1_000_000
        println("A16-sized first sync: store ${bytes} bytes (${bytes / 1024} KB), seed+scan ${seedMs} ms, first sync ${syncMs} ms")
        assertTrue("store $bytes bytes", bytes < 16L * 1024 * 1024)
        assertEquals(50_000, pc.plays().size)
        assertEquals(200, pc.library.lists.value.size)
        assertTrue(syncMs < com.prism.music.sync.SyncRunner.EXCHANGE_TIMEOUT_MS)
    }

    @Test
    fun aPlayThatDoesntFitTheStoreStaysInHistoryAndWaits() = runBlocking {
        val phone = Device("phone", phonePeer, pcPeer, phone = true)
        // A computer whose sync store has room for a handful of plays.
        val pc = Device("pc", pcPeer, phonePeer, phone = false, limits = SyncLimits(maxStoreBytes = 12_000))
        phone.runner.transport = SyncTransport { _, b -> pc.runner.serve(phonePeer, b) }
        pc.runner.transport = SyncTransport { _, b -> phone.runner.serve(pcPeer, b) }
        val store = pc.runner.engine()!!.store
        val ids = (1..60).map { "madeup" + it.toString().padStart(5, '0') }
        ids.forEachIndexed { i, id -> pc.play(id, 1_000L * (i + 1)) }
        // Every play stays in the computer's own history; only what fits is in the store, the rest is held.
        assertEquals(60, pc.plays().size)
        val inStore = store.live(SyncKinds.PLAY).size
        assertTrue("$inStore in the store", inStore in 1..59)
        val held = pc.runner.status.value as SyncStatus.Failed
        assertEquals(SyncFailure.FULL, held.reason)
        // An exchange sends what fits and keeps the store-full words on the screen. (The plays' own sync, 100 ms after
        // the last one, may queue behind it and run once more right after: read the words once the runner has stayed
        // idle for a while, not at the first moment between the two.)
        pc.runner.syncAll()
        val idleBy = System.currentTimeMillis() + 20_000
        var idleSince = 0L
        while (System.currentTimeMillis() < idleBy) {
            val now = System.currentTimeMillis()
            if (pc.runner.status.value is SyncStatus.Syncing) idleSince = 0L else if (idleSince == 0L) idleSince = now else if (now - idleSince >= 1_000) break
            kotlinx.coroutines.delay(20)
        }
        assertEquals(inStore, phone.plays().size)
        assertEquals(SyncFailure.FULL, (pc.runner.status.value as SyncStatus.Failed).reason)
        val state = pc.sync.control.state.value as SyncState.Failed
        assertEquals(com.prism.music.tr(com.prism.music.sync.SyncWords.reasonId(SyncFailure.FULL)), state.reason)
        // A write past the cap (an Undo of removed plays) lands whole or not at all: nothing is half written.
        val events = pc.db.read { d -> d.plays().events(0, Long.MAX_VALUE) }
        val songs = pc.db.read { d -> d.songs().getAll(ids) }.associateBy { it.id }
        val before = store.bytes()
        assertFalse(DbKinds.restorePlays(store, events, songs))
        assertEquals(before, store.bytes())
        assertEquals(inStore, store.live(SyncKinds.PLAY).size)
    }

    @Test
    fun songsWithJapaneseTitlesKeepTheStoresReserve() {
        val cap = 60_000L
        val store = SyncStore.open(com.prism.music.sync.MemorySyncStorage(), { "made-up-pc" }, limits = SyncLimits(maxStoreBytes = cap))
        // Titles three bytes a character in UTF-8: sized by characters, each would look a third of its size.
        val title = "夜明けの歌".repeat(120)
        var held = false
        for (n in 1..60) {
            val id = "madeup" + n.toString().padStart(5, '0')
            val song = song(id, "$title $n").toEntity()
            val r = DbKinds.recordPlay(store, PlayEventEntity(songId = id, timestamp = 1_000L * n, playedMs = 60_000), song)
            // A tenth of the store stays free for what comes in from the other devices.
            assertTrue("${store.bytes()} after play $n", store.bytes() <= cap - cap / 10)
            if (r == DbKinds.Recorded.HELD) { held = true; break }
        }
        assertTrue("the store filled up and held the rest", held)
    }

    @Test
    fun roomIsCountedInTheStoresOwnBytes() {
        val store = SyncStore.open(com.prism.music.sync.MemorySyncStorage(), { "made-up-pc" })
        store.write(listOf(com.prism.music.sync.Edit(DbKinds.SONG, "madeup00000", "{}")))
        for (title in listOf("Made-up Song", "夜明けの歌".repeat(60), "Café \"Ñandú\" \\ 🎵".repeat(20))) {
            val e = com.prism.music.sync.Edit(DbKinds.SONG, "madeup" + title.length.toString().padStart(5, '0'), DbKinds.songValue(song("x", title)))
            val before = store.bytes()
            store.write(listOf(e))
            assertEquals(title, store.bytes() - before, DbKinds.sizeOf(store, listOf(e)))
        }
    }
}
