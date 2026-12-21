package com.prism.music.sync

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** A member of an ordered list: its id (a song id) and its value (the song, as the app writes it). */
data class Member(val id: String, val value: String)

/**
 * Ordered lists (a playlist's songs) kept so that concurrent edits on two devices merge well. The rule, kept simple:
 *
 * - **Membership:** each member is its own item, of the list's entry kind, id `<listId>/<memberId>`, value `"1"`. Adding
 *   writes it, removing writes its deletion marker; last change wins per member. So songs added on two devices at the
 *   same time both stay, and a removal on one device isn't undone by the other (which never touched that member).
 * - **Value:** the member's value (the song's title, cover...) is a separate item, of kind `<entry kind>#value`, same
 *   id. Editing it never touches membership, so a new cover written on one device can't bring back a song the other
 *   removed. (A member whose value item is missing is left out of the list.)
 * - **Order:** one more item per list, of kind `<entry kind>#order`, id `<listId>`: the member ids in order. It is
 *   written only when the order isn't what the rule below already gives (a reorder, or an add in the middle). Last
 *   change wins.
 * - **The list:** members placed by the order item come first, in its order: those it names that are still in the list
 *   and were added before it was written. Then every other member, in the order they were added (by the stamp of the
 *   membership item, then id). So a plain add lands at the end, and a song added on one device while the other
 *   reordered lands at the end too.
 *
 * A list's [listId] must not contain '/'.
 */
object OrderedLists {
    /** The kind of a list kind's order items. */
    fun orderKind(entryKind: String) = "$entryKind#order"

    /** The kind of a list kind's member values. */
    fun valueKind(entryKind: String) = "$entryKind#value"

    fun entryId(listId: String, memberId: String): String {
        require('/' !in listId) { "a list id can't hold '/': $listId" }
        return "$listId/$memberId"
    }

    /** The list an entry id belongs to. */
    fun listOf(entryId: String): String = entryId.substringBefore('/')

    /** The member an entry id names. */
    fun memberOf(entryId: String): String = entryId.substringAfter('/')

    /** The list's members, in order, as [store] has them now. */
    fun members(store: SyncStore, entryKind: String, listId: String): List<Member> = synchronized(store) {
        resolve(store.scan(entryKind, "$listId/"), store.scan(valueKind(entryKind), "$listId/"), store.get(orderKind(entryKind), listId))
    }

    /**
     * Writes what it takes for [store]'s copy of the list to be exactly [members] (as the app has it): new members,
     * changed values (compared with [same]), removed members, and the order item when the rule wouldn't give this order
     * by itself. Returns the changes written (none when the list is already so).
     */
    fun set(
        store: SyncStore,
        entryKind: String,
        listId: String,
        members: List<Member>,
        same: (String, String) -> Boolean = Canonical::same,
    ): List<Change> = synchronized(store) {
        val wanted = members.distinctBy { it.id }
        val entries = store.scan(entryKind, "$listId/").associateBy { memberOf(it.id) }
        val values = store.scan(valueKind(entryKind), "$listId/").associateBy { memberOf(it.id) }
        val order = store.get(orderKind(entryKind), listId)
        val edits = ArrayList<Edit>()
        val ids = HashSet<String>()
        for (m in wanted) {
            ids += m.id
            val eid = entryId(listId, m.id)
            // A new member (or one back after a removal): added after the order item, so it lands at the end.
            if (entries[m.id]?.value == null) edits += Edit(entryKind, eid, PRESENT, after = order?.stamp)
            val v = values[m.id]?.value
            if (v == null || !same(v, m.value)) edits += Edit(valueKind(entryKind), eid, m.value)
        }
        for ((id, c) in entries) if (c.value != null && id !in ids) {
            edits += Edit(entryKind, entryId(listId, id), null)
            if (values[id]?.value != null) edits += Edit(valueKind(entryKind), entryId(listId, id), null)
        }
        val out = ArrayList(store.write(edits))
        val now = members(store, entryKind, listId).map { it.id }
        val target = wanted.map { it.id }
        if (now != target) {
            val latest = (store.scan(entryKind, "$listId/").map { it.stamp } + listOfNotNull(store.get(orderKind(entryKind), listId)?.stamp)).maxOrNull()
            out += store.put(orderKind(entryKind), listId, ids(target), after = latest)
        }
        out
    }

