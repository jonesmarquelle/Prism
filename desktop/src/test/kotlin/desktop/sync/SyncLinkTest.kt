package desktop.sync

import com.prism.music.connect.LinkKeys
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.link.HandshakeLimiter
import com.prism.music.sync.link.SyncAddresses
import com.prism.music.sync.link.SyncException
import com.prism.music.sync.link.SyncFound
import com.prism.music.sync.link.SyncHandler
import com.prism.music.sync.link.SyncHome
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncNode
import com.prism.music.sync.link.SyncPairing
import com.prism.music.sync.link.SyncPeer
import com.prism.music.sync.link.SyncServer
import com.prism.music.sync.link.SyncWire
import desktop.connect.NetworkCard
import desktop.signin.connect.PairingStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import com.prism.music.sync.control.SyncPeer as Marked

/**
 * Home-network sync's transport (plan-sync.md Part 2), end to end on this computer's loopback: a "phone" end (the shared
 * [SyncNode] as the phone runs it) and a "desktop" end (this app's own wiring, [DesktopSyncLink], on a [PairingStore]),
 * finding each other on an in-memory network. And what the transport has to refuse: a device that isn't a sync
 * pairing, another device answering, replayed, reordered or altered frames, frames too long or too slow, too much at
 * once, connections cut short; and what it must never say on the network.
 */
class SyncLinkTest {
    @get:Rule val tmp = TemporaryFolder()

    private val limits = SyncLimits(
        maxMessage = 64 * 1024, handshakeMs = 3_000, helloMs = 1_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500,
        connectMs = 1_000, messageMs = 1_500, inFlightBytes = 100_000,
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val net = FakeSyncNetwork()
    private val key = LinkKeys.nonce() + LinkKeys.nonce()
    private val keyHex = LinkKeys.hex(key)
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address
    @Volatile private var desktopHome: NetworkCard.Home? = NetworkCard.Home(loopback, 8)
    private val phoneHome = MutableStateFlow<SyncHome?>(SyncHome(loopback, 8))
    private lateinit var store: PairingStore
    private lateinit var desktop: SyncNode
    private lateinit var phone: SyncNode
    private val phonePairings = MemorySyncPairings()
    private val desktopAsked = AtomicInteger()
    private val phoneAsked = AtomicInteger()

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        store = PairingStore(tmp.newFolder("data"))
        desktop = DesktopSyncLink.create(
            store, scope, homeNow = { desktopHome }, finder = { net.finder() },
            limits = limits, port = 0, allowLoopback = true, pollMs = 50,
        ).apply { handler = SyncHandler { _, r -> desktopAsked.incrementAndGet(); "pc:".toByteArray() + r } }
        phone = phoneNode(phonePairings)
    }

    private fun phoneNode(pairings: MemorySyncPairings, browseAlways: Boolean = true, me: String = PHONE) = SyncNode(
        me = { me }, kind = SyncIds.KIND_PHONE, pairings = pairings, home = phoneHome, discovery = { net.discovery() }, scope = scope,
        limits = limits, port = 0, allowLoopback = true, browseAlways = browseAlways,
    ).apply { handler = SyncHandler { _, r -> phoneAsked.incrementAndGet(); "phone:".toByteArray() + r } }

    @After fun tearDown() {
        if (::desktop.isInitialized) desktop.close()
        if (::phone.isInitialized) phone.close()
        scope.cancel()
    }

    /** The two paired for sync, as the setup leaves them: the same key on both, each pairing marked for sync. */
    private fun pairBoth() {
        store.save(PHONE, "Test Pixel", keyHex, kind = SyncIds.KIND_PHONE)
        store.markSync(PHONE)
        phonePairings.pair(store.device, keyHex)
        phonePairings.mark(Marked(store.device, "Test PC"))
    }

    private fun startBoth(): Pair<SyncPeer, SyncPeer> {
        pairBoth()
        desktop.start(); phone.start()
        assertTrue(until { desktop.listening.value && phone.listening.value })
        assertTrue("they find each other", until { phone.peers().value.size == 1 && desktop.peers().value.size == 1 })
        return phone.peers().value.single() to desktop.peers().value.single()
    }

