package com.prism.music.sync

import com.prism.music.sync.World.Companion.DAY
import com.prism.music.sync.World.Companion.MINUTE
import com.prism.music.sync.World.Companion.SECOND
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The third read's findings on ab89c1ba (fix round 3), lettered as there; built from its probe tests P1-P4. */
class HardeningThreeTest {
    private val w = World()
    private val phone = Device("phone", w)
    private val pc = Device("pc", w)

    /** A page that proves a clash on [d] (a change under its id it never made), as anyone could send. */
    private fun forgeProof(d: Device, claimed: String, peerKey: String?, item: String) {
        val key = peerKey ?: claimed // no key: each claimed name its own peer
        val h = d.store.hello(key)
        val me = d.store.device
        val forged = Change((h.seen[me] ?: 0L) + 1, SyncKinds.PLAYLIST, item, Stamp(w.t, 0, me), "v")
        d.engine.receive(SyncBatch(claimed, listOf(forged), emptyMap(), answers = h.fingerprint()), key)
    }

    private fun Device.order(list: String, vararg songs: String) {
        this.songs.lists[list] = songs.map { Member(it, "{\"title\":\"$it\"}") }.toMutableList()
    }

    // ---------------------------------------------------------------- A. New ids: a budget whoever asks, peers known by their pairing

    @Test fun aPeerNamingANewDeviceEachTimeGetsOneNewIdADay() {
        phone.edit { playlists.rows["a"] = "1" }
        sync(phone, pc)
        val ids = linkedSetOf(phone.store.device)
        for (i in 1..6) { forgeProof(phone, "evil$i", null, "x$i"); ids += phone.store.device }
        assertEquals("one new id, not six: $ids", 2, ids.size)
        assertTrue(phone.store.retired().size <= 1)
    }

    @Test fun atMostThreeNewIdsAWeekWhoeverAsks() {
        val at = ArrayList<Long>()
        var last = phone.store.device
        for (day in 0 until 21) {
            for (p in listOf("a", "b", "c")) {
                forgeProof(phone, "dev-$p", "key-$p", "x$day$p")
                if (phone.store.device != last) { at += w.t; last = phone.store.device }
            }
            w.advance(DAY)
        }
        assertTrue("some new ids were taken", at.isNotEmpty())
        for (t in at) assertTrue("at $t: ${at.count { it in t until t + 7 * DAY }} in a week", at.count { it in t until t + 7 * DAY } <= 3)
        for (i in 1 until at.size) assertTrue(at[i] - at[i - 1] >= DAY)
    }

    @Test fun aForgedMarkerForThisDeviceCountsAgainstTheSameBudget() {
        val ids = linkedSetOf(phone.store.device)
        for (i in 1..6) {
            val h = phone.store.hello("t")
            val marker = Change(i.toLong(), SyncStore.RETIRED, phone.store.device, Stamp(w.t, 0, "evil$i"), "1")
            phone.engine.receive(SyncBatch("evil$i", listOf(marker), emptyMap(), answers = h.fingerprint()), "evil$i")
            ids += phone.store.device
        }
        assertEquals("one new id, not six: $ids", 2, ids.size)
    }

    @Test fun weakSignsCountByThePairedPeerNotTheNameItGives() {
        phone.edit { playlists.rows["a"] = "1" }
        sync(phone, pc)
        val first = phone.store.device
        for (i in 1..2) { // the PC claims a different latest change of the phone's, under a different name each time
            pc.engine.scan()
            val h = phone.engine.hello("t")
            val real = pc.engine.answer(h, peerKey = "phone")
            val head = Head(h.seen[first] ?: 0L, Stamp(1, 0, first), "bogus")
            phone.engine.receive(real.copy(device = "alias$i", yourHead = head), peerKey = "pc")
        }
        assertNotEquals("the same paired peer showed it twice", first, phone.store.device)
    }

    // ---------------------------------------------------------------- B. Peers are capped and counted

    @Test fun pairedPeersAreCappedAndCountInTheStoreSize() {
        val vec = (1..50).associate { "d$it" to 0L }
        val before = pc.store.bytes()
        for (i in 1..20) { // since round 4 a peer past the cap pushes out the quietest one instead of being refused
            val h = pc.store.hello("t")
            pc.engine.receive(SyncBatch("evil$i", emptyList(), vec, answers = h.fingerprint()), "key$i")
            w.advance(SECOND)
        }
        assertEquals(SyncStore.MAX_PEERS, pc.store.peers().size)
        assertTrue("bytes ${pc.store.bytes()} vs $before", pc.store.bytes() > before + SyncStore.MAX_PEERS * 50 * 4)
        // Unpairing one makes room.
        pc.store.forgetPeer("key1")
        val h = pc.store.hello("t")
        pc.engine.receive(SyncBatch("new", emptyList(), vec, answers = h.fingerprint()), "key-new")
        assertTrue("key-new" in pc.store.peers())
    }

