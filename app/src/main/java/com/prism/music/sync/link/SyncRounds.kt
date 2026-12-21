package com.prism.music.sync.link

import com.prism.music.sync.SyncBatch
import com.prism.music.sync.SyncEngine
import com.prism.music.sync.SyncHello
import com.prism.music.sync.SyncRefusedException
import com.prism.music.sync.SyncStore
import com.prism.music.sync.control.SyncAccountCheck
import com.prism.music.sync.control.SyncIdentity
import com.prism.music.sync.control.SyncPairings
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.WeakHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Sync over a transport session (plan-sync.md Part 2). In the apps, the adapters' runner ([com.prism.music.sync.SyncRunner])
 * drives the exchange: its requests ride the session as data frames ([SyncLinkTransport] on the calling side,
 * [handler] with the runner's `serve` on the answering side). The engine-level rounds below ([exchange], the engine
 * [handler]: the caller pulls page by page what the other has, then the other takes, page by page, what the caller
 * has) are the same exchange without the runner, for the link's own tests. Messages are JSON or data frames, sealed
 * by the transport.
 *
 * A refused page ([SyncRefusedException], on either side: not an answer to a hello, too many devices, past 200 pages,
 * the store full) ends the exchange as refused; a page that landed with some changes skipped ([SyncStore.skipped]) is
 * a page that landed. Neither touches the pairing: [SyncLoop] waits before the next try.
 *
 * Every session starts with the account check ([SyncAccountGate], api.md "Account check"), on both sides, before its
 * first data frame: the caller's first message is its proof, the answer the other's. Data goes only after GO on both
 * sides; the answering side refuses every data request of a session whose check didn't end in GO.
 */
object SyncRounds {
    @Serializable
    data class Request(val op: String, val hello: SyncHello? = null, val batch: SyncBatch? = null, val proof: String? = null)

    @Serializable
    data class Answer(
        val batch: SyncBatch? = null, val hello: SyncHello? = null, val refused: Boolean = false, val proof: String? = null,
        /** Why a pushed page was refused ([SyncRefusedException.Reason]'s name). */
        val reason: String? = null,
    )

    const val ACCOUNT = "account"
    const val PULL = "pull"
    const val HELLO = "hello"
    const val PUSH = "push"

    /**
     * A data frame's first byte: the adapters' runner's request (or its answer) follows as it is, never re-encoded (a
     * JSON message starts with `{`). Only after the session's account check said GO.
     */
    const val DATA: Byte = 0

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The caller's side of one exchange with [peerKey], on [c]. Throws [SyncRefusedException] or [SyncException].
     *
     * [peerKey] is the pairing the session's handshake proved ([SyncPeer.device]: whose key it was), never a device a
     * message names: what the engine's receive keys per peer.
     */
    suspend fun exchange(engine: SyncEngine, peerKey: String, c: SyncConversation, gate: SyncAccountGate) {
        // The account check first: no data frame before both sides said GO.
        val outcome = gate.call(peerKey, c)
        if (outcome != SyncAccountCheck.Outcome.GO) throw SyncAccountException(outcome)
        // This device takes what the other has (the engine refuses past its page limit).
        do {
            val page = call(c, Request(PULL, hello = engine.hello(peerKey))).batch ?: throw broken()
            receive(engine, page, peerKey)
        } while (page.more)
        // The other takes what this device has.
        var pages = 0
        do {
            val theirs = call(c, Request(HELLO)).hello ?: throw broken()
            val page = engine.answer(theirs, peerKey = peerKey)
            val back = call(c, Request(PUSH, batch = page))
            if (back.refused) {
                val why = SyncRefusedException.Reason.entries.firstOrNull { it.name == back.reason } ?: SyncRefusedException.Reason.OTHER
                throw SyncRefusedThereException(why)
            }
            if (++pages > SyncStore.MAX_PAGES) throw SyncRefusedException("too many pages")
        } while (page.more)
    }