    private fun desktopPort() = desktop.listeningPort!!
    private fun at(port: Int) = InetSocketAddress(loopback, port)

    // ------------------------------------------------------------ Working

    @Test fun pairedPhoneAndDesktopFindEachOtherAndExchangeBothWays() = runBlocking {
        val (pc, ph) = startBoth()
        assertEquals(SyncPeer(store.device, "Test PC", listOf(at(desktopPort()))), pc.copy(heard = 0))
        assertEquals("Test Pixel", ph.name)
        assertArrayEquals("pc:hello".toByteArray(), phone.exchange(pc, "hello".toByteArray()))
        assertArrayEquals("phone:back".toByteArray(), desktop.exchange(ph, "back".toByteArray()))
        // Several requests over one session (one handshake), binary and empty ones too.
        val bytes = ByteArray(40_000) { it.toByte() }
        val answers = phone.session(pc) { c -> listOf(c.exchange(bytes), c.exchange(ByteArray(0)), c.exchange("x".toByteArray())) }
        assertArrayEquals("pc:".toByteArray() + bytes, answers[0])
        assertArrayEquals("pc:".toByteArray(), answers[1])
        assertArrayEquals("pc:x".toByteArray(), answers[2])
        assertEquals(4, desktopAsked.get())
        assertTrue("sessions end when done", until { desktop.connections == 0 && phone.connections == 0 })
        assertEquals(0L, desktop.inFlight)
    }

    @Test fun theNetworkHearsOnlyKeyedTagsThatChangeEachTime() {
        startBoth()
        val ads = net.announced
        assertEquals(2, ads.size)
        for (ad in ads) {
            assertEquals(setOf(SyncIds.TXT_NONCE, SyncIds.TXT_TAGS), ad.attrs.keys)
            for (secret in listOf(PHONE, store.device, "Test Pixel", "Test PC", keyHex)) {
                assertFalse(ad.name.contains(secret) || ad.attrs.values.any { it.contains(secret) })
            }
        }
        val pcAd = ads.single { SyncIds.announces(it.attrs, key, SyncIds.KIND_COMPUTER) }
        val phoneAd = ads.single { SyncIds.announces(it.attrs, key, SyncIds.KIND_PHONE) }
        assertNotEquals(pcAd, phoneAd)
        // Without the pairing's key, a tag is noise.
        val other = LinkKeys.nonce() + LinkKeys.nonce()
        assertFalse(ads.any { SyncIds.announces(it.attrs, other, SyncIds.KIND_COMPUTER) || SyncIds.announces(it.attrs, other, SyncIds.KIND_PHONE) })
        // Announced again (another pairing, a new network, every few hours): a new number and new tags, nothing to link.
        store.save("phone-2", "Second Pixel", LinkKeys.hex(other), kind = SyncIds.KIND_PHONE)
        store.markSync("phone-2")
        assertTrue(until { net.announced.none { it.attrs == pcAd.attrs } && net.announced.size == 2 })
        val again = net.announced.single { SyncIds.announces(it.attrs, key, SyncIds.KIND_COMPUTER) }
        assertNotEquals(pcAd.attrs[SyncIds.TXT_NONCE], again.attrs[SyncIds.TXT_NONCE])
        assertNotEquals(pcAd.name, again.name)
        assertTrue(SyncIds.announces(again.attrs, other, SyncIds.KIND_COMPUTER))
        // How many phones it has is rounded to fours.
        assertEquals(4 * SyncIds.TAG_HEX, again.attrs.getValue(SyncIds.TXT_TAGS).length)
    }

