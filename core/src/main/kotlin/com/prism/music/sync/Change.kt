package com.prism.music.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import kotlinx.serialization.ExperimentalSerializationApi
import java.security.MessageDigest

/**
 * One change to one item, as every device keeps and sends it.
 *
 * - [kind]: what sort of item it is (a [DataKind]'s name, e.g. `playlist`, `play`; see [SyncKinds]).
 * - [id]: the item's id within its kind. Stable across devices (a playlist's id, a song's YouTube id, ...).
 * - [stamp]: when, by the [HybridClock] of the device that made it; [Stamp.device] is that device ([origin]).
 * - [seq]: the change's number in its origin device's own log (1, 2, 3, ...): what version vectors count.
 * - [value]: the item's whole new value, as text the kind's adapter writes and reads (usually JSON); null is a
 *   deletion marker (a tombstone).
 *
 * For each item the change with the highest stamp wins ([Merge.wins]).
 */
@Serializable
data class Change(
    val seq: Long,
    val kind: String,
    val id: String,
    val stamp: Stamp,
    val value: String? = null,
) {
    /** The device that made this change. */
    val origin: String get() = stamp.device

    /** A deletion marker. */
    val deleted: Boolean get() = value == null

    val key: ItemKey get() = ItemKey(kind, id)
}

/** An item's address: its kind and its id. Ordered by kind, then id (so one kind's items, or one list's, sit together). */
@Serializable
data class ItemKey(val kind: String, val id: String) : Comparable<ItemKey> {
    override fun compareTo(other: ItemKey): Int = kind.compareTo(other.kind).let { if (it != 0) it else id.compareTo(other.id) }
    override fun toString() = "$kind/$id"
}

/**
 * What a device has seen: for each origin device, the highest [Change.seq] it holds from it (or has something newer
 * for every item that change touched). Missing devices count as 0.
 */
typealias VersionVector = Map<String, Long>

/** The two vectors joined (the higher count for each device). */
fun VersionVector.join(other: VersionVector): VersionVector {
    if (other.isEmpty()) return this
    val out = HashMap(this)
    for ((d, n) in other) if (n > (out[d] ?: 0L)) out[d] = n
    return out
}

/** The merge rules every device runs the same way. */
object Merge {
    /** Whether [incoming] replaces [current] for its item: the higher stamp wins; a missing item takes anything. */
    fun wins(incoming: Change, current: Change?): Boolean = current == null || incoming.stamp > current.stamp
}

// ---------------------------------------------------------------- The exchange's two messages

/**
 * The first message of an exchange: who this is and what it has seen. The other side answers with a [SyncBatch] of
 * everything the sender of the hello is missing ([SyncStore.batchFor]).
 */
