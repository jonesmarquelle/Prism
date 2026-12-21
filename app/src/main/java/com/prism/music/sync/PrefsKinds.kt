package com.prism.music.sync

import android.content.SharedPreferences
import com.prism.music.data.foryou.Excluded
import com.prism.music.data.prefs.SettingsRepository
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/**
 * The sync kinds kept in saved-preference files (BringOver.PREFS and a few more), shared by the phone and the desktop:
 * both keep these files under the phone's names (the desktop as JSON text, android.content.FilePrefs), so one adapter
 * reads either. Values go out as text whatever kind the platform keeps them as (the phone a Long, the desktop "123"), and
 * come back in as the kind the phone reads.
 *
 * Each kind's [after] runs once incoming changes are written: the platform reads its live copy again there (the phone's
 * ArtistPrefs.reload, SongVersions.reload, ...). A key or value of the device's own files (`local:`) never leaves it.
 */
object PrefsKinds {
    internal val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    /** A YouTube video's id: what a song version picks. */
    private val YOUTUBE_ID = Regex("[A-Za-z0-9_-]{11}")
    private val strings = ListSerializer(String.serializer())

    /** A preference's value as text, as either platform keeps it. */
    internal fun text(v: Any?): String? = when (v) {
        null -> null
        is Set<*> -> json.encodeToString(strings, v.filterIsInstance<String>().sorted())
        else -> v.toString()
    }

    /** A set of strings as either platform keeps it (the desktop: a JSON list). */
    internal fun stringSet(prefs: SharedPreferences, key: String): Set<String> = runCatching { prefs.getStringSet(key, null) }.getOrNull()?.toSet()
        ?: prefs.getString(key, null)?.let { t -> runCatching { json.decodeFromString(strings, t).toSet() }.getOrNull() }.orEmpty()

    /** Items that are a file's keys, one value each (best parts, lyric offsets, song versions). */
    abstract class KeyedPrefs(
        final override val name: String,
        private val prefs: () -> SharedPreferences,
        private val after: () -> Unit,
    ) : RegisterKind {
        /** The value to send for [key], or null to keep it here. */
        abstract fun out(key: String, value: String): String?
        /** Writes an incoming value; false when it doesn't read (then the kind refuses it: [LibraryKinds.unreadable]). */
        abstract fun put(ed: SharedPreferences.Editor, key: String, value: String): Boolean

        override fun rows(): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for ((k, v) in prefs().all) {
                if (!SyncKinds.syncable(k) || k.length > SyncStore.MAX_ID) continue
                val t = text(v) ?: continue
                out(k, t)?.let { out[k] = it }
            }
            return out
        }

