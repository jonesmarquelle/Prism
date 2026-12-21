package com.prism.music.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * A sort of data that syncs, as an app registers it with [SyncEngine]: how its rows become changes, and how changes from
 * other devices go back into the app's own store. Two shapes: [RegisterKind] (each item one value) and [ListKind]
 * (ordered lists of members). The app's store stays the truth the app reads; the sync store only follows it.
 */
sealed interface DataKind {
    /** The kind's name: [Change.kind] of its items (see [SyncKinds]). At most 58 characters, no '#'. */
    val name: String

    /**
     * Whether two values mean the same: [SyncEngine.scan] writes a change only when the app's value and the store's
     * differ by this. By default JSON is compared with keys sorted and null members left out ([Canonical]). Override it
     * when the phone and the desktop spell the same thing differently in other ways (a default left out on one side).
     */
    fun same(a: String, b: String): Boolean = Canonical.same(a, b)
}

/** Items that each hold one value (a saved album, a lyric offset, a play). Last change wins per item. */
interface RegisterKind : DataKind {
    /**
     * The app's items now, id → value, for [SyncEngine.scan]. Anything different from the sync store is written as this
     * device's change, and an item gone from here is written as a deletion. Null when the app writes every change
     * through [SyncStore.put] / [SyncStore.delete] itself (plays: too many to list each time); scan then skips the kind.
     */
    fun rows(): Map<String, String>?

    /** Items changed by other devices: write them into the app's store. A null value: the item was deleted. */
    fun applyIncoming(changed: Map<String, String?>)
}

/** Ordered lists of members (a playlist's songs), merged by the rule in [OrderedLists]. */
interface ListKind : DataKind {
    /**
     * The [RegisterKind] whose items own these lists (`playlist` for `playlist.song`), or null. A list is deleted by
     * deleting its owner. A list whose owner is deleted (or not known yet) is not delivered. When the owner comes back
     * (edited on another device after it was deleted here), its list is delivered again whole.
     */
    val parent: String?

    /**
     * The app's lists now, list id → members in order, for [SyncEngine.scan]. Only the lists given are compared: a list
     * missing here is left as it is (delete a list through its [parent]). Null: scan skips the kind.
     */
    fun lists(): Map<String, List<Member>>?

    /** Lists changed by other devices, each whole and in order: make the app's copy exactly this. */
    fun applyIncoming(changed: Map<String, List<Member>>)
}

/**
 * A kind with items whose deliveries keep failing. Those items wait in the sync store and are retried on every receive
 * and scan. The kind's other items sync as usual.
 */
data class Quarantined(
    val kind: String,
    val failures: Int,
    val error: String,
    val waiting: Int,
    /** Why the latest of them is held. */
    val reason: HeldReason = HeldReason.OTHER,
)

/** Why an item is held back ([SyncEngine.heldItems]): switch on it in the UI, not on the message. */
enum class HeldReason {
    /** The sync store is at its cap ([SyncLimits.maxStoreBytes]): the app's change waits until there's room. */
    STORE_FULL,
    /** Another device's change is too big for this build (from a newer Prism): kept and passed on, not shown. */
    TOO_BIG_FOR_THIS_BUILD,
    /** The app's own row (or list) is over this build's sync limits (an id over 512 characters, a value over 1 MB). */
    TOO_BIG_TO_SYNC,
    /** The app's [RegisterKind.applyIncoming] / [ListKind.applyIncoming] threw for it. */
    APP_REFUSED,
    /** Anything else (a write that failed). */
    OTHER,
}

/** One held item: [reason], the message (as [SyncEngine.quarantinedItems] gives it), and how many tries failed. */
data class HeldItem(val reason: HeldReason, val message: String, val failures: Int)

