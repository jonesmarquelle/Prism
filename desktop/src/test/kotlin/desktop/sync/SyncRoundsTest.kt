package desktop.sync

import com.prism.music.connect.LinkKeys
import com.prism.music.sync.Change
import com.prism.music.sync.MemorySyncStorage
import com.prism.music.sync.RegisterKind
import com.prism.music.sync.Stamp
import com.prism.music.sync.SyncEngine
import com.prism.music.sync.SyncRefusedException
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import com.prism.music.sync.SyncLimits as StoreLimits
import com.prism.music.sync.control.SyncPeer as Marked

/**
 * The sync engine's exchange over the transport ([SyncRounds]), and what happens after a refusal ([SyncLoop]): it
 * waits, longer each time, never retries hot, and never touches the pairing. A page with some changes skipped is a page
 * that landed.
 */
class SyncRoundsTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val limits = SyncLimits(handshakeMs = 3_000, exchangeMs = 4_000, idleMs = 3_000, handlerMs = 2_500, connectMs = 1_000)
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val key = LinkKeys.hex(LinkKeys.nonce() + LinkKeys.nonce())
    private val nodes = ArrayList<SyncNode>()

    private class Albums : RegisterKind {
        override val name = "test.album"
        val rows = LinkedHashMap<String, String>()
        override fun rows(): Map<String, String> = LinkedHashMap(rows)
        override fun applyIncoming(changed: Map<String, String?>) { for ((id, v) in changed) if (v == null) rows.remove(id) else rows[id] = v }
    }

    private class Side(id: String, storeLimits: StoreLimits = StoreLimits()) {
        val albums = Albums()
        val store: SyncStore = SyncStore.open(MemorySyncStorage(), { id }, limits = storeLimits)
        val engine = SyncEngine(store, listOf(albums))
    }

    private val phonePairings = MemorySyncPairings().apply { pair(PC, key); mark(Marked(PC, "Test PC")) }
    private val pcPairings = MemorySyncPairings().apply { pair(PHONE, key); mark(Marked(PHONE, "Test Pixel")) }
    // Both signed out here: the account check says PENDING, so data goes (SyncAccountTest checks the rest).
    private val phoneGate = SyncAccountGate({ SyncIdentity.SignedOut }, phonePairings)
    private val pcGate = SyncAccountGate({ SyncIdentity.SignedOut }, pcPairings)

    private fun node(me: String, kind: String, pairings: MemorySyncPairings) = SyncNode(
        { me }, kind, pairings, MutableStateFlow(SyncHome(loopback, 8)), { null }, scope, limits, port = 0, allowLoopback = true,
    ).also { nodes += it; it.start() }

    private val phone = node(PHONE, SyncIds.KIND_PHONE, phonePairings)
    private val pc = node(PC, SyncIds.KIND_COMPUTER, pcPairings)

    private fun pcPeer(): SyncPeer {
        assertTrue(until { pc.listeningPort != null })
        return SyncPeer(PC, "Test PC", listOf(InetSocketAddress(loopback, pc.listeningPort!!)))
    }

    @After fun tearDown() {
        nodes.forEach { it.close() }
        scope.cancel()
    }

    @Test fun twoEnginesExchangeBothWaysPageByPage() = runBlocking {
        val a = Side("phone-sync-id")
        val b = Side("pc-sync-id", StoreLimits(pageChanges = 2))
        repeat(5) { a.albums.rows["a$it"] = "{\"n\":$it}" }
        repeat(7) { b.albums.rows["b$it"] = "{\"n\":$it}" }
        a.engine.scan(); b.engine.scan()
        val handler = SyncRounds.handler(b.engine, pcGate)
        val from = java.util.concurrent.CopyOnWriteArraySet<String>()
        // The answering side's peer is the pairing the handshake proved, whatever a message names.
        pc.handler = SyncHandler { p, r -> from += p.device; handler.onRequest(p, r) }
        val runner = SyncLoop(phone) { peer, c -> SyncRounds.exchange(a.engine, peer.device, c, phoneGate) }
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(pcPeer()))
        assertEquals(setOf(PHONE), from)
        assertEquals(12, a.albums.rows.size)
        assertEquals(a.albums.rows, b.albums.rows)
        assertEquals(12, b.albums.rows.size)
        // Nothing new: a second exchange is quick and changes nothing.
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(pcPeer()))
        assertEquals(12, a.albums.rows.size)
    }

    @Test fun aRefusedExchangeBacksOffAndDoesntRetryHot() = runBlocking {
        var now = 1_000_000L
        val backoff = SyncBackoff(first = 30_000, most = 120_000) { now }
        val a = Side("phone-sync-id")
        val b = Side("pc-sync-id")
        b.albums.rows["x"] = "{}"; b.engine.scan()
        val real = SyncRounds.handler(b.engine, pcGate)
        val asked = AtomicInteger()
        val json = Json { ignoreUnknownKeys = true }
        // The computer answers with a page that isn't an answer to the phone's hello: refused.
        val refusing = SyncHandler { p, bytes ->
            asked.incrementAndGet()
            val r = json.decodeFromString(SyncRounds.Request.serializer(), bytes.decodeToString())
            if (r.op != SyncRounds.PULL) real.onRequest(p, bytes) else {
                val page = b.engine.answer(r.hello!!, peerKey = PHONE).copy(answers = "not-yours")
                json.encodeToString(SyncRounds.Answer.serializer(), SyncRounds.Answer(batch = page)).toByteArray()
            }
        }
        pc.handler = refusing
        val runner = SyncLoop(phone, backoff) { peer, c -> SyncRounds.exchange(a.engine, peer.device, c, phoneGate) }
        val peer = pcPeer()
        assertEquals(SyncLoop.Outcome.Refused(30_000), runner.syncWith(peer))
        // Asked again and again right away: nothing goes out.
        repeat(50) { assertTrue(runner.syncWith(peer) is SyncLoop.Outcome.Waiting) }
        // (Each try: the account check, then the refused page.)
        assertEquals(2, asked.get())
        now += 29_000
        assertEquals(SyncLoop.Outcome.Waiting(1_000), runner.syncWith(peer))
        now += 1_000
        // Refused again: it waits twice as long, up to the most.
        assertEquals(SyncLoop.Outcome.Refused(60_000), runner.syncWith(peer))
        now += 60_000
        assertEquals(SyncLoop.Outcome.Refused(120_000), runner.syncWith(peer))
        now += 120_000
        assertEquals(SyncLoop.Outcome.Refused(120_000), runner.syncWith(peer))
        assertEquals(8, asked.get())
        // The pairing stays on both sides.
        assertNotNull(phonePairings.keyFor(PC))
        assertNotNull(pcPairings.keyFor(PHONE))
        // Once the computer answers properly, it works, and the wait starts over.
        pc.handler = real
        now += 120_000
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(peer))
        assertEquals("{}", a.albums.rows["x"])
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(peer))
        // A connection that fails backs off the same way.
        pc.handler = SyncHandler { _, _ -> error("down") }
        val failed = runner.syncWith(peer)
        assertEquals(SyncLoop.Outcome.Failed(SyncException.Reason.REMOTE, 30_000), failed)
        assertTrue(runner.syncWith(peer) is SyncLoop.Outcome.Waiting)
    }

    @Test fun refusalsFromTheEngineLimitsAndTheOtherSideBackOffToo() = runBlocking {
        var now = 1_000_000L
        val backoff = SyncBackoff { now }
        // An exchange that runs past the phone's page limit (here 3 pages in a row): refused, nothing more asked.
        val a = Side("phone-sync-id", StoreLimits(maxPages = 3))
        val b = Side("pc-sync-id", StoreLimits(pageChanges = 1))
        repeat(10) { b.albums.rows["b$it"] = "{}" }
        b.engine.scan()
        val asked = AtomicInteger()
        val real = SyncRounds.handler(b.engine, pcGate)
        pc.handler = SyncHandler { p, r -> asked.incrementAndGet(); real.onRequest(p, r) }
        val runner = SyncLoop(phone, backoff) { peer, c -> SyncRounds.exchange(a.engine, peer.device, c, phoneGate) }
        val peer = pcPeer()
        assertEquals(SyncLoop.Outcome.Refused(30_000, SyncRefusedException.Reason.TOO_MANY_PAGES), runner.syncWith(peer))
        assertEquals(5, asked.get())
        assertTrue(runner.syncWith(peer) is SyncLoop.Outcome.Waiting)
        // The computer refusing what the phone pushes (its store full): refused as well.
        val c = Side("phone-2-sync-id")
        repeat(3) { c.albums.rows["c$it"] = "{\"pad\":\"${"x".repeat(200)}\"}" }
        c.engine.scan()
        val full = Side("pc-2-sync-id", StoreLimits(maxStoreBytes = 300))
        pc.handler = SyncRounds.handler(full.engine, pcGate)
        val pusher = SyncLoop(phone, SyncBackoff { now }) { peer, conv -> SyncRounds.exchange(c.engine, peer.device, conv, phoneGate) }
        // (Its reason comes back with the refusal: "Sync storage is full" on the other device.)
        assertEquals(SyncLoop.Outcome.Refused(30_000, SyncRefusedException.Reason.STORE_FULL, byOtherDevice = true), pusher.syncWith(peer))
        assertNotNull(phonePairings.keyFor(PC))
    }

    @Test fun unpairingForgetsThePeerInTheEngine() = runBlocking {
        val a = Side("phone-sync-id")
        val b = Side("pc-sync-id")
        b.albums.rows["x"] = "{}"; b.engine.scan()
        pc.handler = SyncRounds.handler(b.engine, pcGate)
        // A peer the store kept from before, no longer paired: forgotten at start.
        val old = Side("old-pc-id").apply { albums.rows["o"] = "{}"; engine.scan() }
        SyncRounds.receive(a.engine, old.engine.answer(a.engine.hello("old-pairing"), peerKey = PHONE), "old-pairing")
        assertTrue("old-pairing" in a.store.peers())
        SyncRounds.forgetUnpaired({ a.engine }, phonePairings, scope) { it }
        assertTrue(until { "old-pairing" !in a.store.peers() })
        // Synced with the computer: the engine keeps its records under the pairing's key, both ways.
        val runner = SyncLoop(phone) { peer, c -> SyncRounds.exchange(a.engine, peer.device, c, phoneGate) }
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(pcPeer()))
        assertEquals(setOf(PC), a.store.peers())
        assertTrue(PHONE in b.store.peers())
        // Unpaired: forgotten in the engine.
        phonePairings.forget(PC)
        assertTrue(until { PC !in a.store.peers() })
    }

    @Test fun aNewerProtocolIsARefusalTheUiCanName() = runBlocking {
        var now = 1_000_000L
        val a = Side("phone-sync-id")
        val b = Side("pc-sync-id")
        val real = SyncRounds.handler(b.engine, pcGate)
        val json = Json { ignoreUnknownKeys = true }
        val asked = AtomicInteger()
        // The computer runs a newer Prism: its pages say a protocol this build doesn't know.
        pc.handler = SyncHandler { p, bytes ->
            asked.incrementAndGet()
            val r = json.decodeFromString(SyncRounds.Request.serializer(), bytes.decodeToString())
            if (r.op != SyncRounds.PULL) real.onRequest(p, bytes) else {
                val page = b.engine.answer(r.hello!!, peerKey = PHONE).copy(protocol = com.prism.music.sync.SyncHello.PROTOCOL + 1)
                json.encodeToString(SyncRounds.Answer.serializer(), SyncRounds.Answer(batch = page)).toByteArray()
            }
        }
        val runner = SyncLoop(phone, SyncBackoff { now }) { peer, c -> SyncRounds.exchange(a.engine, peer.device, c, phoneGate) }
        assertEquals(SyncLoop.Outcome.Refused(30_000, SyncRefusedException.Reason.NEWER_PROTOCOL), runner.syncWith(pcPeer()))
        // Not retried hot.
        repeat(20) { assertTrue(runner.syncWith(pcPeer()) is SyncLoop.Outcome.Waiting) }
        assertEquals(2, asked.get())
    }

    @Test fun skippedChangesAreNotAnError() = runBlocking {
        val a = Side("phone-sync-id")
        val b = Side("pc-sync-id")
        b.albums.rows["good"] = "{}"; b.engine.scan()
        val real = SyncRounds.handler(b.engine, pcGate)
        val json = Json { ignoreUnknownKeys = true }
        // The computer's page carries one change stamped years ahead: the phone skips it and takes the rest.
        pc.handler = SyncHandler { p, bytes ->
            val r = json.decodeFromString(SyncRounds.Request.serializer(), bytes.decodeToString())
            if (r.op != SyncRounds.PULL) real.onRequest(p, bytes) else {
                val page = b.engine.answer(r.hello!!, peerKey = PHONE)
                val bad = Change(99, "test.album", "bad", Stamp(System.currentTimeMillis() + 3 * 365 * 86_400_000L, 0, "pc-sync-id"), "{}")
                json.encodeToString(SyncRounds.Answer.serializer(), SyncRounds.Answer(batch = page.copy(changes = page.changes + bad))).toByteArray()
            }
        }
        val runner = SyncLoop(phone) { peer, c -> SyncRounds.exchange(a.engine, peer.device, c, phoneGate) }
        assertEquals(SyncLoop.Outcome.Done, runner.syncWith(pcPeer()))
        assertEquals(1, a.store.skipped)
        assertEquals("{}", a.albums.rows["good"])
        assertTrue("bad" !in a.albums.rows)
    }

    private companion object {
        const val PHONE = "test-phone-3333"
        const val PC = "test-pc-4444"
    }
}
