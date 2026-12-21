package com.prism.music.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import com.prism.music.sync.control.SyncControl
import com.prism.music.sync.control.SyncCounts
import com.prism.music.sync.control.SyncPairings
import com.prism.music.sync.control.SyncPeer
import com.prism.music.sync.control.SyncState

/**
 * How the runner reaches another device: one request out, one answer back, sealed with the pairing's key on the way
 * (branch sync/transport builds it). The other side's transport hands the request to its own runner's [SyncRunner.serve]
 * and sends back what that returns.
 */
fun interface SyncTransport {
    /** Sends [bytes] to [peer] and returns its answer. Throws when the peer can't be reached or refuses. */
    suspend fun exchange(peer: SyncPeer, bytes: ByteArray): ByteArray

    /**
     * The listener asked for a sync with [peer] now ("Sync now", the first sync after a pairing): a wait after an earlier
     * failure ends, so it really goes. Nothing by default.
     */
    fun retryNow(peer: SyncPeer) {}

    /** How long until [peer] is tried again after a failure (0: now, or no wait kept). Nothing by default. */
    fun waitMs(peer: SyncPeer): Long = 0L
}

/**
 * One try in the background after a failed one ([enqueue]: the phone's one-time SyncWorker, which gets the network
 * while it runs, where a cached app's own tries can't): at most one per run of failures, set up again only after an
 * exchange finished, and never from a try made in the background itself ([inBackground]), so it can't go on by itself.
 */
class BackgroundRetry(private val enqueue: () -> Unit) {
    private val armed = java.util.concurrent.atomic.AtomicBoolean(false)

    /** A background try is running now: its failure sets up nothing. */
    @Volatile var inBackground: Boolean = false

    /**
     * A try failed with something still to send. A background try's failure sets up nothing, and arms, so the retries it
     * leaves behind in this run (after the worker has returned) set up nothing either until an exchange finishes (review
     * of round 4: in a process started for the worker, its own later retry queued the next one).
     */
    fun failed() {
        if (inBackground) { armed.set(true); return }
        if (armed.compareAndSet(false, true)) runCatching(enqueue)
    }

    /** An exchange finished: the next failure may set one up again. */
    fun succeeded() { armed.set(false) }
}

/**
 * Thrown by a [SyncTransport] that isn't trying [SyncPeer] now (a wait after a failure is running): not a new failure.
 * The runner shows nothing new for it: what it showed before stays.
 */
class SyncWaitException(message: String) : java.io.IOException(message)

/**
 * The devices this one has finished an exchange with: a device not among them is a new peer, and the first exchange with
 * it only adds ([Seeding]). Each is kept with the pairing it came through and when it last finished (Settings → Sync's
 * "Last synced"). Kept beside the sync store ([file], `<sync device>\t<pairing id>\t<ms>` a line), so a restore (which
 * empties the sync folder) meets everyone afresh; forgetting a pairing forgets its devices too.
 */
class MetPeers(private val file: java.io.File? = null) {
    private class Met(val peer: String, val at: Long)

    private val met = LinkedHashMap<String, Met>().apply {
        runCatching { file?.takeIf { it.isFile }?.readLines().orEmpty() }.getOrDefault(emptyList()).forEach { line ->
            val parts = line.split('\t')
            val device = parts[0].trim()
            if (device.isNotEmpty()) put(device, Met(parts.getOrNull(1).orEmpty(), parts.getOrNull(2)?.toLongOrNull() ?: 0L))
        }
    }

    operator fun contains(device: String) = synchronized(met) { device in met }

    /** A finished exchange with [device] (its sync id), reached through the pairing [peer], at [at]. */
    fun add(device: String, peer: String = "", at: Long = 0L) {
        if (device.isBlank() || device.length > SyncStore.MAX_DEVICE) return
        synchronized(met) { met[device] = Met(peer.take(SyncStore.MAX_DEVICE).filter { it != '\t' && it != '\n' }, at) }
        save()
    }

    /** When an exchange through the pairing [peer] last finished, or null for never. */
    fun lastSynced(peer: String): Long? = synchronized(met) { met.values.filter { it.peer == peer && it.at > 0 }.maxOfOrNull { it.at } }

    /** Forgets every device met (the sync store was emptied: a new identity meets everyone afresh). */
    fun clear() {
        synchronized(met) { met.clear() }
        file?.delete()
    }

    /** Forgets every device met through the pairing [peer]: pairing again later starts with a first exchange again. */
    fun forget(peer: String) {
        if (peer.isEmpty()) return
        val gone = synchronized(met) { met.entries.removeIf { it.value.peer == peer } }
        if (gone) save()
    }

    private fun save() {
        val f = file ?: return
        val text = synchronized(met) { met.entries.joinToString("\n") { (d, m) -> "$d\t${m.peer}\t${m.at}" } }
        runCatching {
            f.parentFile?.mkdirs()
            val tmp = java.io.File(f.path + ".tmp")
            tmp.writeText(text)
            java.nio.file.Files.move(tmp.toPath(), f.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
        }
    }
}

/** Why a sync didn't finish (the screen words it from this; [SyncStatus.Failed.words] is the plain English for logs). */
enum class SyncFailure {
    /** The other device didn't answer (not on the same network, asleep, Prism closed). */
    UNREACHABLE,
    /** The other device doesn't take this one as paired. */
    NOT_PAIRED,
    /** The other device runs a newer Prism whose sync this one can't read. */
    NEWER_PRISM,
    /** The other device has an older Prism that can't read this one's format: update Prism over there. */
    OLDER_PRISM,
    /** This device's sync data can't be read (from a newer Prism, or damaged). */
    DATA,
    /** Anything else (an answer that didn't read, a store that refused a change). */
    OTHER,
    /**
     * The exchange finished, but some of what came in can't be saved in the app yet (a kind keeps failing: the engine's
     * quarantine). It stays waiting and is tried again; [SyncStatus.Failed.kinds] says which.
     */
    STUCK,
    /**
     * More than half of a kind's items (10 or more) went at once here: far more likely a file that didn't read than the
     * listener's doing, so that kind isn't scanned (nothing goes to the other devices) until "Sync now" says it's meant.
     */
    MASS,
    /** Out of time with pages landed: the next exchange carries on from where this one stopped. */
    TIMEOUT,
    /** The sync store is at its size cap (the phone's 32 MB): what doesn't fit waits. */
    FULL,
    /**
     * Some changes came from a newer Prism and are too big for this build: kept and passed on to the other devices, but
     * not shown here until Prism is updated.
     */
    NEWER_ITEMS,
    /** Some of this device's own items are over this build's sync limits (a value over 1 MB): they stay here only. */
    TOO_BIG,
    /**
     * The two devices are still making sure they're signed in to the same YouTube account (an account id not known yet):
     * nothing was sent; sync starts once it's known.
     */
    ACCOUNT_PENDING,
}

/** What the runner is doing, for the first-sync screen and Settings → Sync. */
sealed interface SyncStatus {
    data object Idle : SyncStatus

    data class Syncing(val peer: SyncPeer) : SyncStatus

    /**
     * Finished with [peer]: [received] counts the other device's changes that won here, by kind ([SyncKinds] names, e.g.
     * `playlist`, `play`); [sent] how many changes went to it.
     */
    data class Done(val peer: SyncPeer, val received: Map<String, Int>, val sent: Int, val at: Long) : SyncStatus {
        val receivedTotal: Int get() = received.values.sum()
    }

