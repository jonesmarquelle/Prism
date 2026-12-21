package com.prism.music.data.mirror

import com.prism.music.data.model.Song
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.random.Random

/**
 * "Keep Prism's playlists in your YouTube account" (plan-sync.md 1b) on fakes: a made-up account in memory, never
 * YouTube. Every rule of [PlaylistMirror] has a test here.
 */
class PlaylistMirrorTest {
    @get:Rule val tmp = TemporaryFolder()

    // ------------------------------------------------------------------ Fakes

    /** An 11-character video id for song [n] ("vid0000001a"). */
    private fun vid(n: Int) = "vid" + n.toString().padStart(7, '0') + "a"
    private fun song(n: Int) = Song(vid(n), "Song $n")

    /** A made-up YouTube Music account: its playlists in memory, every call counted. */
    class FakeAccount : MirrorAccount {
        class Pl(var title: String, var description: String, val items: MutableList<Pair<String, String>> = ArrayList())
        val lists = LinkedHashMap<String, Pl>()
        val calls = ArrayList<String>()
        private var nextId = 1
        private var nextSlot = 1
        var failReads = false
        /** Videos YouTube won't take (removed, private, blocked): left out of an add without a word, as YouTube does. */
        val refuse = HashSet<String>()
        /** YouTube's most songs in a playlist; more are left out. */
        var cap = 5_000
        /** Reads answer without a description (a page YouTube sent short). */
        var noDescription = false
        /** The playlist list stops short: it can't be read whole. */
        var listingFails = false
        var failCreate = false
        var failRemove = false
        /** Runs before each call, with its name ("read", "add"...): something happening meanwhile. */
        var onCall: (String) -> Unit = {}
        /** Every video id sent in an add call that went through. */
        val added = ArrayList<String>()
        /** The next this many add calls fail (a network blip): nothing of theirs is added. */
        var failNextAdds = 0
        /**
         * The next add call takes only this many songs, then the connection drops: it says it can't tell about the
         * rest (Prism's YouTube client after a batch was turned down and sent song by song).
         */
        var dropAfter: Int? = null
        /** A slow YouTube: a new playlist can't be read or listed until [hidden] is cleared. */
        var slow = false
        val hidden = HashSet<String>()
        /**
         * Signed out on YouTube's side (a cookie that stopped working while the app still says signed in): the playlist
         * list comes back empty without an error, and every read finds no playlist of the account's.
         */
        var signedOutThere = false

        private fun takes(p: Pl, v: String) = v !in refuse && p.items.size < cap && p.items.none { it.first == v }

        fun ids(id: String) = lists.getValue(id).items.map { it.first }
        fun count(kind: String) = calls.count { it.startsWith("$kind ") }
        fun mirrorsOf(prismId: String) = lists.filterValues { MirrorMarker.prismIdIn(it.description) == prismId }.keys

        /** A playlist the listener made on YouTube (no marker). */
        fun own(title: String, vararg songs: String, description: String = "My own list"): String {
            val id = "PLown${nextId++}"
            lists[id] = Pl(title, description, songs.map { it to "slot${nextSlot++}" }.toMutableList())
            return id
        }

        override suspend fun playlists(): Map<String, String> {
            calls += "playlists "; onCall("playlists")
            if (listingFails) throw java.io.IOException("the list stopped short")
            if (signedOutThere) return emptyMap()
            return lists.filterKeys { it !in hidden }.mapValues { it.value.title }
        }
        override suspend fun read(id: String): RemoteList? {
            calls += "read $id"; onCall("read")
            if (failReads) throw java.io.IOException("offline")
            if (signedOutThere || id in hidden) return null
            val p = lists[id] ?: return null
            // A row YouTube sent without its slot is written "-".
            return RemoteList(p.title, if (noDescription) null else p.description, p.items.map { (v, s) -> RemoteItem(Song(v, "Remote $v"), s.takeIf { it != "-" }) })
        }
        override suspend fun create(title: String, description: String, videoIds: List<String>): String? {
            calls += "create $title"; onCall("create")
            if (failCreate) return null
            val id = "PLmirror${nextId++}"
            val p = Pl(title, description)
            lists[id] = p
            if (slow) hidden += id
            videoIds.forEach { if (takes(p, it)) p.items += it to "slot${nextSlot++}" }
            return id
        }
        override suspend fun add(id: String, videoIds: List<String>): List<String> {
            calls += "add $id ${videoIds.size}"; onCall("add")
            if (failNextAdds > 0) { failNextAdds--; throw java.io.IOException("offline for a moment") }
            val p = lists.getValue(id)
            val sent = dropAfter?.let { n -> dropAfter = null; videoIds.take(n) } ?: videoIds
            added += sent
            sent.forEach { if (takes(p, it)) p.items += it to "slot${nextSlot++}" }
            return videoIds.drop(sent.size)
        }
        override suspend fun remove(id: String, items: List<Pair<String, String>>) {
            calls += "remove $id ${items.size}"; onCall("remove")
            val p = lists.getValue(id)
            // YouTube refuses the whole request when a slot isn't there (any more).
            if (failRemove || items.any { (_, slot) -> p.items.none { it.second == slot } }) throw java.io.IOException("Precondition check failed")
            val slots = items.map { it.second }.toSet()
            p.items.removeAll { it.second in slots }
        }
        override suspend fun move(id: String, slot: String, before: String?) {
            calls += "move $id"
            val items = lists.getValue(id).items
            val item = items.first { it.second == slot }
            items.remove(item)
            val at = before?.let { b -> items.indexOfFirst { it.second == b } } ?: items.size
            items.add(at, item)
        }
        override suspend fun edit(id: String, title: String?, description: String?) {
            calls += "edit $id"; onCall("edit")
            val p = lists.getValue(id)
            title?.let { p.title = it }
            description?.let { p.description = it }
        }
        override suspend fun delete(id: String) { calls += "delete $id"; lists.remove(id) }
    }

