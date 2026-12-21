package com.prism.music.sync.link

import com.prism.music.connect.LinkKeys
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncPeer as Marked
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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Home-network sync's transport as the phone app builds it (the shared code, compiled in :app): two ends on loopback
 * find each other and exchange both ways; an unpaired caller gets nothing; peers are matched by keyed tags only; the
 * phone listens only on a Wi-Fi or Ethernet home network. The full set of refusals (replay, reorder, alteration, frame
 * sizes, slow senders, connections cut short) runs on the desktop, where both ends run on the same code:
 * desktop/src/test/kotlin/desktop/sync/SyncLinkTest.kt.
 */
class SyncLinkPhoneTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val limits = SyncLimits(handshakeMs = 3_000, helloMs = 1_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500, connectMs = 1_000)
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val nodes = ArrayList<SyncNode>()

    /** Announcements reach every browser, at 127.0.0.1. */
    private class Net {
        val ads = CopyOnWriteArrayList<SyncFound>()
        val browsers = CopyOnWriteArrayList<(SyncFound) -> Unit>()
        fun discovery() = object : SyncDiscovery {
            override fun announce(name: String, port: Int, attrs: Map<String, String>): Closeable {
                val f = SyncFound(name, listOf(InetAddress.getByName("127.0.0.1")), port, attrs)
                ads += f; browsers.forEach { it(f) }
                return Closeable { ads.remove(f) }
            }
            override fun browse(onFound: (SyncFound) -> Unit, onLost: (String) -> Unit): Closeable {
                browsers += onFound; ads.forEach(onFound)
                return Closeable { browsers.remove(onFound) }
            }
        }
    }

    private fun node(me: String, kind: String, pairings: MemorySyncPairings, net: Net, answer: String, home: MutableStateFlow<SyncHome?> = MutableStateFlow(SyncHome(loopback, 8)), browseAlways: Boolean = true) = SyncNode(
        { me }, kind, pairings, home, { net.discovery() }, scope, limits, port = 0, allowLoopback = true, browseAlways = browseAlways,
    ).apply { handler = SyncHandler { _, r -> answer.toByteArray() + r } }.also { nodes += it }

    private fun marked(peer: String, name: String, key: String) = MemorySyncPairings().apply { pair(peer, key); mark(Marked(peer, name)) }

    @After fun tearDown() {
        nodes.forEach { it.close() }
        scope.cancel()
    }

    private fun until(cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + 4_000
        while (System.currentTimeMillis() < end) { if (cond()) return true; Thread.sleep(15) }
        return cond()
    }

    /**
     * As the app builds the phone's node (no browseAlways): it looks for its computer only while sync asks for it, and the
     * sync runner's transport finds it then (review of 2fc446c1, item 1).
     */
    @Test fun thePhoneLooksOnlyWhenSyncAsksAndFindsTheComputer() = runBlocking {
        val key = LinkKeys.hex(LinkKeys.nonce() + LinkKeys.nonce())
        val net = Net()
        val phonePairings = marked("pc-1", "My PC", key)
        val pcPairings = marked("phone-1", "Pixel", key)
        val phone = node("phone-1", SyncIds.KIND_PHONE, phonePairings, net, "phone:", browseAlways = false)
        val pc = node("pc-1", SyncIds.KIND_COMPUTER, pcPairings, net, "pc:")
        pc.handler = SyncRounds.handler({ _, b -> "pc:".toByteArray() + b }, SyncAccountGate({ com.prism.music.sync.control.SyncIdentity.SignedOut }, pcPairings))
        phone.start(); pc.start()
        assertTrue(until { pc.peers().value.size == 1 })
        Thread.sleep(200)
        assertFalse("not looking while nothing asks", phone.browsing)
        val t = SyncLinkTransport(phone, SyncAccountGate({ com.prism.music.sync.control.SyncIdentity.SignedOut }, phonePairings), scope, findMs = 4_000)
        assertEquals("pc:hi", t.exchange(Marked("pc-1", "My PC"), "hi".toByteArray()).decodeToString())
        assertTrue("stops looking once found", until { !phone.browsing })
    }

    @Test fun phoneAndComputerExchangeBothWays() = runBlocking {
        val keyBytes = LinkKeys.nonce() + LinkKeys.nonce()
        val key = LinkKeys.hex(keyBytes)
        val net = Net()
        val phone = node("phone-1", SyncIds.KIND_PHONE, marked("pc-1", "My PC", key), net, "phone:")
        val pc = node("pc-1", SyncIds.KIND_COMPUTER, marked("phone-1", "Pixel", key), net, "pc:")
        phone.start(); pc.start()
        assertTrue(until { phone.peers().value.size == 1 && pc.peers().value.size == 1 })
        assertEquals("My PC", phone.peers().value.single().name)
        assertArrayEquals("pc:hi".toByteArray(), phone.exchange(phone.peers().value.single(), "hi".toByteArray()))
        assertArrayEquals("phone:yo".toByteArray(), pc.exchange(pc.peers().value.single(), "yo".toByteArray()))
        // The network heard a number and keyed tags only: no id, name or key.
        assertEquals(2, net.ads.size)
        for (ad in net.ads) {
            assertEquals(setOf(SyncIds.TXT_NONCE, SyncIds.TXT_TAGS), ad.attrs.keys)
            assertFalse(listOf("phone-1", "pc-1", "Pixel", "My PC", key).any { s -> ad.name.contains(s) || ad.attrs.values.any { it.contains(s) } })
        }
        assertTrue(net.ads.any { SyncIds.announces(it.attrs, keyBytes, SyncIds.KIND_PHONE) })
        assertTrue(net.ads.any { SyncIds.announces(it.attrs, keyBytes, SyncIds.KIND_COMPUTER) })
    }

    @Test fun anUnpairedOrUnmarkedCallerGetsNothing() {
        val key = "ab".repeat(32)
        val pairings = marked("phone-1", "Pixel", key).apply { pair("tv-1", key) }
        val pc = node("pc-1", SyncIds.KIND_COMPUTER, pairings, Net(), "pc:")
        pc.start()
        assertTrue(until { pc.listening.value })
        for ((id, kind) in listOf("stranger-1" to SyncIds.KIND_PHONE, "tv-1" to SyncIds.KIND_PHONE, "phone-1" to SyncIds.KIND_COMPUTER)) {
            Socket(loopback, pc.listeningPort!!).use { s ->
                s.soTimeout = 3_000
                val hello = SyncWire.Hello(id, kind, ByteArray(32) { 9 }, LinkKeys.nonce())
                SyncWire.writeFrame(s.getOutputStream(), hello.encode())
                assertEquals("$id as $kind: closed without a byte", -1, s.getInputStream().read())
            }
        }
    }

    @Test fun listensOnlyOnAHomeNetwork() {
        val home = MutableStateFlow<SyncHome?>(null)
        val phone = node("phone-1", SyncIds.KIND_PHONE, marked("pc-1", "My PC", "ab".repeat(32)), Net(), "phone:", home)
        phone.start()
        Thread.sleep(200)
        assertFalse(phone.listening.value)
        home.value = SyncHome(loopback, 8)
        assertTrue(until { phone.listening.value })
        home.value = null
        assertTrue(until { !phone.listening.value })
        assertNull(phone.listeningPort)
        // Which network is home: Wi-Fi or Ethernet with a private IPv4 address, never mobile data or a VPN.
        val lan = InetAddress.getByName("192.168.1.20") to 24
        assertEquals(SyncHome(lan.first, 24), HomeNetworks.homeOf(HomeNetworks.Candidate(wifi = true, addresses = listOf(lan))))
        assertEquals(SyncHome(lan.first, 24), HomeNetworks.homeOf(HomeNetworks.Candidate(ethernet = true, addresses = listOf(InetAddress.getByName("fe80::1") to 64, lan))))
        assertNull(HomeNetworks.homeOf(HomeNetworks.Candidate(cellular = true, addresses = listOf(lan))))
        assertNull(HomeNetworks.homeOf(HomeNetworks.Candidate(wifi = true, vpn = true, addresses = listOf(lan))))
        assertNull(HomeNetworks.homeOf(HomeNetworks.Candidate(wifi = true, cellular = true, addresses = listOf(lan))))
        assertNull(HomeNetworks.homeOf(HomeNetworks.Candidate(wifi = true, addresses = listOf(InetAddress.getByName("100.93.1.1") to 10))))
        assertNull(HomeNetworks.homeOf(HomeNetworks.Candidate(wifi = true, addresses = listOf(InetAddress.getByName("fd12::1") to 64))))
        assertNull(HomeNetworks.homeOf(HomeNetworks.Candidate(wifi = true, addresses = listOf(InetAddress.getByName("10.0.0.2") to 32))))
        // Callers and peers: only that subnet.
        val h = SyncHome(lan.first, 24)
        assertTrue(SyncAddresses.onHome(InetAddress.getByName("192.168.1.77"), h))
        assertFalse(SyncAddresses.onHome(InetAddress.getByName("192.168.5.77"), h))
        assertFalse(SyncAddresses.onHome(InetAddress.getByName("100.93.1.1"), h))
    }

    @Test fun peersAreMatchedByKeyedTagAndNamedByThePairing() {
        val k1 = LinkKeys.nonce() + LinkKeys.nonce()
        val k2 = LinkKeys.nonce() + LinkKeys.nonce()
        val pairings = listOf(SyncPairing("pc-1", "My PC", LinkKeys.hex(k1)), SyncPairing("pc-2", "Laptop", LinkKeys.hex(k2)))
        val a = InetAddress.getByName("192.168.1.20")
        val b = InetAddress.getByName("192.168.1.21")
        val pc1 = SyncIds.announcement(listOf(k1), SyncIds.KIND_COMPUTER)
        val found = listOf(
            SyncFound("prism-x", listOf(a), 47323, pc1),
            // The same announcement copied elsewhere: both addresses are kept, to try in turn.
            SyncFound("prism-copy", listOf(b), 47324, pc1),
            // Another device; a phone's tag for the same key (wrong kind); a system port; junk; only a public address.
            SyncFound("prism-y", listOf(a), 47323, SyncIds.announcement(listOf(LinkKeys.nonce() + LinkKeys.nonce()), SyncIds.KIND_COMPUTER)),
            SyncFound("prism-p", listOf(a), 47325, SyncIds.announcement(listOf(k2), SyncIds.KIND_PHONE)),
            SyncFound("prism-z", listOf(a), 80, SyncIds.announcement(listOf(k2), SyncIds.KIND_COMPUTER)),
            SyncFound("prism-w", listOf(a), 47323, mapOf("id" to "pc-2")),
            SyncFound("prism-v", listOf(InetAddress.getByName("8.8.8.8")), 47323, SyncIds.announcement(listOf(k2), SyncIds.KIND_COMPUTER)),
        )
        val home = SyncHome(a, 24)
        assertEquals(
            // The newest announcement first (heard last).
            listOf(SyncPeer("pc-1", "My PC", listOf(InetSocketAddress(b, 47324), InetSocketAddress(a, 47323)))),
            SyncNode.match(found, pairings, SyncIds.KIND_PHONE) { SyncAddresses.onHome(it, home) },
        )
        // A new announcement is a new number and new tags: nothing to follow from one to the next.
        val again = SyncIds.announcement(listOf(k1), SyncIds.KIND_COMPUTER)
        assertNotEquals(pc1[SyncIds.TXT_NONCE], again[SyncIds.TXT_NONCE])
        assertNotEquals(pc1[SyncIds.TXT_TAGS], again[SyncIds.TXT_TAGS])
        assertTrue(SyncIds.announces(again, k1, SyncIds.KIND_COMPUTER))
        assertFalse(SyncIds.announces(again, k1, SyncIds.KIND_PHONE))
        assertFalse(SyncIds.announces(again, k2, SyncIds.KIND_COMPUTER))
        assertFalse(SyncPairing("d", "n", "secretkey").toString().contains("secretkey"))
    }
}