    /** [kinds]: for [SyncFailure.STUCK], the kinds whose changes wait ([SyncKinds] names). */
    data class Failed(val peer: SyncPeer?, val reason: SyncFailure, val words: String, val kinds: List<String> = emptyList()) : SyncStatus
}

/**
 * One request of the exchange: round 1 carries [hello], round 2 carries [batch]. [yields]: the sender is the device
 * being set up, so in a first exchange the answerer's Looks and settings win ([LookSide]). [page]: 0 for an exchange's
 * first hello (the answerer scans first), then 1, 2, … for the hellos asking for further pages.
 */
@Serializable
data class SyncRequest(val device: String, val hello: SyncHello? = null, val batch: SyncBatch? = null, val yields: Boolean = false, val page: Int = 0)

/** The answer: to round 1 the answerer's [batch] and its own [hello]; to round 2 nothing. [error] when it refused. */
@Serializable
data class SyncReply(val batch: SyncBatch? = null, val hello: SyncHello? = null, val error: String? = null, val yields: Boolean = false)

/**
 * One device's sync: it opens the sync store, holds the [SyncEngine] with the app's [kinds], and decides when to sync.
 * It is the platforms' [SyncControl] (Settings → Sync and the setup after a pairing use it): its peers are the sync
 * pairings it's given ([pairings]); [state] is the plain summary of [status].
 *
 * **The exchange** (api.md's four steps, over two request/answer rounds of [transport]):
 * 1. This device scans, then sends its hello. The other scans and answers with what this one is missing, plus its own hello.
 * 2. This device applies that, then sends what the other is missing. The other applies it and answers with nothing.
 *
 * **When** (the platform calls these):
 * - [changed] after a local edit: a scan and, if it found something, an exchange with each peer, [debounceMs] later
 *   (about 5 s; edits in a row wait for the last one).
 * - [syncAll] on the platform's moments: the phone on opening or coming back on Wi-Fi and every hour in the background;
 *   the desktop on start and every few minutes while it runs.
 * - [firstSync] right after the QR pairing: one exchange with that peer at once, its progress in [status] and [state].
 * - [syncNow] from Settings → Sync: [syncAll] at once, Wi-Fi or not.
 * - [serve] when another device's request comes in (the transport calls it).
 *
 * Nothing runs while [pairedPeers] is empty (no scan, no exchange), and an exchange only when [mayExchange] says so (the
 * phone: on Wi-Fi). Only one exchange this device starts runs at a time; answering another device's request doesn't wait
 * for it (both devices may start one at the same moment), and the engine keeps both apart.
 */
class SyncRunner(
    private val storage: SyncStorage,
    private val kinds: List<DataKind>,
    /** The devices paired for sync (the setup marks them; the transport finds their keys here too). */
    private val pairings: SyncPairings,
    private val scope: CoroutineScope,
    /** Null until a transport is plugged in: then the runner scans but sends nothing. */
    @Volatile var transport: SyncTransport? = null,
    /** Whether an exchange may start now (the phone: on Wi-Fi). [firstSync] doesn't ask. */
    private val mayExchange: () -> Boolean = { true },
    private val debounceMs: Long = DEBOUNCE_MS,
    /** Run once, after the store first opens on this run (seeding plays the store doesn't hold yet). */
    private val prepare: (SyncEngine) -> Unit = {},
    /** The devices met before ([MetPeers]; the platforms keep it in the sync folder). */
    private val met: MetPeers = MetPeers(),
    /**
     * This device is the one being set up when it pairs (the desktop: its first sign-in comes from the phone), so in
     * the first exchange of [firstSync] the other device's Looks and settings win where both have one.
     */
    private val firstSyncYields: Boolean = false,
    /** The listener's words for a failure, in the app's language ([SyncState.Failed.reason]); English by default. */
    private val reasonWords: (SyncStatus.Failed) -> String = { it.words },
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    /** Changes a page carries at most (tests make it small to see the paging). */
    private val pageChanges: Int = SyncStore.PAGE_CHANGES,
    /**
     * The sync store's limits: [SyncLimits.PHONE] on the phone (32 MB), [SyncLimits.DESKTOP] on the desktop (128 MB).
     */
    private val limits: SyncLimits = SyncLimits(),
    /**
     * "Keep look and settings the same" (plan D3): while it's off, [gatedKinds] aren't registered with the engine, so
     * what comes in for them waits in the store (never counted as delivered) and nothing of theirs is scanned. Turned
     * back on, what other devices sent meanwhile goes into the app first, then the usual scan.
     */
    private val gate: () -> Boolean = { true },
    private val gatedKinds: Set<String> = setOf(SyncKinds.SETTING, SyncKinds.LOOK),
    /**
     * Likes travel only while this device is signed out of YouTube (signed in, they are the account's): while this is
     * off, [SyncKinds.LIKE] isn't registered, the way [gate] leaves its kinds out, so this device neither sends its
     * likes nor takes others'; theirs wait in the store, quietly (never held, stuck or counted). Back on (signed out
     * again, this run or a later one), every like the store holds that's missing here goes into the app first, so the
     * scan after it never reads one as unliked (a sign-in's account pull drops the likes that aren't the account's).
     */
    private val likesGate: () -> Boolean = { true },
    /** One exchange's time limit, one request's, and the pause before an exchange out of time carries on (tests shorten them). */
    private val exchangeTimeoutMs: Long = EXCHANGE_TIMEOUT_MS,
    private val requestTimeoutMs: Long = REQUEST_TIMEOUT_MS,
    private val carryOnMs: Long = CARRY_ON_MS,
    /** The phone: one background try after a failed one with something still to send ([BackgroundRetry]). */
    private val backgroundRetry: BackgroundRetry? = null,
) : SyncControl {
    private val _status = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    /** What the runner is doing, in detail (counts by kind, the failure's kind). */
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _state = MutableStateFlow<SyncState>(SyncState.Idle)
    override val state: StateFlow<SyncState> = _state.asStateFlow()

    override val pairedPeers: StateFlow<List<SyncPeer>> get() = pairings.peers

    /** Whether an exchange that runs out of time now carries on by itself ([MAX_CARRY_ON] times at most). */
    @Volatile private var carryingOn = false

    /** Whether the last exchange wasn't tried at all ([SyncWaitException]). */
    @Volatile private var waited = false

    /** Whether the exchange running now is a first sync ([SyncState]'s `first`). */
    @Volatile private var firstNow = false

    private fun show(s: SyncStatus) {
        _status.value = s
        _state.value = when (s) {
            SyncStatus.Idle -> SyncState.Idle
            is SyncStatus.Syncing -> SyncState.Syncing(s.peer, firstNow)
            is SyncStatus.Done -> SyncState.Done(s.peer, countsOf(s.received), firstNow, s.at)
            // Out of time with more to come: still syncing, never "didn't answer".
            is SyncStatus.Failed -> if (s.reason == SyncFailure.TIMEOUT && carryingOn) SyncState.Syncing(s.peer, firstNow)
                else SyncState.Failed(s.peer, runCatching { reasonWords(s) }.getOrElse { s.words }, firstNow)
        }
    }

    private val outgoing = Mutex()
    /** Guards opening the store and building the engine (may take a while: the first open seeds every play). */
    private val openLock = Any()
    /** Guards the debounce alone, so [changed] never waits for an open. */
    private val pendingLock = Any()
    private var pending: Job? = null
    @Volatile private var delaying = false
    @Volatile private var wantScan = false
    @Volatile private var store: SyncStore? = null
    @Volatile private var built: SyncEngine? = null
    @Volatile private var builtGate = true
    @Volatile private var builtLikes = true
    /** What [likesGate] said when the engine was built ([builtLikes] stays false while the store's likes can't go in). */
    @Volatile private var builtLikesWanted = true
    /** [likesOff] since the engine was built: the next [engine] call builds it again. */
    @Volatile private var likesStale = false
    /** The exchange count ([exchanges]) at which taking the likes in last failed: tried again only in a later exchange. */
    @Volatile private var likesFailedAt = -1
    /** Exchanges started (this device's and others'), for [likesFailedAt]. */
    private val exchanges = java.util.concurrent.atomic.AtomicInteger()
    /** The kinds the engine has now ([kinds] less the gated ones that are off): what a first exchange's seeding uses. */
    @Volatile private var activeKinds: List<DataKind> = kinds
    @Volatile private var openFailed: Throwable? = null
    private var prepared = false
    /** Per pairing: how much the store held ([version]) when the last exchange with it finished. */
    private val sentVersion = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun gateOn() = runCatching(gate).getOrDefault(false)
    private fun likesOn() = runCatching(likesGate).getOrDefault(false)

    /**
     * Likes are off from now on (this device signed in, or is about to read the account's likes): kept beside the store
     * at once, before anything here drops a like (an account pull drops the likes that aren't the account's), and the
     * engine is built again at its next use. So when likes come back on, the store's likes go back in first and none is
     * sent as an unlike, even if no exchange ran while signed in.
     */
    fun likesOff() {
        runCatching { storage.setFlag(LIKES_OFF, true) }.onFailure { log("sync: keeping likes off failed: $it") }
        likesStale = true
    }

    /**
     * Kinds a first exchange's seeding leaves alone, as the engine does: likes while they're off (a signed-in device
     * neither takes others' likes nor stamps its own old ones again).
     */
    private fun offKinds(): Set<String> = if (builtLikes) emptySet() else setOf(SyncKinds.LIKE)

    /** Whether the engine built is still right for [on] and [likes]. */
    private fun fresh(on: Boolean, likes: Boolean) = !likesStale && builtGate == on && builtLikesWanted == likes &&
        (builtLikes == likes || likesFailedAt == exchanges.get())

    /**
     * The engine, opened on first use; null when the store can't be read (then nothing syncs this run). Rebuilt when
     * [gate] changes, with [gatedKinds] registered only while it's on. Call it off the main thread: the first call opens
     * the store and seeds the plays ([prepare]).
     */
    fun engine(): SyncEngine? {
        val on = gateOn()
        val likes = likesOn()
        built?.let { if (fresh(on, likes)) return it }
        synchronized(openLock) {
            built?.let { if (fresh(on, likes)) return it }
            if (openFailed != null) return null
            val s = store ?: runCatching { SyncStore.open(storage, limits = limits) }
                .onFailure { e -> openFailed = e; log("sync: the store can't be opened: $e"); show(SyncStatus.Failed(null, SyncFailure.DATA, words(SyncFailure.DATA))) }
                .getOrNull()?.also { store = it } ?: return null
            val turnedOn = built != null && !builtGate && on
            likesStale = false
            // Read again under the lock, after clearing the stale mark: a sign-in since the read above counts (review of
            // af8a74a7: one that came between them was lost, and the flag was cleared).
            val likesIn = likesOn()
            // Back on, the likes the store holds go in first; until they could, the kind stays off.
            val likesNow = likesTurned(s, likesIn)
            val active = kinds.filterNot { (!on && it.name in gatedKinds) || (!likesNow && it.name == SyncKinds.LIKE) }
            val e = SyncEngine(s, active.map { k -> when (k) { is RegisterKind -> Guarded(k, s); is ListKind -> GuardedLists(k, s); else -> k } })
            if (turnedOn) runCatching { takeTheirs(s) }.onFailure { log("sync: taking Looks and settings in failed: $it") }
            activeKinds = active
            built = e
            builtGate = on
            builtLikes = likesNow
            builtLikesWanted = likesIn
            if (!prepared) {
                prepared = true
                runCatching { prepare(e) }.onFailure { log("sync: preparing failed: $it") }
            }
            return e
        }
    }

    /**
     * [likesGate] is now [on]: off, that's kept beside the store (a later start still knows); back on after being off,
     * every like the store holds that's missing in the app goes into it before any scan ([likesGate]). Whether the like
     * kind is registered now: false while off, and while what the store holds couldn't go in yet.
     */
    private fun likesTurned(s: SyncStore, on: Boolean): Boolean {
        val wasOff = runCatching { storage.flag(LIKES_OFF) }.getOrDefault(false)
        if (!on) { if (!wasOff) runCatching { storage.setFlag(LIKES_OFF, true) }; return false }
        if (!wasOff) return true
        // Failed already in this exchange: once per exchange, not at every use of the engine.
        if (likesFailedAt == exchanges.get()) return false
        val k = kinds.firstOrNull { it.name == SyncKinds.LIKE } as? RegisterKind
        val done = k == null || runCatching {
            val rows = k.rows() ?: emptyMap()
            val give = LinkedHashMap<String, String?>()
            for ((id, v) in s.live(k.name)) if (id !in rows) give[id] = v
            if (give.isNotEmpty()) k.applyIncoming(give)
        }.onFailure { log("sync: taking the likes in failed: $it") }.isSuccess
        // Signed in again while they went in (likesOff() since): likes stay off, and the flag stays set.
        if (done && (likesStale || !likesOn())) return false
        // Not taken in: the kind stays off for now (tried again at the next exchange), so nothing reads as unliked.
        if (done) { runCatching { storage.setFlag(LIKES_OFF, false) }; likesFailedAt = -1 } else likesFailedAt = exchanges.get()
        return done
    }

    /**
     * The switch was turned back on: what other devices sent for [gatedKinds] while it was off goes into the app first
     * (theirs, as a first sync takes them), so the scan after it never reads an item missing here as deleted.
     */
    private fun takeTheirs(s: SyncStore) {
        val mine = s.device.substringBefore('.')
        for (k in kinds) {
            if (k !is RegisterKind || k.name !in gatedKinds) continue
            val rows = k.rows() ?: continue
            val give = LinkedHashMap<String, String?>()
            for ((id, v) in s.live(k.name)) {
                val c = s.get(k.name, id) ?: continue
                if (c.stamp.device.substringBefore('.') == mine) continue
                val app = rows[id]
                if (app == null || !k.same(app, v)) give[id] = v
            }
            if (give.isNotEmpty()) k.applyIncoming(give)
        }
    }

    /**
     * Starts afresh (another library was put in place of this device's, as a restore does): waits for an exchange in
     * progress, drops the open store, runs [wipe] (the platform deletes its sync folder), and forgets the devices met.
     * The next use opens a new store: a new identity, and a first, add-only exchange with every device.
     */
    suspend fun reset(wipe: () -> Unit) {
        outgoing.withLock { appLock.withLock { resetNow(wipe) } }
        show(SyncStatus.Idle)
    }

    /**
     * Another library put in place of this device's ([swap]), with sync paused around it: no exchange of this device's,
     * no other device's request ([serve]) and no scan runs from before [swap] until sync has started afresh ([reset]'s
     * steps, when [swap] returned non-null: it went through). So nothing reads the new library against the old store,
     * which would take what's missing in it as deleted and send that to the other devices. [swap]'s result.
     */
    suspend fun <T : Any> replacing(wipe: () -> Unit, swap: suspend () -> T?): T? {
        val done = outgoing.withLock {
            appLock.withLock {
                swap()?.also { resetNow(wipe) }
            }
        }
        if (done != null) show(SyncStatus.Idle)
        return done
    }

    private suspend fun resetNow(wipe: () -> Unit) = withContext(Dispatchers.IO) {
        synchronized(openLock) {
            built = null
            store = null
            // A first exchange half answered from the old store never settles into the new one.
            synchronized(serving) { serving.clear() }
            synchronized(servedCounts) { servedCounts.clear() }
            firstPending.clear()
            openFailed = null
            prepared = false
            sentVersion.clear()
            appHeld.clear()
            met.clear()
            wipe()
        }
    }

    /**
     * Held while the app's stores and the engine are read into each other outside this device's own exchanges (a scan,
     * another device's request): [replacing] takes it (after [outgoing]) so none runs across a library swap.
     */
    private val appLock = Mutex()

    /**
     * Something of this device's waits ([SyncFailure.FULL]: a play that didn't fit the store): the state says so in plain
     * words, and keeps saying so after each exchange until [release].
     */
    fun held(reason: SyncFailure) {
        appHeld += reason
        show(SyncStatus.Failed(null, reason, words(reason)))
    }

    /** What [held] said is settled (the waiting plays went into the store). */
    fun release(reason: SyncFailure) {
        appHeld -= reason
    }

    private val appHeld: MutableSet<SyncFailure> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** This device's id in the sync (made when the store is first opened). */
    val deviceId: String? get() = engine()?.store?.device

    /** How much the store holds, all devices' changes counted: it grows with every change made here or taken in. */
    private fun version(e: SyncEngine): Long = e.store.seen().values.sum()

    /**
     * Something changed here: an exchange [debounceMs] after the last call, if the store then holds anything a peer
     * hasn't had. [scan]: the app's stores are read first (a play writes its own change and needs none). Returns at once.
     */
    fun changed(scan: Boolean = true) {
        if (pairedPeers.value.isEmpty()) return
        synchronized(pendingLock) {
            if (scan) wantScan = true
            if (delaying) pending?.cancel()
            delaying = true
            pending = scope.launch {
                delay(debounceMs)
                val scanNow = synchronized(pendingLock) { delaying = false; wantScan.also { wantScan = false } }
                syncAll(onlyIfChanged = true, scan = scanNow)
            }
        }
    }

    /**
     * Scans (with [scan]), then exchanges with every paired peer (each in turn). With [onlyIfChanged], only with a peer
     * the store holds something new for since their last exchange. Nothing when no peer is paired, or [mayExchange] says
     * no (the scan still runs then, so the change is stamped when it was made). Returns how many peers were synced.
     */
    suspend fun syncAll(onlyIfChanged: Boolean = false, force: Boolean = false, scan: Boolean = true): Int {
        val peers = pairedPeers.value
        if (peers.isEmpty()) return 0
        if (withContext(Dispatchers.IO) { engine() } == null) return 0
        if (scan) appLock.withLock { withContext(Dispatchers.IO) { engine()?.let { scanNow(it, mass = force) } } }
        if (transport == null || (!force && !mayExchange())) return 0
        // "Sync now": a wait after a failure doesn't hold it back.
        if (force) peers.forEach { p -> runCatching { transport?.retryNow(p) } }
        var done = 0
        for (p in peers) {
            val engine = withContext(Dispatchers.IO) { engine() } ?: return done
            val firstOpen = firstPending[p.id]
            if (onlyIfChanged && firstOpen == null && sentVersion[p.id] == version(engine)) continue
            // A first sync that hasn't finished yet stays a first sync (its progress, its Looks side) until one does.
            if (exchangeWith(p, scanFirst = false, yields = firstOpen ?: false, first = firstOpen != null)) done++
        }
        return done
    }

    /**
     * The first sync with [peer], right after the QR pairing: an exchange at once (Wi-Fi or not), its progress in [status].
     * Like every first exchange with a new peer it only adds ([Seeding]). With [takeTheirs] (the device being set up: the
     * computer whose first sign-in the phone scanned), the other device's Looks and settings win where both have one.
     * True when it finished.
     */
    suspend fun runFirstSync(peer: SyncPeer, takeTheirs: Boolean = firstSyncYields): Boolean {
        // A pairing (again): a wait left from before it doesn't hold its first sync back.
        runCatching { transport?.retryNow(peer) }
        firstPending[peer.id] = takeTheirs
        return exchangeWith(peer, scanFirst = true, yields = takeTheirs, first = true)
    }

    /** First syncs asked for ([runFirstSync]) and not finished yet: each pairing's `takeTheirs`. Memory only. */
    private val firstPending = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** [SyncControl.firstSync]: [runFirstSync] in the background; [state] follows it. */
    override fun firstSync(peer: SyncPeer) {
        scope.launch { runFirstSync(peer) }
    }

    /** [SyncControl.syncNow]: a scan and an exchange with every paired device, at once and Wi-Fi or not. */
    override fun syncNow() {
        scope.launch { syncAll(force = true) }
    }

    /** [SyncControl.forget]: the pairing goes; a later pairing with the same device starts with a first exchange again. */
    override fun forget(peer: SyncPeer) {
        val key = peerKey(peer.id)
        met.forget(peer.id)
        sentVersion.remove(peer.id)
        firstPending.remove(peer.id)
        retries.remove(peer.id)?.cancel()
        pairings.forget(peer.id)
        if (key != null) scope.launch(Dispatchers.IO) { runCatching { engine()?.store?.forgetPeer(key) } }
    }

    override fun lastSynced(peer: SyncPeer): Long? = met.lastSynced(peer.id)

    /**
     * An exchange with [peer] (a scan first if [scanFirst]); true when it finished. Its progress goes to [status].
     * [retry]: this is the one try after a wait ([retryWhenTheWaitEnds]); when it fails too, no further try is set up.
     */
    suspend fun exchangeWith(peer: SyncPeer, scanFirst: Boolean = true, yields: Boolean = false, first: Boolean = false, round: Int = 0, retry: Boolean = false): Boolean {
        if (withContext(Dispatchers.IO) { engine() } == null) return false
        if (scanFirst) appLock.withLock { withContext(Dispatchers.IO) { engine()?.let { scanNow(it) } } }
        val counts = HashMap<String, Int>()
        return outgoing.withLock {
            firstNow = first
            carryingOn = round < MAX_CARRY_ON
            val sent = exchange(peer, counts, yields) ?: run {
                // Not tried now, or not reached: one try again once the transport's wait is over (when something is
                // still to send then), so a change made while the other device was away goes when it's back. Only once:
                // a failed retry sets up nothing more (review of round 3: it went on every 30 s to 30 min while away).
                if (!retry) retryWhenTheWaitEnds(peer)
                // Not tried now (a wait after a failure): nothing new to show, and nothing carries on by itself.
                if (waited) return@withLock false
                // A try that failed with something still to send: once, a try in the background (the phone).
                backgroundRetry?.let { b -> if (unsent(peer)) b.failed() }
                // Out of time with pages landed: still syncing, and the next exchange goes on from there by itself.
                val f = _status.value as? SyncStatus.Failed
                if (f?.reason == SyncFailure.TIMEOUT && round < MAX_CARRY_ON) {
                    show(SyncStatus.Syncing(peer))
                    scope.launch { delay(carryOnMs); exchangeWith(peer, scanFirst = false, yields = yields, first = first, round = round + 1, retry = retry) }
                }
                return@withLock false
            }
            val engine = withContext(Dispatchers.IO) { engine() } ?: return@withLock false
            sentVersion[peer.id] = version(engine)
            firstPending.remove(peer.id)
            backgroundRetry?.succeeded()
            val items = engine.heldItems()
            val held = items.values.mapNotNullTo(HashSet(appHeld)) { heldFor(it.reason) }
            // Items held for a reason of their own (the store full, a newer Prism's, too big) say so; the rest are stuck.
            val stuck = engine.quarantined().filter { q -> items.any { (k, h) -> k.kind == q.kind && heldFor(h.reason) == null } }
            val mass = massHeld.toList()
            // A scan held back (half a kind gone at once) stays on screen until "Sync now" settles it.
            if (mass.isNotEmpty()) show(SyncStatus.Failed(null, SyncFailure.MASS, words(SyncFailure.MASS, mass), mass))
            else if (SyncFailure.FULL in held) show(SyncStatus.Failed(null, SyncFailure.FULL, words(SyncFailure.FULL)))
            else if (stuck.isEmpty() && SyncFailure.NEWER_ITEMS in held) show(SyncStatus.Failed(peer, SyncFailure.NEWER_ITEMS, words(SyncFailure.NEWER_ITEMS)))
            else if (stuck.isEmpty() && SyncFailure.TOO_BIG in held) show(SyncStatus.Failed(peer, SyncFailure.TOO_BIG, words(SyncFailure.TOO_BIG)))
            else if (stuck.isEmpty()) show(SyncStatus.Done(peer, counts, sent, now()))
            else {
                stuck.forEach { log("sync: ${it.kind} waits (${it.waiting} changes, ${it.failures} tries): ${it.error}") }
                val names = stuck.map { it.kind }
                show(SyncStatus.Failed(peer, SyncFailure.STUCK, words(SyncFailure.STUCK, names), names))
            }
            true
        }
    }

    /** The one try waiting for each pairing's wait to end ([retryWhenTheWaitEnds]). */
    private val retries = java.util.concurrent.ConcurrentHashMap<String, Job>()

    /**
     * One exchange with [peer] once the transport's wait after a failure is over ([SyncTransport.waitMs]), if by then
     * the store holds something [peer] hasn't had (or its first sync hasn't finished) and [mayExchange] says yes. A new
     * call replaces the one waiting; nothing when no wait is kept.
     */
    private fun retryWhenTheWaitEnds(peer: SyncPeer) {
        val ms = runCatching { transport?.waitMs(peer) }.getOrNull() ?: 0L
        if (ms <= 0L) return
        lateinit var job: Job
        job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            delay(ms + RETRY_SLACK_MS)
            retries.remove(peer.id, job)
            if (pairedPeers.value.none { it.id == peer.id } || !runCatching(mayExchange).getOrDefault(false)) return@launch
            val engine = withContext(Dispatchers.IO) { engine() } ?: return@launch
            val firstOpen = firstPending[peer.id]
            if (firstOpen == null && sentVersion[peer.id] == version(engine)) return@launch
            exchangeWith(peer, scanFirst = false, yields = firstOpen ?: false, first = firstOpen != null, retry = true)
        }
        retries.put(peer.id, job)?.cancel()
        job.start()
    }

