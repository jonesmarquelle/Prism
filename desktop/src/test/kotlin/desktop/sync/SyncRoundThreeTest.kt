package desktop.sync

import com.prism.music.connect.LinkKeys
import com.prism.music.sync.MemorySyncStorage
import com.prism.music.sync.RegisterKind
import com.prism.music.sync.SyncEngine
import com.prism.music.sync.SyncRefusedException
import com.prism.music.sync.SyncStore
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.link.SyncAddresses
import com.prism.music.sync.link.SyncBackoff
import com.prism.music.sync.link.SyncException
import com.prism.music.sync.link.SyncFound
import com.prism.music.sync.link.SyncHandler
import com.prism.music.sync.link.SyncHome
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncNode
import com.prism.music.sync.link.SyncPairing
import com.prism.music.sync.link.SyncPeer
import com.prism.music.sync.link.SyncRounds
import com.prism.music.sync.link.SyncLoop
import desktop.connect.NetworkCard
import desktop.signin.connect.PairingStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import com.prism.music.sync.control.SyncPeer as Marked

/**
 * The re-review's round 3: copied announcements can't block sync or fill memory; the phone's calls go out on the home
 * network only; every failure waits, and a wait to reach a peer ends when it comes back; a page can't name another
 * pairing's device; a device paired as something else is never a sync partner.
 */
class SyncRoundThreeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val limits = SyncLimits(handshakeMs = 3_000, helloMs = 1_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500, connectMs = 500)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val net = FakeSyncNetwork()
    private val key = LinkKeys.nonce() + LinkKeys.nonce()
    private val keyHex = LinkKeys.hex(key)
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    private lateinit var store: PairingStore
    private lateinit var desktop: SyncNode
    private val phonePairings = MemorySyncPairings()
    private val nodes = ArrayList<SyncNode>()
    private val binds = CopyOnWriteArrayList<Boolean>()
    @Volatile private var bindFails = false

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        store = PairingStore(tmp.newFolder("data"))
        desktop = DesktopSyncLink.create(
            store, scope, homeNow = { NetworkCard.Home(loopback, 8) }, finder = { net.finder() },
            limits = limits, port = 0, allowLoopback = true, pollMs = 50,
        ).apply { handler = SyncHandler { _, r -> "pc:".toByteArray() + r } }
        nodes += desktop
    }

    @After fun tearDown() {
        nodes.forEach { it.close() }
        scope.cancel()
    }

    private fun phone(kindOf: (String) -> String? = { null }) = SyncNode(
        { PHONE }, SyncIds.KIND_PHONE, phonePairings, MutableStateFlow(SyncHome(loopback, 8)), { net.discovery() }, scope, limits,
        port = 0, allowLoopback = true, browseAlways = true, kindOf = kindOf,
        bind = { s -> binds += s.isConnected; if (bindFails) throw java.io.IOException("no home network") },
    ).also { nodes += it }

    private fun pairBoth() {
        store.save(PHONE, "Test Pixel", keyHex, kind = SyncIds.KIND_PHONE)
        store.markSync(PHONE)
        phonePairings.pair(store.device, keyHex)
        phonePairings.mark(Marked(store.device, "Test PC"))
    }

    /** [n] different ports nothing listens on. */
    private fun deadPorts(n: Int): List<Int> {
        val held = (1..n).map { ServerSocket(0, 1, loopback) }
        return held.map { it.localPort }.also { held.forEach(ServerSocket::close) }
    }

    // ------------------------------------------------------------ 1. Copied announcements

    @Test fun nineOldCopiesHeardFirstStillReachTheRealDevice() = runBlocking {
        pairBoth()
        val phone = phone().apply { start() }
        // An old announcement of the computer's, copied nine times to addresses where nothing answers, heard first.
        val old = SyncIds.announcement(listOf(key), SyncIds.KIND_COMPUTER)
        deadPorts(9).forEachIndexed { i, p -> net.announce("prism-copy-$i", p, old) }
        assertTrue(until { phone.foundCount == 9 })
        desktop.start()
        assertTrue(until { phone.peers().value.singleOrNull()?.endpoints?.size == 10 })
        val peer = phone.peers().value.single()
        assertEquals("the newest announcement first", desktop.listeningPort, peer.endpoints.first().port)
        assertArrayEquals("pc:hi".toByteArray(), phone.exchange(peer, "hi".toByteArray()))
        // Nine more copies heard after the real one: the address that worked is still tried first.
        deadPorts(9).forEachIndexed { i, p -> net.announce("prism-later-$i", p, old) }
        assertTrue(until { phone.peers().value.single().endpoints.size == 19 })
        assertArrayEquals("pc:again".toByteArray(), phone.exchange(phone.peers().value.single(), "again".toByteArray()))
    }

    @Test fun onlyAnnouncementsForAPairingAreKeptAndNoMoreThan32() = runBlocking {
        pairBoth()
        val phone = phone().apply { start() }
        desktop.start()
        assertTrue(until { phone.peers().value.size == 1 })
        assertArrayEquals("pc:1".toByteArray(), phone.exchange(phone.peers().value.single(), "1".toByteArray()))
        // Announcements for no pairing of this phone's: not kept at all.
        deadPorts(40).forEachIndexed { i, p -> net.announce("prism-other-$i", p, SyncIds.announcement(listOf(LinkKeys.nonce() + LinkKeys.nonce()), SyncIds.KIND_COMPUTER)) }
        Thread.sleep(200)
        assertEquals(1, phone.foundCount)
        // Fifty copies of a real tag: at most 32 kept, and the real one (it worked) stays.
        val old = SyncIds.announcement(listOf(key), SyncIds.KIND_COMPUTER)
        deadPorts(50).forEachIndexed { i, p -> net.announce("prism-copy-$i", p, old) }
        assertTrue(until { phone.peers().value.single().endpoints.size == SyncNode.MOST_FOUND })
        assertEquals(SyncNode.MOST_FOUND, phone.foundCount)
        assertTrue(phone.peers().value.single().endpoints.any { it.port == desktop.listeningPort })
        assertArrayEquals("pc:2".toByteArray(), phone.exchange(phone.peers().value.single(), "2".toByteArray()))
    }

    @Test fun twoAddressesAtMostFromOneAnnouncement() {
        val attrs = SyncIds.announcement(listOf(key), SyncIds.KIND_COMPUTER)
        val hosts = (1..6).map { InetAddress.getByName("192.168.1.$it") }
        val peers = SyncNode.match(listOf(SyncFound("a", hosts, 47323, attrs)), listOf(SyncPairing("pc", "PC", keyHex)), SyncIds.KIND_PHONE) {
            SyncAddresses.onHome(it, SyncHome(hosts[0], 24))
        }
        assertEquals(hosts.take(2).map { InetSocketAddress(it, 47323) }, peers.single().endpoints)
    }

    // ------------------------------------------------------------ 2. The phone's calls on the home network

    @Test fun everyCallIsBoundToTheHomeNetworkBeforeItConnects() = runBlocking {
        pairBoth()
        val phone = phone().apply { start() }
        desktop.start()
        assertTrue(until { phone.peers().value.size == 1 })
        val peer = phone.peers().value.single()
        assertArrayEquals("pc:x".toByteArray(), phone.exchange(peer, "x".toByteArray()))
        assertEquals(listOf(false), binds.toList())
        // No home network to bind to (gone, or only a VPN): nothing goes out.
        bindFails = true
        val e = runCatching { phone.exchange(peer, "y".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.UNREACHABLE, e.reason)
        assertEquals(2, binds.size)
    }

    // ------------------------------------------------------------ 3. Every failure waits; coming back ends the wait

    @Test fun anyFailureWaitsAndAPeerThatComesBackIsTriedAtOnce() = runBlocking {
        var now = 1_000_000L
        pairBoth()
        val phone = phone().apply { start() }
        desktop.start()
        assertTrue(until { phone.peers().value.size == 1 })
        val peer = phone.peers().value.single()
        // The engine (or its storage) failing, not the connection: it waits too.
        val tries = AtomicInteger()
        var boom = true
        var home: Any? = "home-1"
        val runner = SyncLoop(phone, SyncBackoff { now }, home = { home }) { _, c ->
            tries.incrementAndGet(); if (boom) error("disk full") else c.exchange("ok".toByteArray())
        }
        assertEquals(SyncLoop.Outcome.Failed(null, 30_000), runner.syncWith(peer))
        assertTrue(runner.syncWith(peer) is SyncLoop.Outcome.Waiting)
        assertEquals(1, tries.get())
        boom = false
        now += 30_000
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(peer))
        // The computer goes off: it can't be reached, and the next try waits.
        desktop.close()
        assertTrue(runner.syncWith(peer) is SyncLoop.Outcome.Failed)
        assertTrue(runner.syncWith(peer) is SyncLoop.Outcome.Waiting)
        // It comes back with a new announcement: tried at once, not after the wait.
        val back = DesktopSyncLink.create(
            store, scope, homeNow = { NetworkCard.Home(loopback, 8) }, finder = { net.finder() }, limits = limits, port = 0, allowLoopback = true, pollMs = 50,
        ).apply { handler = SyncHandler { _, r -> r } }
        nodes += back
        back.start()
        assertTrue(until { phone.peers().value.singleOrNull()?.let { it.heard > peer.heard && it.endpoints.any { e -> e.port == back.listeningPort } } == true })
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(phone.peers().value.single()))
        // A new home network ends a wait to reach it as well.
        val gone = phone.peers().value.single()
        back.close()
        assertTrue(runner.syncWith(gone) is SyncLoop.Outcome.Failed)
        assertTrue(runner.syncWith(gone) is SyncLoop.Outcome.Waiting)
        home = "home-2"
        assertTrue(runner.syncWith(gone) is SyncLoop.Outcome.Failed)
    }

    @Test fun aRefusalWaitsWhateverChanges() = runBlocking {
        var now = 1_000_000L
        var home: Any? = "home-1"
        pairBoth()
        val phone = phone().apply { start() }
        desktop.start()
        assertTrue(until { phone.peers().value.size == 1 })
        val runner = SyncLoop(phone, SyncBackoff { now }, home = { home }) { _, _ -> throw SyncRefusedException("store full") }
        val peer = phone.peers().value.single()
        assertEquals(SyncLoop.Outcome.Refused(30_000), runner.syncWith(peer))
        home = "home-2"
        assertTrue(runner.syncWith(peer.copy(heard = peer.heard + 1)) is SyncLoop.Outcome.Waiting)
    }

    // ------------------------------------------------------------ 5. A page under another pairing's device

    private class Albums : RegisterKind {
        override val name = "test.album"
        val rows = LinkedHashMap<String, String>()
        override fun rows(): Map<String, String> = LinkedHashMap(rows)
        override fun applyIncoming(changed: Map<String, String?>) { for ((id, v) in changed) if (v == null) rows.remove(id) else rows[id] = v }
    }

    private class Side(id: String) {
        val albums = Albums()
        val engine = SyncEngine(SyncStore.open(MemorySyncStorage(), { id }), listOf(albums))
    }

    @Test fun aPageUnderAnotherPairingsDeviceIsRefused() {
        val phone = Side("phone-engine")
        val pc = Side("pc-engine").apply { albums.rows["a"] = "{}"; engine.scan() }
        val other = Side("other-engine")
        // From the computer's pairing: lands.
        SyncRounds.receive(phone.engine, pc.engine.answer(phone.engine.hello("pc-pairing"), peerKey = "phone-pairing"), "pc-pairing")
        assertEquals("{}", phone.albums.rows["a"])
        // Another paired device sending a page that names the computer's engine: refused, nothing applied.
        val forged = other.engine.answer(phone.engine.hello("tv-pairing"), peerKey = "phone-pairing").copy(device = "pc-engine")
        assertTrue(runCatching { SyncRounds.receive(phone.engine, forged, "tv-pairing") }.exceptionOrNull() is SyncRefusedException)
        // Or naming this phone's own engine.
        val mine = other.engine.answer(phone.engine.hello("tv-pairing"), peerKey = "phone-pairing").copy(device = "phone-engine")
        assertTrue(runCatching { SyncRounds.receive(phone.engine, mine, "tv-pairing") }.exceptionOrNull() is SyncRefusedException)
        // Its own engine's pages land.
        SyncRounds.receive(phone.engine, other.engine.answer(phone.engine.hello("tv-pairing"), peerKey = "phone-pairing"), "tv-pairing")
    }

    // ------------------------------------------------------------ 7. Paired as something else

    @Test fun aDevicePairedAsSomethingElseIsNeverASyncPartner() = runBlocking {
        // Kept as a TV at pairing, marked for sync all the same: the computer answers it nothing.
        store.save("tv-device", "Living room TV", keyHex, kind = "tv")
        store.markSync("tv-device")
        desktop.start()
        assertTrue(until { desktop.listening.value })
        RawCaller(desktop.listeningPort!!, "tv-device").use { c -> assertNull(c.hello()) }
        // The phone side the same: a pairing kept as a TV is never called.
        pairBoth()
        val phone = phone(kindOf = { if (it == store.device) "tv" else null }).apply { start() }
        assertTrue(until { phone.listening.value })
        val e = runCatching { phone.exchange(SyncPeer(store.device, "PC", listOf(InetSocketAddress(loopback, desktop.listeningPort!!))), "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REFUSED, e.reason)
        assertFalse(phone.peers().value.any { it.device == store.device })
    }

    private companion object {
        const val PHONE = "test-phone-5555"
    }
}