    /**
     * The answering side: what a [SyncNode]'s handler does with each request, on [engine]. The peer is the pairing the
     * handshake proved ([SyncPeer.device]), passed on as the engine's peer key.
     */
    fun handler(engine: SyncEngine, gate: SyncAccountGate) = SyncHandler { peer, bytes ->
        val r = checked(peer, bytes, gate) ?: return@SyncHandler accountAnswer(peer, bytes, gate)
        val a = when (r.op) {
            PULL -> Answer(batch = engine.answer(r.hello ?: error("no hello"), peerKey = peer.device))
            HELLO -> Answer(hello = engine.hello(peer.device))
            PUSH -> try {
                receive(engine, r.batch ?: error("no batch"), peer.device); Answer()
            } catch (e: SyncRefusedException) {
                Answer(refused = true, reason = e.reason.name)
            }
            else -> error("unknown op")
        }
        json.encodeToString(Answer.serializer(), a).toByteArray()
    }

    /**
     * The answering side in the apps: the account check as above, then each data frame's request goes to [serve] (the
     * adapters' runner's `serve`, which checks the pairing and answers in its own format) under the pairing the
     * handshake proved. Nothing else is taken: the engine-level ops are only the link's tests'.
     */
    fun handler(serve: suspend (com.prism.music.sync.control.SyncPeer, ByteArray) -> ByteArray, gate: SyncAccountGate) = SyncHandler { peer, bytes ->
        if (bytes.isEmpty() || bytes[0] != DATA) return@SyncHandler accountAnswer(peer, bytes, gate)
        // No data unless this session's account check said GO.
        val session = coroutineContext[SyncSessionContext] ?: error("no session")
        if (session.state != SyncAccountCheck.Outcome.GO) error("no account check")
        val back = serve(com.prism.music.sync.control.SyncPeer(peer.device, peer.name), bytes.copyOfRange(1, bytes.size))
        ByteArray(back.size + 1).also { out -> out[0] = DATA; back.copyInto(out, 1) }
    }

    /** A JSON request of a session that passed its account check (GO); null for the check itself. Throws otherwise. */
    private suspend fun checked(peer: SyncPeer, bytes: ByteArray, gate: SyncAccountGate): Request? {
        val r = json.decodeFromString(Request.serializer(), bytes.decodeToString())
        if (r.op == ACCOUNT) return null
        // No data unless this session's account check said GO.
        val session = coroutineContext[SyncSessionContext] ?: error("no session")
        if (session.state != SyncAccountCheck.Outcome.GO) error("no account check")
        return r
    }

    /** The session's account check, once: this side's proof back, and the outcome kept for the session. */
    private suspend fun accountAnswer(peer: SyncPeer, bytes: ByteArray, gate: SyncAccountGate): ByteArray {
        val r = json.decodeFromString(Request.serializer(), bytes.decodeToString())
        if (r.op != ACCOUNT) error("no account check")
        val session = coroutineContext[SyncSessionContext] ?: error("no session")
        if (session.state != null) error("checked already")
        val (proof, outcome) = gate.answer(peer.device, session.sessionKey, r.proof)
        session.state = outcome
        return json.encodeToString(Answer.serializer(), Answer(proof = proof)).toByteArray()
    }

    /** Which pairing ([peerKey]) each engine device id has come from, per engine (this run only). */
    private val speakers = WeakHashMap<SyncEngine, LinkedHashMap<String, String>>()

    /**
     * A page into [engine] from the pairing [peerKey]: the engine keeps its per-peer records under that key, never under
     * the device id the page names. A page naming an engine id another pairing has used, or this device's own, is
     * refused: a paired device can't send under another device's name.
     */
    internal fun receive(engine: SyncEngine, page: SyncBatch, peerKey: String) {
        synchronized(speakers) {
            val known = speakers.getOrPut(engine) { LinkedHashMap() }
            val owner = known[page.device]
            if (page.device == engine.store.device || (owner != null && owner != peerKey)) {
                throw SyncRefusedException("a page under another device's id")
            }
        }
        engine.receive(page, peerKey = peerKey)
        synchronized(speakers) {
            val known = speakers.getOrPut(engine) { LinkedHashMap() }
            known.remove(page.device)
            known[page.device] = peerKey
            while (known.size > MOST_SPEAKERS) known.remove(known.keys.first())
        }
    }

    private const val MOST_SPEAKERS = 256