        override fun applyIncoming(changed: Map<String, String?>) {
            val ed = prefs().edit()
            var any = false
            for ((k, v) in changed) {
                if (!SyncKinds.syncable(k)) continue
                if (v == null) { ed.remove(k); any = true } else if (put(ed, k, v)) any = true else LibraryKinds.unreadable(name, k)
            }
            if (any) { ed.commit(); after() }
        }
    }

    /** The listener's own best parts (`best_part_mine`): song id → ms. */
    class BestParts(prefs: () -> SharedPreferences, after: () -> Unit = {}) : KeyedPrefs(SyncKinds.BEST_PART, prefs, after) {
        override fun out(key: String, value: String) = value.toLongOrNull()?.takeIf { it >= 0 }?.toString()
        override fun put(ed: SharedPreferences.Editor, key: String, value: String): Boolean {
            val ms = value.toLongOrNull()?.takeIf { it >= 0 } ?: return false
            ed.putLong(key, ms); return true
        }
    }

    /** Lyric offsets (`lyric_offsets`): song id (or `<id>:video`) → ms. */
    class LyricOffsets(prefs: () -> SharedPreferences, after: () -> Unit = {}) : KeyedPrefs(SyncKinds.LYRIC_OFFSET, prefs, after) {
        private companion object { val RANGE = -600_000L..600_000L }
        override fun out(key: String, value: String) = value.toLongOrNull()?.takeIf { it in RANGE }?.toString()
        override fun put(ed: SharedPreferences.Editor, key: String, value: String): Boolean {
            val ms = value.toLongOrNull()?.takeIf { it in RANGE } ?: return false
            ed.putLong(key, ms); return true
        }
    }

    /** Versions picked to play in a song's place (`song_versions`): song id → "pick id, label, song". A file's pick stays. */
    class SongVersions(prefs: () -> SharedPreferences, after: () -> Unit = {}) : KeyedPrefs(SyncKinds.SONG_VERSION, prefs, after) {
        override fun out(key: String, value: String): String? {
            val pick = value.substringBefore('\t')
            return value.takeIf { '\t' in value && pick.matches(YOUTUBE_ID) }
        }
        override fun put(ed: SharedPreferences.Editor, key: String, value: String): Boolean {
            if (out(key, value) == null) return false
            ed.putString(key, value); return true
        }
    }

    /** Items kept as one set (or list) under one key of a file: [read] them all, [write] them all back. */
    abstract class CollectionPrefs(
        final override val name: String,
        protected val prefs: () -> SharedPreferences,
        private val after: () -> Unit,
    ) : RegisterKind {
        abstract fun read(): Map<String, String>
        /** Writes the items as [items] (already merged); returns false to write nothing. */
        abstract fun write(ed: SharedPreferences.Editor, items: Map<String, String>): Boolean
        /** Whether an incoming value reads. */
        open fun valid(id: String, value: String): Boolean = true

        override fun rows(): Map<String, String> = read()

        override fun applyIncoming(changed: Map<String, String?>) {
            val items = LinkedHashMap(read())
            var any = false
            for ((id, v) in changed) {
                if (v == null) { if (items.remove(id) != null) any = true }
                else if (!valid(id, v)) LibraryKinds.unreadable(name, id)
                else if (items[id] != v) { items[id] = v; any = true }
            }
            if (!any) return
            val ed = prefs().edit()
            if (write(ed, items)) { ed.commit(); after() }
        }
    }

    /** Disliked songs (`dislikes`, the set "ids"): song id → "1". */
    class Dislikes(prefs: () -> SharedPreferences, after: () -> Unit = {}) : CollectionPrefs(SyncKinds.DISLIKE, prefs, after) {
        override fun read() = stringSet(prefs(), KEY).filter { valid(it, "1") }.associateWith { "1" }
        override fun valid(id: String, value: String) = value == "1" && SyncKinds.syncable(id) && id.length <= 64
        override fun write(ed: SharedPreferences.Editor, items: Map<String, String>): Boolean {
            // The device's own files' dislikes stay as they were.
            val local = stringSet(prefs(), KEY).filterNot(SyncKinds::syncable)
            ed.putStringSet(KEY, (items.keys + local).toSet()); return true
        }
        companion object { const val KEY = "ids" }
    }

    /** What's left out of recommendations (`exclusions`): `<artists|playlists|songs>/<id>` → the [Excluded] item. */
    class Exclusions(prefs: () -> SharedPreferences, after: () -> Unit = {}) : CollectionPrefs(SyncKinds.EXCLUSION, prefs, after) {
        private val list = ListSerializer(Excluded.serializer())

        private fun group(key: String): List<Excluded> =
            prefs().getString(key, null)?.let { runCatching { json.decodeFromString(list, it) }.getOrNull() }.orEmpty()

        override fun read(): Map<String, String> {
            val out = LinkedHashMap<String, String>()
            for (g in GROUPS) for (e in group(g)) {
                val v = json.encodeToString(Excluded.serializer(), e)
                if (e.id.isNotBlank() && SyncKinds.syncable(e.id) && valid("$g/${e.id}", v)) out["$g/${e.id}"] = v
            }
            return out
        }

        override fun valid(id: String, value: String): Boolean {
            val g = id.substringBefore('/')
            val e = runCatching { json.decodeFromString(Excluded.serializer(), value) }.getOrNull() ?: return false
            return g in GROUPS && e.id == id.substringAfter('/') && e.id.length <= 300
        }

        override fun write(ed: SharedPreferences.Editor, items: Map<String, String>): Boolean {
            for (g in GROUPS) {
                val mine = group(g)
                val wanted = items.filterKeys { it.startsWith("$g/") }.values
                    .mapNotNull { runCatching { json.decodeFromString(Excluded.serializer(), it) }.getOrNull() }
                    .map { it.copy(name = it.name.take(200)) }
                // Kept in the order they were left out: those still here first, then the new ones; the device's own stay.
                val ids = wanted.map { it.id }.toSet()
                val kept = mine.filter { it.id in ids || !SyncKinds.syncable(it.id) }
                val byId = wanted.associateBy { it.id }
                val next = kept.map { byId[it.id] ?: it } + wanted.filter { w -> kept.none { it.id == w.id } }
                if (next != mine) ed.putString(g, json.encodeToString(list, next))
            }
            return true
        }

        companion object { val GROUPS = listOf("artists", "playlists", "songs") }
    }

    /** A starred artist, as `artist_prefs`' "favorites" keeps it (the phone's FavoriteArtist, field for field). */
    @Serializable
    data class Favorite(val id: String, val name: String, val thumbnail: String? = null, val at: Long = 0)

    /** Starred artists (`artist_prefs`, the list "favorites"): artist id → the [Favorite]. */
    class FavoriteArtists(prefs: () -> SharedPreferences, after: () -> Unit = {}) : CollectionPrefs(SyncKinds.FAVORITE_ARTIST, prefs, after) {
        private val list = ListSerializer(Favorite.serializer())
        private fun all(): List<Favorite> = prefs().getString(KEY, null)?.let { runCatching { json.decodeFromString(list, it) }.getOrNull() }.orEmpty()

        override fun read() = all().filter { it.id.isNotBlank() && it.id.length <= 300 }.associate { it.id to json.encodeToString(Favorite.serializer(), it) }

        override fun valid(id: String, value: String) =
            runCatching { json.decodeFromString(Favorite.serializer(), value) }.getOrNull()?.id == id && id.length <= 300

        override fun write(ed: SharedPreferences.Editor, items: Map<String, String>): Boolean {
            val next = items.values.mapNotNull { runCatching { json.decodeFromString(Favorite.serializer(), it) }.getOrNull() }
                .map { it.copy(name = it.name.take(200), thumbnail = it.thumbnail?.takeIf { t -> t.startsWith("https://") }) }
                .sortedByDescending { it.at }
            ed.putString(KEY, json.encodeToString(list, next)); return true
        }

        companion object { const val KEY = "favorites" }
    }

    /**
     * Own covers and artist photos (the phone's PlaylistCovers, the desktop's OwnCovers): their key → a web address. Photos
     * kept on the device itself aren't sent yet (the picture files come later). A cover picked later on another device
     * takes a photo's place, as any later change does; a cover taken off elsewhere never takes a photo picked here.
     */
    interface CoverBook {
        /** Every key with what's kept for it (a web address, or the device's own photo); null while they aren't open. */
        fun kept(): Map<String, String>?
        /** Other devices' changes: key → a web address, or null: back to its own picture. */
        fun applySynced(changed: Map<String, String?>)
    }

    class Covers(private val book: CoverBook, private val store: () -> SyncStore? = { null }) : RegisterKind {
        override val name = SyncKinds.COVER

        /**
         * Web covers as they are; a key with a photo kept on this device reads as what the store held for it (the other
         * devices' cover stays theirs: a scan never turns the photo here into a deletion there).
         */
        override fun rows(): Map<String, String>? {
            val kept = book.kept() ?: return null
            val held = LibraryKinds.Held(store(), name)
            val out = LinkedHashMap<String, String>()
            for ((k, v) in kept) {
                if (sendable(k, v)) out[k] = v
                else if (!web(v)) held.value(k)?.let { out[k] = it }
            }
            return out
        }

        /** Never replaces or deletes a photo picked on this device: sync only ever touches web covers. */
        override fun applyIncoming(changed: Map<String, String?>) {
            val mine = book.kept() ?: throw IllegalStateException("covers aren't open yet")
            val out = LinkedHashMap<String, String?>()
            for ((k, v) in changed) {
                if (!SyncKinds.syncable(k.substringAfter(':')) || !SyncKinds.syncable(k)) continue
                val here = mine[k]
                if (here != null && !web(here)) continue
                if (v == null) { if (here != null) out[k] = null } else if (web(v)) out[k] = v else LibraryKinds.unreadable(name, k)
            }
            if (out.isNotEmpty()) book.applySynced(out)
        }

        companion object {
            fun web(v: String) = v.startsWith("https://") && v.length <= 2_000
            fun sendable(key: String, value: String) = web(value) && SyncKinds.syncable(key) && SyncKinds.syncable(key.substringAfter(':'))
        }
    }

    /** Playlists kept downloaded (the setting `kept_playlists`, never the audio): keep key → "1". */
    class KeptPlaylists(private val settings: SettingsRepository) : RegisterKind {
        override val name = SyncKinds.KEPT_PLAYLIST
        // The store as it is now (settings.current follows a write a moment later; a scan right after a delivery
        // would read the new ones as gone).
        override fun rows() = kotlinx.coroutines.runBlocking { settings.storedOf(settings.prefsLatest()) }.behavior.keptPlaylists
            .filter { it.isNotBlank() && SyncKinds.syncable(it) }.associateWith { "1" }
        override fun applyIncoming(changed: Map<String, String?>) {
            changed.entries.firstOrNull { (k, v) -> SyncKinds.syncable(k) && v != null && v != "1" }?.let { LibraryKinds.unreadable(name, it.key) }
            val keep = changed.filter { (k, v) -> SyncKinds.syncable(k) && (v == null || v == "1") }.mapValues { (_, v) -> v != null }
            // In the store when this returns, so the scan after it reads them.
            if (keep.isNotEmpty()) kotlinx.coroutines.runBlocking { settings.setKeptPlaylistsNow(keep) }
        }
    }
}