    /** Whether the store holds something [peer] hasn't had, or its first sync hasn't finished. */
    private suspend fun unsent(peer: SyncPeer): Boolean {
        if (firstPending.containsKey(peer.id)) return true
        val engine = withContext(Dispatchers.IO) { engine() } ?: return false
        return sentVersion[peer.id] != version(engine)
    }

    /** What the exchanges other devices ran with this one brought in so far, by pairing ([serve]). */
    private val servedCounts = HashMap<String, HashMap<String, Int>>()

    /**
     * An exchange [from] started finished here ([serve]): this device's status says so too, unless an exchange of its
     * own runs now or the status says something that exchange doesn't settle (a store full, a scan held back...). So
     * "didn't answer" from an earlier try of this device's goes once the other device has synced with it.
     */
    private fun servedDone(from: SyncPeer, received: Map<String, Int>, first: Boolean) {
        if (!outgoing.tryLock()) return
        try {
            val shown = _status.value
            val replace = when (shown) {
                SyncStatus.Idle, is SyncStatus.Done -> true
                is SyncStatus.Failed -> shown.reason in SETTLED_BY_AN_EXCHANGE && (shown.peer == null || shown.peer.id == from.id)
                else -> false
            }
            if (first) firstPending.remove(from.id)
            backgroundRetry?.succeeded()
            if (!replace) return
            firstNow = first
            show(SyncStatus.Done(pairedPeers.value.firstOrNull { it.id == from.id } ?: from, received, 0, now()))
        } finally {
            outgoing.unlock()
        }
    }

