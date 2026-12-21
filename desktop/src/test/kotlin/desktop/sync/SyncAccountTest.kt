package desktop.sync

import com.prism.music.connect.LinkKeys
import com.prism.music.sync.MemorySyncStorage
import com.prism.music.sync.RegisterKind
import com.prism.music.sync.SyncEngine
import com.prism.music.sync.SyncStore
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncIdentity
import com.prism.music.sync.link.SyncAccountGate
import com.prism.music.sync.link.SyncBackoff
import com.prism.music.sync.link.SyncException
import com.prism.music.sync.link.SyncHandler
import com.prism.music.sync.link.SyncHome
import com.prism.music.sync.link.SyncIds
import com.prism.music.sync.link.SyncLimits
import com.prism.music.sync.link.SyncNode
import com.prism.music.sync.link.SyncPeer
import com.prism.music.sync.link.SyncRounds
import com.prism.music.sync.link.SyncLoop
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import com.prism.music.sync.control.SyncPeer as Marked

/**
 * The account check at the start of every sync session (api.md "Account check"), end to end: two real engines over the
 * real link, each side with its own identity. Data moves only after GO on both sides; HOLD sends none and waits like a
 * failed reach; OTHER sends none and suspends the pair on both sides. Every case also checks that the check ran first,
 * so each fails if it's skipped.
 */
class SyncAccountTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val limits = SyncLimits(handshakeMs = 3_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500, connectMs = 1_000)
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val key = LinkKeys.hex(LinkKeys.nonce() + LinkKeys.nonce())
    private val json = Json { ignoreUnknownKeys = true }
    private var now = 1_000_000L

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

    private val phonePairings = MemorySyncPairings().apply { pair(PC, key); mark(Marked(PC, "Test PC")) }
    private val pcPairings = MemorySyncPairings().apply { pair(PHONE, key); mark(Marked(PHONE, "Test Pixel")) }
    @Volatile private var phoneIs: SyncIdentity = SyncIdentity.SignedOut
    @Volatile private var pcIs: SyncIdentity = SyncIdentity.SignedOut
    private val phoneGate = SyncAccountGate({ phoneIs }, phonePairings)
    private val pcGate = SyncAccountGate({ pcIs }, pcPairings)

    private val phoneSide = Side("phone-engine").apply { albums.rows["from-phone"] = "{}"; engine.scan() }
    private val pcSide = Side("pc-engine").apply { albums.rows["from-pc"] = "{}"; engine.scan() }

    /** Every request the computer was sent, by op, in order. */
    private val ops = CopyOnWriteArrayList<String>()

    private fun node(me: String, kind: String, pairings: MemorySyncPairings) = SyncNode(
        { me }, kind, pairings, MutableStateFlow(SyncHome(loopback, 8)), { null }, scope, limits, port = 0, allowLoopback = true,
    ).also { it.start() }

    private val phone = node(PHONE, SyncIds.KIND_PHONE, phonePairings)
    private val pc = node(PC, SyncIds.KIND_COMPUTER, pcPairings).apply {
        val real = SyncRounds.handler(pcSide.engine, pcGate)
        handler = SyncHandler { p, r -> ops += json.decodeFromString(SyncRounds.Request.serializer(), r.decodeToString()).op; real.onRequest(p, r) }
    }

    private val runner = SyncLoop(phone, SyncBackoff { now }, home = { "home" }) { peer, c -> SyncRounds.exchange(phoneSide.engine, peer.device, c, phoneGate) }

    private fun pcPeer(): SyncPeer {
        assertTrue(until { pc.listeningPort != null })
        return SyncPeer(PC, "Test PC", listOf(InetSocketAddress(loopback, pc.listeningPort!!)))
    }

    @After fun tearDown() {
        phone.close(); pc.close()
        scope.cancel()
    }

    private fun dataMoved() = "from-pc" in phoneSide.albums.rows || "from-phone" in pcSide.albums.rows
    private fun dataOps() = ops.filter { it != SyncRounds.ACCOUNT }

    @Test fun a_sameAccountBothSidesDataFlows() = runBlocking {
        phoneIs = SyncIdentity.Known("account-1"); pcIs = SyncIdentity.Known("account-1")
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(pcPeer()))
        assertEquals(SyncRounds.ACCOUNT, ops.first())
        assertEquals("{}", phoneSide.albums.rows["from-pc"])
        assertEquals("{}", pcSide.albums.rows["from-phone"])
    }

    @Test fun b_differentAccountsNoDataAndSuspendedOnBothSides() = runBlocking {
        phoneIs = SyncIdentity.Known("account-1"); pcIs = SyncIdentity.Known("account-2")
        assertEquals(SyncLoop.Outcome.Suspended, runner.syncWith(pcPeer()))
        assertEquals(listOf(SyncRounds.ACCOUNT), ops.toList())
        assertTrue(!dataMoved())
        assertEquals(setOf(PC), phonePairings.suspended.value)
        assertEquals(setOf(PHONE), pcPairings.suspended.value)
        // Later sessions stay suspended: not even opened, by either side.
        now += 3_600_000
        val later = runner.syncWith(pcPeer())
        assertTrue("$later", later is SyncLoop.Outcome.Failed && later.reason == SyncException.Reason.REFUSED)
        pcIs = SyncIdentity.Known("account-1")
        assertNull(phonePairings.keyFor(PC))
        val e = runCatching { pc.exchange(SyncPeer(PHONE, "Test Pixel", listOf(InetSocketAddress(loopback, phone.listeningPort ?: 1))), "x".toByteArray()) }.exceptionOrNull() as SyncException
        assertEquals(SyncException.Reason.REFUSED, e.reason)
        assertEquals(listOf(SyncRounds.ACCOUNT), ops.toList())
        assertTrue(!dataMoved())
    }

    @Test fun c_anIdNotKnownYetHoldsThenGoes() = runBlocking {
        phoneIs = SyncIdentity.Unknown; pcIs = SyncIdentity.Known("account-1")
        val held = runner.syncWith(pcPeer())
        assertEquals(SyncLoop.Outcome.Held(30_000), held)
        assertEquals(listOf(SyncRounds.ACCOUNT), ops.toList())
        assertTrue(!dataMoved())
        assertTrue(phonePairings.suspended.value.isEmpty() && pcPairings.suspended.value.isEmpty())
        // Held like a failed reach: it waits, then tries again.
        assertTrue(runner.syncWith(pcPeer()) is SyncLoop.Outcome.Waiting)
        // The id arrives: GO.
        phoneIs = SyncIdentity.Known("account-1")
        now += 30_000
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(pcPeer()))
        assertEquals(listOf(SyncRounds.ACCOUNT, SyncRounds.ACCOUNT), ops.take(2))
        assertEquals("{}", phoneSide.albums.rows["from-pc"])
        // The other side not knowing its id holds too.
        pcIs = SyncIdentity.Unknown
        phoneSide.albums.rows["later"] = "{}"; phoneSide.engine.scan()
        now += 3_600_000
        assertTrue(runner.syncWith(pcPeer()) is SyncLoop.Outcome.Held)
        assertTrue("later" !in pcSide.albums.rows)
    }

    @Test fun d_oneSideSignedOutDataFlows() = runBlocking {
        phoneIs = SyncIdentity.SignedOut; pcIs = SyncIdentity.Known("account-1")
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(pcPeer()))
        assertEquals(SyncRounds.ACCOUNT, ops.first())
        assertEquals("{}", phoneSide.albums.rows["from-pc"])
        assertEquals("{}", pcSide.albums.rows["from-phone"])
    }

    @Test fun e_afterAnAccountSwitchOnOneSideNoData() = runBlocking {
        phoneIs = SyncIdentity.Known("account-1"); pcIs = SyncIdentity.Known("account-1")
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(pcPeer()))
        val before = ops.size
        // The computer signs in to another account (its marks may not have caught up yet): the next session moves nothing.
        pcIs = SyncIdentity.Known("account-2")
        pcSide.albums.rows["after-switch"] = "{}"; pcSide.engine.scan()
        phoneSide.albums.rows["phone-after"] = "{}"; phoneSide.engine.scan()
        now += 3_600_000
        assertEquals(SyncLoop.Outcome.Suspended, runner.syncWith(pcPeer()))
        assertEquals(listOf(SyncRounds.ACCOUNT), ops.drop(before))
        assertTrue("after-switch" !in phoneSide.albums.rows)
        assertTrue("phone-after" !in pcSide.albums.rows)
    }

    @Test fun aCallerThatSkipsTheCheckGetsNoData() = runBlocking {
        phoneIs = SyncIdentity.Known("account-1"); pcIs = SyncIdentity.Known("account-2")
        // A caller that goes straight to data (an older or altered build): every data request is refused.
        val skipping = SyncLoop(phone, SyncBackoff { now }) { _, c ->
            val back = c.exchange(json.encodeToString(SyncRounds.Request.serializer(), SyncRounds.Request(SyncRounds.PULL, hello = phoneSide.engine.hello(PC))).toByteArray())
            error("answered: ${back.size} bytes")
        }
        val r = skipping.syncWith(pcPeer())
        assertEquals(SyncLoop.Outcome.Failed(SyncException.Reason.REMOTE, 30_000), r)
        assertTrue(!dataMoved())
        assertEquals(listOf(SyncRounds.PULL), dataOps())
    }

    private companion object {
        const val PHONE = "test-phone-6666"
        const val PC = "test-pc-7777"
    }
}
