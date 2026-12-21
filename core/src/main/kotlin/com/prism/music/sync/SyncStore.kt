package com.prism.music.sync

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import com.prism.music.sync.SyncRefusedException.Reason
import java.security.MessageDigest
import java.util.TreeMap
import java.util.TreeSet
import java.util.UUID

/** One local change to write ([SyncStore.write]): [value] null deletes. [after]: a stamp the new one must be above. */
data class Edit(val kind: String, val id: String, val value: String?, val after: Stamp? = null)

/**
 * The limits a [SyncStore] keeps to, so a broken or hostile peer can't fill a device's memory or stall its sync.
 * Sizes are encoded bytes (UTF-8 after JSON escaping). The defaults are the constants in [SyncStore]; tests pass smaller
 * ones.
 */
data class SyncLimits(
    /** One page of an answer: at most this many changes... */
    val pageChanges: Int = SyncStore.PAGE_CHANGES,
    /** ...and about this many bytes. */
    val pageBytes: Int = SyncStore.PAGE_BYTES,
    /** A page with more changes than this is refused. */
    val maxBatchChanges: Int = SyncStore.MAX_BATCH_CHANGES,
    /** The most devices this one keeps count of: a page that would take it past this is refused. */
    val maxDevices: Int = SyncStore.MAX_SEEN,
    /** The most pages in a row that say "more": past it the exchange is refused (a peer that never ends). */
    val maxPages: Int = SyncStore.MAX_PAGES,
    /** The most the store may hold; a page that would take it past this (after dropping unknown kinds) is refused. */
    val maxStoreBytes: Long = SyncStore.MAX_STORE_BYTES,
    /** The most it keeps of kinds this build doesn't know; the oldest beyond it are dropped. */
    val maxUnknownBytes: Long = SyncStore.MAX_UNKNOWN_BYTES,
    /** A change stamped further ahead of this device's time than this is skipped. */
    val maxFutureMs: Long = SyncStore.MAX_FUTURE_MS,
    /** The least time between two new ids taken on one peer's word, and between any two new ids. */
    val reidEveryMs: Long = SyncStore.REID_EVERY_MS,
    /** The most bytes one incoming page may carry (its changes, encoded): a bigger page is refused before it lands. */
    val maxPageBytes: Long = SyncStore.MAX_PAGE_BYTES_IN,
    /** The most paired devices this one keeps track of: a page from one more is refused ([SyncStore.forgetPeer]). */
    val maxPeers: Int = SyncStore.MAX_PEERS,
    /** The most new ids this device takes in any 7 days, whoever asks. */
    val maxReidsAWeek: Int = SyncStore.MAX_REIDS_A_WEEK,
    /** The most retired device ids this device keeps; markers past it are skipped. */
    val maxRetired: Int = SyncStore.MAX_RETIRED,
) {
    companion object {
        /** The phone's: a 32 MB store (it fits the smallest heap Prism runs on, the Galaxy A16's). */
        val PHONE = SyncLimits(maxStoreBytes = SyncStore.PHONE_STORE_BYTES, maxUnknownBytes = SyncStore.PHONE_UNKNOWN_BYTES)
        /** The desktop's: a 128 MB store. */
        val DESKTOP = SyncLimits(maxStoreBytes = SyncStore.MAX_STORE_BYTES)
    }
}

/**
 * One device's sync data:
 * - the winning change of every item it knows, its own and other devices';
 * - what it has seen from each device;
 * - what its direct peers have seen;
 * - which changes from other devices still have to reach the app ([pending], each with the item as it was before,
 *   [pendingBase]);
 * - its clock.
 *
 * Kept in a [SyncStorage] as a snapshot (written as a stream) plus an append-only log of frames. Each write is one
 * frame, written before anything changes in memory, so it lands whole or not at all.
 *
 * - Local edits: [put], [delete], [write] (several in one frame).
 * - Exchange: [hello] → the other side's [batchFor] → [apply] here; again while the batch says [SyncBatch.more].
 * - Delivery: [apply] marks what won as [pending]; [SyncEngine] hands it to the app, then calls [delivered].
 * - Reading: [get], [live], [scan].
 * - [compact] folds the log into a new snapshot. It runs by itself when the log reaches a quarter of the snapshot (at
 *   least [MIN_LOG_BYTES]). There it drops:
 *   - deletion markers held for [TOMBSTONE_KEEP_MS] that every direct peer has seen;
 *   - devices nobody has heard from for as long.
 * - [device] changes if another device turns out to use the same id (a phone set up from another's backup): see [apply].
 *
 * Thread-safe (one lock). Open with [open].
 */