    /**
     * The two rounds with [peer], page by page ([SyncBatch.more]); how many changes were sent, or null when it failed
     * ([status] says why). A first exchange with a new device is seeded page by page ([Seeding.prepare]) and its lists
     * settled once every page is in.
     */
    private suspend fun exchange(peer: SyncPeer, counts: MutableMap<String, Int>, yields: Boolean = false): Int? {
        exchanges.incrementAndGet()
        val engine = withContext(Dispatchers.IO) { engine() } ?: return null
        val t = transport ?: return fail(peer, SyncFailure.UNREACHABLE, null)
        val key = peerKey(peer.id) ?: return fail(peer, SyncFailure.NOT_PAIRED, null)
        waited = false
        val before = _status.value
        show(SyncStatus.Syncing(peer))
        var landed = 0
        return try {
            withTimeout(exchangeTimeoutMs) {
                suspend fun ask(r: SyncRequest): SyncReply = withTimeout(requestTimeoutMs) { decodeReply(t.exchange(peer, encode(r))) }
                // Round 1: the other device's pages, each answering a fresh hello of this one.
                var reply = ask(SyncRequest(engine.store.device, hello = engine.hello(key), yields = yields))
                reply.error?.let { return@withTimeout fail(peer, failureOf(it), null) }
                var theirHello = reply.hello ?: return@withTimeout fail(peer, SyncFailure.OTHER, null)
                if (theirHello.protocol > SyncHello.PROTOCOL) return@withTimeout fail(peer, SyncFailure.NEWER_PRISM, null)
                if (theirHello.protocol < SyncHello.PROTOCOL) return@withTimeout fail(peer, SyncFailure.OLDER_PRISM, null)
                val seeding = isNew(engine, theirHello.device)
                // A first exchange: the device being set up takes the other's Looks and settings (D3), however it started.
                val iYield = yields || (seeding && firstSyncYields)
                val side = when { iYield -> LookSide.THEIRS; reply.yields -> LookSide.OURS; else -> LookSide.BY_STAMP }
                val settles = ArrayList<Seeding.Settle>()
                val theirs = ArrayList<Change>()
                var pages = 0
                while (true) {
                    val page = reply.batch ?: return@withTimeout fail(peer, SyncFailure.OTHER, null)
                    if (page.protocol > SyncHello.PROTOCOL) return@withTimeout fail(peer, SyncFailure.NEWER_PRISM, null)
                    if (page.protocol < SyncHello.PROTOCOL) return@withTimeout fail(peer, SyncFailure.OLDER_PRISM, null)
                    if (++pages > MAX_PAGES) return@withTimeout fail(peer, SyncFailure.OTHER, null)
                    val won = withContext(Dispatchers.IO) {
                        if (seeding) {
                            val seeded = Seeding.prepare(engine.store, activeKinds, page, side, off = offKinds())
                            seeded.taken.forEach { (k, n) -> counts[k] = (counts[k] ?: 0) + n }
                            settles += seeded.settle
                            theirs += page.changes.filter { isListChange(it.kind) }
                        }
                        engine.receive(page, key)
                    }
                    landed++
                    won.groupingBy { kindOf(it.kind) }.eachCount().forEach { (k, n) -> counts[k] = (counts[k] ?: 0) + n }
                    if (!page.more) break
                    reply = ask(SyncRequest(engine.store.device, hello = engine.hello(key), yields = iYield, page = pages))
                    reply.error?.let { return@withTimeout fail(peer, failureOf(it), null) }
                    reply.hello?.let { theirHello = it }
                }
                if (settles.isNotEmpty()) withContext(Dispatchers.IO) { Seeding.settle(engine.store, activeKinds, settles, theirs) }
                // Round 2: this device's pages, each answering the other's latest hello.
                var sent = 0
                pages = 0
                var answering = theirHello
                while (true) {
                    val mine = withContext(Dispatchers.IO) { engine.answer(answering, key, maxChanges = pageChanges) }
                    val r = ask(SyncRequest(engine.store.device, batch = mine, yields = iYield))
                    r.error?.let { return@withTimeout fail(peer, failureOf(it), null) }
                    landed++
                    sent += mine.changes.size
                    if (!mine.more) break
                    if (++pages > MAX_PAGES) return@withTimeout fail(peer, SyncFailure.OTHER, null)
                    answering = r.hello ?: return@withTimeout fail(peer, SyncFailure.OTHER, null)
                }
                met.add(theirHello.device, peer.id, now())
                sent
            }
        } catch (e: CancellationException) {
            // Out of time: with pages landed, the next exchange carries on from there ("Still syncing"), else no answer.
            if (e is kotlinx.coroutines.TimeoutCancellationException) fail(peer, if (landed > 0) SyncFailure.TIMEOUT else SyncFailure.UNREACHABLE, e) else throw e
        } catch (e: SyncWaitException) {
            // The transport isn't trying this device now (a wait after a failure): what showed before stays.
            waited = true
            show(before)
            null
        } catch (e: java.io.IOException) {
            fail(peer, if (landed > 0) SyncFailure.TIMEOUT else SyncFailure.UNREACHABLE, e)
        } catch (e: SyncRefusedException) {
            fail(peer, refusal(e), e)
        } catch (e: SyncStoreFullException) {
            fail(peer, SyncFailure.FULL, e)
        } catch (e: Exception) {
            fail(peer, SyncFailure.OTHER, e)
        }
    }