    /** Prism's own playlists in memory. */
    class FakeOwn : OwnLists {
        val lists = LinkedHashMap<String, OwnList>()
        override fun all() = lists.values.toList()
        override fun replace(before: OwnList, title: String, description: String, songs: List<Song>): Boolean {
            val now = lists[before.id] ?: return false
            if (now.title != before.title || now.description != before.description || now.songs.map { it.id } != before.songs.map { it.id }) return false
            lists[before.id] = OwnList(before.id, title, description, songs)
            return true
        }
        fun ids(id: String) = lists.getValue(id).songs.map { it.id }
    }

    private val own = FakeOwn()
    private val accounts = mapOf("A" to FakeAccount(), "B" to FakeAccount())
    private var account: String? = "A"
    private var on = true
    private var clock = 1_000_000L
    /** The account the connection itself says it's for, when that's known apart from the app's settings. */
    private var connection: String? = null
    private val yt get() = accounts.getValue(account ?: "A")

    /** Whichever account is signed in. */
    private val current = object : MirrorAccount {
        val a get() = yt
        override fun accountKey(fallback: String?) = connection ?: fallback
        override suspend fun playlists() = a.playlists()
        override suspend fun read(id: String) = a.read(id)
        override suspend fun create(title: String, description: String, videoIds: List<String>) = a.create(title, description, videoIds)
        override suspend fun add(id: String, videoIds: List<String>) = a.add(id, videoIds)
        override suspend fun remove(id: String, items: List<Pair<String, String>>) = a.remove(id, items)
        override suspend fun move(id: String, slot: String, before: String?) = a.move(id, slot, before)
        override suspend fun edit(id: String, title: String?, description: String?) = a.edit(id, title, description)
        override suspend fun delete(id: String) = a.delete(id)
    }

    private val storeFile by lazy { tmp.newFolder("library").resolve(MirrorStore.FILE) }
    private fun mirror(store: MirrorStore = MirrorStore(storeFile), lists: OwnLists = own) =
        PlaylistMirror(store, lists, current, { account }, { on }, { clock })

    private fun prism(id: String, title: String, vararg n: Int, description: String = "") {
        own.lists[id] = OwnList(id, title, description, n.map { song(it) })
    }

    private fun sync(m: PlaylistMirror, changedOnly: Boolean = false) = runBlocking { m.sync(changedOnly) }
    private fun mirrorOf(prismId: String): String = yt.mirrorsOf(prismId).single()

    // ------------------------------------------------------------------ Tests

    @Test fun eachPrismPlaylistGetsAPrivateMirrorWithTheMarkerAndItsSongsInOrder() {
        prism("prism:road", "Road trip", 3, 1, 2, description = "For the drive")
        val r = sync(mirror())
        assertEquals(1, r.created)
        val id = mirrorOf("prism:road")
        val p = yt.lists.getValue(id)
        assertEquals("Road trip", p.title)
        assertEquals("Made with Prism (prism:road)\n\nFor the drive", p.description)
        assertEquals(listOf(vid(3), vid(1), vid(2)), yt.ids(id))
        // Made once: the next sync only reads it.
        sync(mirror())
        assertEquals(1, yt.count("create"))
    }

    @Test fun offOrSignedOutNothingHappensAtAll() {
        prism("prism:a", "A list", 1)
        on = false
        assertTrue(sync(mirror()).skipped)
        on = true; account = null
        assertTrue(sync(mirror()).skipped)
        assertTrue(accounts.values.all { it.calls.isEmpty() })
    }