    // ---------------------------------------------------------------- C. A new id keeps each item's time, and sorts right after the old one

    @Test fun aNewIdDoesntBeatALaterEditMadeElsewhere() {
        val pc = Device("pc", w, offset = -MINUTE) // the PC's clock a minute behind
        phone.edit { playlists.rows["p"] = "phone v1" }
        sync(phone, pc)
        pc.edit { playlists.rows["p"] = "pc v2 (later)" }
        val old = phone.store.device
        forgeProof(phone, "tablet", "tablet", "zz") // the phone takes a new id before it hears of the PC's edit
        val fresh = phone.store.device
        assertNotEquals(old, fresh)
        assertTrue("$fresh sorts right after $old", fresh > old && fresh.startsWith(old))
        repeat(3) { sync(phone, pc) }
        assertEquals("pc v2 (later)", phone.playlists.rows["p"])
        assertEquals("pc v2 (later)", pc.playlists.rows["p"])
    }

    @Test fun aNewIdSortsAfterTheOldOneWhateverTheGeneratorGives() {
        var n = 0
        val s = SyncStore.open(MemorySyncStorage(), { if (n++ == 0) "m-device" else "a-random-${n}" }, w::t) // later ids sort first
        s.put(SyncKinds.PLAYLIST, "p", "1")
        val h = s.hello("t")
        s.apply(SyncBatch("tablet", listOf(Change(2, SyncKinds.PLAYLIST, "q", Stamp(w.t, 0, "m-device"), "v")), emptyMap(), answers = h.fingerprint()), "tablet")
        assertTrue("${s.device} right after m-device", s.device > "m-device" && s.device.startsWith("m-device."))
        assertTrue(s.get(SyncKinds.PLAYLIST, "p")!!.origin == s.device)
    }

    @Test fun aSecondNewIdStillSortsAfterTheFirst() {
        forgeProof(phone, "tablet", "tablet", "a")
        val first = phone.store.device
        w.advance(DAY + SECOND)
        forgeProof(phone, "tablet", "tablet", "b")
        val second = phone.store.device
        assertTrue("$second after $first", second > first)
        assertTrue(second.length <= SyncStore.MAX_DEVICE && first.length == second.length)
    }

    // ---------------------------------------------------------------- E. A list waiting on the app is rebased once

    @Test fun aListThatKeepsFailingIsRebasedOnceNotOnEveryTry() {
        phone.edit { playlists.rows["P"] = "list"; addSong("P", "s1"); addSong("P", "s2"); addSong("P", "s3") }
        sync(phone, pc)
        w.advance(MINUTE)
        pc.songs.failAlways = true
        phone.edit { order("P", "s3", "s1", "s2"); addSong("P", "s4") }
        sync(phone, pc) // waits on the PC
        w.advance(MINUTE)
        pc.order("P", "s2", "s1", "s3") // reordered on the PC meanwhile
        pc.engine.scan() // its order goes in on top, once
        w.advance(MINUTE)
        sync(phone, pc)
        w.advance(MINUTE)
        phone.edit { order("P", "s4", "s1", "s3", "s2") } // a newer reorder on the phone
        sync(phone, pc) // the PC tries again: its app hasn't changed, so nothing of its is written again
        w.advance(MINUTE)
        pc.engine.scan()
        pc.songs.failAlways = false
        sync(phone, pc); sync(phone, pc)
        assertEquals(listOf("s4", "s1", "s3", "s2"), phone.songs.ids("P"))
        assertEquals(listOf("s4", "s1", "s3", "s2"), pc.songs.ids("P"))
    }

    // ---------------------------------------------------------------- F. One item this build can't write stops nothing else

    @Test fun anIncomingIdTooLongForThisBuildIsKeptButHeldFromTheApp() { // since round 4: kept, not skipped
        val h = pc.store.hello("t")
        val long = Change(1, SyncKinds.PLAYLIST, "l".repeat(SyncStore.MAX_ID + 1), Stamp(w.t, 0, "newer"), "v")
        val fine = Change(2, SyncKinds.PLAYLIST, "ok", Stamp(w.t, 0, "newer"), "v")
        pc.engine.receive(SyncBatch("newer", listOf(long, fine), mapOf("newer" to 2L), answers = h.fingerprint()), "newer")
        assertNotNull(pc.store.get(SyncKinds.PLAYLIST, long.id))
        assertTrue(long.id !in pc.playlists.rows)
        assertTrue(ItemKey(SyncKinds.PLAYLIST, long.id) in pc.engine.quarantinedItems())
        assertEquals("v", pc.playlists.rows["ok"])
        pc.engine.scan()
        assertEquals("v", pc.playlists.rows["ok"])
    }