    /** A first exchange being answered here, page by page: what settles once its last page is in. */
    private class Serving(val settles: MutableList<Seeding.Settle> = ArrayList(), val theirs: MutableList<Change> = ArrayList(), var kept: Int = 0)
    private val serving = HashMap<String, Serving>()

    /** First exchanges being answered now, half done (tests). */
    internal fun servingCount(): Int = synchronized(serving) { serving.size }

    /**
     * Another device's request (the transport hands it in after checking the seal): a hello gets this device's next page
     * and its own hello (after a scan, so the answer holds the newest edits); a page is applied, and answered with a
     * fresh hello while more pages follow. [from] must be paired.
     */
    suspend fun serve(from: SyncPeer, request: ByteArray): ByteArray = appLock.withLock { serveNow(from, request) }

    private suspend fun serveNow(from: SyncPeer, request: ByteArray): ByteArray {
        if (pairedPeers.value.none { it.id == from.id }) return encode(SyncReply(error = ERR_NOT_PAIRED))
        val key = peerKey(from.id) ?: return encode(SyncReply(error = ERR_NOT_PAIRED))
        val engine = withContext(Dispatchers.IO) { engine() } ?: return encode(SyncReply(error = ERR_DATA))
        val req = runCatching { json.decodeFromString(SyncRequest.serializer(), request.decodeToString()) }.getOrNull()
            ?: return encode(SyncReply(error = ERR_BAD))
        return withContext(Dispatchers.IO) {
            try {
                when {
                    req.hello != null -> {
                        if (req.hello.protocol > SyncHello.PROTOCOL) return@withContext encode(SyncReply(error = ERR_NEWER))
                        if (req.hello.protocol < SyncHello.PROTOCOL) return@withContext encode(SyncReply(error = ERR_OLDER))
                        // A scan for the exchange's first page only; its further pages follow at once.
                        if (req.page == 0) scanNow(engine)
                        val first = firstSyncYields && isNew(engine, req.device)
                        encode(SyncReply(batch = engine.answer(req.hello, key, maxChanges = pageChanges), hello = engine.hello(key), yields = first))
                    }
                    req.batch != null -> {
                        if (req.batch.protocol > SyncHello.PROTOCOL) return@withContext encode(SyncReply(error = ERR_NEWER))
                        if (req.batch.protocol < SyncHello.PROTOCOL) return@withContext encode(SyncReply(error = ERR_OLDER))
                        // A first exchange only adds: what was kept here goes back to the other device in a moment.
                        val first = isNew(engine, req.device)
                        val sv = if (!first) null else synchronized(serving) { serving.getOrPut(from.id) { Serving() } }
                        val got = synchronized(servedCounts) { servedCounts.getOrPut(from.id) { HashMap() } }
                        if (sv != null) {
                            val seeded = Seeding.prepare(engine.store, activeKinds, req.batch, when { firstSyncYields -> LookSide.THEIRS; req.yields -> LookSide.OURS; else -> LookSide.BY_STAMP }, off = offKinds())
                            sv.kept += seeded.keptBack
                            sv.settles += seeded.settle
                            sv.theirs += req.batch.changes.filter { isListChange(it.kind) }
                            synchronized(servedCounts) { seeded.taken.forEach { (k, n) -> got[k] = (got[k] ?: 0) + n } }
                        }
                        val won = engine.receive(req.batch, key)
                        synchronized(servedCounts) { won.groupingBy { kindOf(it.kind) }.eachCount().forEach { (k, n) -> got[k] = (got[k] ?: 0) + n } }
                        if (req.batch.more) return@withContext encode(SyncReply(hello = engine.hello(key)))
                        synchronized(serving) { serving.remove(from.id) }
                        synchronized(servedCounts) { servedCounts.remove(from.id) }
                        val settled = if (sv == null) 0 else Seeding.settle(engine.store, activeKinds, sv.settles, sv.theirs)
                        met.add(req.device, from.id, now())
                        servedDone(from, got, first)
                        if ((sv?.kept ?: 0) + settled > 0) scope.launch { delay(debounceMs); syncAll() }
                        encode(SyncReply())
                    }
                    else -> encode(SyncReply(error = ERR_BAD))
                }
            } catch (e: Exception) {
                log("sync: a request from ${from.id} failed: $e")
                synchronized(serving) { serving.remove(from.id) }
                synchronized(servedCounts) { servedCounts.remove(from.id) }
                encode(SyncReply(error = errorFor(e)))
            }
        }
    }

