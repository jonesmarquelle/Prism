package com.prism.music.data.mirror

import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.Song
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * "Keep Prism's playlists in your YouTube account" (plan-sync.md 1b, owner 14 Dec 2026): each of Prism's own playlists
 * gets a private YouTube Music playlist that mirrors it (title, description, songs in order), so it shows on every device
 * signed in to the account, on any network. The phone and the desktop run this same code.
 *
 * The rules, as built:
 * - Edits follow both ways. What changed since the last sync ([MirrorLink], the base: what the mirror really held) is
 *   worked out on each side: only Prism's edits are pushed to the mirror, only the mirror's are pulled into Prism, and
 *   edits on both are merged (songs taken out on either side go, songs added on either side stay; Prism's order and words
 *   win where both changed).
 * - A mirror only ever takes out of Prism a song that was in the mirror and then went. Songs YouTube wouldn't take (a
 *   removed, private or blocked video, the 5,000-song limit) stay in Prism ([MirrorLink.refusals]): what the mirror
 *   holds is read back after every change, never assumed. A song counts as refused only when YouTube was asked and said
 *   no; one whose add failed or went unanswered (no connection, busy) is sent again next sync. A refused song is sent
 *   again after a wait that grows each time ([Refusal.due]), so none is refused for good. A read missing more than half
 *   the mirror's songs at once while Prism's playlist is unchanged looks short and takes nothing out ([looksShort]).
 * - Prism's edits made while a sync runs are never written over: Prism's playlist is only written if it is still what
 *   the sync read ([OwnLists.replace]); otherwise the merge is done again with the newer playlist.
 * - Prism's marker ([MirrorMarker]) in the description says Prism made the playlist, and for which Prism playlist. A
 *   playlist is edited or deleted only after a read in the same sync found that marker naming the playlist it mirrors:
 *   a YouTube playlist without it is never touched. One whose marker was taken out is let go, but only after a read that
 *   had the description; a read without one changes nothing.
 * - A deleted Prism playlist deletes its own mirror, and only it ([deleted]); so does a link whose Prism playlist is gone
 *   (unless Prism has no playlists at all: that looks like a file that didn't load, not a delete).
 * - A mirror deleted on YouTube: the Prism playlist stays, the link goes, and that playlist isn't mirrored again (no loop
 *   of making it again). "Deleted" needs the account's playlist list read whole without it, and proof in the same sync
 *   that the account answers as itself (signed out on YouTube's side, the list is empty and every read finds nothing).
 * - Signed out or switched off: nothing happens. Links are kept per account, and the account is the one the calls go
 *   to ([MirrorAccount.accountKey]); a sync stops if it changes partway.
 * - Covers, folders and Prism's own extras aren't mirrored (home-network sync carries them). Smart playlists and songs
 *   that aren't on YouTube (files on the device) stay out of the mirror ([OwnLists]); they keep their place in Prism.
 * - Calls are few: a sync that follows an edit here reads only the playlists changed here; adds go 50 to a request,
 *   removals too, songs are moved only when their order differs, and a mirror that couldn't be made waits
 *   [MAKE_BACKOFF_MS] before it is tried again.
 */
class PlaylistMirror(
    private val store: MirrorStore,
    private val own: OwnLists,
    private val remote: MirrorAccount,
    /** The signed-in account's key ([MirrorStore.accountKeyOf]), or null when signed out. */
    private val accountKey: () -> String?,
    /** The switch. */
    private val on: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex = Mutex()

    /** What a sync did, for the diagnostics and the tests. */
    data class Report(
        val created: Int = 0,
        val linked: Int = 0,
        val pushed: Int = 0,
        val pulled: Int = 0,
        val deleted: Int = 0,
        val released: Int = 0,
        val failed: Int = 0,
        val skipped: Boolean = false,
    )

    /** The account the calls go to, as the connection says it, else as the app says it. */
    private fun key(): String? = remote.accountKey(accountKey())

    /** The mirrors of the signed-in account (YouTube ids, without "VL"), so lists of the account's playlists can leave them out. */
    fun mirrorIds(): Set<String> = key()?.let { k -> store.get(k).links.mapTo(HashSet()) { it.mirrorId } } ?: emptySet()

    /** A Prism playlist was deleted on this device: its mirror, in every account that has one, is deleted at the next sync. */
    fun deleted(prismId: String) {
        store.updateAll { a ->
            val link = a.links.firstOrNull { it.prismId == prismId } ?: return@updateAll a
            a.copy(links = a.links - link, deleting = a.deleting + (link.mirrorId to prismId), deletingMade = a.deletingMade + (link.mirrorId to link.linkedAt))
        }
    }

    /**
     * Brings the mirrors and Prism's playlists in line. [changedOnly]: right after an edit here, only the playlists that
     * changed here are read (and new ones made); a full sync (after the account was read) reads every mirror.
     */
    suspend fun sync(changedOnly: Boolean = false): Report = mutex.withLock {
        val key = key()
        if (key == null || !on()) return@withLock Report(skipped = true)
        Run(key).go(changedOnly)
    }

    /** The account changed (or the switch went off) partway: the sync stops before its next call. */
    private class Stopped : Exception()

    /** One sync for one account. Every call and store write first checks the account is still the same one. */
    private inner class Run(val key: String) {
        var r = Report()
        /** The account's playlists (id -> title), read once and only when needed; null when they couldn't be read whole. */
        private var listing: Map<String, String>? = null
        private var listed = false

        private suspend fun listing(): Map<String, String>? {
            if (!listed) {
                listed = true
                listing = try { remote.playlists() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            }
            return listing
        }

        private fun same() = key() == key && on()

        /** A call to the account, only while it's still the account this sync is for. */
        private suspend fun <T> call(block: suspend () -> T): T {
            if (!same()) throw Stopped()
            return block()
        }

        private fun save(f: (AccountMirrors) -> AccountMirrors): Boolean {
            if (!same()) return false
            store.update(key, f)
            return true
        }

        private fun fail() { r = r.copy(failed = r.failed + 1) }

        /** A read of one of the account's playlists came back in this run: the account answers as itself. */
        private var answers = false
        private var probed = false

        /** A read of the account's playlist [id]; one that finds it is proof the account answers ([accountAnswers]). */
        private suspend fun readOwn(id: String): RemoteList? = call { remote.read(id) }.also { if (it != null) answers = true }

        /**
         * A playlist YouTube says isn't there: gone only when the account's own list, read whole, doesn't have it either,
         * and the account is known to answer as itself in this run ([accountAnswers]).
         */
        private suspend fun gone(mirrorId: String): Boolean {
            val list = listing() ?: return false
            return mirrorId !in list && accountAnswers(list, mirrorId)
        }

        /**
         * Signed out on YouTube's side (a cookie that stopped working while the app still says signed in), the account's
         * list comes back empty without an error and every read finds nothing: that must never pass for mirrors deleted
         * there. The account answers when a read in this run found one of its playlists, when its list holds another of
         * its mirrors, or when a read of another playlist on its list (up to [PROBES]) finds it.
         */
        private suspend fun accountAnswers(list: Map<String, String>, missing: String): Boolean {
            if (answers) return true
            val a = store.get(key)
            val mirrors = a.links.mapTo(HashSet()) { it.mirrorId } + a.deleting.keys
            if (list.keys.any { it != missing && it in mirrors }) return true
            if (!probed) {
                probed = true
                for (id in list.keys.filter { it != missing }.take(PROBES)) {
                    val found = try { readOwn(id) } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { null }
                    if (found != null) break
                }
            }
            return answers
        }

        suspend fun go(changedOnly: Boolean): Report {
            try {
                deletePending()
                // Asked before the playlists are read: ones that load in between never make every link look like an orphan.
                val loaded = own.loaded()
                val lists = own.all()
                val byId = lists.associateBy { it.id }
                // Links whose Prism playlist is gone (deleted while no sync could hear it): their mirrors go the same way.
                // Not when Prism has no playlists at all: a playlist file that didn't load must never empty the account.
                if (loaded) {
                    val orphans = store.get(key).links.filter { it.prismId !in byId }
                    if (orphans.isNotEmpty()) {
                        save { a ->
                            a.copy(
                                links = a.links - orphans.toSet(), deleting = a.deleting + orphans.associate { it.mirrorId to it.prismId },
                                deletingMade = a.deletingMade + orphans.associate { it.mirrorId to it.linkedAt },
                            )
                        }
                        deletePending()
                    }
                }
                for (link in store.get(key).links) {
                    if (!same()) return r
                    val list = byId[link.prismId] ?: continue
                    follow(link, list, changedOnly)
                }
                val after = store.get(key)
                val linked = after.links.mapTo(HashSet()) { it.prismId }
                for (list in lists) {
                    if (!same()) return r
                    if (list.id in linked || list.id in after.released) continue
                    val failedAt = after.backoff[list.id]
                    if (failedAt != null && now() - failedAt < MAKE_BACKOFF_MS) continue
                    make(list)
                }
            } catch (e: Stopped) {
                // Another account (or the switch off) from here on: nothing more for this one.
            }
            return r
        }

        /**
         * Mirrors whose Prism playlist was deleted: each is deleted once a read shows it is still that playlist's mirror.
         * One YouTube doesn't find stays queued while it's new ([NEW_MS]: YouTube can take a while to show a new playlist)
         * or while the account's list can't say it's gone.
         */
        private suspend fun deletePending() {
            val pending = store.get(key)
            for ((mirrorId, prismId) in pending.deleting) {
                if (!same()) return
                val read = try { readOwn(mirrorId) } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { fail(); continue }
                when {
                    read == null && (now() - (pending.deletingMade[mirrorId] ?: 0L) < NEW_MS || !gone(mirrorId)) -> { fail(); continue }
                    // A read without the description can't say whose it is: asked again next time.
                    read != null && read.description == null -> { fail(); continue }
                    read != null && MirrorMarker.prismIdIn(read.description) == prismId -> {
                        try { call { remote.delete(mirrorId) } } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { fail(); continue }
                        r = r.copy(deleted = r.deleted + 1)
                    }
                    // Gone already, or no longer Prism's (its marker taken out): nothing to delete.
                    else -> Unit
                }
                save { it.copy(deleting = it.deleting - mirrorId, deletingMade = it.deletingMade - mirrorId) }
            }
        }

        /** One linked playlist: read its mirror, merge both sides' edits, write back what changed. */
        private suspend fun follow(link: MirrorLink, list: OwnList, changedOnly: Boolean) {
            if (changedOnly && unchangedHere(link, list)) return
            val read = try { readOwn(link.mirrorId) } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { fail(); return }
            if (read == null) {
                // Just made: YouTube can take a while to show it. Otherwise it was deleted on YouTube (or can't be read).
                if (now() - link.linkedAt < NEW_MS || !gone(link.mirrorId)) { fail(); return }
                release(link)
                return
            }
            // No description in the answer: whose it is can't be told, so nothing is done with it this time.
            if (read.description == null) { fail(); return }
            // Its marker was taken out (or names another playlist): it's the listener's own now, never touched again.
            if (MirrorMarker.prismIdIn(read.description) != link.prismId) { release(link); return }
            merge(link, list, read)
        }

        /** The songs of [link] YouTube refused and that wait before they're sent again. */
        private fun held(link: MirrorLink): Set<String> = link.refusals.filterValues { now() < it.due() }.keys

        /** What YouTube refused after this pass: refused before and still not in, and sent now (asked) and not taken. */
        private fun refusalsAfter(link: MirrorLink, local: OwnList, tried: Set<String>, nowSet: Set<String>): Map<String, Refusal> {
            val localAll = mirrorable(local.songs).toHashSet()
            val next = HashMap<String, Refusal>()
            for ((id, r) in link.refusals) if (id in localAll && id !in nowSet) next[id] = r
            for (id in tried) if (id in localAll && id !in nowSet) next[id] = Refusal(now(), (link.refusals[id]?.times ?: 0) + 1)
            return next
        }

        private fun unchangedHere(link: MirrorLink, list: OwnList): Boolean {
            val refused = held(link)
            return list.title == link.title && list.description == link.description && mirrorable(list.songs).filter { it !in refused } == link.songs
        }

        private fun release(link: MirrorLink) {
            if (save { a -> a.copy(links = a.links.filterNot { it.prismId == link.prismId }, released = a.released + link.prismId) }) {
                r = r.copy(released = r.released + 1)
            }
        }

        /**
         * Both sides' edits merged against the base, the mirror changed and read back, Prism's playlist written only if
         * it is still what was read (else the merge is done again with the newer playlist and the mirror as it is now).
         */
        private suspend fun merge(first: MirrorLink, firstList: OwnList, read: RemoteList) {
            var link = first
            var local = firstList
            var there = read
            repeat(3) {
                val refused = held(link).intersect(local.songs.mapTo(HashSet()) { it.id })
                val localIds = mirrorable(local.songs).filter { it !in refused }
                val remoteIds = there.items.map { it.song.id }.distinct()
                // A read that looks short (B4): nothing comes out of Prism and nothing is sent; the mirror's new songs come in.
                val short = looksShort(link.songs, localIds, remoteIds, link.baseKnown)
                val target = if (short) (localIds + remoteIds).distinct() else mergeIds(link.songs, localIds, remoteIds, baseKnown = link.baseKnown)
                val remoteTitle = keepLong(there.title.ifBlank { local.title }, local.title, TITLE_MAX)
                val remoteDesc = keepLong(MirrorMarker.userPart(there.description.orEmpty()), local.description, MirrorMarker.DESCRIPTION_MAX)
                val title = mergeText(link.title, local.title, remoteTitle, link.baseKnown)
                val description = mergeText(link.description, local.description, remoteDesc, link.baseKnown)
                var changedThere = false
                // Songs sent in add calls that went through: only these can be counted as refused.
                val tried = HashSet<String>()
                // A song in the mirror twice (added twice on YouTube) counts as a change too: one copy is taken out (when
                // YouTube gave that copy a slot; one without can't be taken out, so it isn't tried at every sync).
                // A song the mirror holds without a slot can't be taken out there: one Prism took out isn't a change to
                // send (B5), or it would be sent, and the mirror read again, at every sync.
                val targetSet = target.toHashSet()
                val canGo = there.items.filter { it.slot != null }.mapTo(HashSet()) { it.song.id }
                if (!short && (target != remoteIds.filter { it in targetSet || it in canGo } || extraCopyCanGo(there.items))) {
                    try { pushSongs(link.mirrorId, there, target, tried); changedThere = true } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { changedThere = true; fail() }
                }
                // Words go on their own: songs YouTube refuses never hold back a new name.
                val newTitle = title.take(TITLE_MAX).takeIf { it != there.title }
                val newDesc = MirrorMarker.description(description, link.prismId).takeIf { MirrorMarker.userPart(it) != MirrorMarker.userPart(there.description.orEmpty()) }
                if (newTitle != null || newDesc != null) {
                    try { call { remote.edit(link.mirrorId, newTitle, newDesc) }; changedThere = true } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { fail() }
                }
                // What the mirror really holds now (never assumed: YouTube may have taken only some of the songs).
                val now = if (!changedThere) there else (try { readOwn(link.mirrorId) } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { null })
                    ?.takeIf { it.description != null } ?: run { fail(); return }
                if (changedThere) r = r.copy(pushed = r.pushed + 1)
                val nowIds = now.items.map { it.song.id }.distinct()
                val nowSet = nowIds.toHashSet()
                // Prism's songs YouTube was asked for and didn't take stay in Prism, kept out of the comparison for a
                // while. Songs of an add that failed or went unanswered aren't in the mirror nor in the base: they're
                // sent again next sync.
                val newRefusals = refusalsAfter(link, local, tried, nowSet)
                // A song added on YouTube while this ran (in neither what was read nor what was sent) isn't in the base:
                // it's the mirror's new song, kept and brought into Prism next time, never taken for one Prism took out.
                val thereSet = there.items.mapTo(HashSet()) { it.song.id }
                val synced = nowIds.filter { it in targetSet || it in thereSet }
                val pull = target != localIds || title != local.title || description != local.description
                if (pull) {
                    val known = (there.items.map { it.song } + now.items.map { it.song } + local.songs).associateBy { it.id }
                    val songs = withOwn(local.songs, target.mapNotNull { known[it] }, keepOut = refused)
                    if (!same()) throw Stopped()
                    if (!own.replace(local, title.take(OWN_TITLE_MAX), description.take(MirrorMarker.DESCRIPTION_MAX), songs)) {
                        // After a short read the base isn't moved: the link stays as it was and the next sync looks again.
                        if (short) { fail(); return }
                        // Changed in Prism while this ran. The base moves to what both sides are known to have had: the
                        // playlist this pass read, and the mirror as it is now. A song counts as in the base when both
                        // had it, or when it was meant to go (so the side that still has it loses it); one just added
                        // on one side doesn't. Then Prism's change since this read (removals too) is merged into the
                        // mirror as it is now, and refused songs aren't sent again. Saved, so a sync that loses every
                        // race still leaves a base the next one can trust.
                        val localSet = localIds.toHashSet()
                        val base = (localIds + synced).distinct().filter { it !in targetSet || (it in localSet && it in nowSet) }
                        link = link.copy(title = local.title, description = local.description, songs = base, baseKnown = true, refusals = newRefusals)
                        val moved = link
                        save { a -> a.copy(links = a.links.map { l -> if (l.prismId == moved.prismId) moved else l }) }
                        local = own.all().firstOrNull { it.id == local.id } ?: return
                        there = now
                        return@repeat
                    }
                    r = r.copy(pulled = r.pulled + 1)
                }
                // After a short read the base keeps the songs the read missed (only the mirror's new ones join it), so the
                // same short read next time is held back the same way, and nothing missed is ever sent again as new.
                val base = if (short) (link.songs + synced).distinct() else synced
                if (short) fail()
                save { a -> a.copy(links = a.links.map { l ->
                    if (l.prismId != link.prismId) l
                    else l.copy(title = title, description = description, songs = base, baseKnown = true, refusals = newRefusals)
                }) }
                return
            }
            // Changed in Prism three times while this ran: the link stays as it was and the next sync merges again.
            fail()
        }

        /** A second copy of a song that has a slot, so it can be taken out. */
        private fun extraCopyCanGo(items: List<RemoteItem>): Boolean {
            val seen = HashSet<String>()
            return items.any { !seen.add(it.song.id) && it.slot != null }
        }

        /**
         * Makes the remote list [target]: removals and adds in batches, then moves only for songs out of order. The songs
         * of each add call that went through are put in [tried] (less the ones it couldn't say about); a call that fails
         * stops it there (throws).
         */
        private suspend fun pushSongs(mirrorId: String, read: RemoteList, target: List<String>, tried: MutableSet<String>) {
            val want = target.toHashSet()
            val seen = HashSet<String>()
            // Each entry by its own slot: a song in the mirror twice has its second copy taken out, once.
            val drop = read.items.filter { !(it.song.id in want && seen.add(it.song.id)) }
                .mapNotNull { i -> i.slot?.let { i.song.id to it } }.distinctBy { it.second }
            if (drop.isNotEmpty()) call { remote.remove(mirrorId, drop) }
            val add = target.filter { it !in seen }
            for (chunk in add.chunked(BATCH)) { val unsure = call { remote.add(mirrorId, chunk) }.toSet(); tried += chunk.filter { it !in unsure } }
            if (read.items.map { it.song.id }.filter { it in want }.distinct() + add == target) return
            // Out of order: the slots of the songs just added are needed, so it's read once more.
            val now = readOwn(mirrorId) ?: return
            val slots = LinkedHashMap<String, String>()
            now.items.forEach { i -> if (i.song.id in want) i.slot?.let { slots.putIfAbsent(i.song.id, it) } }
            val order = slots.keys.toList()
            for ((song, before) in moves(order, target.filter { it in slots })) {
                call { remote.move(mirrorId, slots.getValue(song), before?.let { slots.getValue(it) }) }
            }
        }

        /** A Prism playlist without a mirror: linked to one another device made, or a new private one made. */
        private suspend fun make(list: OwnList) {
            val ids = mirrorable(list.songs)
            // Another device signed in to the account may have made its mirror already (the same playlist, brought over by
            // home-network sync): the account's playlists of the same name are read for this one's marker.
            val found = listing()?.filterValues { it == list.title.take(TITLE_MAX) }?.keys?.firstNotNullOfOrNull { id ->
                val read = try { readOwn(id) } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { null }
                read?.takeIf { it.description != null && MirrorMarker.prismIdIn(it.description) == list.id }?.let { id to it }
            }
            if (found != null) {
                val (id, read) = found
                val link = MirrorLink(list.id, id, list.title, list.description, emptyList(), now(), baseKnown = false)
                if (!save { a -> a.copy(links = a.links + link) }) return
                r = r.copy(linked = r.linked + 1)
                merge(link, list, read)
                return
            }
            val id = try {
                call { remote.create(list.title.take(TITLE_MAX), MirrorMarker.description(list.description, list.id), ids.take(FIRST)) }
                    ?.removePrefix("VL")
            } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { null }
            if (id == null) {
                // Tried again after a while, not at every sync.
                save { a -> a.copy(backoff = a.backoff + (list.id to now())) }
                fail()
                return
            }
            // The songs of calls that went through; a failed call's songs are sent again next sync, not counted refused.
            val tried = HashSet(ids.take(FIRST))
            if (ids.size > FIRST) try {
                for (chunk in ids.drop(FIRST).chunked(BATCH)) { val unsure = call { remote.add(id, chunk) }.toSet(); tried += chunk.filter { it !in unsure } }
            } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { fail() }
            // What YouTube really took. Not readable now: no base yet, so the next sync only adds (and takes nothing out).
            val now = try { readOwn(id) } catch (e: CancellationException) { throw e } catch (e: Stopped) { throw e } catch (e: Exception) { null }
            val nowIds = now?.items?.map { it.song.id }?.distinct()
            val link = MirrorLink(
                list.id, id, list.title, list.description, nowIds.orEmpty(), now(), baseKnown = nowIds != null,
                refusals = nowIds?.let { have -> val h = have.toHashSet(); ids.filter { it in tried && it !in h }.associateWith { Refusal(now()) } }.orEmpty(),
            )
            // Signed out or switched while it was made: the mirror stays the last account's, unlinked here.
            if (!save { a -> a.copy(links = a.links + link, backoff = a.backoff - list.id) }) return
            r = r.copy(created = r.created + 1)
            // Deleted in Prism while its mirror was being made: the new mirror goes too.
            if (own.all().none { it.id == list.id }) {
                save { a -> a.copy(links = a.links - link, deleting = a.deleting + (id to list.id), deletingMade = a.deletingMade + (id to link.linkedAt)) }
                deletePending()
            }
        }
    }

    companion object {
        /** YouTube's longest playlist title. */
        const val TITLE_MAX = 150
        /** Prism's longest playlist title (PrismLibrary.fromMirror). */
        const val OWN_TITLE_MAX = 200
        /** Songs a new mirror is made with; the rest follow in batches (one huge request can be refused). */
        const val FIRST = 50
        /** Songs added in one call. */
        const val BATCH = 50
        /** How long a new mirror that YouTube doesn't find yet still counts as there. */
        const val NEW_MS = 10 * 60_000L
        /** How long a mirror that couldn't be made waits before it's tried again. */
        const val MAKE_BACKOFF_MS = 60 * 60_000L
        /** Other playlists on the account's list read, at most, to learn whether it answers as itself ([Run.accountAnswers]). */
        const val PROBES = 3

        /** The fewest songs a mirror's base holds before a read missing most of them is taken as short ([looksShort]). */
        const val MASS_SHORT = 10

        /**
         * Release check 1.9.0 B4: a read of the mirror that looks short. Prism's playlist unchanged since the last sync
         * ([local] is the [base]) and more than half of the base (at least [MASS_SHORT] songs) gone from [remote] at once
         * is far more likely a page YouTube sent short (a continuation the reader doesn't know, rows it hid) than a
         * listener who took that much out on YouTube (home sync's mass guard reads it the same way). Such a read takes
         * nothing out of Prism. Taking that many out on YouTube goes through once Prism's playlist changes too. The
         * header's song count isn't read, so it isn't compared.
         */
        fun looksShort(base: List<String>, local: List<String>, remote: List<String>, baseKnown: Boolean = true): Boolean {
            if (!baseKnown || local != base || base.size < MASS_SHORT) return false
            val there = remote.toHashSet()
            return base.count { it !in there } * 2 > base.size
        }

        /** The songs of [songs] a YouTube playlist can hold (video ids, once each, in order). */
        fun mirrorable(songs: List<Song>): List<String> = YouTubeMusic.videoIdsFor(songs.map { it.id })

        /**
         * The mirror's [remote] text, or Prism's own [local] when the mirror's is only its start cut at [max] (YouTube's
         * or Prism's limit): a long name never comes back short.
         */
        fun keepLong(remote: String, local: String, max: Int): String =
            if (local.length > max && remote.isNotEmpty() && remote.trim() == local.take(max).trim()) local else remote

        /**
         * The songs both sides should have: [base] is what the mirror held at the last sync. Only one side changed: that
         * side's list. Both: the songs either side took out go, the ones either side added stay, in Prism's order with the
         * mirror's new songs after. With no base yet ([baseKnown] false, a mirror another device made), nothing goes.
         * Either way only a song of [base] can go: a song Prism has that the mirror never held is never taken out.
         */
        fun mergeIds(base: List<String>, local: List<String>, remote: List<String>, baseKnown: Boolean = true): List<String> {
            if (!baseKnown) return (local + remote).distinct()
            if (remote == base) return local
            val b = base.toHashSet()
            if (local == base) return remote
            val gone = b.filterTo(HashSet()) { it !in local || it !in remote }
            val l = local.filter { it !in gone }
            val have = l.toHashSet()
            return l + remote.filter { it !in b && have.add(it) }
        }

        /** A title or description: the side that changed it since the last sync; Prism's when both did (or no base yet). */
        fun mergeText(base: String, local: String, remote: String, baseKnown: Boolean = true): String =
            if (baseKnown && local == base && remote != base) remote else local

        /**
         * The moves that put [current] in [target]'s order (both the same songs): the longest run already in order stays,
         * every other song goes just before the song after it in [target] (null: to the end), from the last one back.
         */
        fun moves(current: List<String>, target: List<String>): List<Pair<String, String?>> {
            if (current == target) return emptyList()
            val pos = target.withIndex().associate { it.value to it.index }
            val seq = current.map { pos.getValue(it) }
            val keep = longestRising(seq).mapTo(HashSet()) { target[it] }
            val out = ArrayList<Pair<String, String?>>()
            for (i in target.indices.reversed()) if (target[i] !in keep) out += target[i] to target.getOrNull(i + 1)
            return out
        }

        private fun longestRising(seq: List<Int>): List<Int> {
            if (seq.isEmpty()) return emptyList()
            val tails = ArrayList<Int>() // index into seq of the smallest tail of a run of each length
            val prev = IntArray(seq.size) { -1 }
            for (i in seq.indices) {
                var lo = 0; var hi = tails.size
                while (lo < hi) { val m = (lo + hi) / 2; if (seq[tails[m]] < seq[i]) lo = m + 1 else hi = m }
                if (lo > 0) prev[i] = tails[lo - 1]
                if (lo == tails.size) tails += i else tails[lo] = i
            }
            val out = ArrayList<Int>()
            var k = tails.last()
            while (k >= 0) { out += seq[k]; k = prev[k] }
            return out.asReversed()
        }

        /**
         * [merged] (the mirrored songs, in order) with Prism's songs that stay out of the mirror put back where they were:
         * files on the device and [keepOut] (songs YouTube wouldn't take), each after the song it followed, or first; ones
         * whose song went, at the end.
         */
        fun withOwn(local: List<Song>, merged: List<Song>, keepOut: Set<String> = emptySet()): List<Song> {
            fun outside(s: Song) = s.id in keepOut || YouTubeMusic.videoIdsFor(listOf(s.id)).isEmpty()
            if (local.none(::outside)) return merged
            val after = LinkedHashMap<String?, MutableList<Song>>()
            var prev: String? = null
            for (s in local) if (outside(s)) after.getOrPut(prev) { ArrayList() } += s else prev = s.id
            val out = ArrayList<Song>()
            after.remove(null)?.let { out += it }
            for (s in merged) { out += s; after.remove(s.id)?.let { out += it } }
            after.values.forEach { out += it }
            return out.distinctBy { it.id }
        }
    }
}

/** One of Prism's own playlists, as the mirror sees it. */
data class OwnList(val id: String, val title: String, val description: String, val songs: List<Song>)

/** Prism's side: its playlists that can be mirrored (not smart ones), and a pull from a mirror. */
interface OwnLists {
    fun all(): List<OwnList>
    /** Prism's playlists were read: false when it has none at all, which looks like a file that didn't load. */
    fun loaded(): Boolean = all().isNotEmpty()
    /**
     * The playlist made [title], [description] and [songs] from its mirror, in one change, only if it is still exactly
     * [before] (title, description and songs). False when it changed meanwhile, or is gone: nothing was written.
     */
    fun replace(before: OwnList, title: String, description: String, songs: List<Song>): Boolean
}

/** One song in a mirror, with its own slot (YouTube's setVideoId, needed to take it out or move it). */
data class RemoteItem(val song: Song, val slot: String?)

/** A mirror as read from the account. [description] null: the answer had none to read (not the same as an empty one). */
data class RemoteList(val title: String, val description: String?, val items: List<RemoteItem>)

/** The account's side: the playlist calls both apps already make. */
interface MirrorAccount {
    /** The account these calls go to ([MirrorStore.accountKeyOf]), or null signed out; [fallback] when it can't tell. */
    fun accountKey(fallback: String?): String? = fallback
    /** The account's own playlists, id (without "VL") -> title. Throws when they couldn't be read whole. */
    suspend fun playlists(): Map<String, String>
    /** A playlist the account owns, read whole; null when YouTube shows no such playlist of the account's. Throws otherwise. */
    suspend fun read(id: String): RemoteList?
    /** A new private playlist; its id, or null when YouTube didn't make it. */
    suspend fun create(title: String, description: String, videoIds: List<String>): String?
    /**
     * Adds songs, in one call. Returns the ones it can't say about (the connection dropped, YouTube was busy): those
     * aren't counted as refused and are sent again. Throws when none went in.
     */
    suspend fun add(id: String, videoIds: List<String>): Collection<String>
    /** Takes out entries by their own slots, (video id, slot). */
    suspend fun remove(id: String, items: List<Pair<String, String>>)
    /** The entry in slot [slot] goes just before the one in [before] (null: to the end). */
    suspend fun move(id: String, slot: String, before: String?)
    suspend fun edit(id: String, title: String?, description: String?)
    suspend fun delete(id: String)
}

/**
 * Prism's marker in a mirror's description: says Prism made it, and for which Prism playlist. It is the first line, so a
 * long description YouTube shortens never loses it; it counts only as a line of its own, exactly as Prism writes it.
 */
object MirrorMarker {
    private val RX = Regex("""^[ \t]*Made with Prism \((prism:[A-Za-z0-9_-]{1,64})\)[ \t]*$""", RegexOption.MULTILINE)

    fun of(prismId: String) = "Made with Prism ($prismId)"

    /** The Prism playlist [description]'s marker names, or null when it has none. */
    fun prismIdIn(description: String?): String? = description?.let { RX.find(it)?.groupValues?.get(1) }

    /** What the listener wrote, without the marker's line. */
    fun userPart(description: String): String = RX.find(description)?.let { description.removeRange(it.range) }?.trim() ?: description.trim()

    /** A mirror's description: the marker, then the Prism playlist's own words (cut at Prism's own limit). */
    fun description(user: String, prismId: String): String {
        val words = user.trim().take(DESCRIPTION_MAX).trim()
        return of(prismId) + (if (words.isEmpty()) "" else "\n\n$words")
    }

    /** Prism's longest playlist description (PrismLibrary.fromMirror); YouTube takes 5,000 with the marker. */
    const val DESCRIPTION_MAX = 2_000
}

/** The live [MirrorAccount]: Prism's YouTube Music client. */
class YouTubeMirrorAccount(private val ytm: YouTubeMusic) : MirrorAccount {
    override fun accountKey(fallback: String?): String? {
        val sync = ytm.accountDataSyncId ?: return null
        return MirrorStore.accountKeyOf(sync, "") ?: fallback
    }

    override suspend fun playlists(): Map<String, String> =
        ytm.libraryPlaylistsWhole().filterIsInstance<com.prism.music.data.model.PlaylistItem>().associate { it.id.removePrefix("VL") to it.title }

    override suspend fun read(id: String): RemoteList? {
        val p = try {
            ytm.ownedPlaylistWhole(id)
        } catch (e: com.prism.music.data.innertube.InnerTubeException) {
            if (e.code in 400..404) return null else throw e
        } ?: return null
        return RemoteList(p.title, p.description, p.entries.map { (song, slot) -> RemoteItem(song, slot) })
    }

    override suspend fun create(title: String, description: String, videoIds: List<String>): String? =
        ytm.createPlaylist(title, videoIds, description, "PRIVATE")?.removePrefix("VL")

    override suspend fun add(id: String, videoIds: List<String>): Collection<String> = ytm.addAllToPlaylist(id, videoIds).unsure
    override suspend fun remove(id: String, items: List<Pair<String, String>>) = ytm.removeAllFromPlaylist(id, items)
    override suspend fun move(id: String, slot: String, before: String?) = ytm.movePlaylistItem(id, slot, before)
    override suspend fun edit(id: String, title: String?, description: String?) = ytm.editPlaylist(id, title = title, description = description)
    override suspend fun delete(id: String) = ytm.deletePlaylist(id)
}