    /**
     * Keeps the engine's per-peer records to this moment's sync pairings: a pairing unpaired or forgotten (Settings →
     * Sync, the sign-in page, an account change) is forgotten in the engine too ([SyncStore.forgetPeer]). At start (the
     * first time a pairing is listed), the records the store still keeps for pairings gone meanwhile are forgotten.
     *
     * [peerKeyOf] gives a pairing's key in the store (the adapters' runner keys its records by a digest of the pairing's
     * key, [com.prism.music.sync.SyncRunner.peerKeyOf]); it is remembered while the pairing is listed, since a pairing
     * gone (or suspended) has no key to ask for. [engine] is asked only when there is something to forget or check, so
     * a device that never paired never opens its store for this.
     */
    fun forgetUnpaired(
        engine: () -> SyncEngine?,
        pairings: SyncPairings,
        scope: CoroutineScope,
        peerKeyOf: (String) -> String? = { id -> pairings.keyFor(id)?.let(com.prism.music.sync.SyncRunner::peerKeyOf) },
    ): Job = scope.launch(Dispatchers.IO) {
        val known = HashMap<String, String>()
        var swept = false
        pairings.peers.collect { list ->
            val ids = list.mapTo(HashSet()) { it.id }
            for (id in ids) peerKeyOf(id)?.let { known[id] = it }
            val gone = known.keys.filter { it !in ids }
            if (gone.isEmpty() && (swept || ids.isEmpty())) return@collect
            val e = runCatching { engine() }.getOrNull() ?: return@collect
            gone.forEach { id -> known.remove(id)?.let { forget(e, it) } }
            if (!swept && ids.isNotEmpty()) {
                swept = true
                val keep = known.values.toSet()
                (e.store.peers() - keep).forEach { forget(e, it) }
            }
        }
    }

    /** Forgets the pairing [peerKey] in [engine]: what it had seen, its clash and re-id records, the ids it used. */
    fun forget(engine: SyncEngine, peerKey: String) {
        engine.store.forgetPeer(peerKey)
        synchronized(speakers) { speakers[engine]?.values?.removeAll { it == peerKey } }
    }

    internal suspend fun call(c: SyncConversation, r: Request): Answer {
        val back = c.exchange(json.encodeToString(Request.serializer(), r).toByteArray())
        return runCatching { json.decodeFromString(Answer.serializer(), back.decodeToString()) }.getOrElse { throw broken() }
    }

    internal fun broken() = SyncException(SyncException.Reason.BROKEN, "bad answer")
}

/** The account check ended a session before any data: [outcome] is HOLD or SUSPENDED. */
class SyncAccountException(val outcome: SyncAccountCheck.Outcome) : Exception("account check: $outcome")

/** The other device refused this one's page, for [reason] (its answer said so). */
class SyncRefusedThereException(val reason: SyncRefusedException.Reason) : Exception("the other device refused a page: $reason")

/**
 * The account check (api.md "Account check", [SyncAccountCheck]) as a sync session runs it, on either side:
 * 1. ensure the id ([me]: the phone's Handoff.ensureSyncAccount(), the desktop's SyncAccount.identity(...)),
 * 2. prove it, sealed, with the session's key, 3. verify the other side's proof, 4. settle: GO, HOLD or SUSPENDED (OTHER
 * suspends the pair in [pairings] on this side; the other side does the same on its own).
 */
class SyncAccountGate(
    private val me: suspend () -> SyncIdentity,
    private val pairings: SyncPairings,
) {
    /** The caller's side: sends its proof as the session's first message, checks the answer's. */
    suspend fun call(peerKey: String, c: SyncConversation): SyncAccountCheck.Outcome {
        val key = c.sessionKey ?: throw SyncRounds.broken()
        val mine = me()
        val back = SyncRounds.call(c, SyncRounds.Request(SyncRounds.ACCOUNT, proof = SyncAccountCheck.prove(key, mine, caller = true)))
        val verdict = SyncAccountCheck.verify(key, mine, back.proof.orEmpty(), theyAreCaller = false)
        return SyncAccountCheck.settle(verdict, peerOf(peerKey), pairings)
    }

    /** The answering side: checks the caller's [proof]; this side's proof to send back, and the session's outcome. */
    suspend fun answer(peerKey: String, sessionKey: ByteArray, proof: String?): Pair<String, SyncAccountCheck.Outcome> {
        val mine = me()
        val verdict = SyncAccountCheck.verify(sessionKey, mine, proof.orEmpty(), theyAreCaller = true)
        return SyncAccountCheck.prove(sessionKey, mine, caller = false) to SyncAccountCheck.settle(verdict, peerOf(peerKey), pairings)
    }

    private fun peerOf(id: String) = com.prism.music.sync.control.SyncPeer(id, pairings.peers.value.firstOrNull { it.id == id }?.name ?: id)
}