    @Test fun prismsAddsRemovesAndReorderingArePushedWithFewCalls() {
        prism("prism:a", "Mix", 1, 2, 3, 4, 5)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        yt.calls.clear()
        // Song 2 out, 6 and 7 in, 5 to the front.
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(5, 1, 3, 6, 4, 7).map { song(it) })
        val r = sync(m, changedOnly = true)
        assertEquals(1, r.pushed)
        assertEquals(listOf(5, 1, 3, 6, 4, 7).map { vid(it) }, yt.ids(id))
        assertEquals("one batch out", 1, yt.count("remove"))
        assertEquals("one batch in", 1, yt.count("add"))
        // 5 to the front and 6 before 4: two moves, not one per song.
        assertEquals(2, yt.count("move"))
        assertEquals(listOf(5, 1, 3, 6, 4, 7).map { vid(it) }, own.ids("prism:a"))
    }

    @Test fun anEditOnlyHereReadsOnlyThatPlaylist() {
        prism("prism:a", "One", 1); prism("prism:b", "Two", 2)
        val m = mirror()
        sync(m)
        yt.calls.clear()
        own.lists["prism:b"] = own.lists.getValue("prism:b").copy(songs = listOf(song(2), song(9)))
        sync(m, changedOnly = true)
        assertEquals(listOf("read ${mirrorOf("prism:b")}"), yt.calls.filter { it.startsWith("read") }.distinct())
        yt.calls.clear()
        sync(m, changedOnly = true)
        assertTrue("nothing changed here: no call", yt.calls.isEmpty())
    }

    @Test fun aMirrorChangedElsewhereUpdatesThePrismPlaylist() {
        prism("prism:a", "Gym", 1, 2, 3, description = "Loud")
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        // On another device: song 4 added, 1 taken out, 3 moved first, renamed, description changed (marker kept).
        runBlocking {
            yt.add(id, listOf(vid(4)))
            yt.remove(id, listOf(vid(1) to yt.lists.getValue(id).items.first { it.first == vid(1) }.second))
            val s3 = yt.lists.getValue(id).items.first { it.first == vid(3) }.second
            val s2 = yt.lists.getValue(id).items.first { it.first == vid(2) }.second
            yt.move(id, s3, s2)
            yt.edit(id, "Gym 2026", "Made with Prism (prism:a)\n\nVery loud")
        }
        yt.calls.clear()
        val r = sync(m)
        assertEquals(1, r.pulled)
        val now = own.lists.getValue("prism:a")
        assertEquals(listOf(3, 2, 4).map { vid(it) }, now.songs.map { it.id })
        assertEquals("Gym 2026", now.title)
        assertEquals("Very loud", now.description)
        assertEquals("nothing written back", 0, yt.calls.count { !it.startsWith("read") })
    }

    @Test fun aRenameHereIsPushedAndTheMarkerKept() {
        prism("prism:a", "Old name", 1, description = "Words")
        val m = mirror()
        sync(m)
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(title = "New name", description = "New words")
        sync(m, changedOnly = true)
        val p = yt.lists.getValue(mirrorOf("prism:a"))
        assertEquals("New name", p.title)
        assertEquals("Made with Prism (prism:a)\n\nNew words", p.description)
        assertEquals(1, yt.count("edit"))
    }

    @Test fun editsOnBothSidesAreMerged() {
        prism("prism:a", "Both", 1, 2, 3, 4)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        // Here: 2 out, 5 in. There: 4 out, 6 in.
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(1, 3, 4, 5).map { song(it) })
        runBlocking {
            yt.remove(id, listOf(vid(4) to yt.lists.getValue(id).items.first { it.first == vid(4) }.second))
            yt.add(id, listOf(vid(6)))
        }
        sync(m)
        val want = listOf(1, 3, 5, 6).map { vid(it) }
        assertEquals(want, own.ids("prism:a"))
        assertEquals(want, yt.ids(id))
    }

    @Test fun aDeletedPrismPlaylistDeletesItsOwnMirrorOnly() {
        prism("prism:a", "Going", 1); prism("prism:b", "Staying", 2)
        val mine = yt.own("Going", vid(1))
        val m = mirror()
        sync(m)
        val goingMirror = mirrorOf("prism:a")
        own.lists.remove("prism:a")
        m.deleted("prism:a")
        val r = sync(m, changedOnly = true)
        assertEquals(1, r.deleted)
        assertFalse(goingMirror in yt.lists)
        assertTrue("the listener's own playlist of the same name stays", mine in yt.lists)
        assertEquals(1, yt.mirrorsOf("prism:b").size)
        assertEquals(listOf("delete $goingMirror"), yt.calls.filter { it.startsWith("delete") })
    }

    @Test fun aPlaylistWithoutTheMarkerIsNeverEditedOrDeleted() {
        // The listener's own playlists, one with Prism's title, one with a marker-like line that isn't the marker.
        val same = yt.own("Chill", vid(1), vid(2))
        val near = yt.own("Chill", vid(3), description = "Made with Prism, sort of")
        prism("prism:c", "Chill", 1, 2, 5)
        val m = mirror()
        sync(m)
        val mirrorId = mirrorOf("prism:c")
        assertTrue(mirrorId != same && mirrorId != near)
        // The listener takes the marker out of the mirror: it's theirs now. Prism lets it go and never touches it.
        runBlocking { yt.edit(mirrorId, null, "All mine now") }
        own.lists["prism:c"] = own.lists.getValue("prism:c").copy(songs = listOf(song(9)))
        yt.calls.clear()
        val r = sync(m)
        assertEquals(1, r.released)
        own.lists.remove("prism:c"); m.deleted("prism:c")
        sync(m)
        val touched = yt.calls.filter { c -> listOf("add", "remove", "move", "edit", "delete").any { c.startsWith("$it ") } }
        assertTrue("no write to any unmarked playlist: $touched", touched.none { it.contains(same) || it.contains(near) || it.contains(mirrorId) })
        assertEquals(listOf(vid(1), vid(2)), yt.ids(same))
        assertEquals(listOf(vid(1), vid(2), vid(5)), yt.ids(mirrorId))
        assertEquals("All mine now", yt.lists.getValue(mirrorId).description)
    }

    @Test fun aMirrorDeletedOnYouTubeDropsTheLinkAndIsNotMadeAgain() {
        // The listener's own playlist: a read of it shows the account answers (an empty account looks signed out, B2).
        yt.own("Mine", vid(9))
        prism("prism:a", "Kept", 1, 2)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        runBlocking { yt.delete(id) }
        clock += PlaylistMirror.NEW_MS + 1
        val r = sync(m)
        assertEquals(1, r.released)
        assertEquals("the Prism playlist stays", listOf(vid(1), vid(2)), own.ids("prism:a"))
        repeat(3) { sync(m) }
        assertEquals("no loop of making it again", 1, yt.count("create"))
        assertTrue(yt.mirrorsOf("prism:a").isEmpty())
        assertTrue(m.mirrorIds().isEmpty())
    }

    @Test fun aNewMirrorYouTubeDoesntShowYetIsNotTakenForDeleted() {
        prism("prism:a", "Fresh", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        val p = yt.lists.remove(id)!!
        val r = sync(m)
        assertEquals(0, r.released)
        assertEquals(1, r.failed)
        yt.lists[id] = p
        assertEquals(setOf(id), m.mirrorIds())
    }

    @Test fun aReadThatFailsChangesNothing() {
        prism("prism:a", "Net", 1, 2)
        val m = mirror()
        sync(m)
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(2)))
        yt.failReads = true
        val r = sync(m)
        assertTrue(r.failed > 0)
        assertEquals(0, yt.calls.count { c -> listOf("add", "remove", "move", "edit", "delete").any { c.startsWith("$it ") } })
        yt.failReads = false
        sync(m, changedOnly = true)
        assertEquals(listOf(vid(2)), yt.ids(mirrorOf("prism:a")))
    }

    @Test fun linksArePerAccountAndSignOutStopsEverything() {
        prism("prism:a", "Shared", 1, 2)
        val m = mirror()
        sync(m)
        val inA = accounts.getValue("A").mirrorsOf("prism:a").single()
        // Signed out: an edit waits, nothing is called.
        account = null
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(2), song(3)))
        assertTrue(sync(m).skipped)
        // Another account: its own mirror; the first account's is left alone.
        account = "B"
        sync(m)
        val inB = accounts.getValue("B").mirrorsOf("prism:a").single()
        assertEquals(listOf(1, 2, 3).map { vid(it) }, accounts.getValue("B").ids(inB))
        assertEquals(listOf(1, 2).map { vid(it) }, accounts.getValue("A").ids(inA))
        assertEquals(setOf(inB), m.mirrorIds())
        // Back to the first: its link is still there, nothing new is made, and the edit reaches it.
        account = "A"
        sync(m)
        assertEquals(1, accounts.getValue("A").count("create"))
        assertEquals(listOf(1, 2, 3).map { vid(it) }, accounts.getValue("A").ids(inA))
        // A delete reaches each account's mirror, at its next sync there.
        own.lists.remove("prism:a"); m.deleted("prism:a")
        sync(m)
        assertFalse(inA in accounts.getValue("A").lists)
        assertTrue(inB in accounts.getValue("B").lists)
        account = "B"; sync(m)
        assertFalse(inB in accounts.getValue("B").lists)
    }

    @Test fun anotherDeviceLinksToTheMirrorAlreadyMadeInsteadOfMakingASecond() {
        prism("prism:a", "Both devices", 1, 2)
        sync(mirror())
        // The desktop: the same Prism playlist (home-network sync brought it), its own links file, one more song.
        val desktop = FakeOwn().apply { lists["prism:a"] = OwnList("prism:a", "Both devices", "", listOf(song(1), song(2), song(3))) }
        val r = sync(mirror(MirrorStore(tmp.newFolder("desktop").resolve(MirrorStore.FILE)), desktop))
        assertEquals(1, r.linked)
        assertEquals(1, yt.count("create"))
        assertEquals(listOf(1, 2, 3).map { vid(it) }, yt.ids(mirrorOf("prism:a")))
    }

    @Test fun aLongPlaylistIsMadeThenFilledInBatches() {
        prism("prism:big", "Big", *(1..120).toList().toIntArray())
        sync(mirror())
        val id = mirrorOf("prism:big")
        assertEquals((1..120).map { vid(it) }, yt.ids(id))
        // 50 to a call (one request each), so a call that fails loses only its own songs: they're sent again next sync.
        assertEquals(listOf("create Big", "add $id 50", "add $id 20"), yt.calls.filter { it.startsWith("create") || it.startsWith("add") })
    }

    @Test fun filesOnTheDeviceStayInPrismWhereTheyWere() {
        val file = Song("local:42", "My recording")
        own.lists["prism:f"] = OwnList("prism:f", "Mixed", "", listOf(song(1), file, song(2)))
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:f")
        assertEquals(listOf(vid(1), vid(2)), yt.ids(id))
        runBlocking { yt.add(id, listOf(vid(3))) }
        sync(m)
        assertEquals(listOf(vid(1), "local:42", vid(2), vid(3)), own.ids("prism:f"))
    }

    @Test fun theMarkerIsALineOfItsOwn() {
        assertEquals("prism:abc", MirrorMarker.prismIdIn("Made with Prism (prism:abc)"))
        assertEquals("prism:abc", MirrorMarker.prismIdIn("Made with Prism (prism:abc)\n\nWords"))
        // Moved to the end by the listener: still Prism's.
        assertEquals("prism:abc", MirrorMarker.prismIdIn("Words\n\nMade with Prism (prism:abc)\n"))
        assertNull(MirrorMarker.prismIdIn("Made with Prism (prism:abc) and then more"))
        assertNull(MirrorMarker.prismIdIn("Words Made with Prism (prism:abc)"))
        assertNull(MirrorMarker.prismIdIn("Made with Prism, sort of"))
        assertNull(MirrorMarker.prismIdIn(null))
        assertEquals("Words", MirrorMarker.userPart("Made with Prism (prism:abc)\n\nWords"))
        assertEquals("Words", MirrorMarker.userPart("Words\n\nMade with Prism (prism:abc)"))
        assertEquals("", MirrorMarker.userPart(MirrorMarker.description("", "prism:x")))
        // A long description is cut, never the marker.
        val long = MirrorMarker.description("x".repeat(9_000), "prism:x")
        assertTrue(long.length <= 5_000)
        assertEquals("prism:x", MirrorMarker.prismIdIn(long.take(200)))
    }

    @Test fun mergeRules() {
        val b = listOf("a", "b", "c")
        assertEquals(listOf("a", "c", "d"), PlaylistMirror.mergeIds(b, listOf("a", "c", "d"), b))
        assertEquals(listOf("c", "a"), PlaylistMirror.mergeIds(b, b, listOf("c", "a")))
        assertEquals(listOf("a", "d", "e"), PlaylistMirror.mergeIds(b, listOf("a", "c", "d"), listOf("a", "b", "e")))
        assertEquals(listOf("x", "y"), PlaylistMirror.mergeIds(emptyList(), listOf("x"), listOf("y", "x"), baseKnown = false))
        assertEquals("there", PlaylistMirror.mergeText("base", "base", "there"))
        assertEquals("here", PlaylistMirror.mergeText("base", "here", "there"))
    }

    @Test fun movesPutAnyOrderRightWithTheFewestMoves() {
        val rnd = Random(7)
        repeat(300) {
            val target = (1..rnd.nextInt(0, 12)).map { "s$it" }
            val current = target.shuffled(rnd)
            val moves = PlaylistMirror.moves(current, target)
            val list = current.toMutableList()
            for ((s, before) in moves) { list.remove(s); list.add(before?.let { list.indexOf(it) } ?: list.size, s) }
            assertEquals(target, list)
            assertTrue(moves.size <= target.size)
        }
        assertEquals(1, PlaylistMirror.moves(listOf("b", "c", "d", "a"), listOf("a", "b", "c", "d")).size)
    }

    @Test fun theAccountKeyIsAHashAndTheSameOnEveryDevice() {
        val k = MirrorStore.accountKeyOf("made-up-channel-id||", "")
        assertNotNull(k)
        assertEquals(k, MirrorStore.accountKeyOf("made-up-channel-id||", "someone@example.com"))
        assertFalse(k!!.contains("made-up"))
        assertNull(MirrorStore.accountKeyOf("", " "))
        assertEquals(MirrorStore.accountKeyOf("", "Someone@Example.com"), MirrorStore.accountKeyOf("||", "someone@example.com"))
    }

    @Test fun linksSurviveARestart() {
        prism("prism:a", "Kept", 1)
        sync(mirror())
        val again = mirror(MirrorStore(storeFile))
        assertEquals(setOf(mirrorOf("prism:a")), again.mirrorIds())
        sync(again)
        assertEquals(1, yt.count("create"))
    }

    // ------------------------------------------------------------------ Review round (15 Dec): each failed on f8503540..6dcd162f

    /** 1: a song YouTube won't take stays in Prism; only a song that was in the mirror and went is taken out. */
    @Test fun songsYouTubeRefusesStayInPrism() {
        yt.refuse += vid(3)
        prism("prism:a", "Picky", 1, 2, 3, 4)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        assertEquals(listOf(1, 2, 4).map { vid(it) }, yt.ids(id))
        repeat(2) { sync(m); sync(m, changedOnly = true) }
        assertEquals("the refused song is still in Prism, in its place", listOf(1, 2, 3, 4).map { vid(it) }, own.ids("prism:a"))
        // Refused when added later, too.
        yt.refuse += vid(5)
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = own.lists.getValue("prism:a").songs + song(5))
        sync(m, changedOnly = true); sync(m)
        assertEquals(listOf(1, 2, 3, 4, 5).map { vid(it) }, own.ids("prism:a"))
        // A song taken out on YouTube still goes.
        runBlocking { yt.remove(id, listOf(vid(1) to yt.lists.getValue(id).items.first { it.first == vid(1) }.second)) }
        sync(m)
        assertEquals(listOf(2, 3, 4, 5).map { vid(it) }, own.ids("prism:a"))
    }

    @Test fun aPlaylistOverYouTubesLimitKeepsAllItsSongsInPrism() {
        yt.cap = 5_000
        prism("prism:huge", "Huge", *(1..5_010).toList().toIntArray())
        val m = mirror()
        sync(m)
        assertEquals(5_000, yt.ids(mirrorOf("prism:huge")).size)
        sync(m); sync(m)
        assertEquals((1..5_010).map { vid(it) }, own.ids("prism:huge"))
    }

    /** 2: an edit made in Prism while a sync waits on YouTube is kept, and reaches the mirror. */
    @Test fun anEditMadeDuringASyncIsNotLost() {
        prism("prism:a", "Busy", 1, 2)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        runBlocking { yt.add(id, listOf(vid(4))) } // changed on another device
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(2), song(5))) // and here
        var once = true
        yt.onCall = { call ->
            if (call == "read" && once) {
                once = false
                // The listener adds a song while the sync waits on YouTube.
                own.lists["prism:a"] = own.lists.getValue("prism:a").let { it.copy(songs = it.songs + song(9)) }
            }
        }
        sync(m)
        yt.onCall = {}
        assertEquals(setOf(1, 2, 4, 5, 9).map { vid(it) }.toSet(), own.ids("prism:a").toSet())
        sync(m, changedOnly = true)
        assertEquals(own.ids("prism:a").toSet(), yt.ids(id).toSet())
    }

    /** 3: a read without the description, or a playlist list that stops short, drops nothing. */
    @Test fun aReadWithoutTheDescriptionKeepsTheLink() {
        prism("prism:a", "Short", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        yt.noDescription = true
        val r = sync(m)
        assertEquals(0, r.released)
        assertEquals(setOf(id), m.mirrorIds())
        yt.noDescription = false
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(2)))
        sync(m, changedOnly = true)
        assertEquals(listOf(vid(1), vid(2)), yt.ids(id))
    }

    @Test fun aPlaylistListThatStopsShortNeverCountsAMirrorAsDeleted() {
        yt.own("Mine", vid(9))
        prism("prism:a", "Listed", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        val p = yt.lists.remove(id)!!
        clock += PlaylistMirror.NEW_MS + 1
        yt.listingFails = true
        assertEquals(0, sync(m).released)
        assertEquals(setOf(id), m.mirrorIds())
        yt.listingFails = false
        assertEquals(1, sync(m).released)
        assertTrue(p.items.isNotEmpty())
    }

    /** 4: a song in the mirror twice: one copy is taken out, once, and a rename isn't held back by a refused removal. */
    @Test fun aSongTwiceInTheMirrorIsTakenOutOnce() {
        prism("prism:a", "Twice", 1, 2)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        runBlocking { yt.lists.getValue(id).items += vid(2) to "slot-extra" }
        sync(m)
        assertEquals(listOf(vid(1), vid(2)), yt.ids(id))
        assertEquals(listOf(vid(1), vid(2)), own.ids("prism:a"))
        assertEquals(1, yt.count("remove"))
        // YouTube refuses every removal now: the new name still goes through.
        yt.failRemove = true
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(title = "Once", songs = listOf(song(1)))
        sync(m, changedOnly = true)
        assertEquals("Once", yt.lists.getValue(id).title)
    }

    /** 5: a playlist deleted while its mirror is being made takes the new mirror with it. */
    @Test fun aPlaylistDeletedWhileItsMirrorIsMadeLeavesNoMirror() {
        prism("prism:a", "Gone soon", 1)
        val m = mirror()
        yt.onCall = { call -> if (call == "create") { own.lists.remove("prism:a"); m.deleted("prism:a") } }
        sync(m)
        yt.onCall = {}
        assertTrue(yt.mirrorsOf("prism:a").isEmpty())
        assertTrue(m.mirrorIds().isEmpty())
    }

    @Test fun aLinkWhosePlaylistIsGoneDeletesItsMirrorButAnEmptyLibraryDeletesNothing() {
        prism("prism:a", "Stays", 1); prism("prism:b", "Goes", 2)
        val m = mirror()
        sync(m)
        val goes = mirrorOf("prism:b")
        val stays = mirrorOf("prism:a")
        // Deleted while no sync could hear it (no deleted() call).
        own.lists.remove("prism:b")
        sync(m)
        assertFalse(goes in yt.lists)
        // Prism's file didn't load: no playlists at all. Nothing is deleted.
        val saved = own.lists.toMap()
        own.lists.clear()
        sync(m)
        assertTrue(stays in yt.lists)
        own.lists.putAll(saved)
        sync(m)
        assertEquals(setOf(stays), m.mirrorIds())
    }

    /** 6: long words, Prism's own song details, a failed make waiting, an account change partway. */
    @Test fun longTitlesAndDescriptionsNeverComeBackShort() {
        val title = "T".repeat(180)
        val words = "w".repeat(2_500)
        prism("prism:a", title, 1, description = words)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        assertEquals(150, yt.lists.getValue(id).title.length)
        yt.calls.clear()
        sync(m); sync(m)
        assertEquals(title, own.lists.getValue("prism:a").title)
        assertEquals(words, own.lists.getValue("prism:a").description)
        assertEquals("no edit loop", 0, yt.count("edit"))
    }

    @Test fun pulledSongsKeepPrismsDetails() {
        own.lists["prism:a"] = OwnList("prism:a", "Details", "", listOf(Song(vid(1), "Prism's own title")))
        val m = mirror()
        sync(m)
        runBlocking { yt.add(mirrorOf("prism:a"), listOf(vid(2))) }
        sync(m)
        assertEquals(listOf("Prism's own title", "Remote ${vid(2)}"), own.lists.getValue("prism:a").songs.map { it.title })
    }

    @Test fun aMirrorThatCouldntBeMadeWaitsBeforeTryingAgain() {
        prism("prism:a", "Later", 1)
        yt.failCreate = true
        val m = mirror()
        sync(m)
        yt.calls.clear()
        sync(m); sync(m, changedOnly = true)
        assertTrue("no calls while it waits: ${yt.calls}", yt.calls.isEmpty())
        yt.failCreate = false
        clock += PlaylistMirror.MAKE_BACKOFF_MS
        assertEquals(1, sync(m).created)
    }

    @Test fun anAccountChangePartwayStopsTheSync() {
        prism("prism:a", "One", 1); prism("prism:b", "Two", 2)
        val m = mirror()
        val a = accounts.getValue("A")
        a.onCall = { call -> if (call == "create") account = "B" }
        sync(m)
        a.onCall = {}
        assertEquals("only the first, already under way", 1, a.count("create"))
        assertTrue("nothing reached the other account", accounts.getValue("B").calls.isEmpty())
        // The links follow the account the connection says its calls go to, not only what the app's settings say.
        account = "A"; connection = "A-as-the-connection-says"
        sync(m)
        assertEquals(setOf(mirrorOf("prism:b")) + mirrorOf("prism:a"), m.mirrorIds())
        connection = null
        assertTrue("the settings' account has its own links", m.mirrorIds().isEmpty())
    }

    @Test fun eachRowOfAPlaylistPageKeepsItsOwnSlot() {
        val page = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"contents":[
              {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"aaaaaaaaaaa","playlistSetVideoId":"S1"}}},
              {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"bbbbbbbbbbb","playlistSetVideoId":"S2"}}},
              {"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"aaaaaaaaaaa","playlistSetVideoId":"S3"}}}
            ]}""",
        )
        assertEquals(
            listOf("aaaaaaaaaaa" to "S1", "bbbbbbbbbbb" to "S2", "aaaaaaaaaaa" to "S3"),
            com.prism.music.data.innertube.YouTubeMusic.setVideoIdEntriesIn(page),
        )
    }

    // ------------------------------------------------------------------ Fix round 2

    /** R2-1: a song taken out in Prism while a sync runs is not put back by the merge done again. */
    @Test fun aRemovalInPrismDuringASyncIsNotPutBack() {
        prism("prism:a", "Busy", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        runBlocking { yt.add(id, listOf(vid(3))) } // y, added on YouTube
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(2))) // x, added here
        var once = true
        // Pushing x to the mirror, the listener takes x out of Prism again.
        yt.onCall = { call -> if (call == "add" && once) { once = false; own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1))) } }
        sync(m)
        yt.onCall = {}
        assertEquals(listOf(vid(1), vid(3)), own.ids("prism:a"))
        assertEquals(listOf(vid(1), vid(3)), yt.ids(id))
    }

    /** R2-1: three passes that each lose the race leave a link the next sync merges right; a refused song is sent once. */
    @Test fun threeLostRacesThenTheNextSyncIsStillRight() {
        prism("prism:a", "Busy", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        runBlocking { yt.add(id, listOf(vid(3))) }
        yt.refuse += vid(7)
        yt.added.clear()
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(2), song(7)))
        var reads = 0
        var removed = false
        yt.onCall = { call ->
            if (call == "add" && !removed) { removed = true; own.lists["prism:a"] = own.lists.getValue("prism:a").let { l -> l.copy(songs = l.songs.filterNot { it.id == vid(2) }) } }
            // Every read, the listener edits the description: every pass loses the race.
            if (call == "read") own.lists["prism:a"] = own.lists.getValue("prism:a").copy(description = "edit ${reads++}")
        }
        val r = sync(m)
        yt.onCall = {}
        assertEquals("all three passes lost the race", 1, r.failed)
        assertEquals(0, r.pulled)
        sync(m)
        // The refused song keeps its place in Prism; the mirror's new song comes after Prism's own.
        assertEquals(listOf(vid(1), vid(7), vid(3)), own.ids("prism:a"))
        assertEquals(listOf(vid(1), vid(3)), yt.ids(id))
        assertEquals("a refused song is sent once", 1, yt.added.count { it == vid(7) })
        assertEquals(own.lists.getValue("prism:a").description, MirrorMarker.userPart(yt.lists.getValue(id).description))
    }

    /** R2-2: an add that fails partway while a mirror is made: its songs are sent again next time, not refused. */
    @Test fun aNetworkBlipWhileMakingSendsTheRestNextTime() {
        prism("prism:big", "Big", *(1..120).toList().toIntArray())
        yt.failNextAdds = 1
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:big")
        assertTrue(yt.ids(id).size < 120)
        sync(m)
        assertEquals((1..120).map { vid(it) }, yt.ids(id))
        assertEquals((1..120).map { vid(it) }, own.ids("prism:big"))
    }

    /** R2-2: an add that fails partway while Prism's songs are pushed: sent again next sync. */
    @Test fun aNetworkBlipWhilePushingSendsTheRestNextTime() {
        prism("prism:a", "Grows", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = (1..61).map { song(it) })
        yt.failNextAdds = 1
        sync(m, changedOnly = true)
        sync(m, changedOnly = true)
        assertEquals((1..61).map { vid(it) }, yt.ids(id))
        assertEquals((1..61).map { vid(it) }, own.ids("prism:a"))
    }

    /** R2-3: deleted while its mirror is made, on a YouTube slow to show new playlists: deleted once YouTube shows it. */
    @Test fun aMirrorMadeOnASlowYouTubeIsStillDeletedWithItsPlaylist() {
        prism("prism:a", "Gone soon", 1)
        yt.slow = true
        val m = mirror()
        yt.onCall = { call -> if (call == "create") { own.lists.remove("prism:a"); m.deleted("prism:a") } }
        sync(m)
        yt.onCall = {}
        val id = yt.mirrorsOf("prism:a").single()
        clock += 60_000
        sync(m) // still not shown: the delete waits
        yt.slow = false; yt.hidden.clear()
        clock += 60_000
        sync(m)
        assertFalse(id in yt.lists)
    }

    /** R2-3: a playlist deleted on a later sync, soon after its mirror was made and before YouTube shows it. */
    @Test fun aPlaylistDeletedSoonAfterItsMirrorWasMadeStillDeletesIt() {
        prism("prism:a", "Short lived", 1)
        yt.slow = true
        val m = mirror()
        sync(m)
        val id = yt.mirrorsOf("prism:a").single()
        own.lists.remove("prism:a"); m.deleted("prism:a")
        clock += 60_000
        sync(m)
        yt.slow = false; yt.hidden.clear()
        clock += 60_000
        sync(m)
        assertFalse(id in yt.lists)
    }

    /** Small: a second copy YouTube sends without a slot can't be taken out, so it isn't tried at every sync. */
    @Test fun aSecondCopyWithoutASlotIsNotPushedAtEverySync() {
        prism("prism:a", "Twice", 1, 2)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        yt.lists.getValue(id).items += vid(1) to "-"
        sync(m)
        yt.calls.clear()
        val r = sync(m)
        assertEquals(0, r.pushed)
        assertEquals(listOf("read $id"), yt.calls)
        assertEquals(listOf(vid(1), vid(2)), own.ids("prism:a"))
    }

    // ------------------------------------------------------------------ Fix round 3

    /** R3-1b: a batch turned down, sent song by song, the connection drops after song 20: the rest aren't refused. */
    @Test fun songsAConnectionDropLeftUnsentAreSentAgainNotRefused() {
        prism("prism:a", "Grows", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = (1..51).map { song(it) })
        yt.dropAfter = 20
        sync(m, changedOnly = true)
        assertEquals(21, yt.ids(id).size)
        sync(m, changedOnly = true)
        assertEquals((1..51).map { vid(it) }, yt.ids(id))
        assertEquals((1..51).map { vid(it) }, own.ids("prism:a"))
    }

    /** R3-1a: a refused song is sent again after an hour, then after a wait that doubles; once YouTube takes it, it's in. */
    @Test fun aRefusedSongIsTriedAgainLaterNotNeverAndNotEverySync() {
        prism("prism:a", "Waits", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        yt.refuse += vid(9)
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(9)))
        fun sent() = yt.added.count { it == vid(9) }
        sync(m)
        assertEquals(1, sent())
        clock += 30 * 60_000L; sync(m)
        assertEquals("not again within the hour", 1, sent())
        clock += 31 * 60_000L; sync(m)
        assertEquals("again after an hour", 2, sent())
        clock += 61 * 60_000L; sync(m)
        assertEquals("the next wait is two hours", 2, sent())
        clock += 60 * 60_000L; sync(m)
        assertEquals(3, sent())
        assertEquals(listOf(vid(1), vid(9)), own.ids("prism:a"))
        yt.refuse.clear()
        clock += 5 * 60 * 60_000L; sync(m)
        assertEquals(listOf(vid(1), vid(9)), yt.ids(id))
        assertEquals(listOf(vid(1), vid(9)), own.ids("prism:a"))
        // The wait never grows past a week.
        assertEquals(Refusal.REFUSAL_MAX_MS, Refusal(0, 30).due())
    }

    /** R3-2: a song added on another device while a sync runs stays in the mirror and reaches Prism. */
    @Test fun aSongAddedOnYouTubeDuringASyncStays() {
        prism("prism:a", "Shared", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(2)))
        var once = true
        yt.onCall = { call -> if (call == "add" && once) { once = false; yt.lists.getValue(id).items += vid(5) to "slot-other" } }
        sync(m)
        yt.onCall = {}
        sync(m)
        assertTrue(vid(5) in yt.ids(id))
        assertTrue(vid(5) in own.ids("prism:a"))
    }

    /** R3-2, the retry: a song added on YouTube while a pass loses the race with Prism also stays. */
    @Test fun aSongAddedOnYouTubeDuringALostRaceStays() {
        prism("prism:a", "Shared", 1)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(2)))
        var once = true
        yt.onCall = { call ->
            if (call == "add" && once) {
                once = false
                yt.lists.getValue(id).items += vid(5) to "slot-other"
                // And here, a rename: this pass loses the race and merges again.
                own.lists["prism:a"] = own.lists.getValue("prism:a").copy(title = "Shared too")
            }
        }
        sync(m)
        yt.onCall = {}
        sync(m)
        assertTrue(vid(5) in yt.ids(id))
        assertTrue(vid(5) in own.ids("prism:a"))
        assertEquals("Shared too", yt.lists.getValue(id).title)
    }

    // ------------------------------------------------------------------ Release check 1.9.0 (B2-B5)

    /** B2: signed out on YouTube's side, the list is empty and every read finds nothing: no link goes, no delete is dropped. */
    @Test fun anEmptyListingAndNullReadsReleaseNothing() {
        prism("prism:a", "One", 1); prism("prism:b", "Two", 2); prism("prism:c", "Three", 3)
        val m = mirror()
        sync(m)
        val a = mirrorOf("prism:a"); val b = mirrorOf("prism:b"); val c = mirrorOf("prism:c")
        own.lists.remove("prism:c"); m.deleted("prism:c")
        clock += PlaylistMirror.NEW_MS + 1
        yt.signedOutThere = true
        val r = sync(m)
        assertEquals(0, r.released)
        assertEquals(setOf(a, b), m.mirrorIds())
        val stored = MirrorStore(storeFile).get("A")
        assertTrue("nothing let go for good: ${stored.released}", stored.released.isEmpty())
        assertEquals("the delete stays queued", setOf(c), stored.deleting.keys)
        // Signed in again on YouTube's side: the mirrors are followed as before and the queued delete goes through.
        yt.signedOutThere = false
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1), song(4)))
        val back = sync(m)
        assertEquals(0, back.released)
        assertEquals(1, back.deleted)
        assertFalse(c in yt.lists)
        assertEquals(listOf(vid(1), vid(4)), yt.ids(a))
        assertEquals("no mirror made again", 3, yt.count("create"))
    }

    /** B2: with the account readable (another mirror listed and read), a mirror deleted on YouTube is still let go. */
    @Test fun aMirrorDeletedOnYouTubeIsLetGoWhenTheAccountReadsFine() {
        prism("prism:a", "Kept", 1); prism("prism:b", "Deleted there", 2)
        val m = mirror()
        sync(m)
        val a = mirrorOf("prism:a"); val b = mirrorOf("prism:b")
        runBlocking { yt.delete(b) }
        clock += PlaylistMirror.NEW_MS + 1
        val r = sync(m)
        assertEquals(1, r.released)
        assertEquals(setOf(a), m.mirrorIds())
        assertEquals(setOf("prism:b"), MirrorStore(storeFile).get("A").released)
    }

    /**
     * B4: a read of the mirror missing more than half its songs while Prism is unchanged (a page YouTube sent short)
     * takes nothing out of Prism and sends nothing; a song added there still comes in.
     */
    @Test fun aMirrorReadMissingHalfItsSongsTakesNothingOutOfPrism() {
        val all = (1..12).toList().toIntArray()
        prism("prism:a", "Big", *all)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        val items = yt.lists.getValue(id).items
        items.removeAll { it.first in (1..7).map { n -> vid(n) } }
        items += vid(20) to "slot-new"
        yt.calls.clear()
        sync(m)
        assertEquals("nothing taken out, the new song in", (1..12).map { vid(it) } + vid(20), own.ids("prism:a"))
        assertEquals("nothing sent", 0, yt.calls.count { c -> listOf("add", "remove", "move").any { c.startsWith("$it ") } })
        // The same short read next time: still nothing out, nothing sent.
        yt.calls.clear()
        sync(m)
        assertEquals((1..12).map { vid(it) } + vid(20), own.ids("prism:a"))
        assertEquals(0, yt.calls.count { c -> listOf("add", "remove", "move").any { c.startsWith("$it ") } })
        // Really taken out on YouTube: it goes through once Prism's playlist changes too.
        own.lists["prism:a"] = own.lists.getValue("prism:a").let { it.copy(songs = it.songs + song(21)) }
        sync(m)
        assertEquals((8..12).map { vid(it) } + vid(20) + vid(21), own.ids("prism:a"))
        assertEquals(own.ids("prism:a"), yt.ids(id))
    }

    /** B4: a few songs taken out on YouTube (not more than half) still come out of Prism. */
    @Test fun aMirrorMissingAFewSongsTakesThemOutOfPrism() {
        prism("prism:a", "Big", *(1..12).toList().toIntArray())
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        yt.lists.getValue(id).items.removeAll { it.first in (1..6).map { n -> vid(n) } }
        sync(m)
        assertEquals((7..12).map { vid(it) }, own.ids("prism:a"))
    }

    /** B5: a song Prism took out whose mirror row has no slot can't be taken out there, so it isn't sent at every sync. */
    @Test fun aSlotlessSongPrismTookOutIsNotPushedAtEverySync() {
        prism("prism:a", "Slots", 1, 2)
        val m = mirror()
        sync(m)
        val id = mirrorOf("prism:a")
        val items = yt.lists.getValue(id).items
        items[1] = vid(2) to "-"
        own.lists["prism:a"] = own.lists.getValue("prism:a").copy(songs = listOf(song(1)))
        sync(m)
        yt.calls.clear()
        val r = sync(m)
        assertEquals(0, r.pushed)
        assertEquals(listOf("read $id"), yt.calls)
        assertEquals(listOf(vid(1)), own.ids("prism:a"))
    }
}