/**
 * The sync engine of one device: its [store] and the [kinds] the app registered (owners before their lists).
 *
 * - [scan]: the app's rows → local changes. Call it about 5 s after a change, and before every exchange. It first
 *   delivers anything still [SyncStore.pending], and skips the items (and lists) that still have changes waiting to
 *   reach the app, so it never writes back an old value over one that came in.
 * - An exchange between devices A and B (the transport carries the messages, sealed):
 *   1. A sends `A.hello()`.
 *   2. B answers `B.answer(helloA)`, one page (a [SyncBatch]), and sends `B.hello()` with it.
 *   3. A calls `A.receive(page)`. While `page.more`, A sends a new `A.hello()` and B answers it with the next page.
 *   4. The same the other way round: A answers B's hello, B receives, page by page.
 *   Any step may fail or be cut off: each page lands whole or not at all, and the next exchange picks up from there.
 * - [receive] writes the page to the sync store first, then hands what won to the kinds, item by item where needed.
 *   - An item (or list) the kind can't take stays pending and is retried later. The rest goes on, and
 *     [quarantined] says which kind and why.
 *   - At delivery, an item the app changed since the incoming change arrived keeps the app's value: it is written as
 *     this device's newer change, never overwritten.
 *   - [RegisterKind.applyIncoming] and [ListKind.applyIncoming] must be idempotent: after a failure an item may be
 *     handed over again.
 *
 * Changes of kinds this app doesn't know (from a newer Prism) are kept, passed on, and delivered once a build that
 * knows the kind registers it.
 */
class SyncEngine(val store: SyncStore, kinds: List<DataKind>) {
    private val registers: Map<String, RegisterKind>
    private val lists: Map<String, ListKind>
    private val failures = LinkedHashMap<ItemKey, HeldItem>()
    /** App rows (or lists) [scan] can't write: over this build's limits. Tried again on every scan. */
    private val refused = LinkedHashMap<ItemKey, HeldItem>()

    init {
        val names = kinds.map { it.name }
        require(names.size == names.toSet().size) { "a kind is registered twice" }
        require(names.all { it.isNotEmpty() && it.length <= SyncStore.MAX_KIND - 6 && '#' !in it && !it.startsWith(SyncStore.INTERNAL) }) { "bad kind name" }
        registers = kinds.filterIsInstance<RegisterKind>().associateBy { it.name }
        lists = kinds.filterIsInstance<ListKind>().associateBy { it.name }
        store.listParents = lists.values.mapNotNull { k -> k.parent?.let { k.name to it } }.toMap()
        store.knownKinds = registers.keys + lists.keys.flatMap { listOf(it, OrderedLists.valueKind(it), OrderedLists.orderKind(it)) }
    }

    /** The app's rows of every kind (or of [only]) written as this device's changes; the changes written. */
    @Synchronized
    fun scan(only: Collection<String>? = null): List<Change> {
        runCatching { deliverPending() }
        val waiting = store.pending()
        val out = ArrayList<Change>()
        for (k in registers.values) {
            if (only != null && k.name !in only) continue
            val rows = k.rows() ?: continue
            refused.keys.removeAll { it.kind == k.name }
            val have = store.live(k.name)
            val edits = ArrayList<Edit>()
            for ((id, v) in rows) {
                val key = ItemKey(k.name, id)
                if (key in waiting) continue
                val h = have[id]
                if (h != null && k.same(h, v)) continue
                if (store.writable(k.name, id, v)) edits += Edit(k.name, id, v) else refused[key] = HeldItem(HeldReason.TOO_BIG_TO_SYNC, TOO_BIG, 1)
            }
            for (id in have.keys) if (id !in rows && ItemKey(k.name, id) !in waiting) edits += Edit(k.name, id, null)
            // Deletions first: when the store is full they make room for the rest.
            for (chunk in chunks(edits.sortedBy { it.value != null })) out += writeOrHold(chunk)
        }
        val waitingLists = waiting.mapNotNullTo(HashSet()) { key -> listOwning(key.kind)?.let { it.name to listIdOf(key) } }
        for (k in lists.values) {
            if (only != null && k.name !in only) continue
            val all = k.lists() ?: continue
            refused.keys.removeAll { it.kind == k.name }
            for ((listId, members) in all) {
                if ((k.name to listId) in waitingLists || (k.parent != null && ItemKey(k.parent!!, listId) in waiting)) continue
                try { out += OrderedLists.set(store, k.name, listId, members, k::same) }
                catch (e: IllegalArgumentException) { refused[ItemKey(k.name, listId)] = HeldItem(HeldReason.TOO_BIG_TO_SYNC, e.message ?: TOO_BIG, 1) }
                catch (e: SyncStoreFullException) { refused[ItemKey(k.name, listId)] = HeldItem(HeldReason.STORE_FULL, FULL, 1) }
            }
        }
        return out
    }