    private val listKinds: Set<String> = kinds.filterIsInstance<ListKind>().map { it.name }.toSet()

    /** A list's entry, value or order change (kept through a first exchange to settle its order). */
    private fun isListChange(kind: String) = kind.substringBefore('#') in listKinds

    /**
     * Every page this device takes in goes through here, with the pairing it came through. [peerKey] is that pairing's
     * stable key ([SyncPairings.keyFor]), never the other device's sync id (which can change after a clone is found):
     * core round 3 adds it to [SyncEngine.receive], and this is the one call to pass it in.
     */

    /**
     * The pairing's stable identity for the store's per-peer records: a digest of its key ([SyncPairings.keyFor]), at
     * most 64 characters; null (the store then uses the batch's device id) only for a pairing without a key.
     */
    private fun peerKey(pairing: String): String? = pairings.keyFor(pairing)?.let(::peerKeyOf)

    /** Whether [device] is a new peer: this device has never finished an exchange with it ([MetPeers]). */
    private fun isNew(engine: SyncEngine, device: String) = device != engine.store.device && device !in met

    private fun fail(peer: SyncPeer?, reason: SyncFailure, e: Throwable?): Int? {
        e?.let { log("sync: with ${peer?.id}: $reason: $it") }
        show(SyncStatus.Failed(peer, reason, words(reason)))
        return null
    }

