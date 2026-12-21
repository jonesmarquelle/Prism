package com.prism.music.sync

/**
 * A kind's rule for the first exchange with a new peer ([Seeding]): where both devices hold an item with different values,
 * true keeps this device's, false takes the other's, null leaves it to the later change. It must answer the same from
 * both sides (`keepOurs(a, b) == !keepOurs(b, a)` whenever it isn't null), or the two would each keep their own.
 */
interface SeedRule {
    fun keepOurs(id: String, ours: String, theirs: String): Boolean?
}

/** Whose Looks and settings win where both devices have one, in a first exchange ([SyncRunner.firstSync]'s takeTheirs). */
enum class LookSide { BY_STAMP, OURS, THEIRS }

/**
 * The first exchange between two devices that never synced (owner's decision, 14 Dec): they may already share data
 * (Bring, a backup), and that exchange only adds, as Bring does. Before a new peer's batch is applied:
 *
 * - An item the other device deleted that this one holds: kept. It's written again here, above the deletion, so it goes
 *   back to the other device too.
 * - An item this one deleted that the other holds: taken, above this device's deletion, into the app as well.
 * - An item both hold with different values: by the kind's [SeedRule] (playlists: the copy changed last), Looks and
 *   settings by [LookSide], everything else by the later change (the engine's own rule, nothing to do here).
 *
 * Plays and a playlist's songs are a union already (one item each). So nothing is deleted on either side by a first
 * exchange; deletions made after it sync as usual.
 */
object Seeding {
    /**
     * What [prepare] did: this device's items written again (they go back to the other), and the other's taken, by kind;
     * [settle]: lists whose owner was settled by its kind's rule, with the order of the copy that won ([settle] puts it
     * back once the batch is in: the union of both copies' songs, the winner's first in its order).
     */
    data class Result(val keptBack: Int, val taken: Map<String, Int>, val settle: List<Settle> = emptyList()) {
        companion object { val NONE = Result(0, emptyMap()) }
    }

    /**
     * A list ([kind], [listId]) whose order follows the copy that won: [order], its member ids in that copy's order, or
     * null when the other device's copy won (its order is read from all the pages it sent, at [settle]).
     */
    data class Settle(val kind: String, val listId: String, val order: List<String>?)

    /**
     * Prepares [store] (and the app, for what it takes) for [batch] from a new peer. Items of the kinds in [off] (switched
     * off here: likes while signed in) are left as they are, neither taken nor kept.
     */
    fun prepare(store: SyncStore, kinds: List<DataKind>, batch: SyncBatch, look: LookSide = LookSide.BY_STAMP, off: Set<String> = emptySet()): Result {
        val registers = kinds.filterIsInstance<RegisterKind>().associateBy { it.name }
        val lists = kinds.filterIsInstance<ListKind>().associateBy { it.name }
        val incoming = HashMap<ItemKey, Change>()
        for (c in batch.changes) if (Merge.wins(c, incoming[c.key])) incoming[c.key] = c

        val keep = ArrayList<Edit>()
        val adopt = ArrayList<Edit>()
        val settle = ArrayList<Settle>()
        /** The lists [key] owns follow the copy that won (ours as the store has it now, or theirs as the batch has it). */
        fun follow(key: ItemKey, ours: Boolean) {
            for (l in lists.values) {
                if (l.parent != key.kind || '/' in key.id) continue
                settle += Settle(l.name, key.id, if (ours) OrderedLists.members(store, l.name, key.id).map { it.id } else null)
            }
        }
        for ((key, c) in incoming) {
            if (key.kind in off) continue
            val ours = store.get(key.kind, key.id) ?: continue
            if (ours.value == c.value) continue
            val oursValue = ours.value
            val theirsValue = c.value
            when {
                theirsValue == null -> if (c.stamp > ours.stamp) keep += Edit(key.kind, key.id, oursValue, after = c.stamp)
                oursValue == null -> if (ours.stamp > c.stamp) adopt += Edit(key.kind, key.id, theirsValue, after = ours.stamp)
                else -> {
                    val oursWins = rule(key, oursValue, theirsValue, registers, look) ?: continue
                    follow(key, oursWins)
                    if (oursWins && c.stamp > ours.stamp) keep += Edit(key.kind, key.id, oursValue, after = c.stamp)
                    else if (!oursWins && ours.stamp > c.stamp) adopt += Edit(key.kind, key.id, theirsValue, after = ours.stamp)
                }
            }
        }
        if (keep.isEmpty() && adopt.isEmpty()) return if (settle.isEmpty()) Result.NONE else Result(0, emptyMap(), settle)

        // What's taken goes into the app first (a kind that fails leaves this device's own: nothing lost), then the store.
        val adoptedRegisters = adopt.filter { it.kind in registers }
        adoptedRegisters.groupBy { it.kind }.forEach { (kind, edits) -> registers.getValue(kind).applyIncoming(edits.associate { it.id to it.value }) }
        store.write(keep + adopt)
        val touched = LinkedHashMap<String, MutableSet<String>>()
        for (e in adopt) {
            val entryKind = e.kind.substringBefore('#')
            val k = lists[entryKind] ?: continue
            touched.getOrPut(k.name) { LinkedHashSet() } += if (e.kind == OrderedLists.orderKind(entryKind)) e.id else OrderedLists.listOf(e.id)
        }
        for ((kind, ids) in touched) lists.getValue(kind).applyIncoming(ids.associateWith { OrderedLists.members(store, kind, it) })
        return Result(keep.size, adopt.groupingBy { it.kind.substringBefore('#') }.eachCount(), settle)
    }