    /** Writes [chunk]; if the store would be over its cap, each edit on its own, holding back those that don't fit. */
    private fun writeOrHold(chunk: List<Edit>): List<Change> = try {
        store.write(chunk)
    } catch (e: SyncStoreFullException) {
        chunk.flatMap { e1 ->
            try { store.write(listOf(e1)) } catch (f: SyncStoreFullException) { refused[ItemKey(e1.kind, e1.id)] = HeldItem(HeldReason.STORE_FULL, FULL, 1); emptyList() }
        }
    }

    /** This device's first message of an exchange (and of each further page). */
    fun hello(peerKey: String): SyncHello = store.hello(peerKey)

    /** One page of the answer to another device's hello: what it hasn't seen. */
    fun answer(hello: SyncHello, peerKey: String, maxChanges: Int = store.limits.pageChanges, maxBytes: Int = store.limits.pageBytes): SyncBatch =
        store.batchFor(hello, peerKey, maxChanges, maxBytes)

    /**
     * Applies a page from the other device (its answer to this device's [hello]) and delivers what won to the kinds.
     * Returns the changes that won. When [SyncBatch.more] is set, ask again with a new [hello]. A page that landed is
     * never reported as failed: a kind that can't take its part keeps it pending ([quarantined]).
     *
     * @throws SyncRefusedException when the page isn't an answer to this device's hello, or is over the limits
     *   (nothing applied).
     */
    @Synchronized
    fun receive(batch: SyncBatch, peerKey: String): List<Change> {
        val won = store.apply(batch, peerKey)
        runCatching { deliverPending() }
        return won
    }

    /** Kinds with items whose deliveries keep failing, for the UI ("Some playlists couldn't be updated: ..."). */
    @Synchronized fun quarantined(): List<Quarantined> =
        heldItems().entries.groupBy { it.key.kind }.map { (kind, list) ->
            Quarantined(kind, list.maxOf { it.value.failures }, list.last().value.message, list.size, list.last().value.reason)
        }

    /**
     * The items (a list: its kind and list id) whose deliveries keep failing, and the app's rows this build can't sync
     * (over its limits), with the last error.
     */
    @Synchronized fun quarantinedItems(): Map<ItemKey, String> = heldItems().mapValues { it.value.message }

    /** The same items as [quarantinedItems], each with a typed [HeldReason] for the UI. */
    @Synchronized fun heldItems(): Map<ItemKey, HeldItem> = LinkedHashMap(failures).apply { putAll(refused) }