    @Test fun listensOnlyWhileThereIsASyncPairingOnAHomeNetwork() {
        desktop.start(); phone.start()
        Thread.sleep(200)
        assertFalse(desktop.listening.value || phone.listening.value)
        assertNull(desktop.listeningPort)
        assertEquals(0, net.browsing)
        assertTrue(net.everAnnounced.isEmpty())
        // A Connect pairing the setup didn't mark (a TV, a phone only moving music) is no sync pairing.
        store.save("tv-device", "Living room TV", keyHex, kind = "tv")
        store.save(PHONE, "Test Pixel", keyHex, kind = SyncIds.KIND_PHONE)
        Thread.sleep(200)
        assertFalse(desktop.listening.value)
        pairBoth()
        assertTrue(until { desktop.listening.value && phone.listening.value })
        assertTrue(until { net.browsing == 2 })
        // Off the home network (the phone on mobile data, a VPN): nothing runs; back on it, it runs again.
        phoneHome.value = null
        assertTrue(until { !phone.listening.value })
        assertEquals(1, net.announced.size)
        phoneHome.value = SyncHome(loopback, 8)
        assertTrue(until { phone.listening.value && net.announced.size == 2 })
        // Forgotten on both sides: listening, announcing and looking stop.
        store.forget(PHONE)
        phonePairings.forget(store.device)
        assertTrue(until { !desktop.listening.value && !phone.listening.value })
        assertNull(desktop.listeningPort)
        assertTrue(net.announced.isEmpty())
        assertEquals(0, net.browsing)
        assertEquals(0, net.discoveriesOpen)
    }

    @Test fun theDesktopStartsAgainOnANewCard() {
        startBoth()
        assertEquals(loopback, desktop.listeningAddress)
        val first = net.announced.single { SyncIds.announces(it.attrs, key, SyncIds.KIND_COMPUTER) }
        // The card changes (another network, a new address): it listens there, announced afresh.
        val other = InetAddress.getByName("127.0.0.2") as Inet4Address
        desktopHome = NetworkCard.Home(other, 8)
        assertTrue(until { desktop.listeningAddress == other })
        assertTrue(until { net.announced.size == 2 && net.announced.none { it.attrs == first.attrs } })
        // Off the network: it stops; back on: it starts.
        desktopHome = null
        assertTrue(until { !desktop.listening.value })
        desktopHome = NetworkCard.Home(loopback, 8)
        assertTrue(until { desktop.listening.value && desktop.listeningAddress == loopback })
    }

    @Test fun aPhoneLooksOnlyWhileItsSyncWantsToKnow() = runBlocking {
        pairBoth()
        desktop.start()
        val lazy = phoneNode(phonePairings, browseAlways = false)
        try {
            lazy.start()
            assertTrue(until { lazy.listening.value })
            // Listening and announced, so the computer finds it, but not looking itself.
            assertTrue(until { desktop.peers().value.size == 1 })
            assertFalse(lazy.browsing)
            assertTrue(lazy.peers().value.isEmpty())
            val watching = scope.launch { lazy.peers().collect { } }
            assertTrue(until { lazy.browsing && lazy.peers().value.size == 1 })
            watching.cancel()
            assertTrue(until { !lazy.browsing })
        } finally {
            lazy.close()
        }
    }

    @Test fun anotherDevicesAnnouncementIsNotAPeer() {
        startBoth()
        net.announce("prism-stranger", 4242, SyncIds.announcement(listOf(LinkKeys.nonce() + LinkKeys.nonce()), SyncIds.KIND_COMPUTER))
        net.announce("prism-junk", 4243, mapOf("id" to PHONE, SyncIds.TXT_TAGS to "zz"))
        Thread.sleep(200)
        assertEquals(listOf(store.device), phone.peers().value.map { it.device })
        assertEquals(listOf(PHONE), desktop.peers().value.map { it.device })
    }

    @Test fun aCopiedAnnouncementCantHideTheRealOne() = runBlocking {
        val (_, _) = startBoth()
        val real = net.announced.single { SyncIds.announces(it.attrs, key, SyncIds.KIND_COMPUTER) }
        // Someone copies the computer's announcement, with its own port, and answers there without the key.
        RawAnswerer(store.device, null).use { fake ->
            net.announce("prism-copy", fake.port, real.attrs)
            assertTrue(until { phone.peers().value.singleOrNull()?.endpoints?.size == 2 })
            val peer = phone.peers().value.single()
            // Whichever comes first, the exchange ends up with the real computer.
            for (order in listOf(peer.endpoints, peer.endpoints.reversed())) {
                assertArrayEquals("pc:ok".toByteArray(), phone.exchange(peer.copy(endpoints = order), "ok".toByteArray()))
            }
        }
        // As found: every announcement with the pairing's tag adds its address (newest first), a public or system port never.
        val found = listOf(
            SyncFound("a", listOf(loopback), 5000, real.attrs), SyncFound("b", listOf(loopback), 5001, real.attrs),
            SyncFound("c", listOf(loopback), 80, real.attrs), SyncFound("d", listOf(InetAddress.getByName("8.8.8.8")), 5002, real.attrs),
        )
        val peers = SyncNode.match(found, listOf(SyncPairing(store.device, "PC", keyHex)), SyncIds.KIND_PHONE) { SyncAddresses.onHome(it, SyncHome(loopback, 8), true) }
        assertEquals(listOf(at(5001), at(5000)), peers.single().endpoints)
    }