    /**
     * A kind whose rows come back empty while the sync store holds [MASS_EMPTY] or more of its items is skipped by that
     * scan: far more likely a file that didn't read than a listener who emptied it all at once, and a scan would turn it
     * into deletions on every other device. Emptying it by hand then syncs once some of it is back, or on the other side.
     */
    private inner class Guarded(private val inner: RegisterKind, private val store: SyncStore) : RegisterKind by inner {
        override fun rows(): Map<String, String>? {
            val rows = inner.rows() ?: return null
            if (allowMass) return rows
            // What another device sent that hasn't reached the app yet isn't gone: it's on its way in (the delivery reads
            // these rows too). Counted, a first sync's settings read as "14 of 14 gone at once" (A16 retest, 5c029aef).
            val coming = store.pendingIds(name)
            val held = store.live(name).keys - coming
            if (held.size >= MASS_EMPTY) {
                val gone = held.count { it !in rows }
                if (gone * 2 > held.size) {
                    log("sync: ${inner.name}: $gone of ${held.size} gone at once here: not scanned until Sync now")
                    massHeld += inner.name
                    return null
                }
            }
            return rows
        }
    }

    /**
     * [Guarded]'s rule for each list of a list kind (a playlist's songs, review S-3): a list that held [MASS_EMPTY] or
     * more members and comes back with more than half of them gone is left out of that scan (and delivery), so a short
     * read never sends its songs' removals everywhere at once. The kind's other lists sync as usual; "Sync now" lets
     * it through. Members on their way in (pending) aren't counted, as in [Guarded].
     */
    private inner class GuardedLists(private val inner: ListKind, private val store: SyncStore) : ListKind by inner {
        override fun lists(): Map<String, List<Member>>? {
            val lists = inner.lists() ?: return null
            if (allowMass) return lists
            val coming = store.pendingIds(name)
            var out: MutableMap<String, List<Member>>? = null
            for ((listId, members) in lists) {
                val held = OrderedLists.members(store, name, listId).mapTo(HashSet()) { it.id }
                    .apply { removeAll { "$listId/$it" in coming } }
                if (held.size < MASS_EMPTY) continue
                val here = members.mapTo(HashSet()) { it.id }
                val gone = held.count { it !in here }
                if (gone * 2 > held.size) {
                    log("sync: ${inner.name}: $gone of ${held.size} gone at once from one list here: not scanned until Sync now")
                    massHeld += inner.name
                    (out ?: LinkedHashMap(lists).also { out = it }).remove(listId)
                }
            }
            return out ?: lists
        }
    }

    /** Kinds whose last scan was held back by [Guarded]; "Sync now" ([allowMass]) lets such a scan through. */
    private val massHeld: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile private var allowMass = false

    /** A scan, held back as [Guarded] says; the listener's word ([mass], from "Sync now") lets a big removal through. */
    private fun scanNow(engine: SyncEngine, mass: Boolean = false) {
        massHeld.clear()
        allowMass = mass
        try {
            runCatching { engine.scan() }.onFailure { log("sync: scan failed: $it") }
        } finally {
            allowMass = false
        }
        if (massHeld.isNotEmpty()) massHeld.toList().let { k -> show(SyncStatus.Failed(null, SyncFailure.MASS, words(SyncFailure.MASS, k), k)) }
    }