    /**
     * Hands every pending change to its kind, item by item where needed. An item the app changed since the change
     * arrived keeps the app's value (written as this device's newer change). Returns true when nothing is left
     * waiting for a registered kind.
     */
    @Synchronized
    fun deliverPending(): Boolean {
        val keys = store.pending()
        if (keys.isEmpty()) { failures.clear(); return true }
        val byKind = keys.groupBy { it.kind }
        val done = HashSet<ItemKey>()
        val failedParents = HashSet<ItemKey>()

        for (k in registers.values) {
            val pend = byKind[k.name] ?: continue
            val rows = k.rows()
            val give = LinkedHashMap<String, String?>()
            val local = ArrayList<Edit>()
            for (key in pend) {
                val incoming = store.value(k.name, key.id)
                // Too big for this build (a newer Prism's): kept and passed on, never handed to the app.
                if (!store.writable(k.name, key.id, incoming)) { fail(key, NEWER, HeldReason.TOO_BIG_FOR_THIS_BUILD); continue }
                if (rows == null) { give[key.id] = incoming; continue }
                val app = rows[key.id]
                when {
                    same(k, app, incoming) -> done += key
                    !same(k, app, store.pendingBase(key)?.value) ->
                        // Changed in the app since this came in: the app's value is the newer edit (if it can be written).
                        if (store.writable(k.name, key.id, app)) local += Edit(k.name, key.id, app, after = store.get(k.name, key.id)?.stamp)
                        else fail(key, TOO_BIG, HeldReason.TOO_BIG_TO_SYNC)
                    else -> give[key.id] = incoming
                }
            }
            for (chunk in chunks(local)) {
                val keys = chunk.map { ItemKey(it.kind, it.id) }
                if (attempt(keys.first(), writing = true) { store.write(chunk) }) { done += keys; keys.forEach { failures.remove(it) } }
            }
            if (give.isEmpty()) continue
            val ok = runCatching { k.applyIncoming(give) }.isSuccess
            for ((id, v) in give) {
                val key = ItemKey(k.name, id)
                if (ok || attempt(key) { k.applyIncoming(mapOf(id to v)) }) { done += key; failures.remove(key) }
            }
        }

        for (k in lists.values) {
            val touched = LinkedHashSet<String>()
            val keysOf = HashMap<String, MutableList<ItemKey>>()
            for (kind in listOf(k.name, OrderedLists.valueKind(k.name), OrderedLists.orderKind(k.name))) {
                byKind[kind]?.forEach { key -> val l = listIdOf(key); touched += l; keysOf.getOrPut(l) { ArrayList() } += key }
            }
            val parent = k.parent
            if (parent != null) byKind[parent]?.forEach { if (store.value(parent, it.id) != null) touched += it.id }
            if (touched.isEmpty()) continue
            val apps = k.lists()
            for (listId in touched) {
                val listKeys = keysOf[listId].orEmpty()
                // A list whose owner is deleted (or not here yet) has nowhere to go: it comes whole when the owner does.
                if (parent != null && store.value(parent, listId) == null) { done += listKeys; continue }
                var incoming = OrderedLists.members(store, k.name, listId)
                val app = apps?.get(listId)
                val listKey = ItemKey(k.name, listId)
                if (app != null) {
                    if (sameList(k, app, incoming)) { done += listKeys; failures.remove(listKey); store.setRebased(listKey, null); continue }
                    // The app's edits since: against the list before the incoming changes, or, once rebased, against
                    // the app's list then (so a list that keeps failing isn't written again on every try).
                    val base = store.rebasedFrom(listKey)?.let(::decodeList) ?: baseMembers(k.name, listId)
                    if (!sameList(k, app, base)) {
                        // Changed in the app since this came in: its own edits go in on top, then the merged list goes back.
                        val rebased = attempt(listKey, writing = true) { OrderedLists.rebase(store, k.name, listId, base, app, k::same) }
                        if (!rebased) { if (parent != null) failedParents += ItemKey(parent, listId); continue }
                        store.setRebased(listKey, encodeList(app))
                        incoming = OrderedLists.members(store, k.name, listId)
                    }
                }
                if (incoming.any { !store.writable(OrderedLists.valueKind(k.name), OrderedLists.entryId(listId, it.id), it.value) }) {
                    fail(listKey, NEWER, HeldReason.TOO_BIG_FOR_THIS_BUILD)
                    if (parent != null) failedParents += ItemKey(parent, listId)
                    continue
                }
                val delivered = attempt(listKey) { k.applyIncoming(mapOf(listId to incoming)) }
                if (delivered) { done += listKeys; store.setRebased(listKey, null) }
                else if (parent != null) failedParents += ItemKey(parent, listId)
            }
        }

        // An owner (a playlist) is done once its own kind and its lists have it.
        val finished = done - failedParents
        if (finished.isNotEmpty()) store.delivered(finished)
        val left = store.pending()
        fun stillWaiting(f: ItemKey) = left.any { it == f || (listOwning(it.kind)?.name == f.kind && listIdOf(it) == f.id) }
        failures.keys.retainAll(::stillWaiting)
        for (key in store.rebasedKeys()) if (!stillWaiting(key)) store.setRebased(key, null)
        return left.none { it.kind in registers || listOwning(it.kind) != null }
    }