    @Test fun handlerErrorsComeBackAsCodesAndTheSessionGoesOn() = runBlocking {
        val (pc, _) = startBoth()
        desktop.handler = SyncHandler { _, r -> if (r.decodeToString() == "boom") error("secret detail") else r }
        phone.session(pc) { c ->
            val e = runCatching { c.exchange("boom".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.REMOTE, e.reason)
            assertEquals("failed", e.message)
            assertArrayEquals("ok".toByteArray(), c.exchange("ok".toByteArray()))
        }
        desktop.handler = null
        val e = runCatching { phone.exchange(pc, "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REMOTE, e.reason)
        assertEquals("unavailable", e.message)
    }

    // ------------------------------------------------------------ Who gets answered

    @Test fun anUnpairedDeviceGetsNothing() {
        startBoth()
        // A device the computer doesn't know: its hello is met with a closed connection, not a byte.
        RawCaller(desktopPort(), "stranger-device").use { c ->
            assertNull(c.hello())
            assertTrue(c.closedOnUs())
        }
        // Paired for Connect but not marked for sync (a TV, a phone moving music): nothing either.
        store.save("tv-device", "Living room TV", keyHex, kind = "tv")
        RawCaller(desktopPort(), "tv-device").use { c -> assertNull(c.hello()) }
        // A sync pairing's id said by something that isn't a phone: nothing.
        RawCaller(desktopPort(), PHONE, kind = SyncIds.KIND_COMPUTER).use { c -> assertNull(c.hello()) }
        RawCaller(desktopPort(), PHONE, kind = "tv").use { c -> assertNull(c.hello()) }
        // The real client, unpaired on the other side, is refused.
        val strangerPairings = MemorySyncPairings().apply { pair(store.device, keyHex); mark(Marked(store.device, "PC")) }
        val stranger = phoneNode(strangerPairings, me = "stranger-device")
        val e = runCatching { runBlocking { stranger.exchange(SyncPeer(store.device, "PC", listOf(at(desktopPort()))), "x".toByteArray()) } }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REFUSED, e.reason)
        assertEquals(0, desktopAsked.get())
    }

    @Test fun aWrongKeyIsRefusedAndNothingIsSealed() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertNotNull("a sync pairing's id gets the hello back", c.hello())
            assertFalse("but without the key it never gets a proof", c.handshake(LinkKeys.nonce() + LinkKeys.nonce()))
            assertNull("nothing at all comes back after a wrong proof", c.proofBack)
            assertTrue(c.closedOnUs())
        }
        assertEquals(0, desktopAsked.get())
    }

    @Test fun anotherDeviceAnsweringIsRefused() = runBlocking {
        pairBoth()
        for ((id, k) in listOf("someone-else" to key, store.device to null)) {
            RawAnswerer(id, k).use { fake ->
                val e = runCatching { phone.exchange(SyncPeer(store.device, "Test PC", listOf(at(fake.port))), "secret".toByteArray()) }.exceptionOrNull() as SyncException
                assertEquals(SyncException.Reason.REFUSED, e.reason)
            }
        }
    }

