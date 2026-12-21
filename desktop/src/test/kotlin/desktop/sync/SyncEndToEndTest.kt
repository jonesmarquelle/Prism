package desktop.sync

import android.content.FilePrefsContext
import android.content.SharedPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import com.prism.music.connect.LinkKeys
import com.prism.music.data.PrismLibrary
import com.prism.music.data.SavedAlbum
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.toEntity
import com.prism.music.data.looks.Look
import com.prism.music.data.looks.LookStore
import com.prism.music.data.lyrics.UserLyricsStore
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.SettingsRepository
import com.prism.music.sync.ListKind
import com.prism.music.sync.RegisterKind
import com.prism.music.sync.SyncFailure
import com.prism.music.sync.SyncKinds
import com.prism.music.sync.SyncRunner
import com.prism.music.sync.SyncStatus
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncAccount
import com.prism.music.sync.control.SyncIdentity
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.link.SyncAccountGate
import com.prism.music.sync.link.SyncHandler
import com.prism.music.sync.link.SyncHome
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncLinkTransport
import com.prism.music.sync.link.SyncLoop
import com.prism.music.sync.link.SyncNode
import com.prism.music.sync.link.SyncRounds
import desktop.data.DesktopDatabase
import desktop.data.DesktopPaths
import desktop.data.DesktopSettings
import desktop.data.extras.OwnBestParts
import desktop.data.extras.OwnCovers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Sync end to end, as the apps wire it (integration step 2): two full stacks, each the adapters' runner on real stores
 * ([DesktopSync]: the phone-shaped one keeps its prefs typed, as Android does) plugged into a real [SyncNode]
 * ([SyncLinkTransport.plug]: the account check first in every session, then the runner's requests as data frames), the
 * two nodes finding each other on a made-up home network at 127.0.0.1. Made-up data only.
 */
class SyncEndToEndTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val opened = ArrayList<AutoCloseable>()
    private val net = FakeSyncNetwork()
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val limits = SyncLimits(handshakeMs = 3_000, exchangeMs = 10_000, idleMs = 5_000, handlerMs = 8_000, connectMs = 1_000)
    /** The pairing's key, both sides (what the QR pairing gave them). */
    private val key = LinkKeys.hex(LinkKeys.nonce() + LinkKeys.nonce())

    @After fun end() {
        opened.reversed().forEach { runCatching { it.close() } }
        scope.cancel()
    }

    /**
     * One device, whole: its stores, its runner, its link node, its account. Its node browses as the app's does: a
     * computer all the while, a phone only while something asks for its peers ([browseAlways]). [startNode] false: its
     * node starts later ([Device.node]`.start()`), as a phone not yet announced.
     */
    inner class Device(
        name: String, val me: SyncPeer, val other: SyncPeer, val phone: Boolean, browseAlways: Boolean = !phone, startNode: Boolean = true,
        /** False: its mDNS never works (nothing announced, nothing found), as on a network that drops multicast. */
        discovers: Boolean = true,
        port: Int = 0,
        peerPort: Int = SyncIds.PORT,
        val addresses: com.prism.music.sync.link.SyncAddressBook = com.prism.music.sync.link.SyncAddressBook.Memory(),
    ) {
        val dir: File = Files.createTempDirectory(DesktopPaths.dataDir.toPath(), "e2e-$name-").toFile()
        val library = PrismLibrary(File(dir, "library"))
        val settings: SettingsRepository = DesktopSettings.open(dir, scope)
        private val typed = HashMap<String, DesktopSyncTest.TypedPrefs>()
        private val files = FilePrefsContext(File(dir, "prefs"))
        val prefs: (String) -> SharedPreferences = if (phone) { n -> synchronized(typed) { typed.getOrPut(n) { DesktopSyncTest.TypedPrefs() } } } else { n -> files.getSharedPreferences(n, 0) }
        val db: DesktopDatabase = DesktopDatabase.open(File(dir, "prism.db")).also { opened += it }
        val looks = LookStore(FilePrefsContext(File(dir, "looks")), settings, scope)
        private val covers = OwnCovers(File(dir, "covers"))
        private val bestParts = OwnBestParts(prefs(DesktopSync.BEST_PARTS))
        private val lyrics = UserLyricsStore(File(dir, UserLyricsStore.DIR))
        val pairings = MemorySyncPairings().apply { pair(other.id, key); mark(other) }
        @Volatile var account: SyncIdentity = SyncAccount.identity(true, "made-up-account-1")
        val sync = DesktopSync(
            dir,
            DesktopSync.Parts(library, settings, prefs, db, { covers }, { bestParts }, { looks }, { lyrics }),
            scope, pairings, debounceMs = 100, firstSyncYields = !phone, log = {},
        )
        val runner: SyncRunner get() = sync.runner
        val node = SyncNode(
            { me.id }, if (phone) SyncIds.KIND_PHONE else SyncIds.KIND_COMPUTER, pairings, MutableStateFlow(SyncHome(loopback, 8)),
            { if (discovers) net.discovery() else null }, scope, limits, port = port, allowLoopback = true, browseAlways = browseAlways,
            addresses = addresses, peerPort = peerPort,
        ).also { opened += AutoCloseable { it.close() } }
        val gate = SyncAccountGate({ account }, pairings)
        /** Every line the transport logged. */
        val logged = CopyOnWriteArrayList<String>()
        val transport: SyncLinkTransport = SyncLinkTransport.plug(runner, node, gate, pairings, scope, findMs = 4_000) { logged += it }

        /** Data frames this device answered (requests other devices' runners sent it, past the account check). */
        val served = AtomicInteger()
        /** Every request this device was sent, in order: "account" or "data". */
        val requests = CopyOnWriteArrayList<String>()

        init {
            val real = node.handler!!
            node.handler = SyncHandler { p, r ->
                val data = r.isNotEmpty() && r[0] == SyncRounds.DATA
                requests += if (data) "data" else "account"
                real.onRequest(p, r).also { if (data) served.incrementAndGet() }
            }
            if (startNode) node.start()
        }

        fun setting(name: String) = settings.prefsNow.value.asMap().entries.firstOrNull { it.key.name == name }?.value
        fun settled() = runBlocking { settings.editNow { } }

        fun play(songId: String, at: Long) {
            val e = PlayEventEntity(songId = songId, timestamp = at, playedMs = 60_000)
            db.write { d ->
                if (d.songs().get(songId) == null) d.songs().upsert(song(songId).toEntity())
                d.plays().insert(e)
            }
            runBlocking { sync.recordPlay(e, db.read { d -> d.songs().get(songId) })?.join() }
        }

        fun plays(): List<Pair<String, Long>> = db.read { d -> d.plays().events(0, Long.MAX_VALUE) }.map { it.songId to it.timestamp }.sortedBy { it.second }

        /** Whether the other device is found on the (made-up) home network now. */
        fun sees(): Boolean = node.peers().value.any { it.device == other.id }

        /** The store's records of the other device's pairing (by the runner's key for it). */
        fun keepsPeer(): Boolean = SyncRunner.peerKeyOf(key) in runner.engine()!!.store.peers()
    }

    private val phonePeer = SyncPeer("e2e-phone", "Made-up Pixel")
    private val pcPeer = SyncPeer("e2e-pc", "Made-up PC")

    /** A phone and a computer paired for sync, both running; the computer has found the phone (it looks all the while). */
    private fun pair(): Pair<Device, Device> {
        val phone = Device("phone", phonePeer, pcPeer, phone = true)
        val pc = Device("pc", pcPeer, phonePeer, phone = false)
        assertTrue("the computer found the phone", until(8_000) { pc.sees() })
        return phone to pc
    }

    /** Every kind reads the same on both sides. */
    private fun assertConverged(phone: Device, pc: Device) {
        for (k in phone.sync.kinds) {
            when (k) {
                is RegisterKind -> assertEquals("kind ${k.name}", k.rows(), (pc.sync.kinds.first { it.name == k.name } as RegisterKind).rows())
                is ListKind -> assertEquals("kind ${k.name}", k.lists(), (pc.sync.kinds.first { it.name == k.name } as ListKind).lists())
            }
        }
    }

    private fun failure(d: Device) = (d.runner.status.value as? SyncStatus.Failed)?.reason

    // (a) -----------------------------------------------------------------------------------------------------------

    @Test
    fun a_aReorderedPlaylistArrivesInItsOrderAndEditsOnBothSidesConverge() = runBlocking {
        val (phone, pc) = pair()
        val mix = phone.library.create("Made-up mix", listOf(song(A), song(B), song(C), song(D)))
        phone.library.reorder(mix, listOf(song(C), song(A), song(D), song(B)))
        // The computer's first sync after the QR pairing, over the link.
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertEquals(listOf(C, A, D, B), pc.library.list(mix)!!.songs.map { it.id })
        assertEquals("Made-up mix", pc.library.list(mix)!!.title)

        // Edits on both sides: the phone moves a song and drops one, the computer renames and adds one.
        phone.library.reorder(mix, listOf(song(B), song(C), song(A), song(D)))
        phone.library.remove(mix, D)
        pc.library.rename(mix, "Made-up mix, renamed", "")
        pc.library.add(mix, listOf(song(E)))
        assertEquals(1, phone.runner.syncAll())
        assertEquals(1, pc.runner.syncAll())
        phone.settled(); pc.settled()
        val onPhone = phone.library.list(mix)!!
        val onPc = pc.library.list(mix)!!
        assertEquals("Made-up mix, renamed", onPhone.title)
        assertEquals(onPhone.title, onPc.title)
        assertEquals(onPhone.songs.map { it.id }, onPc.songs.map { it.id })
        assertEquals(listOf(B, C, A), onPhone.songs.map { it.id }.filter { it != E })
        assertTrue(E in onPhone.songs.map { it.id })
        assertFalse(D in onPc.songs.map { it.id })
        assertConverged(phone, pc)
        // Each exchange went through the account check first, then data.
        assertEquals("account", pc.requests.first())
        assertEquals("account", phone.requests.first())
    }

    // (b) -----------------------------------------------------------------------------------------------------------

    @Test
    fun b_aFirstSyncBetweenTwoSidesWithDataOnlyAdds() = runBlocking {
        val (phone, pc) = pair()
        val phoneMix = phone.library.create("Phone mix", listOf(song(A), song(B)))
        phone.library.saveAlbum(SavedAlbum("MPREb_phone1", "Phone Album", "Made-up Artist", "https://lh3.googleusercontent.com/p", savedAt = 5))
        phone.play(A, 1_000)
        val pcMix = pc.library.create("PC mix", listOf(song(C)))
        pc.library.saveAlbum(SavedAlbum("MPREb_pc1", "PC Album", "Made-up Artist", "https://lh3.googleusercontent.com/q", savedAt = 6))
        pc.play(C, 2_000)

        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        // The computer's own things are kept and go back to the phone (an add-only first exchange, then one more).
        assertTrue(until(8_000) { phone.library.list(pcMix) != null })
        phone.runner.syncAll()
        pc.runner.syncAll()
        phone.settled(); pc.settled()

        for (d in listOf(phone, pc)) {
            assertEquals(listOf(A, B), d.library.list(phoneMix)!!.songs.map { it.id })
            assertEquals(listOf(C), d.library.list(pcMix)!!.songs.map { it.id })
            assertTrue(d.library.isSaved("MPREb_phone1"))
            assertTrue(d.library.isSaved("MPREb_pc1"))
            assertEquals(listOf(A to 1_000L, C to 2_000L), d.plays())
        }
        assertConverged(phone, pc)
    }

    // (c) -----------------------------------------------------------------------------------------------------------

    @Test
    fun c_playsOnBothSidesEndAsTheUnionWithNoDoubles() = runBlocking {
        val (phone, pc) = pair()
        phone.play(A, 1_000)
        phone.play(B, 3_000)
        pc.play(C, 2_000)
        pc.play(A, 4_000)
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        phone.runner.syncAll()
        pc.runner.syncAll()
        val union = listOf(A to 1_000L, C to 2_000L, B to 3_000L, A to 4_000L)
        assertEquals(union, phone.plays())
        assertEquals(union, pc.plays())
        // More plays, and sync again and again: still each once.
        phone.play(D, 5_000)
        pc.play(D, 6_000)
        repeat(2) { phone.runner.syncAll(); pc.runner.syncAll() }
        val more = union + listOf(D to 5_000L, D to 6_000L)
        assertEquals(more, phone.plays())
        assertEquals(more, pc.plays())
    }

    // (d) -----------------------------------------------------------------------------------------------------------

    @Test
    fun d_looksSyncOnlyWhileKeepLookAndSettingsTheSameIsOn() = runBlocking {
        val (phone, pc) = pair()
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        // Off on both: a Look and an accent made on the phone stay there; the rest still syncs.
        for (d in listOf(phone, pc)) {
            d.settings.setSyncLookSettings(false)
            withTimeout(5_000) { d.settings.flow.first { !it.behavior.syncLookSettings } }
        }
        val sunset = phone.looks.keep(Look("sunset", "Made-up Sunset", mapOf("accent" to "i:77")))
        phone.settings.editNow { it[intPreferencesKey("accent")] = 77 }; phone.settled()
        val mix = phone.library.create("Made-up list", listOf(song(A)))
        assertEquals(1, phone.runner.syncAll())
        pc.settled()
        assertTrue(pc.looks.mine.value.none { it.id == sunset.id })
        assertNull(pc.setting("accent"))
        assertEquals(listOf(A), pc.library.list(mix)!!.songs.map { it.id })
        // On again, on both: the Look and the accent arrive.
        for (d in listOf(phone, pc)) {
            d.settings.setSyncLookSettings(true)
            withTimeout(5_000) { d.settings.flow.first { it.behavior.syncLookSettings } }
        }
        phone.runner.syncAll()
        pc.runner.syncAll()
        phone.settled(); pc.settled()
        assertTrue("the Look on the computer", pc.looks.mine.value.any { it.id == sunset.id })
        assertEquals(77, pc.setting("accent"))
        // The switch itself never leaves its device.
        pc.settings.setSyncLookSettings(false); pc.settled()
        phone.runner.syncAll()
        assertEquals(true, phone.settings.current.behavior.syncLookSettings)
    }

    // (e) -----------------------------------------------------------------------------------------------------------

    @Test
    fun e_unpairingStopsAllExchangeAndForgetsThePeer() = runBlocking {
        val (phone, pc) = pair()
        phone.library.create("Before", listOf(song(A)))
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        phone.runner.syncAll()
        assertTrue(phone.keepsPeer())
        assertTrue(pc.keepsPeer())

        // The computer forgets the phone (Settings → Sync's "Forget this device"): its engine forgets the pairing too.
        pc.sync.control.forget(phonePeer)
        assertTrue("forgotten in the computer's engine", until { !pc.keepsPeer() })
        val servedBefore = pc.served.get()
        val after = phone.library.create("After", listOf(song(B)))
        // The phone still has the pairing: it tries, and the computer answers nothing (not paired there any more).
        assertEquals(0, phone.runner.syncAll())
        assertEquals(SyncFailure.UNREACHABLE, failure(phone))
        assertEquals(servedBefore, pc.served.get())
        assertNull(pc.library.list(after))
        // Nothing goes out from the computer either: no peer to sync with.
        assertEquals(0, pc.runner.syncAll())

        // The phone unpairs too (the sign-in page's way: the pairing goes, not through the runner): forgotten there.
        phone.pairings.forget(pcPeer.id)
        assertTrue("forgotten in the phone's engine", until { !phone.keepsPeer() })
        assertEquals(0, phone.runner.syncAll())
        assertEquals(servedBefore, pc.served.get())
    }

    // (f) -----------------------------------------------------------------------------------------------------------

    @Test
    fun f_differentAccountsMoveNothingAndSuspendThePair() = runBlocking {
        val (phone, pc) = pair()
        phone.account = SyncAccount.identity(true, "made-up-account-1")
        pc.account = SyncAccount.identity(true, "made-up-account-2")
        val mix = phone.library.create("Made-up mix", listOf(song(A)))
        pc.library.create("PC mix", listOf(song(B)))
        phone.play(A, 1_000)

        assertFalse(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        // Only the account check ran: no data frame either way, nothing moved.
        assertEquals(0, phone.served.get())
        assertEquals(0, pc.served.get())
        assertEquals(listOf("account"), phone.requests.toList())
        assertNull(pc.library.list(mix))
        assertTrue(pc.plays().isEmpty())
        // Suspended on both sides: "Pair again to sync"; the runner says the other device doesn't take this one now.
        assertTrue(until { pcPeer.id in phone.pairings.suspended.value && phonePeer.id in pc.pairings.suspended.value })
        assertEquals(SyncFailure.NOT_PAIRED, failure(pc))
        assertEquals(0, phone.runner.syncAll())
        assertEquals(SyncFailure.NOT_PAIRED, failure(phone))
        assertEquals(0, pc.served.get())
        // The link's own outcome for that session.
        assertEquals(SyncLoop.Outcome.Suspended, pc.transport.outcomes[phonePeer.id])
    }

    // Fix round (review of 2fc446c1) ------------------------------------------------------------------------------

    /** The phone looks for its computer only while sync needs it, and an exchange it starts finds it (review item 1). */
    @Test
    fun g_thePhoneStartsAndFindsTheComputer() = runBlocking {
        val (phone, pc) = pair()
        assertTrue(until { pc.node.listeningPort != null })
        assertFalse("not looking while nothing asks", phone.node.browsing)
        val mix = phone.library.create("Made-up mix", listOf(song(A), song(B)))
        pc.library.create("PC mix", listOf(song(C)))
        assertTrue(phone.runner.runFirstSync(pcPeer, takeTheirs = false))
        assertEquals(listOf(A, B), pc.library.list(mix)!!.songs.map { it.id })
        assertEquals(2, phone.library.lists.value.size)
        // "Sync now" and the sync after an edit find it the same way.
        phone.library.add(mix, listOf(song(D)))
        assertEquals(1, phone.runner.syncAll())
        assertEquals(listOf(A, B, D), pc.library.list(mix)!!.songs.map { it.id })
        assertTrue("stops looking once done", until { !phone.node.browsing })
    }

    /** The computer's first sync after the QR pairing, started before the phone's announcement is heard (review item 1). */
    @Test
    fun h_theComputersFirstSyncWaitsForThePhoneToBeHeard() = runBlocking {
        val phone = Device("phone", phonePeer, pcPeer, phone = true, startNode = false)
        val pc = Device("pc", pcPeer, phonePeer, phone = false)
        val mix = phone.library.create("Made-up mix", listOf(song(A)))
        val first = scope.async(Dispatchers.IO) { pc.runner.runFirstSync(phonePeer, takeTheirs = true) }
        Thread.sleep(1_000)
        assertFalse(pc.sees())
        phone.node.start()
        assertTrue(withTimeout(20_000) { first.await() })
        assertTrue("the first-sync card says Here", pc.runner.state.value is com.prism.music.sync.control.SyncState.Done)
        assertEquals(listOf(A), pc.library.list(mix)!!.songs.map { it.id })
    }

    /**
     * An account id not known yet: its own words, not "didn't answer"; a try during the wait after it shows nothing new,
     * and the transport logs the hold once, not once per try (review item 3).
     */
    @Test
    fun i_anAccountNotKnownYetHasItsOwnWordsAndWaitsQuietly() = runBlocking {
        val (phone, pc) = pair()
        phone.account = SyncIdentity.Unknown
        assertFalse(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertEquals(SyncFailure.ACCOUNT_PENDING, failure(pc))
        assertEquals(0, phone.served.get())
        val loggedBefore = pc.logged.size
        repeat(5) { pc.play(A, 1_000L + it); pc.runner.syncAll() }
        assertEquals(SyncFailure.ACCOUNT_PENDING, failure(pc))
        assertEquals(loggedBefore, pc.logged.size)
        assertEquals(0, phone.served.get())
    }

    // Fix round 2 (review of 06ce056b) ---------------------------------------------------------------------------

    /** "Sync now" during a wait (here, the account not known yet, then known) really exchanges (item 3). */
    @Test
    fun j_syncNowDuringAWaitReallyExchanges() = runBlocking {
        val (phone, pc) = pair()
        phone.account = SyncIdentity.Unknown
        assertFalse(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertEquals(SyncFailure.ACCOUNT_PENDING, failure(pc))
        phone.account = SyncAccount.identity(true, "made-up-account-1")
        val mix = phone.library.create("Made-up mix", listOf(song(A)))
        pc.sync.control.syncNow()
        assertTrue("Sync now went through", until(8_000) { pc.library.list(mix) != null })
    }

    /** Pairing again by QR after the pair was suspended: the first sync completes and its card says Here (item 3). */
    @Test
    fun k_aFirstSyncAfterPairingAgainCompletes() = runBlocking {
        val (phone, pc) = pair()
        pc.account = SyncAccount.identity(true, "made-up-account-2")
        assertFalse(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertTrue(until { pcPeer.id in phone.pairings.suspended.value && phonePeer.id in pc.pairings.suspended.value })
        // Signed in to the same account now, and paired again: a new key on both sides, the marks made afresh.
        pc.account = SyncAccount.identity(true, "made-up-account-1")
        val again = LinkKeys.hex(LinkKeys.nonce() + LinkKeys.nonce())
        phone.pairings.pair(pcPeer.id, again); phone.pairings.mark(pcPeer)
        pc.pairings.pair(phonePeer.id, again); pc.pairings.mark(phonePeer)
        val mix = phone.library.create("Made-up mix", listOf(song(A)))
        assertTrue(until(8_000) { pc.sees() })
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertTrue(pc.runner.state.value is com.prism.music.sync.control.SyncState.Done)
        assertEquals(listOf(A), pc.library.list(mix)!!.songs.map { it.id })
    }

    // Fix round 3 (A16 ↔ PC trial on 7a0771da) -------------------------------------------------------------------

    /** Item 1: two signed-out devices, paired for sync: the first sync completes (their account check is pending). */
    @Test
    fun l_twoSignedOutDevicesFirstSyncCompletes() = runBlocking {
        val (phone, pc) = pair()
        phone.account = SyncAccount.identity(false, null)
        pc.account = SyncAccount.identity(false, null)
        val mix = phone.library.create("Made-up mix", listOf(song(A)))
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertTrue(pc.runner.state.value is com.prism.music.sync.control.SyncState.Done)
        assertEquals(listOf(A), pc.library.list(mix)!!.songs.map { it.id })
    }

    private fun freePort(): Int = java.net.ServerSocket(0, 1, loopback).use { it.localPort }

    /**
     * Item 2a and 2b: mDNS never works on this network. The phone calls its computer at the last address that worked;
     * the computer keeps the address the phone called in from, so it reaches a phone it never found.
     */
    @Test
    fun m_devicesNeverFoundAreReachedAtTheirLastAddress() = runBlocking {
        val phonePort = freePort()
        val pc = Device("pc", pcPeer, phonePeer, phone = false, discovers = false, peerPort = phonePort)
        assertTrue(until { pc.node.listeningPort != null })
        val book = com.prism.music.sync.link.SyncAddressBook.Memory()
        book.put(pcPeer.id, java.net.InetSocketAddress(loopback, pc.node.listeningPort!!))
        val phone = Device("phone", phonePeer, pcPeer, phone = true, discovers = false, port = phonePort, addresses = book)
        assertTrue(until { phone.node.listeningPort == phonePort })
        assertFalse(pc.sees())
        val mix = phone.library.create("Made-up mix", listOf(song(A)))
        assertEquals(1, phone.runner.syncAll(force = true))
        assertEquals(listOf(A), pc.library.list(mix)!!.songs.map { it.id })
        // The computer kept where the phone called in from (on the port a phone listens on), and reaches it there.
        assertEquals(java.net.InetSocketAddress(loopback, phonePort), pc.addresses.get(phonePeer.id))
        val back = pc.library.create("Made-up mix from the PC", listOf(song(B)))
        assertEquals(1, pc.runner.syncAll(force = true))
        assertEquals(listOf(B), phone.library.list(back)!!.songs.map { it.id })
    }

    /** Item 2: an old address (nothing answers there now) falls back to mDNS, and the address that worked is kept. */
    @Test
    fun n_aStaleAddressFallsBackToMdns() = runBlocking {
        val pc = Device("pc", pcPeer, phonePeer, phone = false)
        assertTrue(until { pc.node.listeningPort != null })
        val book = com.prism.music.sync.link.SyncAddressBook.Memory()
        val stale = java.net.InetSocketAddress(loopback, freePort())
        book.put(pcPeer.id, stale)
        val phone = Device("phone", phonePeer, pcPeer, phone = true, addresses = book)
        val mix = phone.library.create("Made-up mix", listOf(song(A)))
        assertEquals(1, phone.runner.syncAll(force = true))
        assertEquals(listOf(A), pc.library.list(mix)!!.songs.map { it.id })
        assertEquals(java.net.InetSocketAddress(loopback, pc.node.listeningPort!!), book.get(pcPeer.id))
    }

    /**
     * The A16 retest on d5598115: mDNS off on both sides from the start (a Public network). Each side keeps the other's
     * first address at pairing, as the pairing code does ([com.prism.music.sync.link.SyncNode.rememberPaired]: the phone
     * the QR's host and `sp`, the computer the address the phone's pairing came from), and the first sync completes in
     * both directions on those addresses alone.
     */
    @Test
    fun o_mdnsOffFromTheStartTheFirstSyncUsesTheAddressesFromThePairing() = runBlocking {
        val phonePort = freePort()
        val pc = Device("pc", pcPeer, phonePeer, phone = false, discovers = false, peerPort = phonePort)
        val phone = Device("phone", phonePeer, pcPeer, phone = true, discovers = false, port = phonePort)
        assertTrue(until { pc.node.listeningPort != null && phone.node.listeningPort == phonePort })
        // The pairing: the phone keeps the QR's address and sync port; the computer where the phone's pairing came from.
        phone.node.rememberPaired(pcPeer.id, loopback, pc.node.listeningPort)
        pc.node.rememberPaired(phonePeer.id, loopback)
        assertFalse(pc.sees())
        assertFalse(phone.sees())
        // The computer's first sync (it was set up from the phone), then a change each way.
        val mix = phone.library.create("Made-up mix", listOf(song(A)))
        assertTrue(pc.runner.runFirstSync(phonePeer, takeTheirs = true))
        assertEquals(listOf(A), pc.library.list(mix)!!.songs.map { it.id })
        val fromPc = pc.library.create("Made-up mix from the PC", listOf(song(B)))
        assertEquals(1, pc.runner.syncAll(force = true))
        assertEquals(listOf(B), phone.library.list(fromPc)!!.songs.map { it.id })
        val fromPhone = phone.library.create("Another made-up mix", listOf(song(A), song(B)))
        assertEquals(1, phone.runner.syncAll(force = true))
        assertEquals(listOf(A, B), pc.library.list(fromPhone)!!.songs.map { it.id })
    }

    /**
     * A16 retest on d5598115 (D): the phone away, its last address known, the computer tried every 49.5 s: the direct
     * call cleared the wait left by the search before, so every failure waited 30 s again. Now the waits grow (30 s,
     * 1 min, 2 min, ...): at most 4 real tries in 5 minutes of tries every 10 s.
     */
    @Test
    fun p_anUnreachablePhoneAtAKnownAddressIsTriedLessAndLessOften() = runBlocking {
        val pc = Device("pc", pcPeer, phonePeer, phone = false, discovers = false)
        assertTrue(until { pc.node.listeningPort != null })
        pc.node.rememberPaired(phonePeer.id, loopback, freePort())
        var now = 1_000_000L
        val t = SyncLinkTransport(pc.node, pc.gate, scope, com.prism.music.sync.link.SyncBackoff(clock = { now }), findMs = 200)
        var tries = 0
        while (now < 1_000_000L + 300_000L) {
            val e = runCatching { t.exchange(phonePeer, "made-up".toByteArray()) }.exceptionOrNull()
            assertTrue("$e", e is java.io.IOException)
            if (e !is com.prism.music.sync.SyncWaitException) tries++
            now += 10_000
        }
        assertTrue("$tries tries in 5 minutes", tries in 1..4)
    }

    /** A caller that skips the account check and sends the runner's request straight away gets no answer, no data. */
    @Test
    fun f_aDataFrameBeforeTheAccountCheckGetsNothing() = runBlocking {
        val (phone, pc) = pair()
        phone.library.create("Made-up mix", listOf(song(A)))
        val found = pc.node.peers().value.first { it.device == phonePeer.id }
        val hello = com.prism.music.sync.SyncRequest(pc.runner.deviceId!!, hello = pc.runner.engine()!!.hello("made-up"))
        val asked = runCatching {
            pc.node.session(found) { c -> c.exchange(byteArrayOf(SyncRounds.DATA) + SyncRunner.encode(hello)) }
        }
        assertTrue("${asked.exceptionOrNull()}", (asked.exceptionOrNull() as? com.prism.music.sync.link.SyncException)?.reason == com.prism.music.sync.link.SyncException.Reason.REMOTE)
        assertEquals(0, phone.served.get())
        assertEquals(listOf("data"), phone.requests.toList())
    }

    companion object {
        fun song(id: String) = Song(id, "Made-up $id", listOf(ArtistRef("Made-up Artist", "UCmadeup")), durationSec = 200)
        const val A = "aaaaaaaaaaa"
        const val B = "bbbbbbbbbbb"
        const val C = "ccccccccccc"
        const val D = "ddddddddddd"
        const val E = "eeeeeeeeeee"
    }
}
