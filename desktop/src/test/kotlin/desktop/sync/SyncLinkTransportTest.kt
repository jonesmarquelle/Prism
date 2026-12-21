package desktop.sync

import com.prism.music.connect.LinkKeys
import com.prism.music.sync.SyncRunner
import com.prism.music.sync.SyncWaitException
import com.prism.music.sync.control.MemorySyncPairings
import com.prism.music.sync.control.SyncAccount
import com.prism.music.sync.control.SyncIdentity
import com.prism.music.sync.link.SyncAccountGate
import com.prism.music.sync.link.SyncBackoff
import com.prism.music.sync.link.SyncConversation
import com.prism.music.sync.link.SyncLinkTransport
import com.prism.music.sync.link.SyncPeer
import com.prism.music.sync.link.SyncRounds
import com.prism.music.sync.link.SyncSessionContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import com.prism.music.sync.control.SyncPeer as Marked
import com.prism.music.sync.link.SyncTransport as Link

/**
 * [SyncLinkTransport] on an in-memory link (no sockets): each session runs the other side's real handler
 * ([SyncRounds.handler] with an echoing "runner"), with its own session context, as the server would.
 */
class SyncLinkTransportTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val key = LinkKeys.hex(LinkKeys.nonce() + LinkKeys.nonce())
    private val other = SyncPeer("made-up-pc", "Made-up PC")

    private val mine = MemorySyncPairings().apply { pair(other.device, key); mark(Marked(other.device, other.name)) }
    private val theirs = MemorySyncPairings().apply { pair("made-up-phone", key); mark(Marked("made-up-phone", "Made-up Pixel")) }
    @Volatile private var myAccount: SyncIdentity = SyncAccount.identity(true, "made-up-account")
    private val theirGate = SyncAccountGate({ SyncAccount.identity(true, "made-up-account") }, theirs)
    private val sessions = AtomicInteger()
    private val served = AtomicInteger()

    /** The other side: echoes each data request back (the runner's `serve` stands in). */
    private val handler = SyncRounds.handler({ _, bytes -> served.incrementAndGet(); bytes }, theirGate)

    private val link = object : Link {
        override fun peers(): StateFlow<List<SyncPeer>> = MutableStateFlow(listOf(other))
        override suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T {
            sessions.incrementAndGet()
            val context = SyncSessionContext(LinkKeys.nonce() + LinkKeys.nonce())
            val me = SyncPeer("made-up-phone", "Made-up Pixel")
            return block(object : SyncConversation {
                override val sessionKey: ByteArray = context.sessionKey
                override suspend fun exchange(request: ByteArray): ByteArray = withContext(context) { handler.onRequest(me, request) }
            })
        }
    }

    @After fun end() { scope.cancel() }

    private fun transport(idleMs: Long, log: (String) -> Unit = {}, clock: () -> Long = System::currentTimeMillis) =
        SyncLinkTransport(link, SyncAccountGate({ myAccount }, mine), scope, SyncBackoff(clock = clock), idleMs = idleMs, log = log, findMs = 1_000)

    private val peer = Marked(other.device, other.name)

    /**
     * Requests arriving right as a session's idle time runs out are never lost (review item 2): each gets its answer,
     * whether the old session or a new one carries it.
     */
    @Test
    fun aRequestArrivingAsTheIdleTimeRunsOutIsNeverLost() = runBlocking {
        val t = transport(idleMs = 1)
        repeat(3_000) { i ->
            val sent = "request-$i".toByteArray()
            val back = withTimeout(5_000) { t.exchange(peer, sent) }
            assertEquals("request-$i", back.decodeToString())
            if (i % 2 == 0) Thread.sleep(0, (i % 7) * 100_000) else delay(i % 3L)
        }
        assertEquals(3_000, served.get())
    }

    /** Requests in a row share one session: one handshake and one account check for the runner's whole exchange. */
    @Test
    fun requestsInARowShareOneSession() = runBlocking {
        val t = transport(idleMs = 2_000)
        repeat(10) { assertEquals("r$it", t.exchange(peer, "r$it".toByteArray()).decodeToString()) }
        assertEquals(1, sessions.get())
    }

    /**
     * An account id not known yet: the runner's own "checking your account" answer; tries during the wait after it are
     * a quiet [SyncWaitException], logged once in all (review item 3).
     */
    @Test
    fun aHeldCheckIsItsOwnAnswerAndTheWaitAfterItIsQuiet() = runBlocking {
        val logged = CopyOnWriteArrayList<String>()
        var now = 1_000_000L
        val t = transport(idleMs = 500, log = { logged += it }, clock = { now })
        myAccount = SyncIdentity.Unknown
        val back = SyncRunner.decodeReply(t.exchange(peer, "hello".toByteArray()))
        assertEquals(SyncRunner.ERR_ACCOUNT_PENDING, back.error)
        repeat(10) {
            val e = runCatching { t.exchange(peer, "hello".toByteArray()) }.exceptionOrNull()
            assertTrue("$e", e is SyncWaitException)
        }
        assertEquals(1, logged.size)
        assertEquals(0, served.get())
        // The wait over and the account known: data goes.
        now += 31_000
        myAccount = SyncAccount.identity(true, "made-up-account")
        assertEquals("again", t.exchange(peer, "again".toByteArray()).decodeToString())
        assertEquals(1, served.get())
    }

    /**
     * A device not on the network now (a computer asleep) is looked for once; the tries after it wait quietly, without
     * another search, until the wait ends (review of 06ce056b, item 2).
     */
    @Test
    fun aDeviceNotFoundIsLookedForOnceThenWaitsQuietly() = runBlocking {
        // A search waits up to findMs (300 ms) for the device to show up; a try that doesn't search returns at once.
        val nobody = MutableStateFlow<List<SyncPeer>>(emptyList())
        val asleep = object : Link {
            override fun peers(): StateFlow<List<SyncPeer>> = nobody
            override suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T = error("never reached")
        }
        var now = 1_000_000L
        val t = SyncLinkTransport(asleep, SyncAccountGate({ myAccount }, mine), scope, SyncBackoff(clock = { now }), idleMs = 500, findMs = 300)
        fun timed(): Pair<Throwable?, Long> {
            val started = System.currentTimeMillis()
            val e = runCatching { runBlocking { t.exchange(peer, "hello".toByteArray()) } }.exceptionOrNull()
            return e to System.currentTimeMillis() - started
        }
        val (first, searched) = timed()
        assertTrue("$first", first is com.prism.music.sync.link.SyncException)
        assertTrue("the first try searched", searched >= 290)
        repeat(5) {
            val (e, took) = timed()
            assertTrue("$e", e is SyncWaitException)
            assertTrue("no search while waiting ($took ms)", took < 200)
        }
        // The wait over: it's looked for again.
        now += 31_000
        val (again, searchedAgain) = timed()
        assertTrue("$again", again is com.prism.music.sync.link.SyncException)
        assertTrue("searched again", searchedAgain >= 290)
    }

    /** A forced try ("Sync now", a first sync after pairing again) ends a wait and really goes (item 3). */
    @Test
    fun aForcedTryEndsTheWait() = runBlocking {
        var now = 1_000_000L
        val t = transport(idleMs = 500, clock = { now })
        myAccount = SyncIdentity.Unknown
        assertEquals(SyncRunner.ERR_ACCOUNT_PENDING, SyncRunner.decodeReply(t.exchange(peer, "hello".toByteArray())).error)
        assertTrue(runCatching { t.exchange(peer, "x".toByteArray()) }.exceptionOrNull() is SyncWaitException)
        myAccount = SyncAccount.identity(true, "made-up-account")
        t.retryNow(peer)
        assertEquals("now", t.exchange(peer, "now".toByteArray()).decodeToString())
    }

    /**
     * Fix round 3, item 2c: a forced try ("Sync now", a first sync) looks for longer than an automatic one, so a full
     * mDNS answer that comes late (15 s and more on a busy network) is still caught.
     */
    @Test
    fun aForcedTryLooksLongerThanAnAutomaticOne() = runBlocking {
        val late = MutableStateFlow<List<SyncPeer>>(emptyList())
        val slow = object : Link {
            override fun peers(): StateFlow<List<SyncPeer>> = late
            override suspend fun <T> session(peer: SyncPeer, block: suspend (SyncConversation) -> T): T = link.session(peer, block)
        }
        val t = SyncLinkTransport(slow, SyncAccountGate({ myAccount }, mine), scope, SyncBackoff(), idleMs = 500, findMs = 300)
        // Automatic: looked for 300 ms, not found.
        assertTrue(runCatching { t.exchange(peer, "auto".toByteArray()) }.exceptionOrNull() is com.prism.music.sync.link.SyncException)
        // Forced: its search waits long enough for the answer that comes 1.2 s later.
        t.retryNow(peer)
        scope.launch { delay(1_200); late.value = listOf(other) }
        assertEquals("forced", withTimeout(10_000) { t.exchange(peer, "forced".toByteArray()) }.decodeToString())
    }
}