    @Test fun onlyTheHomeSubnetIsCalledOrAnswered() = runBlocking {
        val home = SyncHome(InetAddress.getByName("192.168.1.10"), 24)
        for (a in listOf("192.168.1.20", "192.168.1.254")) assertTrue(a, SyncAddresses.onHome(InetAddress.getByName(a), home))
        for (a in listOf("192.168.2.20", "10.0.0.7", "8.8.8.8", "100.93.1.1", "fe80::1", "127.0.0.1", "224.0.0.251", "0.0.0.0")) {
            assertFalse(a, SyncAddresses.onHome(InetAddress.getByName(a), home))
        }
        assertFalse("no home network, nobody", SyncAddresses.onHome(InetAddress.getByName("192.168.1.20"), null))
        assertTrue(SyncAddresses.onHome(InetAddress.getByName("fd12::5"), SyncHome(InetAddress.getByName("fd12::1"), 64)))
        assertFalse(SyncAddresses.onHome(InetAddress.getByName("2001:4860::8888"), SyncHome(InetAddress.getByName("2001:4860::1"), 64)))
        assertFalse(SyncAddresses.portOk(80))
        assertTrue(SyncAddresses.portOk(47323))
        // A peer said to be somewhere public, or on a system port, is never called.
        pairBoth()
        for (e in listOf(InetSocketAddress("8.8.8.8", 47323), InetSocketAddress(loopback, 80))) {
            val x = runCatching { phone.exchange(SyncPeer(store.device, "PC", listOf(e)), "x".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.UNREACHABLE, x.reason)
        }
    }

    @Test fun aPairingForgottenMidSessionGetsNoMoreAnswers() = runBlocking {
        val (pc, _) = startBoth()
        phone.session(pc) { c ->
            assertArrayEquals("pc:1".toByteArray(), c.exchange("1".toByteArray()))
            store.forget(PHONE)
            val e = runCatching { c.exchange("2".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, e.reason)
        }
        assertEquals(1, desktopAsked.get())
    }

    @Test fun aSessionEndsAtItsNextRequestAfterForgetOnItsOwnSide() = runBlocking {
        val (pc, _) = startBoth()
        phone.session(pc) { c ->
            assertArrayEquals("pc:1".toByteArray(), c.exchange("1".toByteArray()))
            phonePairings.forget(store.device)
            val e = runCatching { c.exchange("2".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.REFUSED, e.reason)
            val again = runCatching { c.exchange("3".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, again.reason)
        }
        assertEquals(1, desktopAsked.get())
        assertTrue(until { desktop.connections == 0 })
    }

    // ------------------------------------------------------------ Frames

    @Test fun aReplayedRequestIsRefused() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val one = c.seal("one".toByteArray())
            c.send(one)
            assertArrayEquals("pc:one".toByteArray(), c.read()!!.second)
            c.send(one)
            assertNull(c.read())
            assertTrue(c.closedOnUs())
        }
        assertEquals(1, desktopAsked.get())
        val captured = RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            c.seal("captured".toByteArray()).also { c.send(it); assertNotNull(c.read()) }
        }
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            c.send(captured)
            assertNull(c.read())
        }
        assertEquals(2, desktopAsked.get())
    }