    companion object {
        /** How many items a kind may hold before an empty read of it is taken as a failed read ([Guarded]). */
        const val MASS_EMPTY = 10

        /** About 5 s after an edit (plan-sync.md, "When it syncs"). */
        const val DEBOUNCE_MS = 5_000L

        /** The flag beside the store while likes are off ([likesGate]). */
        const val LIKES_OFF = "likes_off"
        /** The longest one exchange may take; past it, the next one carries on (each page lands whole). */
        const val EXCHANGE_TIMEOUT_MS = 15 * 60_000L
        /** A first sync that runs out of time goes on by itself this many times, this long apart. */
        const val MAX_CARRY_ON = 20
        const val CARRY_ON_MS = 2_000L
        /** A try again after a wait goes this long after the wait's end (so the transport's wait is surely over). */
        const val RETRY_SLACK_MS = 500L
        /**
         * Failures an exchange the other device ran with this one settles (it reached this one, its account check passed):
         * this device's status then says Done.
         */
        private val SETTLED_BY_AN_EXCHANGE = setOf(SyncFailure.UNREACHABLE, SyncFailure.TIMEOUT, SyncFailure.ACCOUNT_PENDING, SyncFailure.OTHER)
        /** The longest one request may wait for its answer. */
        const val REQUEST_TIMEOUT_MS = 60_000L

        const val ERR_NOT_PAIRED = "not-paired"
        /** The request is in a newer format than this device reads: the asker's Prism is the newer one. */
        const val ERR_NEWER = "newer"
        /** The request is in an older format than this device speaks: the asker's Prism is the older one. */
        const val ERR_OLDER = "older"
        const val ERR_DATA = "data"
        const val ERR_BAD = "bad-request"
        const val ERR_OTHER = "other"
        /** The page didn't answer a hello of the receiver's (it synced with someone else meanwhile): the next try works. */
        const val ERR_REFUSED = "refused"
        /** The answering device's sync store is at its size cap. */
        const val ERR_FULL = "full"
        /** The account check held (an account id not known yet): the transport answers it in the runner's own words. */
        const val ERR_ACCOUNT_PENDING = "account-pending"

        /** What a refused page means for the listener: a full store, a long run of pages (it carries on), or other. */
        internal fun refusal(e: SyncRefusedException): SyncFailure = when (e.reason) {
            SyncRefusedException.Reason.STORE_FULL -> SyncFailure.FULL
            SyncRefusedException.Reason.TOO_MANY_PAGES -> SyncFailure.TIMEOUT
            // A page refused HERE: from a newer Prism, update Prism here; from an older one, update it over there.
            SyncRefusedException.Reason.NEWER_PROTOCOL -> SyncFailure.NEWER_PRISM
            SyncRefusedException.Reason.OLDER_PROTOCOL -> SyncFailure.OLDER_PRISM
            SyncRefusedException.Reason.TOO_MANY_DEVICES, SyncRefusedException.Reason.PAGE_TOO_BIG, SyncRefusedException.Reason.OTHER -> SyncFailure.OTHER
        }

        /**
         * The reply to the asker when its request failed here ([serve]). A refusal of its page by protocol goes back
         * the other way round: its page newer than this device reads is [ERR_NEWER] (the asker shows "update Prism on
         * your other device"), older is [ERR_OLDER] (the asker shows "update Prism here"); see [failureOf].
         */
        internal fun errorFor(e: Exception): String = when (e) {
            is SyncStoreFullException -> ERR_FULL
            is SyncRefusedException -> when (e.reason) {
                SyncRefusedException.Reason.STORE_FULL -> ERR_FULL
                SyncRefusedException.Reason.NEWER_PROTOCOL -> ERR_NEWER
                SyncRefusedException.Reason.OLDER_PROTOCOL -> ERR_OLDER
                else -> ERR_REFUSED
            }
            else -> ERR_OTHER
        }

        /** What the screen says for an item held for [reason] ([SyncEngine.heldItems]); null: stuck in the app. */
        internal fun heldFor(reason: HeldReason): SyncFailure? = when (reason) {
            HeldReason.STORE_FULL -> SyncFailure.FULL
            HeldReason.TOO_BIG_FOR_THIS_BUILD -> SyncFailure.NEWER_ITEMS
            HeldReason.TOO_BIG_TO_SYNC -> SyncFailure.TOO_BIG
            HeldReason.APP_REFUSED, HeldReason.OTHER -> null
        }
        /**
         * The store's key for a pairing whose key (hex) is [pairingKey]: its SHA-256, in hex (64 characters). The
         * transport's `SyncRounds.forgetUnpaired` (the app's link) uses it too, to forget a pairing gone.
         */
        fun peerKeyOf(pairingKey: String): String =
            java.security.MessageDigest.getInstance("SHA-256").digest(pairingKey.encodeToByteArray()).joinToString("") { "%02x".format(it) }

        /** Pages either way in one exchange, at most (about 2 MB each). */
        const val MAX_PAGES = SyncStore.MAX_PAGES

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun encode(r: SyncRequest): ByteArray = json.encodeToString(SyncRequest.serializer(), r).encodeToByteArray()
        fun encode(r: SyncReply): ByteArray = json.encodeToString(SyncReply.serializer(), r).encodeToByteArray()
        fun decodeReply(bytes: ByteArray): SyncReply = json.decodeFromString(SyncReply.serializer(), bytes.decodeToString())

        /** What the asker shows for the other device's reply [error] ([errorFor] made it there). */
        internal fun failureOf(error: String) = when (error) {
            ERR_NOT_PAIRED -> SyncFailure.NOT_PAIRED
            ERR_ACCOUNT_PENDING -> SyncFailure.ACCOUNT_PENDING
            // The answering device found this one's request newer than it reads: it is the older one.
            ERR_NEWER -> SyncFailure.OLDER_PRISM
            ERR_OLDER -> SyncFailure.NEWER_PRISM
            ERR_DATA -> SyncFailure.OTHER
            ERR_FULL -> SyncFailure.FULL
            else -> SyncFailure.OTHER
        }

        /** [SyncState.Done]'s counts: playlists, Looks and plays that came in. */
        fun countsOf(received: Map<String, Int>) = SyncCounts(
            playlists = received[SyncKinds.PLAYLIST] ?: 0,
            looks = received[SyncKinds.LOOK] ?: 0,
            plays = received[SyncKinds.PLAY] ?: 0,
        )

        /** A list's entry and order kinds count as their list kind (`playlist.song#order` → `playlist.song`). */
        private fun kindOf(kind: String) = kind.substringBefore('#')

        /** The plain words for [reason] (logs, and the screen's fallback; screens word it in the listener's language). */
        fun words(reason: SyncFailure, kinds: List<String> = emptyList()): String = when (reason) {
            SyncFailure.UNREACHABLE -> "The other device didn't answer. Check that both are on the same Wi-Fi with Prism open."
            SyncFailure.NOT_PAIRED -> "The other device doesn't know this one. Pair them again with the QR code."
            SyncFailure.NEWER_PRISM -> "The other device has a newer Prism. Update Prism here to keep them in sync."
            SyncFailure.OLDER_PRISM -> "Update Prism on the other device to keep syncing."
            SyncFailure.DATA -> "Prism couldn't read its sync data on this device."
            SyncFailure.OTHER -> "Something went wrong while syncing. Prism will try again."
            SyncFailure.MASS -> "A lot of your " + (kinds.map(::kindWords).distinct().joinToString(", ").ifEmpty { "library" }) +
                " went at once on this device, so Prism held that back to keep your other devices safe. If you meant it, tap Sync now."
            SyncFailure.TIMEOUT -> "Still syncing. Prism will carry on where it stopped."
            SyncFailure.FULL -> "There's more to sync than fits on this device. What fits is in sync; the rest waits."
            SyncFailure.NEWER_ITEMS -> "Some changes came from a newer Prism. They're kept for your other devices; update Prism here to see them."
            SyncFailure.TOO_BIG -> "A few items are too big to sync and stay on this device."
            SyncFailure.ACCOUNT_PENDING -> "Checking your account. Sync will start in a moment."
            SyncFailure.STUCK -> "Some changes couldn't be saved on this device yet" +
                (kinds.map(::kindWords).distinct().takeIf { it.isNotEmpty() }?.joinToString(", ", " (", ")") ?: "") + ". Prism will try again."
        }

        /** A kind's name in plain words (logs and the English fallback). */
        fun kindWords(kind: String): String = when (kind.substringBefore('#')) {
            SyncKinds.PLAYLIST, SyncKinds.PLAYLIST_SONG, SyncKinds.SAVED_PLAYLIST, SyncKinds.KEPT_PLAYLIST -> "playlists"
            SyncKinds.FOLDER, SyncKinds.FOLDER_OF -> "folders"
            SyncKinds.ALBUM -> "albums"
            SyncKinds.PLAY -> "Replay"
            SyncKinds.LOOK -> "Looks"
            SyncKinds.SETTING -> "settings"
            SyncKinds.TAG -> "tags"
            SyncKinds.USER_LYRICS, SyncKinds.LYRIC_OFFSET -> "lyrics"
            SyncKinds.COVER -> "covers"
            else -> "song choices"
        }
    }
}