/**
 * How long to wait before trying a peer again after a failed or refused exchange: [first], doubling up to [most]; an
 * exchange that works starts over. Never forgets a pairing.
 */
class SyncBackoff(
    private val first: Long = 30_000L,
    private val most: Long = 30 * 60_000L,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Wait(val until: Long, val next: Long, val where: Any?)
    private val waits = HashMap<String, Wait>()

    /**
     * How long until [peer] may be tried again (0: now). A wait after a failure to reach it ([failed] with a place) ends
     * as soon as [where] it is now differs: it came back with a new announcement, or this device is on another network.
     */
    @Synchronized fun waitMs(peer: String, where: Any? = null): Long {
        val w = waits[peer] ?: return 0L
        if (w.where != null && where != null && w.where != where) { waits.remove(peer); return 0L }
        return (w.until - clock()).coerceAtLeast(0L)
    }

    /**
     * An exchange with [peer] failed: how long it now waits. [where]: where it was tried, for a failure to reach it
     * (a refusal passes none: it waits wherever the peer is).
     */
    @Synchronized fun failed(peer: String, where: Any? = null): Long {
        val wait = waits[peer]?.next ?: first
        waits[peer] = Wait(clock() + wait, minOf(wait * 2, most), where)
        return wait
    }

    @Synchronized fun succeeded(peer: String) { waits.remove(peer) }
}

/**
 * Runs [exchange] with a peer over [transport], one at a time per peer, waiting as [backoff] says after a failure. In
 * the apps [SyncLinkTransport] runs it, carrying the adapters' runner's requests; for the engine alone:
 * `SyncLoop(node) { peer, c -> SyncRounds.exchange(engine, peer.device, c, gate) }`. A peer that isn't a sync pairing
 * now (keyFor null: unpaired or suspended) is never called: the transport refuses before connecting.
 */