    /**
     * Puts the app's own edits ([app] against [base], the list before the incoming changes) on top of the store's
     * merged list, when the app changed a list while incoming changes to it were waiting: songs the app added or
     * removed, new values, and its order if it moved songs. Incoming changes the app didn't touch stay.
     */
    fun rebase(
        store: SyncStore,
        entryKind: String,
        listId: String,
        base: List<Member>,
        app: List<Member>,
        same: (String, String) -> Boolean = Canonical::same,
    ): List<Change> = synchronized(store) {
        val before = base.associateBy { it.id }
        val now = app.distinctBy { it.id }
        val ids = now.mapTo(HashSet()) { it.id }
        val order = store.get(orderKind(entryKind), listId)
        val edits = ArrayList<Edit>()
        for (m in now) {
            val eid = entryId(listId, m.id)
            val b = before[m.id]
            if (b == null) {
                if (store.value(entryKind, eid) == null) edits += Edit(entryKind, eid, PRESENT, after = order?.stamp)
                val v = store.value(valueKind(entryKind), eid)
                if (v == null || !same(v, m.value)) edits += Edit(valueKind(entryKind), eid, m.value)
            } else if (!same(b.value, m.value)) {
                edits += Edit(valueKind(entryKind), eid, m.value)
            }
        }
        for (b in base) if (b.id !in ids) {
            val eid = entryId(listId, b.id)
            if (store.value(entryKind, eid) != null) edits += Edit(entryKind, eid, null)
            if (store.value(valueKind(entryKind), eid) != null) edits += Edit(valueKind(entryKind), eid, null)
        }
        val out = ArrayList(store.write(edits))
        val common = before.keys.intersect(ids)
        if (base.map { it.id }.filter { it in common } != now.map { it.id }.filter { it in common }) {
            val latest = (store.scan(entryKind, "$listId/").map { it.stamp } + listOfNotNull(store.get(orderKind(entryKind), listId)?.stamp)).maxOrNull()
            out += store.put(orderKind(entryKind), listId, ids(now.map { it.id }), after = latest)
        }
        out
    }

    /** The list from its membership items, value items and order item (see the rule above). */
    fun resolve(entries: List<Change>, values: List<Change>, order: Change?): List<Member> {
        class Live(val id: String, val value: String, val added: Stamp)
        val valueOf = values.associate { memberOf(it.id) to it.value }
        val live = LinkedHashMap<String, Live>()
        for (c in entries) {
            if (c.value == null) continue
            val id = memberOf(c.id)
            val v = valueOf[id] ?: continue
            live[id] = Live(id, v, c.stamp)
        }
        val out = ArrayList<Member>(live.size)
        val placed = HashSet<String>()
        val orderStamp = order?.stamp
        if (orderStamp != null) {
            for (id in order.value?.let(::ids).orEmpty()) {
                val m = live[id] ?: continue
                if (m.added < orderStamp && placed.add(id)) out += Member(id, m.value)
            }
        }
        live.values.filter { it.id !in placed }.sortedWith(compareBy<Live>({ it.added }, { it.id })).forEach { out += Member(it.id, it.value) }
        return out
    }

    /** A membership item's value. */
    const val PRESENT = "1"

    private val json = Json { ignoreUnknownKeys = true }
    private val idList = ListSerializer(String.serializer())

    private fun ids(list: List<String>): String = json.encodeToString(idList, list)
    private fun ids(text: String): List<String> = runCatching { json.decodeFromString(idList, text) }.getOrDefault(emptyList())
}