    @Test fun reorderedRequestsAreRefused() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val first = c.seal("first".toByteArray())
            val second = c.seal("second".toByteArray())
            c.send(second)
            c.send(first)
            assertNull(c.read())
            assertTrue(c.closedOnUs())
        }
        assertEquals(0, desktopAsked.get())
    }

    @Test fun anAlteredRequestIsRefused() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val f = c.seal("pay me".toByteArray())
            f[f.size / 2] = (f[f.size / 2].toInt() xor 0x01).toByte()
            c.send(f)
            assertNull(c.read())
            assertTrue(c.closedOnUs())
        }
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            c.send(c.seal("x".toByteArray(), type = SyncWire.ANSWER))
            assertNull(c.read())
        }
        assertEquals(0, desktopAsked.get())
    }

    @Test fun replayedOrAlteredAnswersAreRefusedByTheCaller() = runBlocking {
        pairBoth()
        RawAnswerer(store.device, key) { _, input, out, ch ->
            RawAnswerer.request(input, ch!!)
            val answer = ch.seal(byteArrayOf(SyncWire.ANSWER) + "a".toByteArray())
            SyncWire.writeFrame(out, answer)
            SyncWire.writeFrame(out, answer)
            RawAnswerer.request(input, ch)
            Thread.sleep(500)
        }.use { fake ->
            phone.session(SyncPeer(store.device, "Test PC", listOf(at(fake.port)))) { c ->
                assertArrayEquals("a".toByteArray(), c.exchange("1".toByteArray()))
                val e = runCatching { c.exchange("2".toByteArray()) }.exceptionOrNull() as SyncException
                assertEquals(SyncException.Reason.BROKEN, e.reason)
            }
        }
        RawAnswerer(store.device, key) { _, input, out, ch ->
            RawAnswerer.request(input, ch!!)
            val answer = ch.seal(byteArrayOf(SyncWire.ANSWER) + "a".toByteArray())
            answer[answer.size - 1] = (answer[answer.size - 1].toInt() xor 0x40).toByte()
            SyncWire.writeFrame(out, answer)
            Thread.sleep(500)
        }.use { fake ->
            val e = runCatching { phone.exchange(SyncPeer(store.device, "Test PC", listOf(at(fake.port))), "1".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, e.reason)
        }
    }

    @Test fun oversizedFramesAreRefused() = runBlocking {
        val (pc, _) = startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            c.output.write(byteArrayOf(0, 0, 2, 1)); c.output.write(ByteArray(513)); c.output.flush()
            assertTrue(c.closedOnUs())
        }
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val n = limits.maxMessage + SyncWire.SEAL_OVERHEAD + 1
            c.output.write(byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte()))
            c.output.flush()
            assertTrue(c.closedOnUs())
        }
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            c.output.write(byteArrayOf(0x7f, -1, -1, -1)); c.output.flush()
            assertTrue(c.closedOnUs())
        }
        assertEquals(0, desktopAsked.get())
        phone.session(pc) { c ->
            val e = runCatching { c.exchange(ByteArray(limits.maxMessage + 1)) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.TOO_BIG, e.reason)
            assertArrayEquals("pc:ok".toByteArray(), c.exchange("ok".toByteArray()))
        }
        desktop.handler = SyncHandler { _, _ -> ByteArray(limits.maxMessage + 1) }
        val big = runCatching { phone.exchange(pc, "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REMOTE, big.reason)
        assertEquals("too-big", big.message)
        RawAnswerer(store.device, key) { _, input, out, ch ->
            RawAnswerer.request(input, ch!!)
            out.write(byteArrayOf(0x7f, -1, -1, -1)); out.flush()
            Thread.sleep(500)
        }.use { fake ->
            val e = runCatching { phone.exchange(SyncPeer(store.device, "Test PC", listOf(at(fake.port))), "1".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, e.reason)
        }
    }

    @Test fun slowSendersCantHoldMemoryOrSlots() {
        startBoth()
        // Two connections each claiming 60 kB and sending only a little: the second goes over the 100 kB being received
        // at once, and is closed at once (the first is still waiting for its bytes).
        val n = 60_000
        val head = byteArrayOf((n ushr 24).toByte(), (n ushr 16).toByte(), (n ushr 8).toByte(), n.toByte())
        RawCaller(desktopPort(), PHONE).use { a ->
            assertTrue(a.handshake(key))
            a.output.write(head); a.output.write(ByteArray(1_000)); a.output.flush()
            assertTrue(until { desktop.inFlight == n.toLong() })
            RawCaller(desktopPort(), PHONE).use { b ->
                assertTrue(b.handshake(key))
                b.output.write(head); b.output.flush()
                // Closed at once, not when its message's time runs out.
                val t0 = System.currentTimeMillis()
                assertTrue(b.closedOnUs())
                assertTrue("closed after ${System.currentTimeMillis() - t0} ms", System.currentTimeMillis() - t0 < limits.messageMs - 500)
                assertTrue(desktop.inFlight <= limits.inFlightBytes)
            }
            // A whole message has [messageMs] however slowly its bytes come: the first is cut off then.
            val trickle = thread { runCatching { repeat(40) { a.output.write(0); a.output.flush(); Thread.sleep(100) } } }
            assertTrue(a.closedOnUs())
            trickle.join(5_000)
        }
        assertTrue(until { desktop.inFlight == 0L && desktop.connections == 0 })
        // A connection that says nothing has [helloMs], not the whole handshake.
        RawCaller(desktopPort(), PHONE).use { c -> assertTrue(c.closedOnUs()) }
        assertEquals(0, desktopAsked.get())
    }

    @Test fun handshakesAreLimitedPerAddressAndSlotsShared() {
        var now = 0L
        val limiter = HandshakeLimiter(perAddress = 3, all = 5) { now }
        repeat(3) { assertTrue(limiter.allow("192.168.1.5")) }
        assertFalse("a fourth from one address in a minute", limiter.allow("192.168.1.5"))
        assertTrue(limiter.allow("192.168.1.6"))
        assertTrue(limiter.allow("192.168.1.7"))
        assertFalse("past the limit for all", limiter.allow("192.168.1.8"))
        now += 61_000
        assertTrue("a minute later", limiter.allow("192.168.1.5"))
        // Two addresses can't hold every connection slot.
        assertTrue(2 * SyncServer.MAX_LINKS_PER_ADDRESS < SyncServer.MAX_LINKS)
    }

    // ------------------------------------------------------------ Cut short

    @Test fun aRequestCutShortNeverReachesTheEngine() {
        startBoth()
        RawCaller(desktopPort(), PHONE).use { c ->
            assertTrue(c.handshake(key))
            val f = c.seal("half of this".toByteArray())
            c.output.write(byteArrayOf(0, 0, 0, f.size.toByte()))
            c.output.write(f, 0, f.size / 2)
            c.output.flush()
        }
        RawCaller(desktopPort(), PHONE).use { c -> assertNotNull(c.hello()) }
        assertTrue("the connections end", until { desktop.connections == 0 && desktop.inFlight == 0L })
        assertEquals(0, desktopAsked.get())
        val pc = phone.peers().value.single()
        runBlocking { assertArrayEquals("pc:after".toByteArray(), phone.exchange(pc, "after".toByteArray())) }
    }

    @Test fun anAnswerCutShortFailsTheExchangeAndLeavesNothingBehind() = runBlocking {
        pairBoth()
        RawAnswerer(store.device, key) { s, input, out, ch ->
            RawAnswerer.request(input, ch!!)
            val answer = ch.seal(byteArrayOf(SyncWire.ANSWER) + "a whole answer".toByteArray())
            out.write(byteArrayOf(0, 0, 0, answer.size.toByte())); out.write(answer, 0, 5); out.flush()
            s.close()
        }.use { fake ->
            val e = runCatching { phone.exchange(SyncPeer(store.device, "Test PC", listOf(at(fake.port))), "1".toByteArray()) }.exceptionOrNull() as SyncException
            assertEquals(SyncException.Reason.BROKEN, e.reason)
        }
        assertEquals(0L, phone.inFlight)
        desktop.start(); phone.start()
        assertTrue(until { phone.peers().value.isNotEmpty() })
        assertArrayEquals("pc:next".toByteArray(), phone.exchange(phone.peers().value.single(), "next".toByteArray()))
    }

    @Test fun aCallerGoneWhileTheEngineAnswersLeavesNoConnection() = runBlocking {
        val (pc, _) = startBoth()
        val asked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        desktop.handler = SyncHandler { _, r -> asked.complete(Unit); release.await(); r }
        val call = scope.async { phone.exchange(pc, "slow".toByteArray()) }
        withTimeout(3_000) { asked.await() }
        call.cancel()
        release.complete(Unit)
        assertTrue(until { desktop.connections == 0 && phone.connections == 0 })
        desktop.handler = SyncHandler { _, r -> delay(10_000); r }
        val e = runCatching { phone.exchange(pc, "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REMOTE, e.reason)
        assertTrue(until { desktop.connections == 0 })
    }

    @Test fun nothingAnswersAfterStop() = runBlocking {
        val (pc, _) = startBoth()
        desktop.close()
        val e = runCatching { phone.exchange(pc, "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertTrue(e.reason == SyncException.Reason.UNREACHABLE || e.reason == SyncException.Reason.REFUSED)
    }

    private companion object {
        const val PHONE = "test-phone-0000-1111"
    }
}