class SyncLoop(
    private val transport: SyncTransport,
    private val backoff: SyncBackoff = SyncBackoff(),
    /** The home network now (a change ends a wait after a failure to reach a peer). */
    private val home: () -> Any? = { (transport as? SyncNode)?.homeNetwork },
    private val exchange: suspend (SyncPeer, SyncConversation) -> Unit,
) {
    /** Where a peer was tried: its addresses, its newest announcement, and this device's home network. */
    private data class Place(val endpoints: Set<java.net.InetSocketAddress>, val heard: Long, val home: Any?)

    sealed interface Outcome {
        data object Done : Outcome
        /** Not tried: [ms] left of a wait, or another exchange with that peer is running (0). */
        data class Waiting(val ms: Long) : Outcome
        /**
         * A page was refused for [reason]; the next try waits [waitMs], whatever changes meanwhile. [byOtherDevice]: the
         * other device refused this one's page (its answer said so), so a protocol reason is about the other way round:
         * NEWER_PROTOCOL refused here means "Update Prism on this device", refused there means the other device is the
         * older one, "Update Prism on your other device"; STORE_FULL there is the other device's sync storage.
         */
        data class Refused(
            val waitMs: Long,
            val reason: SyncRefusedException.Reason = SyncRefusedException.Reason.OTHER,
            val byOtherDevice: Boolean = false,
        ) : Outcome
        /** The account check held (an account id not known yet): no data; the next try waits [waitMs], or less once the peer or the network changes. */
        data class Held(val waitMs: Long) : Outcome
        /** The account check found another YouTube account: no data, and the pair is suspended until a new sync pairing. */
        data object Suspended : Outcome
        /**
         * The connection or the other side failed ([reason]; null: something else, the engine or its storage); the next
         * try waits [waitMs], or less once the peer or the network changes.
         */
        data class Failed(val reason: SyncException.Reason?, val waitMs: Long) : Outcome
        /** A direct call ([syncWith] `direct`) got no session at that address: nothing waits for it (mDNS is next). */
        data object NotReached : Outcome
    }

    private val running = HashSet<String>()

    /**
     * One exchange with [peer]. [direct]: a call to its last address that worked, not to where it was found: when no
     * session opens there, [Outcome.NotReached] and no wait (looking for it on the network comes next).
     */
    suspend fun syncWith(peer: SyncPeer, direct: Boolean = false): Outcome {
        val id = peer.device
        val place = Place(peer.endpoints.toSet(), peer.heard, home())
        // A direct call is made only once its caller found no wait running; asking here with another place would
        // clear the caller's wait (a device not found), and the next failure would wait 30 s again, never longer.
        if (!direct) backoff.waitMs(id, place).let { if (it > 0) return Outcome.Waiting(it) }
        if (!synchronized(running) { running.add(id) }) return Outcome.Waiting(0)
        var opened = false
        return try {
            transport.session(peer) { opened = true; exchange(peer, it) }
            backoff.succeeded(id)
            Outcome.Done
        } catch (e: CancellationException) {
            throw e
        } catch (e: SyncAccountException) {
            if (e.outcome == SyncAccountCheck.Outcome.SUSPENDED) Outcome.Suspended.also { backoff.failed(id) } else Outcome.Held(backoff.failed(id, place))
        } catch (e: SyncRefusedException) {
            Outcome.Refused(backoff.failed(id), e.reason)
        } catch (e: SyncRefusedThereException) {
            Outcome.Refused(backoff.failed(id), e.reason, byOtherDevice = true)
        } catch (e: SyncException) {
            if (direct && !opened) Outcome.NotReached else Outcome.Failed(e.reason, backoff.failed(id, place))
        } catch (_: Exception) {
            if (direct && !opened) Outcome.NotReached else Outcome.Failed(null, backoff.failed(id, place))
        } finally {
            synchronized(running) { running.remove(id) }
        }
    }
}

/**
 * The adapters' runner's transport ([com.prism.music.sync.SyncTransport]) over the link (plan-sync.md Part 2). Each of
 * the runner's requests goes to the paired device found on the home network under the pairing's id ([link]'s peers),
 * inside a session that starts with the account check ([SyncAccountGate], before any data, as every session does) and
 * then carries the runner's requests one after another, as data frames ([SyncRounds.DATA]), until none comes for
 * [idleMs]: one exchange of the runner's is one handshake and one account check, well inside the answering side's
 * handshake limit. [loop] waits after a failure as its [SyncBackoff] says.
 *
 * A device not found yet is looked for (up to [findMs]): asking [link]'s peers is what makes a phone look, so a phone
 * looks for its computer only while sync needs it, and a first sync right after pairing waits for the other device's
 * announcement to be heard.
 *
 * What the runner sees when a request can't go:
 * - the device not found on the home network in time, the connection failing: an [java.io.IOException] (the runner:
 *   "didn't answer");
 * - a wait after a failure is running ([SyncBackoff]): [com.prism.music.sync.SyncWaitException] (the runner shows
 *   nothing new: its last outcome stays);
 * - the account check found another YouTube account (the pair is suspended now on both sides): the runner's own "not
 *   paired" answer, as the next try's (the pairing has no key while suspended) would be;
 * - the account check held (an account id not known yet): the runner's own "checking your account" answer.
 */