    /** Runs [block] for [key]; a failure holds the item, as the app refusing it or (when [writing]) as a write that failed. */
    private fun attempt(key: ItemKey, writing: Boolean = false, block: () -> Unit): Boolean = try {
        block()
        failures.remove(key)
        true
    } catch (e: Exception) {
        val reason = when {
            !writing -> HeldReason.APP_REFUSED
            e is SyncStoreFullException -> HeldReason.STORE_FULL
            e is IllegalArgumentException -> HeldReason.TOO_BIG_TO_SYNC
            else -> HeldReason.OTHER
        }
        fail(key, e.message ?: e.javaClass.simpleName, reason)
        false
    }

    private fun fail(key: ItemKey, error: String, reason: HeldReason) {
        failures[key] = HeldItem(reason, error, (failures[key]?.failures ?: 0) + 1)
    }

    private fun same(k: DataKind, a: String?, b: String?) = if (a == null || b == null) a == b else k.same(a, b)

    private fun sameList(k: DataKind, a: List<Member>, b: List<Member>) =
        a.size == b.size && a.indices.all { a[it].id == b[it].id && k.same(a[it].value, b[it].value) }

    /** The list as it was before its pending changes came in. */
    private fun baseMembers(kind: String, listId: String): List<Member> {
        fun before(c: Change): Change? = if (c.key in store.pending()) store.pendingBase(c.key) else c
        val entries = store.scan(kind, "$listId/").mapNotNull(::before)
        val values = store.scan(OrderedLists.valueKind(kind), "$listId/").mapNotNull(::before)
        val order = store.get(OrderedLists.orderKind(kind), listId)?.let(::before)
        return OrderedLists.resolve(entries, values, order)
    }

    private fun listIdOf(key: ItemKey) = if (key.kind.endsWith("#order")) key.id else OrderedLists.listOf(key.id)

    private fun listOwning(kind: String): ListKind? =
        lists[kind] ?: lists[kind.removeSuffix("#value")]?.takeIf { kind.endsWith("#value") }
            ?: lists[kind.removeSuffix("#order")]?.takeIf { kind.endsWith("#order") }

    /** A list as the store keeps it for [SyncStore.rebasedFrom]: `[[id, value], ...]`. */
    private fun encodeList(list: List<Member>): String =
        JsonArray(list.map { JsonArray(listOf(JsonPrimitive(it.id), JsonPrimitive(it.value))) }).toString()

    private fun decodeList(text: String): List<Member>? = runCatching {
        Json.parseToJsonElement(text).jsonArray.map { e -> val a = e.jsonArray; Member(a[0].jsonPrimitive.content, a[1].jsonPrimitive.content) }
    }.getOrNull()

    private companion object {
        const val TOO_BIG = "over this build's sync limits (id or value too long)"
        const val FULL = "the sync store is full: waits until there's room"
        const val NEWER = "too big for this build (from a newer Prism): kept and passed on, not shown"
    }

    /** Edits in frames of at most about [SyncStore.PAGE_BYTES] (each frame lands whole). */
    private fun chunks(edits: List<Edit>): List<List<Edit>> {
        val out = ArrayList<List<Edit>>()
        var cur = ArrayList<Edit>()
        var bytes = 0L
        for (e in edits) {
            val size = SyncStore.jsonSize(e.kind) + SyncStore.jsonSize(e.id) + (e.value?.let(SyncStore::jsonSize) ?: 0) + 80L
            if (cur.isNotEmpty() && bytes + size > SyncStore.PAGE_BYTES) { out += cur; cur = ArrayList(); bytes = 0 }
            cur += e
            bytes += size
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }
}