    @Test fun anAppRowTooBigToSyncDoesntStopTheScan() {
        phone.playlists.rows["big"] = "\"" + "b".repeat(SyncStore.MAX_VALUE) + "\""
        phone.playlists.rows["fine"] = "1"
        phone.addSong("fine", "s1")
        phone.engine.scan()
        sync(phone, pc)
        assertEquals("1", pc.playlists.rows["fine"])
        assertEquals(listOf("s1"), pc.songs.ids("fine"))
        assertTrue(ItemKey(SyncKinds.PLAYLIST, "big") in phone.engine.quarantinedItems())
    }

    @Test fun aLocalEditTooBigToSyncDoesntStopDelivery() {
        phone.edit { playlists.rows["p"] = "v0"; playlists.rows["q"] = "v0" }
        sync(phone, pc)
        pc.playlists.failAlways = true
        pc.songs.failAlways = true
        phone.edit { playlists.rows["p"] = "v1"; addSong("q", "s1") }
        sync(phone, pc) // p and q's songs wait on the PC
        pc.playlists.rows["p"] = "\"" + "b".repeat(SyncStore.MAX_VALUE) + "\"" // and p is edited there, too big to sync
        pc.playlists.failAlways = false
        pc.songs.failAlways = false
        pc.engine.scan()
        assertEquals(listOf("s1"), pc.songs.ids("q"))
        assertTrue(ItemKey(SyncKinds.PLAYLIST, "p") in pc.engine.quarantinedItems())
    }

    // ---------------------------------------------------------------- G. The store's cap is the app's; a page's size is checked first

    @Test fun aPageTooBigIsRefusedBeforeItLands() {
        val small = Device("small", w, limits = SyncLimits(maxPageBytes = 100_000))
        phone.edit { repeat(3) { playlists.rows["p$it"] = "\"" + "y".repeat(50_000) + "\"" } }
        try { pull(small, phone); fail() } catch (e: SyncRefusedException) { }
        assertTrue(small.playlists.rows.isEmpty())
        pull(small, phone, maxBytes = 60_000) // smaller pages land
        assertEquals(3, small.playlists.rows.size)
        assertEquals(32L * 1024 * 1024, SyncLimits.PHONE.maxStoreBytes)
        assertEquals(128L * 1024 * 1024, SyncLimits.DESKTOP.maxStoreBytes)
    }

    // ---------------------------------------------------------------- H. A log that couldn't be cleared after a new id is never replayed onto it

    @Test fun aNewIdSurvivesALogThatCouldntBeCleared() {
        val flaky = FlakyStorage()
        val dev = Device("phone2", w, storage = flaky)
        dev.edit { playlists.rows["a"] = "1"; playlists.rows["b"] = "2" }
        sync(dev, pc)
        val old = dev.store.device
        flaky.failClearLog = true
        forgeProof(dev, "tablet", "tablet", "zz")
        val fresh = dev.store.device
        assertNotEquals(old, fresh)
        // The app dies here; it opens again from what's on disk.
        flaky.failClearLog = false
        dev.reopen()
        assertEquals(fresh, dev.store.device)
        assertNull("the old log doesn't bring the old id's count back", dev.store.seen()[old])
        dev.edit { playlists.rows["c"] = "3" }
        assertEquals(fresh, dev.store.get(SyncKinds.PLAYLIST, "c")!!.origin)
        repeat(2) { sync(dev, pc) }
        assertEquals(picture(dev), picture(pc))
    }

    // ---------------------------------------------------------------- D. A gone clone with four devices: nothing lost

    @Test fun aGoneCloneWithFourDevicesLosesNothing() {
        val a = phone; val c = pc; val d = Device("tablet", w); val e = Device("laptop", w)
        a.edit { playlists.rows["before"] = "0" }
        val copy = MemorySyncStorage().apply { snapshot = a.mem.readSnapshot(); appendLog(a.mem.readLog()) }
        val b = Device("clone", w, storage = copy)
        b.playlists.rows.putAll(a.playlists.rows)
        w.advance(SECOND)
        a.edit { playlists.rows["a2"] = "from a" }
        b.edit { playlists.rows["b2"] = "from b"; playlists.rows["b3"] = "from b"; playlists.rows["b4"] = "from b" }
        sync(a, c) // C: phone:2 = a2
        sync(b, d) // D: phone:1..4 of the clone
        sync(d, c) // C gets b3, b4; b2 stays on D
        // The clone is gone for good.
        sync(a, d) // A sees phone:3, phone:4 it never made: a new id, and the old one retired
        sync(e, a) // E gets the marker first
        sync(e, c) // C hasn't fetched the old id again yet: E gets a gappy run of it from C
        repeat(4) { sync(e, d); sync(c, d); sync(a, c); sync(e, c); sync(a, d); sync(e, a) }
        for (dev in listOf(a, c, d, e)) for (id in listOf("before", "a2", "b2", "b3", "b4")) assertTrue("${dev.name} lacks $id", id in dev.playlists.rows)
        // Once all hold the same, the old id costs nothing: no change is sent again.
        assertTrue(c.engine.answer(e.engine.hello("pc"), "laptop").changes.isEmpty())
    }
}