class SyncLinkTransport(
    private val link: SyncTransport,
    private val gate: SyncAccountGate,
    private val scope: CoroutineScope,
    private val backoff: SyncBackoff = SyncBackoff(),
    private val idleMs: Long = IDLE_MS,
    private val log: (String) -> Unit = {},
    /** How long a device not found yet on the home network is looked for. */
    private val findMs: Long = FIND_MS,
    /** A pairing's key now ([SyncPairings.keyFor]): a new key (paired again) ends a wait left from the old one. */
    private val keyOf: (String) -> String? = { null },
) : com.prism.music.sync.SyncTransport {
    /** Where a device wasn't found: a wait after it ends once this device is on another home network. */
    private data class NotFound(val home: Any?)

    /** Each device's pairing key as last seen (only to notice a new one). */
    private val keys = java.util.concurrent.ConcurrentHashMap<String, String>()

    /** Pairings a forced try ([retryNow]) asked for: their next search is patient ([FORCED_FIND_MS]). */
    private val forced = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    override fun waitMs(peer: com.prism.music.sync.control.SyncPeer): Long = backoff.waitMs(peer.id)

    override fun retryNow(peer: com.prism.music.sync.control.SyncPeer) {
        backoff.succeeded(peer.id)
        forced += peer.id
        // A pairing made again may have a new key: announced with it at once, so the other device finds this one.
        (link as? SyncNode)?.announceAgain()
    }

    private class Ask(val bytes: ByteArray) { val answer = CompletableDeferred<ByteArray>() }
    /** A request taken off the queue but never carried (its taker was cancelled) goes again, in a new session. */
    private class Burst { val asks = Channel<Ask>(Channel.UNLIMITED) { it.answer.completeExceptionally(Again()) } }
    /** The session open now with each device (by pairing id), taking requests. */
    private val bursts = HashMap<String, Burst>()
    /** A request that reached a session as it ended: it goes again, in a new one. */
    private class Again : Exception()

    val loop = SyncLoop(link, backoff) { peer, c -> carry(peer, c) }

    /** How the last session with each device ended (diagnostics, tests). */
    val outcomes = java.util.concurrent.ConcurrentHashMap<String, SyncLoop.Outcome>()

    override suspend fun exchange(peer: com.prism.music.sync.control.SyncPeer, bytes: ByteArray): ByteArray {
        while (true) {
            val ask = synchronized(bursts) {
                // Into the session open now; one that has just ended refuses it (the refused one is dropped unsent).
                val into = Ask(bytes)
                if (bursts[peer.id]?.asks?.trySend(into)?.isSuccess == true) into
                else Ask(bytes).also { a ->
                    val b = Burst()
                    b.asks.trySend(a)
                    bursts[peer.id] = b
                    start(peer.id, b)
                }
            }
            try {
                return ask.answer.await()
            } catch (_: Again) {
                continue
            }
        }
    }

    private fun start(id: String, b: Burst) = scope.launch(Dispatchers.IO) {
        keyOf(id)?.let { k -> keys.put(id, k)?.let { before -> if (before != k) backoff.succeeded(id) } }
        val patient = forced.remove(id)
        val node = link as? SyncNode
        val listed = link.peers().value.firstOrNull { it.device == id }
        val outcome = if (listed != null) syncWith(listed) else {
            // Not on the network now: after a search that found nothing, the next tries wait quietly (no call, no search
            // each time) until the wait ends or this device is on another network.
            val gone = NotFound(node?.homeNetwork)
            val wait = backoff.waitMs(id, gone)
            if (wait > 0) SyncLoop.Outcome.Waiting(wait)
            else {
                // Its last address that worked first, by a direct call (the pairing's keys prove who answers); then mDNS.
                val direct = node?.lastKnown(id)?.let { loop.syncWith(it, direct = true) }
                if (direct != null && direct != SyncLoop.Outcome.NotReached) direct
                else find(id, if (patient) maxOf(findMs, FORCED_FIND_MS) else findMs)?.let { syncWith(it) }
                    ?: run { backoff.failed(id, gone); null }
            }
        }
        // A wait isn't an outcome: the last real one stays (and isn't logged again for every play meanwhile).
        if (outcome != null && outcome !is SyncLoop.Outcome.Waiting) {
            outcomes[id] = outcome
            if (outcome != SyncLoop.Outcome.Done) log("sync link: with $id: $outcome")
        }
        synchronized(bursts) {
            b.asks.close()
            if (bursts[id] === b) bursts.remove(id)
        }
        // What was asked and not carried: told why (or sent again in a new session when this one ended well).
        while (true) {
            val a = b.asks.tryReceive().getOrNull() ?: break
            when (outcome) {
                SyncLoop.Outcome.Done -> a.answer.completeExceptionally(Again())
                SyncLoop.Outcome.Suspended -> a.answer.complete(notPaired())
                is SyncLoop.Outcome.Held -> a.answer.complete(reply(com.prism.music.sync.SyncRunner.ERR_ACCOUNT_PENDING))
                is SyncLoop.Outcome.Waiting -> a.answer.completeExceptionally(com.prism.music.sync.SyncWaitException("waiting after a failure"))
                null -> a.answer.completeExceptionally(SyncException(SyncException.Reason.UNREACHABLE, "not found on the home network"))
                else -> a.answer.completeExceptionally(SyncException(SyncException.Reason.UNREACHABLE, "not reached: $outcome"))
            }
        }
    }

    private suspend fun syncWith(found: SyncPeer): SyncLoop.Outcome =
        runCatching { loop.syncWith(found) }.getOrElse { SyncLoop.Outcome.Failed(null, 0) }

    /**
     * [id]'s device on the home network: at once when it's found already, else looked for up to [findMs] (collecting
     * [link]'s peers is what makes a phone's node browse); null when it isn't found.
     */
    private suspend fun find(id: String, ms: Long = findMs): SyncPeer? {
        link.peers().value.firstOrNull { it.device == id }?.let { return it }
        val node = link as? SyncNode
        // A patient search lets the discovery take longer over each answer too (the phone's resolve).
        if (ms > findMs) node?.patientUntil = System.currentTimeMillis() + ms
        return try {
            withTimeoutOrNull(ms) { link.peers().first { l -> l.any { it.device == id } } }?.firstOrNull { it.device == id }
        } finally {
            if (ms > findMs) node?.patientUntil = 0L
        }
    }

    /** One session's work: the account check, then the runner's requests in turn until none comes for [idleMs]. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private suspend fun carry(peer: SyncPeer, c: SyncConversation) {
        val b = synchronized(bursts) { bursts[peer.device] } ?: return
        val outcome = gate.call(peer.device, c)
        if (outcome != SyncAccountCheck.Outcome.GO) throw SyncAccountException(outcome)
        while (true) {
            // A select, not a time-out around receive: a request taken as the time runs out is carried, never dropped.
            val a = select<Ask?> {
                b.asks.onReceive { it }
                onTimeout(idleMs) { null }
            } ?: return
            val back = try {
                c.exchange(ByteArray(a.bytes.size + 1).also { out -> out[0] = SyncRounds.DATA; a.bytes.copyInto(out, 1) })
            } catch (e: Throwable) {
                a.answer.completeExceptionally(e)
                throw e
            }
            if (back.isEmpty() || back[0] != SyncRounds.DATA) {
                val e = SyncRounds.broken()
                a.answer.completeExceptionally(e)
                throw e
            }
            a.answer.complete(back.copyOfRange(1, back.size))
        }
    }

    private fun notPaired() = reply(com.prism.music.sync.SyncRunner.ERR_NOT_PAIRED)

    private fun reply(error: String) = com.prism.music.sync.SyncRunner.encode(com.prism.music.sync.SyncReply(error = error))

    companion object {
        /** A session with no request for this long closes (the answering side waits 30 s: [SyncLimits.idleMs]). */
        const val IDLE_MS = 3_000L

        /** How long a device not found yet is looked for (a phone's mDNS answer comes within a few seconds). */
        const val FIND_MS = 15_000L

        /** How long a forced try ("Sync now", a first sync) looks: a slow network's full answer can take 15 s or more. */
        const val FORCED_FIND_MS = 30_000L

        /**
         * Plugs [runner] into [link] (both apps): its requests go out through a [SyncLinkTransport], other devices'
         * requests come in to its `serve` after the account check ([gate], before any data in every session), and
         * the engine forgets a pairing as it goes ([SyncRounds.forgetUnpaired], from start). The transport.
         */
        fun plug(
            runner: com.prism.music.sync.SyncRunner,
            link: SyncNode,
            gate: SyncAccountGate,
            pairings: SyncPairings,
            scope: CoroutineScope,
            findMs: Long = FIND_MS,
            log: (String) -> Unit = {},
        ): SyncLinkTransport {
            val t = SyncLinkTransport(link, gate, scope, log = log, findMs = findMs, keyOf = pairings::keyFor)
            link.handler = SyncRounds.handler(runner::serve, gate)
            runner.transport = t
            SyncRounds.forgetUnpaired({ runner.engine() }, pairings, scope)
            return t
        }
    }
}