class SyncStore private constructor(
    device: String,
    private val storage: SyncStorage,
    private val now: () -> Long,
    private val maxDriftMs: Long,
    private val floorMs: Long,
    private val newDeviceId: () -> String,
    /** The limits this store keeps to. */
    val limits: SyncLimits,
) {
    /** This device's id: made when the store is first opened, kept in the snapshot, replaced only on a clash. */
    @Volatile var device: String = device
        private set

    @Volatile var clock: HybridClock = HybridClock(device, now, null, maxDriftMs, floorMs)
        private set

    private val items = TreeMap<ItemKey, Change>()
    private val seen = HashMap<String, Long>()
    /** Pending items, each with its change before the first incoming one that made it pending (null: none). */
    private val pending = TreeMap<ItemKey, Change?>()
    /** When each held deletion marker was first held here (this device's time). */
    private val heldSince = HashMap<ItemKey, Long>()
    /** Paired peers, by the transport's peer key: what each has seen, and when it was last heard from. */
    private val peers = HashMap<String, Peer>()
    /** Per origin device: when this device last got a change made by it. */
    private val heard = HashMap<String, Long>()
    /** Per origin device: its highest-numbered change held here (this device's own included). */
    private val heads = HashMap<String, Head>()
    /** Per peer key: when this device last took a new id on its word. */
    private val reidAt = HashMap<String, Long>()
    /** When this device took its latest new ids, whoever asked: at most one a day and [SyncLimits.maxReidsAWeek] a week. */
    private val reids = ArrayList<Long>()
    /** Bumped with each new id: log frames written before it are never replayed onto the new id's snapshot. */
    private var epoch = 0L
    /**
     * Device ids retired here (their marker is held and honored); never this device's current id, nor a live peer's.
     * Never counted in [seen].
     */
    private val retiredIds = HashSet<String>()
    /** Per list waiting on the app (list kind, list id): the app's list when it was last rebased onto, encoded. */
    private val rebased = HashMap<ItemKey, String>()
    /** The exchanges under way, by peer key ("" when none was given): each has its own pages, signs and progress. */
    private val exchanges = HashMap<String, Exchange>()
    /** Fingerprints of this device's latest hellos: a batch must answer one of them. */
    private val hellos = ArrayDeque<String>()
    private var snapshotBytes = 0L
    private var logBytes = 0L
    /** Encoded size of all items, and of those of unknown kinds. */
    private var totalBytes = 0L
    private var unknownBytes = 0L
    /** An append failed: no frame may follow before a snapshot replaces the log. */
    private var logSuspect = false
    private val clashVotes = HashMap<String, Int>() // per peer key
    /** Ids retired here (a marker said so) whose old device was this one: take a new id at the end of the exchange. */
    private var retiredMe = false
    /** A new id is due but couldn't be taken yet (over the budget, or not written): tried at the end of each exchange. */
    private var reidDue = false

    /** Changes skipped since the store was opened (malformed, too big, or stamped too far ahead). */
    @Volatile var skipped = 0
        private set

    /**
     * Entry kind → parent kind (`playlist.song` → `playlist`), set by [SyncEngine] from its [ListKind]s: when a parent's
     * deletion marker expires in [compact], its lists' entries, values and order go with it.
     */
    @Volatile var listParents: Map<String, String> = emptyMap()

    /**
     * The item kinds this build's app handles, set by [SyncEngine]. Items of other kinds (from a newer Prism) are kept
     * and passed on within [SyncLimits.maxUnknownBytes]. Null: every kind counts as known.
     */
    @Volatile var knownKinds: Set<String>? = null
        set(value) { synchronized(this) { field = value; recount() } }

    // ------------------------------------------------------------ Reading

    /** What this device has seen from each device (its own count included). */
    @Synchronized fun seen(): VersionVector = HashMap(seen)

    /** The item's winning change (a deletion marker included), or null when this device never heard of it. */
    @Synchronized fun get(kind: String, id: String): Change? = items[ItemKey(kind, id)]

    /** The item's current value, or null when it is deleted or unknown. */
    fun value(kind: String, id: String): String? = get(kind, id)?.value

    /** Every live item of [kind]: id → value. */
    @Synchronized fun live(kind: String): Map<String, String> =
        range(kind, "").mapNotNull { c -> c.value?.let { c.id to it } }.toMap(LinkedHashMap())

    /** Every item of [kind] whose id starts with [idPrefix], deletion markers included, in id order. */
    @Synchronized fun scan(kind: String, idPrefix: String = ""): List<Change> = range(kind, idPrefix).toList()

    /** How many items (deletion markers included) the store holds. */
    @Synchronized fun size(): Int = items.size

    /** The encoded size of everything the store holds, in bytes: its items, and what it keeps of devices and peers. */
    @Synchronized fun bytes(): Long = totalBytes + metaBytes()

    private fun metaBytes(): Long {
        var n = 0L
        for (d in seen.keys) n += jsonSize(d) + 24
        for (d in heard.keys) n += jsonSize(d) + 24
        for (d in heads.keys) n += jsonSize(d) + 120
        for ((k, p) in peers) {
            n += jsonSize(k) + 32 + (p.device?.let(::jsonSize) ?: 0)
            for (d in p.seen.keys) n += jsonSize(d) + 24
            for ((d, h) in p.retired) n += jsonSize(d) + jsonSize(h) + 8
        }
        for (k in clashVotes.keys) n += jsonSize(k) + 16
        for (k in reidAt.keys) n += jsonSize(k) + 24
        n += reids.size * 16L
        for ((k, l) in rebased) n += jsonSize(k.kind) + jsonSize(k.id) + jsonSize(l) + 16
        return n
    }

    /** Items changed by other devices that the app hasn't confirmed it has ([delivered]). */
    @Synchronized fun pending(): Set<ItemKey> = TreeSet(pending.keys)

    /** The ids of [kind]'s [pending] items (read from the sorted keys: only that kind's are walked). */
    @Synchronized fun pendingIds(kind: String): Set<String> =
        pending.subMap(ItemKey(kind, ""), true, ItemKey(kind + '\u0000', ""), false).keys.mapTo(HashSet()) { it.id }

    /**
     * A pending item as it was before the first incoming change that made it pending (null: it didn't exist here).
     * [SyncEngine] compares the app's value with it: a different one is a local edit made since, and it wins.
     */
    @Synchronized fun pendingBase(key: ItemKey): Change? = pending[key]

    /** The paired devices this one exchanges with directly, by peer key (the device id when none was given). */
    @Synchronized fun peers(): Set<String> = HashSet(peers.keys)

    /** Whether [write] would take this edit (an id and value within this build's limits). */
    fun writable(kind: String, id: String, value: String?): Boolean =
        validKey(kind, id) && (value == null || jsonSize(value) <= MAX_VALUE)

    /** The app's list (encoded) when [SyncEngine] last rebased the waiting list [key] onto it; null: not rebased. */
    @Synchronized internal fun rebasedFrom(key: ItemKey): String? = rebased[key]

    /** Records (or, with null, clears) [rebasedFrom]; saved, so a restart doesn't rebase the same edits again. */
    @Synchronized internal fun setRebased(key: ItemKey, list: String?) {
        if (rebased[key] == list) return
        persist(Frame(clock = clock.last, at = localNow(), rebased = listOf(Rebased(key, list))))
        if (list == null) rebased.remove(key) else rebased[key] = list
        afterLanding()
    }

    /** The lists [rebasedFrom] knows. */
    @Synchronized internal fun rebasedKeys(): Set<ItemKey> = HashSet(rebased.keys)

    /** Forgets a paired device (the listener unpaired it): what it had seen, and its re-id and clash records. Saved. */
    @Synchronized fun forgetPeer(peerKey: String) {
        if (peerKey !in peers && peerKey !in clashVotes && peerKey !in reidAt) return
        persist(Frame(clock = clock.last, at = localNow(), forget = listOf(peerKey)))
        dropPeer(peerKey)
        afterLanding()
    }

    private fun dropPeer(peerKey: String) {
        peers.remove(peerKey); clashVotes.remove(peerKey); reidAt.remove(peerKey); exchanges.remove(peerKey)
    }

    /** Device ids retired here because two devices used them: no longer counted, fetched from each peer as needed. */
    @Synchronized fun retired(): Set<String> = HashSet(retiredIds)

    /** The current device ids of the peers heard from in the last [TOMBSTONE_KEEP_MS] (never this device's). */
    private fun liveIds(t: Long): Set<String> =
        peers.values.filter { t - it.at < TOMBSTONE_KEEP_MS }.mapNotNullTo(HashSet()) { it.device }.apply { remove(device) }

    /** Retires [id]: it is no longer counted, and each peer is asked for what it holds under it. */
    private fun retire(id: String) {
        seen.remove(id)
        heads.remove(id)
        retiredIds += id
    }

    /**
     * Held markers not yet honored: those naming this device's id make it take a new one; those naming an id no live
     * peer uses any more are honored now.
     */
    private fun honorWaiting(t: Long) {
        val live = liveIds(t)
        for (c in range(RETIRED, "")) {
            if (c.value == null || c.id in retiredIds) continue
            if (c.id == device) retiredMe = true else if (c.id !in live) retire(c.id)
        }
    }

    private fun range(kind: String, prefix: String): Collection<Change> =
        items.subMap(ItemKey(kind, prefix), true, ItemKey(kind, prefix + '￿'), true).values

    // ------------------------------------------------------------ Local changes

    /** Records this device's new value for an item; its stamp is above the item's current one and above [after]. */
    fun put(kind: String, id: String, value: String, after: Stamp? = null): Change = write(listOf(Edit(kind, id, value, after))).single()

    /** Records a deletion marker for the item; null (nothing written) when it is already deleted or unknown. */
    @Synchronized fun delete(kind: String, id: String): Change? {
        if (items[ItemKey(kind, id)]?.value == null) return null
        return write(listOf(Edit(kind, id, null))).single()
    }

    /**
     * Records several local changes in one frame (all of them land, or none).
     *
     * @throws SyncStoreFullException (nothing written) when they would grow the store past [SyncLimits.maxStoreBytes].
     */
    @Synchronized fun write(edits: List<Edit>): List<Change> {
        if (edits.isEmpty()) return emptyList()
        var seq = seen[device] ?: 0L
        val made = LinkedHashMap<ItemKey, Change>()
        val out = ArrayList<Change>(edits.size)
        for (e in edits) {
            val key = ItemKey(e.kind, e.id)
            require(validKey(e.kind, e.id)) { "bad item: $key" }
            require(e.value == null || jsonSize(e.value) <= MAX_VALUE) { "value too long: $key" }
            val current = made[key] ?: items[key]
            val after = listOfNotNull(current?.stamp, e.after).maxOrNull()
            val c = Change(++seq, e.kind, e.id, clock.tickAfter(after), e.value)
            made[key] = c
            out += c
        }
        val growth = made.values.sumOf { c -> sizeOf(c) - (items[c.key]?.let(::sizeOf) ?: 0L) }
        if (growth > 0 && totalBytes + metaBytes() + growth > limits.maxStoreBytes)
            throw SyncStoreFullException("the sync store is full (${limits.maxStoreBytes} bytes)")
        val t = localNow()
        persist(Frame(changes = out, clock = clock.last, at = t))
        for (c in out) hold(c, t)
        afterLanding()
        return out
    }

    // ------------------------------------------------------------ Exchange

    /** The first message to another device: what this one has seen. A batch must answer one of the latest few. */
    @Synchronized fun hello(peerKey: String): SyncHello {
        val asked = HashMap(seen)
        val progress = exchanges[peerKey]?.progress
        for (r in retiredIds) asked[r] = progress?.get(r) ?: 0L
        val h = SyncHello(device, asked, retired = digests(retiredIds))
        val f = h.fingerprint()
        hellos.remove(f)
        hellos.addLast(f)
        while (hellos.size > HELLOS_KEPT) hellos.removeFirst()
        return h
    }

    /**
     * One page of the answer to another device's [hello]: changes it hasn't seen, by origin and seq, at most
     * [maxChanges] of them and about [maxBytes] (one change at least). [SyncBatch.more] says whether more remain. An
     * empty batch for a protocol this build doesn't know.
     */
    @Synchronized fun batchFor(hello: SyncHello, peerKey: String, maxChanges: Int = limits.pageChanges, maxBytes: Int = limits.pageBytes): SyncBatch {
        val answers = hello.fingerprint()
        if (hello.protocol != SyncHello.PROTOCOL || hello.seen.size > limits.maxDevices + limits.maxRetired || hello.retired.size > limits.maxDevices)
            return SyncBatch(device, emptyList(), emptyMap(), answers = answers)
        val peer = peerKey
        if (hello.device != device) peers[peer]?.let { peers[peer] = Peer(hello.seen, localNow(), hello.device, hello.retired) }
        // Retired ids: sent from where the asker's exchange got to, unless both already hold the same under them.
        val mine = if (hello.retired.isEmpty()) emptyMap() else digests(hello.retired.keys)
        val alike = hello.retired.filter { (r, d) -> mine[r] == d }.keys
        val missing = items.values.filter { it.seq > (hello.seen[it.origin] ?: 0L) && it.origin !in alike }
            .sortedWith(compareBy<Change>({ it.origin }, { it.seq }))
        val page = ArrayList<Change>()
        var bytes = 0L
        for (c in missing) {
            val size = sizeOf(c)
            if (page.isNotEmpty() && (page.size >= maxChanges || bytes + size > maxBytes)) break
            page += c
            bytes += size
        }
        val more = page.size < missing.size
        val yourHead = heads[hello.device]?.takeIf { it.seq == (hello.seen[hello.device] ?: 0L) }
        return SyncBatch(device, page, if (more) emptyMap() else HashMap(seen), answers = answers, more = more, yourHead = yourHead)
    }

    /**
     * Applies a page of another device's answer to one of this device's latest [hello]s. Idempotent: a change already
     * held (or beaten) is skipped, so the same batch twice changes nothing the second time.
     *
     * The frame is written first; then what won is held here and marked [pending] for the app. If the write fails,
     * nothing changed. Once a page has landed, nothing after it (a new id, a compaction) makes this call fail.
     *
     * Kept and passed on: changes of kinds this build doesn't know, within [SyncLimits.maxUnknownBytes] (the oldest
     * beyond it are dropped), and values past this build's own limits up to [MAX_INCOMING_VALUE].
     *
     * Skipped one by one, without stopping the page: changes that are malformed, bigger than that, or stamped more
     * than [SyncLimits.maxFutureMs] ahead.
     *
     * Two devices using this device's id are found here. The signs:
     * - a change under this id that this device never made;
     * - a vector that has seen more of this id than this device holds;
     * - a different latest change under this id ([SyncBatch.yourHead]);
     * - a marker retiring this id.
     * Before acting on the signs:
     * - the weak ones (a vector, a head) must come from the same peer ([peerKey]) on two exchanges in a row; a change
     *   under this id and a marker count at once;
     * - at most one new id a day per peer and in all, and [SyncLimits.maxReidsAWeek] in any 7 days, whoever asks.
     * This device then takes a new id, writes its items again under it, and writes a marker retiring the old one.
     * Every device that gets the marker stops counting the old id and asks each peer for what it holds under it
     * (unless both hold the same, [SyncHello.retired]). Any other device still using it takes a new id in turn, so
     * nothing written under it is lost.
     *
     * [peerKey]: the pairing identity the transport knows the sender by. Per-peer records (what it has seen, clash
     * votes, re-ids) are kept under it, never under the device id the batch names. Required: exchanges with different peers keep apart.
     *
     * @throws SyncRefusedException (nothing applied) for:
     *   - not an answer to this device's hello;
     *   - protocol below 1;
     *   - over the limits: changes or bytes per page, devices, paired peers, pages in a row, the store's size.
     * @return the changes that won.
     */
    @Synchronized fun apply(batch: SyncBatch, peerKey: String): List<Change> {
        if (batch.protocol > SyncHello.PROTOCOL) throw SyncRefusedException("protocol ${batch.protocol}: newer than this build's (${SyncHello.PROTOCOL})", Reason.NEWER_PROTOCOL)
        if (batch.protocol < SyncHello.PROTOCOL) throw SyncRefusedException("protocol ${batch.protocol}", Reason.OLDER_PROTOCOL)
        if (batch.answers == null || batch.answers !in hellos) throw SyncRefusedException("not an answer to this device's hello")
        if (batch.changes.size > limits.maxBatchChanges) throw SyncRefusedException("too many changes or devices", Reason.PAGE_TOO_BIG)
        if (batch.seen.size > limits.maxDevices + limits.maxRetired) throw SyncRefusedException("too many changes or devices", Reason.TOO_MANY_DEVICES)
        if (batch.device.isBlank() || batch.device.length > MAX_DEVICE) throw SyncRefusedException("bad device id")
        val peer = peerKey
        if (peer.isBlank() || peer.length > MAX_PEER_KEY) throw SyncRefusedException("bad peer key")
        if (batch.changes.sumOf(::sizeOf) > limits.maxPageBytes) throw SyncRefusedException("page over ${limits.maxPageBytes} bytes", Reason.PAGE_TOO_BIG)
        val xk = peerKey
        val ex = exchanges.getOrPut(xk) { Exchange() }
        // A refusal ends the exchange: the next one starts counting again.
        fun refuse(why: String, reason: Reason): Nothing { exchanges.remove(xk); throw SyncRefusedException(why, reason) }
        if (batch.more && ++ex.pages > limits.maxPages) refuse("more than ${limits.maxPages} pages", Reason.TOO_MANY_PAGES)
        val t = localNow()
        val usable = ArrayList<Change>(batch.changes.size)
        // Skipped changes still count as seen (so a lone one never stalls an exchange), except under this device's id.
        val counted = ArrayList<Change>(batch.changes.size)
        for (c in batch.changes) {
            if (wellFormed(c, t)) usable += c
            else { skipped++; if (c.seq > 0 && c.origin.isNotBlank() && c.origin.length <= MAX_DEVICE && c.origin != device) counted += c }
        }
        // Markers: at most [SyncLimits.maxRetired] held; the rest are skipped (and counted).
        var room = limits.maxRetired - range(RETIRED, "").count { it.value != null }
        usable.removeAll { c ->
            val extra = c.kind == RETIRED && c.value != null && items[c.key]?.value == null && room-- <= 0
            if (extra) { skipped++; counted += c }
            extra
        }
        counted += usable
        val vector = batch.seen.filter { (d, n) -> d.isNotBlank() && d.length <= MAX_DEVICE && n >= 0 }

        // Ids retired by this page's markers: not a live peer's (that peer decides for itself, within its budget).
        val live = liveIds(t) + batch.device
        val markers = usable.filter { it.kind == RETIRED && it.value != null && it.id != device && it.id !in live }.mapTo(HashSet()) { it.id }
        val retiredNow = retiredIds + markers
        // The devices this one would count after the page (retired ids aside): never past the cap.
        val devices = HashSet(seen.keys)
        counted.forEach { devices += it.origin }
        if (!batch.more) devices += vector.keys
        devices.removeAll(retiredNow)
        if (devices.size > limits.maxDevices) refuse("too many devices", Reason.TOO_MANY_DEVICES)

        val won = LinkedHashMap<ItemKey, Change>()
        val raise = HashMap<String, Long>()
        val got = HashMap<String, Long>()
        for (c in counted) {
            // A retired id is never counted: only how far this exchange got under it.
            if (c.origin in retiredNow) { if (c.seq > (got[c.origin] ?: 0L)) got[c.origin] = c.seq }
            else if (c.seq > maxOf(seen[c.origin] ?: 0L, raise[c.origin] ?: 0L)) raise[c.origin] = c.seq
        }
        for (c in usable) {
            if (c.origin == device && (c.seq > (seen[device] ?: 0L) || (items[c.key] != c && Merge.wins(c, items[c.key])))) ex.proof = true
            if (Merge.wins(c, won[c.key] ?: items[c.key])) won[c.key] = c
        }
        batch.yourHead?.let { h -> heads[device]?.let { mine -> if (mine.seq == h.seq && mine != h) ex.evidence = true } }
        if (!batch.more) {
            if ((vector[device] ?: 0L) > (seen[device] ?: 0L)) ex.evidence = true
            for ((d, n) in vector) if (d !in retiredNow && n > maxOf(seen[d] ?: 0L, raise[d] ?: 0L)) raise[d] = n
        }

        // Room: unknown kinds beyond their cap go, oldest first; a page that grows the store past its cap is refused.
        val replaced = won.keys.sumOf { k -> items[k]?.let(::sizeOf) ?: 0L }
        val adding = won.values.sumOf(::sizeOf)
        val unknownAdding = won.values.filter { isUnknown(it.kind) }.sumOf(::sizeOf) -
            won.keys.filter { isUnknown(it.kind) }.sumOf { k -> items[k]?.let(::sizeOf) ?: 0L }
        val dropped = oldestUnknown(unknownBytes + unknownAdding - limits.maxUnknownBytes, won.keys)
        val droppedBytes = dropped.sumOf { items[it]?.let(::sizeOf) ?: 0L }
        val keptWon = won.filterKeys { it !in dropped }
        val growth = adding - replaced - droppedBytes
        if (growth > 0 && totalBytes + metaBytes() + growth > limits.maxStoreBytes) refuse("the sync store is full (${limits.maxStoreBytes} bytes)", Reason.STORE_FULL)

        val peerSeen = if (!batch.more && batch.device != device) HashMap(vector) else null
        val peerChanged = peerSeen != null && (peers[peer]?.seen != peerSeen || peers[peer]?.device != batch.device)
        // A new peer past the cap: the one heard from least recently makes room.
        val evict = if (peerSeen != null && peer !in peers && peers.size >= limits.maxPeers)
            listOfNotNull(peers.minByOrNull { it.value.at }?.key) else emptyList()
        val changes = keptWon.values.toList()
        if (changes.isNotEmpty() || raise.isNotEmpty() || peerChanged || dropped.isNotEmpty()) {
            for (c in changes) clock.receive(c.stamp)
            val bases = changes.filter { needsDelivery(it.kind) && it.key !in pending }.map { Based(it.key, items[it.key]) }
            persist(Frame(changes = changes, seen = raise, clock = clock.last, at = t, bases = bases,
                peer = peerSeen?.let { peer }, peerSeen = peerSeen, peerDevice = peerSeen?.let { batch.device },
                dropped = dropped.toList(), forget = evict))
            evict.forEach(::dropPeer)
            dropped.forEach(::forget)
            for (b in bases) pending[b.key] = b.base
            for (c in changes) hold(c, t)
            for ((d, n) in raise) seen[d] = maxOf(seen[d] ?: 0L, n)
            if (peerSeen != null) peers[peer] = Peer(peerSeen, t, batch.device, peers[peer]?.retired ?: emptyMap())
            retireFrom(changes, t)
        }
        for ((r, n) in got) if (n > (ex.progress[r] ?: 0L)) ex.progress[r] = n
        if (!batch.more) {
            exchanges.remove(xk)
            honorWaiting(t)
            val votes = if (ex.evidence) (clashVotes[peer] ?: 0) + 1 else 0
            if (votes > 0) clashVotes[peer] = votes else clashVotes.remove(peer)
            val wasDue = reidDue
            if (reidDue || retiredMe || ex.proof || votes >= 2) {
                // The page has landed: a new id that can't be taken now (over the budget, or not written) is kept due,
                // saved, and taken at the end of a later exchange.
                reidDue = !reidAllowed(peer, t) || runCatching { takeNewId(peer, t) }.isFailure
            }
            if (reidDue != wasDue) runCatching { persist(Frame(clock = clock.last, at = t, reidDue = reidDue)) }
        }
        afterLanding()
        return changes
    }

    /** The app has these items' current values: they are no longer [pending]. */
    @Synchronized fun delivered(keys: Collection<ItemKey>) {
        val done = keys.filter { it in pending }.distinct()
        if (done.isEmpty()) return
        persist(Frame(clock = clock.last, at = localNow(), delivered = done))
        done.forEach { pending.remove(it) }
        afterLanding()
    }

    /** A new id may be taken now on [peer]'s word: one a day (per peer and in all), a few a week. */
    private fun reidAllowed(peer: String, t: Long): Boolean {
        reids.removeAll { t - it >= WEEK_MS }
        if (reids.any { t - it < limits.reidEveryMs }) return false
        if (reids.size >= limits.maxReidsAWeek) return false
        return t - (reidAt[peer] ?: Long.MIN_VALUE / 2) >= limits.reidEveryMs
    }

    /**
     * The next id after [old]: `<base>.<generation>-<8 hex>`, so it sorts right after [old] (and after every earlier
     * generation) and before any other device's id that doesn't start with [old]. Ties between stamps (same time and
     * counter) then resolve against every other device exactly as they did under [old]. Falls back to a plain new id
     * past generation 999 or for an id too long to extend.
     */
    private fun nextId(old: String): String {
        val m = GENERATION.matchEntire(old)
        val base = m?.groupValues?.get(1) ?: old
        val gen = (m?.groupValues?.get(2)?.toInt() ?: 0) + 1
        for (i in 0 until 10) {
            val id = if (gen <= 999 && base.length + 14 <= MAX_DEVICE) "$base.${gen.toString().padStart(3, '0')}-${tagOf(newDeviceId() + "#" + i)}"
                else newDeviceId()
            if (id != old && id.isNotBlank() && id.length <= MAX_DEVICE && id !in seen && id !in retiredIds) return id
        }
        return UUID.randomUUID().toString()
    }

    /**
     * This device's id is used by another device too. Takes a new id ([nextId]) and writes again, under it, the items
     * whose winning change carries the old id. Each keeps its time and counter; only the device id in its stamp
     * changes, to one that sorts right after the old one. So the copy beats the old one, and against any other device's
     * change it wins or loses exactly as before. Writes a marker retiring the old id ([RETIRED]); the old id becomes just
     * another device's, retired, and this device asks its peers for what they hold under it.
     *
     * Written durably first, as a snapshot of the new state (a new [epoch]: the old log is never replayed onto it);
     * memory and [device] change only after it landed.
     */
    private fun takeNewId(peer: String, t: Long) {
        val old = device
        val fresh = nextId(old)
        val newClock = HybridClock(fresh, now, clock.last.copy(device = fresh), maxDriftMs, floorMs)
        val newItems = TreeMap(items)
        val newHeads = HashMap(heads).apply { remove(old) }
        var seq = 0L
        for (c in items.values) if (c.origin == old) {
            val again = Change(++seq, c.kind, c.id, Stamp(c.stamp.wall, c.stamp.counter, fresh), c.value)
            newItems[c.key] = again
            newHeads[fresh] = Head.of(again)
        }
        val marker = Change(++seq, RETIRED, old, newClock.tickAfter(items[ItemKey(RETIRED, old)]?.stamp), "1")
        newItems[marker.key] = marker
        newHeads[fresh] = Head.of(marker)
        val newSeen = HashMap(seen).apply { remove(old); put(fresh, seq) }
        val newReid = HashMap(reidAt).apply { put(peer, t) }
        val newReids = reids + t
        writeSnapshot(Snapshot(FORMAT, fresh, newClock.last, newSeen, newItems.values.toList(), pendingList(), heldList(),
            HashMap(peers), HashMap(heard), newHeads, newReid, newReids, epoch + 1, reidDue = false,
            rebased = rebased.map { (k, l) -> Rebased(k, l) }))
        runCatching { storage.clearLog() }.onFailure { logSuspect = true }
        // Landed: now memory.
        device = fresh
        clock = newClock
        items.clear(); items.putAll(newItems)
        seen.clear(); seen.putAll(newSeen)
        heads.clear(); heads.putAll(newHeads)
        reidAt[peer] = t
        reids.add(t)
        epoch++
        retiredIds += old
        exchanges.clear()
        clashVotes.clear()
        retiredMe = false
        reidDue = false
        hellos.clear()
        logBytes = 0
        recount()
    }

    // ------------------------------------------------------------ Compaction

    /**
     * Writes a snapshot of everything and empties the log. Before that it drops:
     * - deletion markers held here for [TOMBSTONE_KEEP_MS] that every direct peer heard from in that time has seen,
     *   with the entries, values and order of lists whose parent such a marker deleted ([listParents]);
     * - devices (and peers) nobody has heard from for as long, when no item carries their change.
     * If the snapshot can't be written, the log is kept.
     */
    @Synchronized fun compact() {
        val t = localNow()
        val activePeers = peers.values.filter { t - it.at < TOMBSTONE_KEEP_MS }
        val expired = items.values.filter { c ->
            c.deleted && t - (heldSince[c.key] ?: t) >= TOMBSTONE_KEEP_MS &&
                activePeers.all { (it.seen[c.origin] ?: 0L) >= c.seq }
        }
        if (expired.isNotEmpty()) {
            val goneParents = expired.mapTo(HashSet()) { it.key }
            expired.forEach { forget(it.key) }
            for ((entryKind, parentKind) in listParents) {
                for (kind in listOf(entryKind, OrderedLists.valueKind(entryKind), OrderedLists.orderKind(entryKind))) {
                    val drop = range(kind, "").filter { c ->
                        ItemKey(parentKind, if (kind == OrderedLists.orderKind(entryKind)) c.id else OrderedLists.listOf(c.id)) in goneParents
                    }.map { it.key }
                    drop.forEach(::forget)
                }
            }
        }
        val origins = items.values.mapTo(HashSet()) { it.origin }
        val quiet = (seen.keys + heard.keys).filter { d ->
            d != device && d !in origins && t - maxOf(heard[d] ?: 0L, peers[d]?.at ?: 0L) >= TOMBSTONE_KEEP_MS
        }
        quiet.forEach { seen.remove(it); heard.remove(it); heads.remove(it) }
        val quietPeers = peers.filter { t - it.value.at >= TOMBSTONE_KEEP_MS }.keys
        quietPeers.forEach(::dropPeer)
        // Retired ids nothing here carries any more, and every active peer holds nothing under either: dropped, with
        // their markers.
        val active = peers.values.filter { t - it.at < TOMBSTONE_KEEP_MS }
        val none = "0" // the digest of nothing held
        for (r in retiredIds.toList()) if (r !in origins && active.all { it.retired[r] == none }) {
            retiredIds.remove(r)
            forget(ItemKey(RETIRED, r))
        }

        writeSnapshot(Snapshot(FORMAT, device, clock.last, HashMap(seen), items.values.toList(), pendingList(), heldList(),
            HashMap(peers), HashMap(heard), HashMap(heads), HashMap(reidAt), ArrayList(reids), epoch, reidDue,
            rebased.map { (k, l) -> Rebased(k, l) }))
        storage.clearLog()
        logBytes = 0
        logSuspect = false
    }

    /** After a frame landed: fold the log if it's grown. A failure here never fails what already landed. */
    private fun afterLanding() {
        if (logBytes > maxOf(MIN_LOG_BYTES.toLong(), snapshotBytes / 4)) runCatching { compact() }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun writeSnapshot(snap: Snapshot) {
        var written = 0L
        storage.writeSnapshotStream { out ->
            val counting = object : java.io.FilterOutputStream(out) {
                override fun write(b: Int) { out.write(b); written++ }
                override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); written += len }
            }
            json.encodeToStream(Snapshot.serializer(), snap, counting)
            counting.flush()
        }
        snapshotBytes = written
    }

    // ------------------------------------------------------------ Inside

    private fun localNow() = clock.physical()

    private fun pendingList() = pending.map { (k, b) -> Based(k, b) }
    private fun heldList() = heldSince.map { (k, v) -> Held(k, v) }

    /** Kinds the app is handed: not this store's own ([RETIRED]); those it doesn't know stay pending until one does. */
    private fun needsDelivery(kind: String) = !kind.startsWith(INTERNAL)

    private fun isUnknown(kind: String): Boolean {
        val known = knownKinds ?: return false
        return !kind.startsWith(INTERNAL) && kind !in known
    }

    /** The oldest items of unknown kinds (by stamp) adding up to at least [over] bytes, never one of [keep]. */
    private fun oldestUnknown(over: Long, keep: Set<ItemKey>): Set<ItemKey> {
        if (over <= 0) return emptySet()
        val out = LinkedHashSet<ItemKey>()
        var freed = 0L
        for (c in items.values.filter { isUnknown(it.kind) && it.key !in keep }.sortedBy { it.stamp }) {
            if (freed >= over) break
            out += c.key
            freed += sizeOf(c)
        }
        return out
    }

    /** Holds [c] if it wins, as a change got at time [t]. */
    private fun hold(c: Change, t: Long) {
        if (Merge.wins(c, items[c.key])) {
            setItem(c.key, c)
            if (c.deleted) heldSince[c.key] = t else heldSince.remove(c.key)
        }
        if (c.origin !in retiredIds && c.seq > (seen[c.origin] ?: 0L)) seen[c.origin] = c.seq
        if (c.seq >= (heads[c.origin]?.seq ?: 0L)) heads[c.origin] = Head.of(c)
        if (c.origin != device && t > (heard[c.origin] ?: 0L)) heard[c.origin] = t
    }

    /**
     * Markers in a frame that just landed (and are held): each retired id is fetched whole again, and this device takes
     * a new id if one is its own. Run after the frame's changes and vector, so the order within a page doesn't matter.
     */
    private fun retireFrom(changes: List<Change>, t: Long) {
        val live = liveIds(t)
        for (c in changes) {
            if (c.kind != RETIRED || c.value == null || items[c.key] != c) continue
            if (c.id == device) retiredMe = true else if (c.id !in live) retire(c.id)
        }
    }

    private fun setItem(key: ItemKey, c: Change) {
        items.put(key, c)?.let { old -> count(old, -1) }
        count(c, +1)
    }

    /** Drops an item altogether (an expired marker, a dropped unknown one). */
    private fun forget(key: ItemKey) {
        items.remove(key)?.let { count(it, -1) }
        heldSince.remove(key)
        pending.remove(key)
    }

    private fun count(c: Change, sign: Int) {
        val size = sizeOf(c)
        totalBytes += sign * size
        if (isUnknown(c.kind)) unknownBytes += sign * size
    }

    private fun recount() {
        totalBytes = 0; unknownBytes = 0
        items.values.forEach { count(it, +1) }
    }

    /** Appends a frame; after a failed append, a snapshot replaces the log first. Memory changes only after it lands. */
    private fun persist(frame: Frame) {
        val bytes = Frames.encode(json.encodeToString(Frame.serializer(), frame.copy(epoch = epoch)).toByteArray())
        if (logSuspect) compact()
        try {
            storage.appendLog(bytes)
        } catch (t: Throwable) {
            logSuspect = true
            throw t
        }
        logBytes += bytes.size
    }

    private fun validKey(kind: String, id: String) =
        kind.isNotEmpty() && kind.length <= MAX_KIND && !kind.startsWith(INTERNAL) && id.isNotEmpty() && id.length <= MAX_ID

    /**
     * Usable as received: any kind, sizes up to a newer Prism's ([MAX_INCOMING_KEY], [MAX_INCOMING_VALUE]), not stamped
     * too far ahead. Changes of known kinds past this build's own limits are kept and passed on; [SyncEngine] holds
     * them back from the app ([writable]).
     */
    private fun wellFormed(c: Change, t: Long): Boolean {
        return c.kind.isNotEmpty() && c.kind.length <= MAX_INCOMING_KEY && c.id.isNotEmpty() &&
            c.id.length <= MAX_INCOMING_KEY && c.seq > 0 && c.stamp.wall >= 0 && c.stamp.wall <= t + limits.maxFutureMs &&
            c.stamp.counter in 0..HybridClock.MAX_COUNTER && c.origin.isNotBlank() && c.origin.length <= MAX_DEVICE &&
            (c.value == null || jsonSize(c.value) <= MAX_INCOMING_VALUE)
    }

    /** Per retired id in [origins]: a digest of the winning changes held under it (order-free; "0" for none). */
    private fun digests(origins: Collection<String>): Map<String, String> {
        if (origins.isEmpty()) return emptyMap()
        val sum = HashMap<String, Long>()
        for (o in origins) sum[o] = 0L
        val md = MessageDigest.getInstance("SHA-256")
        for (c in items.values) {
            val cur = sum[c.origin] ?: continue
            md.reset()
            md.update("${c.kind}\u0000${c.id}\u0000${c.stamp.wall}\u0000${c.stamp.counter}\u0000${c.value?.hashCode() ?: -1}".toByteArray())
            val h = md.digest()
            var x = 0L
            for (i in 0 until 8) x = (x shl 8) or (h[i].toLong() and 0xff)
            sum[c.origin] = cur + x
        }
        return sum.mapValues { java.lang.Long.toHexString(it.value) }
    }

    @Serializable
    private class Peer(
        val seen: Map<String, Long>,
        val at: Long,
        /** The device id it last named. */
        val device: String? = null,
        /** Its last hello's [SyncHello.retired]. */
        val retired: Map<String, String> = emptyMap(),
    )

    private class Exchange {
        var pages = 0
        /** A page carried changes under this device's id that it never made: acted on at once. */
        var proof = false
        /** A weaker sign (a vector ahead, a different head): must repeat on the peer's next exchange ([clashVotes]). */
        var evidence = false
        /** Per retired id: the highest change under it got so far; the next page is asked from there. */
        val progress = HashMap<String, Long>()
    }

    @Serializable
    private class Based(val key: ItemKey, val base: Change? = null)

    @Serializable
    private class Held(val key: ItemKey, val at: Long)

    @Serializable
    private class Rebased(val key: ItemKey, val list: String? = null)

    @Serializable
    private class Snapshot(
        val format: Int,
        val device: String,
        val clock: Stamp,
        val seen: Map<String, Long>,
        val items: List<Change>,
        val pending: List<Based> = emptyList(),
        val held: List<Held> = emptyList(),
        val peers: Map<String, Peer> = emptyMap(),
        val heard: Map<String, Long> = emptyMap(),
        val heads: Map<String, Head> = emptyMap(),
        val reidAt: Map<String, Long> = emptyMap(),
        val reids: List<Long> = emptyList(),
        /** Bumped with each new id; log frames of an earlier one are skipped. */
        val epoch: Long = 0,
        val reidDue: Boolean = false,
        val rebased: List<Rebased> = emptyList(),
    )

    @Serializable
    private data class Frame(
        val changes: List<Change> = emptyList(),
        val seen: Map<String, Long> = emptyMap(),
        val clock: Stamp? = null,
        /** This device's time when the frame was written. */
        val at: Long = 0,
        /** Items that became pending here, each with its change before. */
        val bases: List<Based> = emptyList(),
        val delivered: List<ItemKey> = emptyList(),
        val peer: String? = null,
        val peerSeen: Map<String, Long>? = null,
        /** Items dropped (unknown kinds past their cap). */
        val dropped: List<ItemKey> = emptyList(),
        /** The store's [epoch] when written. */
        val epoch: Long = 0,
        val peerDevice: String? = null,
        /** Peers forgotten (unpaired, or making room for a new one). */
        val forget: List<String> = emptyList(),
        /** A new id became due (or was taken). */
        val reidDue: Boolean? = null,
        val rebased: List<Rebased> = emptyList(),
    )

    companion object {
        /** The snapshot's format. A snapshot of a higher one (a newer Prism) isn't opened. */
        const val FORMAT = 2

        /** Kinds of the store's own (never registered by an app, never handed to one) start with this. */
        const val INTERNAL = "_"

        /** The kind of the markers retiring a device id that two devices used: id the retired device id, value "1". */
        const val RETIRED = "_retired"

        /**
         * How long a deletion marker is kept at least: 400 days from when this device got it, and after that until
         * every direct peer heard from in that time has seen it. Long enough that a device away for a month (or a
         * year: a PC in a cupboard, a phone kept for summer) still learns of the deletion and doesn't bring the item
         * back. A device silent for longer stops holding markers back. If it ever returns, it may bring back items
         * deleted while it was away: never lose something, at worst see it again. Devices nobody has heard from for
         * as long are forgotten.
         */
        const val TOMBSTONE_KEEP_MS = 400L * 24 * 60 * 60 * 1000

        /** The log is folded into the snapshot once it passes a quarter of the snapshot's size, and at least this. */
        const val MIN_LOG_BYTES = 256 * 1024

        /** One page of an answer: at most this many changes... */
        const val PAGE_CHANGES = 5_000
        /** ...and about this many bytes (2 MB, encoded). */
        const val PAGE_BYTES = 2 * 1024 * 1024
        /** A batch with more changes than this is refused. */
        const val MAX_BATCH_CHANGES = 20_000
        /** The most devices a store counts; a hello naming more gets an empty answer. */
        const val MAX_SEEN = 1_000
        /** The most pages in a row that say "more". */
        const val MAX_PAGES = 200
        /** How many of this device's latest hellos a batch may answer. */
        const val HELLOS_KEPT = 8
        /** The most the store holds (encoded): 128 MB. */
        const val MAX_STORE_BYTES = 128L * 1024 * 1024
        /** The most it keeps of kinds this build doesn't know: 32 MB. */
        const val MAX_UNKNOWN_BYTES = 32L * 1024 * 1024
        /** Changes stamped more than a year ahead of this device's time are skipped. */
        const val MAX_FUTURE_MS = 366L * 24 * 60 * 60 * 1000
        /** At most one new id a day (per peer, and in all). */
        const val REID_EVERY_MS = 24L * 60 * 60 * 1000
        /** At most three new ids in any 7 days, whoever asks. */
        const val MAX_REIDS_A_WEEK = 3
        /** The phone's store cap: 32 MB ([SyncLimits.PHONE]). */
        const val PHONE_STORE_BYTES = 32L * 1024 * 1024
        /** An incoming page's changes may add up to at most 16 MB (a page is about 2 MB, but one change may be 8 MB). */
        const val MAX_PAGE_BYTES_IN = 16L * 1024 * 1024
        /** The most paired devices a store keeps track of. */
        const val MAX_PEERS = 16
        /** The most retired device ids a store keeps. */
        const val MAX_RETIRED = 32
        /** The phone's cap on kinds its build doesn't know: 4 MB ([SyncLimits.PHONE]). */
        const val PHONE_UNKNOWN_BYTES = 4L * 1024 * 1024
        /** The longest peer key (the transport's pairing identity). */
        const val MAX_PEER_KEY = 128

        const val MAX_KIND = 64
        const val MAX_ID = 512
        const val MAX_DEVICE = 64
        /** The longest value this device writes (a playlist's order, own synced lyrics): 1 MB, encoded. */
        const val MAX_VALUE = 1_000_000
        /** Changes from other devices may be bigger (a newer Prism's limits): kept and passed on up to these. */
        const val MAX_INCOMING_VALUE = 8_000_000
        const val MAX_INCOMING_KEY = 4_096

        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        private const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
        private val GENERATION = Regex("(.*)\\.(\\d{3})-[0-9a-f]{8}")

        private fun tagOf(s: String): String =
            MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(4).joinToString("") { "%02x".format(it) }

        /** A change's size as it is sent and stored: its text fields as UTF-8 after JSON escaping, plus the rest. */
        fun sizeOf(c: Change): Long = jsonSize(c.kind) + jsonSize(c.id) + jsonSize(c.stamp.device) + (c.value?.let(::jsonSize) ?: 4) + 80L

        /** The bytes [s] takes as a JSON string's content in UTF-8 (escapes counted). */
        fun jsonSize(s: String): Int {
            var n = 0
            var i = 0
            while (i < s.length) {
                val ch = s[i]
                n += when {
                    ch == '"' || ch == '\\' -> 2
                    ch < ' ' -> 6
                    ch.code < 0x80 -> 1
                    ch.code < 0x800 -> 2
                    Character.isHighSurrogate(ch) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> { i++; 4 }
                    else -> 3
                }
                i++
            }
            return n
        }

        /**
         * Opens the store kept in [storage]; a new one is made (with a device id from [newDeviceId]) when there's
         * none. A log cut short at its end is dropped from where it tore, and the store is compacted at once so new
         * frames never follow a torn one.
         *
         * @throws SyncStoreException when the snapshot can't be read or is from a newer Prism. Nothing is changed.
         */
        @OptIn(ExperimentalSerializationApi::class)
        fun open(
            storage: SyncStorage,
            newDeviceId: () -> String = { UUID.randomUUID().toString() },
            now: () -> Long = System::currentTimeMillis,
            maxDriftMs: Long = HybridClock.MAX_DRIFT_MS,
            floorMs: Long = HybridClock.FLOOR_MS,
            limits: SyncLimits = SyncLimits(),
        ): SyncStore {
            val snap = storage.openSnapshot()?.use { input ->
                runCatching { json.decodeFromStream(Snapshot.serializer(), input) }
                    .getOrElse { e -> throw SyncStoreException("the sync snapshot can't be read", e) }
            }
            if (snap != null && snap.format > FORMAT) throw SyncStoreException("the sync snapshot is from a newer Prism (format ${snap.format})")
            val device = snap?.device ?: newDeviceId()
            require(device.isNotBlank() && device.length <= MAX_DEVICE) { "bad device id" }
            val store = SyncStore(device, storage, now, maxDriftMs, floorMs, newDeviceId, limits)
            // The clock as last written (the snapshot's, then each frame's): restored exactly, so it never runs backward.
            var lastClock: Stamp? = snap?.clock
            if (snap != null) {
                snap.items.forEach { store.items[it.key] = it }
                store.seen.putAll(snap.seen)
                snap.pending.forEach { store.pending[it.key] = it.base }
                snap.held.forEach { store.heldSince[it.key] = it.at }
                store.peers.putAll(snap.peers)
                store.heard.putAll(snap.heard)
                store.heads.putAll(snap.heads)
                store.reidAt.putAll(snap.reidAt)
                store.reids.addAll(snap.reids)
                store.epoch = snap.epoch
                store.reidDue = snap.reidDue
                snap.rebased.forEach { r -> r.list?.let { store.rebased[r.key] = it } }
                // Markers held: honored unless a live peer still uses the id; one for this very id: a new id is due.
                store.honorWaiting(now())
            }
            store.snapshotBytes = 0
            store.recount()
            store.snapshotBytes = store.totalBytes

            val log = Frames.read(storage.readLog())
            for (payload in log.payloads) {
                val frame = runCatching { json.decodeFromString(Frame.serializer(), payload.decodeToString()) }
                    .getOrElse { e -> throw SyncStoreException("a sync log frame can't be read", e) }
                // Written before the snapshot's new id (its log couldn't be cleared then): already in the snapshot.
                if (frame.epoch < store.epoch) continue
                frame.dropped.forEach(store::forget)
                frame.bases.forEach { store.pending[it.key] = it.base }
                frame.changes.forEach { store.hold(it, frame.at) }
                for ((d, n) in frame.seen) if (n > (store.seen[d] ?: 0L)) store.seen[d] = n
                frame.forget.forEach(store::dropPeer)
                if (frame.peer != null && frame.peerSeen != null) store.peers[frame.peer] = Peer(frame.peerSeen, frame.at, frame.peerDevice)
                store.retireFrom(frame.changes, frame.at)
                frame.delivered.forEach { store.pending.remove(it) }
                frame.reidDue?.let { store.reidDue = it }
                frame.rebased.forEach { r -> if (r.list == null) store.rebased.remove(r.key) else store.rebased[r.key] = r.list }
                frame.clock?.let { c -> if (lastClock == null || c > lastClock!!) lastClock = c }
            }
            store.logBytes = log.goodBytes.toLong()
            lastClock?.let(store.clock::restore)
            if (snap == null || log.torn) store.compact()
            return store
        }
    }
}
