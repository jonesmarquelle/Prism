package desktop.sync

import com.prism.music.connect.HLink
import com.prism.music.connect.HandoffLocal
import com.prism.music.connect.HandoffPeer
import com.prism.music.connect.HandoffRequest
import com.prism.music.connect.HandoffResult
import com.prism.music.connect.HandoffSnapshot
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.link.SyncHandler
import com.prism.music.sync.link.SyncHome
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncNode
import desktop.connect.NetworkCard
import desktop.signin.SignInStore
import desktop.signin.connect.ConnectReceiver
import desktop.signin.connect.PairingStore
import desktop.test.TestSettings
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
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import com.prism.music.sync.control.SyncPeer as Marked

/**
 * Section Q's path: the phone pairs with the computer through Prism Connect, and whether that pairing is for sync comes
 * only from the setup that asked for it (its sync mark), never from what a device says it is. Each side keeps, at
 * pairing, what the other was; a device that later says it is something else gets nothing.
 */
class SyncAfterPairingTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val limits = SyncLimits(handshakeMs = 3_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500, connectMs = 1_000)
    private lateinit var dir: File
    private lateinit var pairings: PairingStore
    private lateinit var receiver: ConnectReceiver
    private var connectPort = 0
    private val loopback = InetAddress.getByName("127.0.0.1") as Inet4Address

    /** The phone's Connect side as the phone keeps it: keys, and each device's kind as it was at pairing. */
    private class Phone(override val device: String = "test-phone-2222") : HandoffLocal {
        val keys = ConcurrentHashMap<String, String>()
        val names = ConcurrentHashMap<String, String>()
        val kinds = ConcurrentHashMap<String, String>()
        override val name = "Test Pixel"
        override fun secretFor(device: String): String? = keys[device]
        override fun savePairing(device: String, name: String, secret: String) { keys[device] = secret; names[device] = name; kinds.remove(device) }
        override fun forget(device: String) { keys.remove(device); kinds.remove(device) }
        override fun kindOf(device: String): String? = kinds[device]
        override fun pairedKind(device: String, kind: String) { if (keys.containsKey(device)) kinds.putIfAbsent(device, kind) }
        override fun showCode(code: String?, from: String) = Unit
        override fun snapshot(): HandoffSnapshot? = null
        override fun takeOver(s: HandoffSnapshot, from: String): String? = "no"
        override fun stepAside() = Unit
    }

    @Before fun setUp() {
        assumeTrue("DPAPI is Windows only", System.getProperty("os.name").startsWith("Windows"))
        dir = tmp.newFolder("data")
        pairings = PairingStore(dir)
        receiver = ConnectReceiver(SignInStore(TestSettings.fresh(), dir), pairings, name = "Prism on TEST-PC", handshakeMs = 10_000, pairWaitMs = 10_000, allowLoopback = true)
        connectPort = receiver.start(InetAddress.getLoopbackAddress(), 0)!!
    }

    @After fun tearDown() {
        if (::receiver.isInitialized) receiver.stop()
        scope.cancel()
    }

    private fun pair(phone: Phone): HandoffResult {
        val code = receiver.pairingCode.value
        return Socket(InetAddress.getLoopbackAddress(), connectPort).use { s -> HandoffPeer(phone).request(HLink(s), HandoffRequest.Pair) { code } }
    }

    @Test fun aConnectPairingIsForSyncOnlyOnceTheSetupMarksIt() = runBlocking {
        val phone = Phone()
        assertTrue(pair(phone) is HandoffResult.Done)
        // Each side kept what the other was at pairing.
        assertEquals(SyncIds.KIND_COMPUTER, phone.kinds[pairings.device])
        assertEquals(SyncIds.KIND_PHONE, pairings.kindOf(phone.device))
        assertEquals(SyncIds.KIND_PHONE, PairingStore(dir).kindOf(phone.device))
        // Paired, but no sync until the setup marks it.
        assertFalse(pairings.isSync(phone.device))
        assertTrue(pairings.asSyncPairings().peers.value.isEmpty())

        val net = FakeSyncNetwork()
        val desktop = DesktopSyncLink.create(
            pairings, scope, homeNow = { NetworkCard.Home(loopback, 8) }, finder = { net.finder() },
            limits = limits, port = 0, allowLoopback = true, pollMs = 50,
        ).apply { handler = SyncHandler { _, r -> "pc:".toByteArray() + r } }
        val phonePairings = MemorySyncPairings().apply { pair(pairings.device, phone.keys.getValue(pairings.device)) }
        val phoneNode = SyncNode(
            { phone.device }, SyncIds.KIND_PHONE, phonePairings, MutableStateFlow(SyncHome(loopback, 8)), { net.discovery() }, scope, limits,
            port = 0, allowLoopback = true, browseAlways = true,
        )
        try {
            desktop.start(); phoneNode.start()
            Thread.sleep(300)
            assertFalse("not a sync pairing yet: nothing listens", desktop.listening.value || phoneNode.listening.value)
            // As the setup does it: both mark the pairing for sync.
            pairings.markSync(phone.device)
            phonePairings.mark(Marked(pairings.device, "Prism on TEST-PC"))
            assertTrue(until { phoneNode.peers().value.size == 1 })
            val pc = phoneNode.peers().value.single()
            assertEquals("Prism on TEST-PC", pc.name)
            assertArrayEquals("pc:first sync".toByteArray(), phoneNode.exchange(pc, "first sync".toByteArray()))
            // At the default limits, a page carrying one 8 MB value (about 10 MB) goes both ways.
            val page = ByteArray(10 * 1024 * 1024) { (it % 251).toByte() }
            assertArrayEquals("pc:".toByteArray() + page, phoneNode.exchange(pc, page))
            // Forgotten on the computer: no more sync for that phone, and the computer stops listening.
            pairings.forget(phone.device)
            assertTrue(until { !desktop.listening.value })
        } finally {
            desktop.close(); phoneNode.close()
        }
    }

    @Test fun aDeviceThatWasSomethingElseAtPairingIsRefused() {
        // Paired here as a TV (through Connect, by the computer moving music): it can't later be a phone.
        pairings.save("tv-1", "Living room TV", "00".repeat(32), kind = "tv")
        val tv = Phone(device = "tv-1")
        assertTrue(pair(tv) !is HandoffResult.Done)
        assertEquals("tv", pairings.kindOf("tv-1"))
        assertFalse(pairings.isSync("tv-1"))
        assertEquals("00".repeat(32), pairings.secretFor("tv-1"))
    }

    @Test fun pairingAgainStartsOverAndAKindIsKeptOnce() {
        pairings.save("phone-9", "Other Pixel", "11".repeat(32), kind = "phone")
        pairings.markSync("phone-9")
        pairings.pairedKind("phone-9", "computer")
        assertEquals("phone", pairings.kindOf("phone-9"))
        assertEquals(listOf("phone-9"), pairings.asSyncPairings().peers.value.map { it.id })
        // Paired again under the same id: a new key, no sync mark and no kind until this pairing says.
        pairings.save("phone-9", "Other Pixel", "22".repeat(32))
        assertFalse(pairings.isSync("phone-9"))
        assertNull(pairings.kindOf("phone-9"))
        assertNull(pairings.asSyncPairings().keyFor("phone-9"))
        pairings.pairedKind("phone-9", "tv")
        assertEquals("tv", pairings.kindOf("phone-9"))
        // Not paired here: nothing kept.
        pairings.pairedKind("nobody", "phone")
        assertNull(pairings.kindOf("nobody"))
        pairings.forget("phone-9")
        assertNull(pairings.kindOf("phone-9"))
    }
}