    /**
     * After the whole batch is in (every page): each list of [settles] is put in the order of the copy that won, the other
     * copy's songs after it (none goes). [theirs]: the other device's changes, every page of them (its copy's order is
     * read from them). Written as this device's change (it goes to the other device) and delivered to the app. Returns
     * how many lists changed.
     */
    fun settle(store: SyncStore, kinds: List<DataKind>, settles: List<Settle>, theirs: List<Change> = emptyList()): Int {
        val lists = kinds.filterIsInstance<ListKind>().associateBy { it.name }
        var n = 0
        for (s in settles) {
            val kind = lists[s.kind] ?: continue
            if (store.value(kind.parent ?: continue, s.listId) == null) continue
            val order = s.order ?: theirOrder(theirs, s.kind, s.listId)
            val now = OrderedLists.members(store, s.kind, s.listId)
            val byId = now.associateBy { it.id }
            val target = order.mapNotNull { byId[it] } + now.filter { it.id !in order }
            if (target.map { it.id } == now.map { it.id }) continue
            OrderedLists.set(store, s.kind, s.listId, target)
            kind.applyIncoming(mapOf(s.listId to OrderedLists.members(store, s.kind, s.listId)))
            n++
        }
        return n
    }

    /** The other device's copy of a list, from what it sent: its member ids in order. */
    private fun theirOrder(theirs: List<Change>, entryKind: String, listId: String): List<String> {
        val entries = HashMap<ItemKey, Change>()
        var orderItem: Change? = null
        for (c in theirs) {
            if (c.kind == entryKind && OrderedLists.listOf(c.id) == listId) { if (Merge.wins(c, entries[c.key])) entries[c.key] = c }
            else if (c.kind == OrderedLists.orderKind(entryKind) && c.id == listId && Merge.wins(c, orderItem)) orderItem = c
        }
        // Only the order matters here: each live entry stands in for its own value.
        val live = entries.values.sortedBy { it.id }
        return OrderedLists.resolve(live, live.filter { it.value != null }.map { it.copy(kind = OrderedLists.valueKind(entryKind)) }, orderItem).map { it.id }
    }

    private fun rule(key: ItemKey, ours: String, theirs: String, registers: Map<String, RegisterKind>, look: LookSide): Boolean? {
        if (key.kind == SyncKinds.SETTING || key.kind == SyncKinds.LOOK) {
            when (look) {
                LookSide.OURS -> return true
                LookSide.THEIRS -> return false
                LookSide.BY_STAMP -> {}
            }
        }
        return (registers[key.kind] as? SeedRule)?.keepOurs(key.id, ours, theirs)
    }
}