@Serializable
data class SyncHello(
    val device: String,
    val seen: Map<String, Long>,
    val protocol: Int = PROTOCOL,
    /**
     * Retired device ids (two devices used them) → a digest of the changes made under each that the sender holds. The
     * answering side sends its changes under such an id only when its own digest differs (so a gappy run of an old id is
     * filled in from every peer, and nothing is sent once both hold the same). The ids' entries in [seen] count only the
     * current exchange's progress.
     */
    val retired: Map<String, String> = emptyMap(),
) {
    /** What a [SyncBatch] answering this hello carries in [SyncBatch.answers]: a hash of the device, protocol and vector. */
    fun fingerprint(): String {
        val text = buildString {
            append(protocol).append('|').append(device)
            seen.toSortedMap().forEach { (d, n) -> append('|').append(d).append('=').append(n) }
            if (retired.isNotEmpty()) retired.toSortedMap().forEach { (d, h) -> append("|r:").append(d).append('=').append(h) }
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
        return digest.take(12).joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** The exchange's format. A side that gets a higher one than it knows sends nothing and applies nothing. */
        const val PROTOCOL = 2
    }
}

/**
 * The changes one device sends another, as one page: changes it holds that the other hasn't seen, by origin and seq.
 *
 * - [answers]: the [SyncHello.fingerprint] of the hello it answers. A device applies only answers to its own recent
 *   hellos.
 * - [more]: true when this is not the last page. The receiver then sends a new hello and asks again.
 * - [seen]: the sender's vector. It is sent on the last page only (empty while [more]).
 * - [yourHead]: the receiver's own latest change as the sender holds it, when the sender has the same number. If the
 *   receiver's own change with that number is a different one, another device is writing under its id.
 *
 * Applying it ([SyncStore.apply]) is all or nothing, and applying it twice changes nothing the second time.
 */
@Serializable
data class SyncBatch(
    val device: String,
    val changes: List<Change>,
    val seen: Map<String, Long>,
    val protocol: Int = SyncHello.PROTOCOL,
    val answers: String? = null,
    val more: Boolean = false,
    val yourHead: Head? = null,
)

/** A device's latest change: its number, stamp, and a short hash of what it changed ([of]). */
@Serializable
data class Head(val seq: Long, val stamp: Stamp, val digest: String = "") {
    companion object {
        fun of(c: Change): Head {
            val d = MessageDigest.getInstance("SHA-256").digest((c.kind + "\u0000" + c.id + "\u0000" + (c.value ?: "\u0001")).toByteArray())
            return Head(c.seq, c.stamp, d.take(8).joinToString("") { "%02x".format(it) })
        }
    }
}

/**
 * A batch was refused: not an answer to this device's hello, malformed, or over the limits. Nothing was applied.
 * [reason] says which, for the UI (switch on it, not on the message, whose wording may change).
 */
class SyncRefusedException(message: String, val reason: Reason = Reason.OTHER) : Exception(message) {
    enum class Reason {
        /** The page would grow the sync store past [SyncLimits.maxStoreBytes]. */
        STORE_FULL,
        /** More than [SyncLimits.maxPages] pages in a row said "more". */
        TOO_MANY_PAGES,
        /** The page would take this device past [SyncLimits.maxDevices] devices. */
        TOO_MANY_DEVICES,
        /** More than [SyncLimits.maxBatchChanges] changes, or more than [SyncLimits.maxPageBytes] bytes, in one page. */
        PAGE_TOO_BIG,
        /** The sender runs a newer Prism (a newer exchange protocol): update Prism on THIS device. */
        NEWER_PROTOCOL,
        /** The sender runs an older Prism (an older exchange protocol): update Prism on the OTHER device. */
        OLDER_PROTOCOL,
        /** Anything else: not an answer to this device's hello, a bad device id or peer key. */
        OTHER,
    }
}

/**
 * Values compared by meaning, not by spelling, so two apps writing the same thing differently don't keep overwriting
 * each other. JSON is compared with object keys sorted, null members left out, and numbers by value (1.0 is 1);
 * anything else as plain text. A
 * [DataKind] can compare its own way ([DataKind.same]).
 */
object Canonical {
    private val json = Json { ignoreUnknownKeys = true }

    /** The value's canonical text. */
    fun of(text: String): String = runCatching { norm(json.parseToJsonElement(text)).toString() }.getOrDefault(text)

    fun same(a: String?, b: String?): Boolean = a == b || (a != null && b != null && of(a) == of(b))

    @OptIn(ExperimentalSerializationApi::class)
    private fun norm(e: JsonElement): JsonElement = when (e) {
        is JsonObject -> JsonObject(e.filterValues { it !is JsonNull }.mapValues { norm(it.value) }.toSortedMap())
        is JsonArray -> JsonArray(e.map(::norm))
        is JsonPrimitive -> if (e.isString || e is JsonNull) e else
            e.content.toBigDecimalOrNull()?.let { n ->
                JsonUnquotedLiteral(if (n.signum() == 0) "0" else n.stripTrailingZeros().toPlainString())
            } ?: e
    }
}
