package com.prism.music.sync

import com.prism.music.sync.World.Companion.DAY
import com.prism.music.sync.World.Companion.HOUR
import com.prism.music.sync.World.Companion.MINUTE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** The fourth read's findings on ae4c4759 (fix round 4), numbered as there; built from its probes p1-p4. */
class HardeningFourTest {
    private val w = World()
    private val phone = Device("phone", w)
    private val pc = Device("pc", w)
    private val playlist = SyncKinds.PLAYLIST

    private fun big(n: Int) = "\"" + "x".repeat(n) + "\""

    private fun forgeProof(d: Device, claimed: String, peerKey: String, item: String) {
        val h = d.store.hello(peerKey)
        val me = d.store.device
        val forged = Change((h.seen[me] ?: 0L) + 1, playlist, item, Stamp(w.t, 0, me), "v")
        d.engine.receive(SyncBatch(claimed, listOf(forged), emptyMap(), answers = h.fingerprint()), peerKey)
    }

    private fun Device.order(list: String, vararg songs: String) {
        this.songs.lists[list] = songs.map { Member(it, "{\"title\":\"$it\"}") }.toMutableList()
    }

    // ---------------------------------------------------------------- 1. A full store takes what doesn't grow it; local writes keep to the cap

    @Test fun aStoreOverItsCapStillTakesPagesThatDontGrowIt() {
        pc.edit { playlists.rows["shared"] = big(100_000) }
        sync(phone, pc)
        phone.edit { playlists.rows["local"] = big(150_000) }
        // The app opens the store with a cap below what it holds (the phone's cap, set after the store grew).
        val small = Device("phone", w, storage = phone.storage, limits = SyncLimits(maxStoreBytes = 200_000))
        assertTrue(small.store.bytes() > 200_000)
        pull(small, pc) // nothing new: an empty last page lands
        w.advance(MINUTE)
        pc.edit { playlists.rows.remove("shared") }
        val before = small.store.bytes()
        pull(small, pc) // a deletion frees room
        assertTrue("${small.store.bytes()} < $before", small.store.bytes() < before)
        pc.edit { playlists.rows["more"] = big(100_000) }
        try { pull(small, pc); fail("a page that grows a full store is refused") } catch (e: SyncRefusedException) { }
    }

    @Test fun aLocalWriteThatWouldOverfillTheStoreIsHeld() {
        val small = Device("small", w, limits = SyncLimits(maxStoreBytes = 300_000))
        small.edit { playlists.rows["a"] = big(200_000) }
        small.edit { playlists.rows["b"] = big(200_000); playlists.rows["c"] = "1" }
        assertTrue(small.store.bytes() <= 300_000)
        assertNull(small.store.get(playlist, "b"))
        assertEquals("1", small.store.value(playlist, "c"))
        assertTrue(small.engine.quarantinedItems()[ItemKey(playlist, "b")].orEmpty().contains("full"))
        small.edit { playlists.rows.remove("a") } // room again: b goes in
        assertNotNull(small.store.get(playlist, "b"))
        assertTrue(ItemKey(playlist, "b") !in small.engine.quarantinedItems())
    }

    // ---------------------------------------------------------------- 2. A change too big for this build is kept and counted; a malformed one counted and dropped

    @Test fun aChangeTooBigForThisBuildIsKeptPassedOnAndCounted() {
        val newer = SyncStore.open(MemorySyncStorage(), { "newer" }, w::t) // no engine: every kind takes the incoming limits
        val h0 = newer.hello("t")
        val bigOne = Change(1, playlist, "lyrics", Stamp(w.t, 0, "newer2"), big(3_000_000))
        val after = Change(2, playlist, "after", Stamp(w.t, 1, "newer2"), "\"ok\"")
        newer.apply(SyncBatch("newer2", listOf(bigOne, after), mapOf("newer2" to 2L), answers = h0.fingerprint()), "newer2")
        newer.put(playlist, "own", "\"own\"")
        var pages = 0
        do {
            val b = newer.batchFor(phone.engine.hello("newer"), peerKey = "phone")
            phone.engine.receive(b, "newer")
            pages++
        } while (b.more && pages < 1000)
        assertTrue("$pages pages", pages < 10)
        assertTrue("after" in phone.playlists.rows && "own" in phone.playlists.rows)
        assertTrue("held from the app", "lyrics" !in phone.playlists.rows)
        assertNotNull("kept", phone.store.get(playlist, "lyrics"))
        assertTrue(ItemKey(playlist, "lyrics") in phone.engine.quarantinedItems())
        pull(pc, phone)
        assertNotNull("passed on", pc.store.get(playlist, "lyrics"))
    }

    @Test fun aMalformedChangeIsCountedAndDropped() {
        val h = phone.engine.hello("x")
        val future = Change(1, playlist, "f", Stamp(w.t + 2 * 366 * DAY, 0, "other"), "1")
        phone.engine.receive(SyncBatch("other", listOf(future), emptyMap(), answers = h.fingerprint(), more = true), "x")
        assertEquals("not asked for again", 1L, phone.engine.hello("x").seen["other"])
        assertNull(phone.store.get(playlist, "f"))
    }

    // ---------------------------------------------------------------- 3. Markers: capped, not devices, dropped when moot, not honored for a live peer on a third party's word

    @Test fun forgedMarkersAreCappedAndDontCountAsDevices() {
        phone.edit { playlists.rows["a"] = "1" }
        sync(phone, pc)
        val h = phone.store.hello("evil")
        val markers = (1..998).map { Change(it.toLong(), SyncStore.RETIRED, "fake$it", Stamp(w.t, 0, "evil"), "1") }
        phone.engine.receive(SyncBatch("evil", markers, mapOf("evil" to 998L), answers = h.fingerprint()), "evil")
        sync(phone, pc)
        assertTrue(phone.store.retired().size <= SyncStore.MAX_RETIRED)
        assertTrue(pc.store.retired().size <= SyncStore.MAX_RETIRED)
        val tablet = Device("tablet", w)
        tablet.edit { playlists.rows["t"] = "from tablet" }
        sync(phone, tablet)
        sync(pc, tablet)
        assertEquals("from tablet", phone.playlists.rows["t"])
        assertEquals("from tablet", pc.playlists.rows["t"])
    }

    @Test fun retiredIdsDontCountAsDevices() {
        val small = Device("small", w, limits = SyncLimits(maxDevices = 4))
        val h = small.store.hello("x")
        val markers = (1..4).map { Change(it.toLong(), SyncStore.RETIRED, "old$it", Stamp(w.t, 0, "new"), "1") }
        val under = (1..4).map { Change(1, playlist, "o$it", Stamp(w.t, 0, "old$it"), "1") } // changes under the retired ids
        small.engine.receive(SyncBatch("new", markers + under, mapOf("new" to 4L), answers = h.fingerprint()), "x")
        assertEquals(4, small.store.retired().size)
        val h2 = small.store.hello("x") // still room for real devices
        val two = listOf(Change(1, playlist, "p", Stamp(w.t, 0, "third"), "1"), Change(1, playlist, "q", Stamp(w.t, 0, "fourth"), "1"))
        small.engine.receive(SyncBatch("new", two, emptyMap(), answers = h2.fingerprint()), "x")
        assertEquals("1", small.playlists.rows["p"])
    }

    @Test fun aRetiredIdNobodyHoldsIsDroppedOnceAllAgree() {
        sync(phone, pc)
        val h = phone.store.hello("pc")
        val marker = Change(1, SyncStore.RETIRED, "ghost", Stamp(w.t, 0, "gone"), "1")
        phone.engine.receive(SyncBatch(pc.store.device, listOf(marker), emptyMap(), answers = h.fingerprint()), "pc")
        assertTrue("ghost" in phone.store.retired())
        repeat(2) { sync(phone, pc) }
        assertTrue("ghost" in pc.store.retired())
        phone.store.compact(); pc.store.compact()
        assertTrue("ghost" !in phone.store.retired() && "ghost" !in pc.store.retired())
        sync(phone, pc)
        assertTrue("and it doesn't come back", "ghost" !in phone.store.retired() && "ghost" !in pc.store.retired())
        assertTrue("ghost" !in phone.engine.hello("pc").seen)
    }

    @Test fun aMarkerForALivePeersIdIsntHonoredOnAThirdPartysWord() {
        phone.edit { playlists.rows["a"] = "1" }
        sync(phone, pc)
        val ph = phone.store.device
        val h = pc.store.hello("evil")
        pc.engine.receive(SyncBatch("evil", listOf(Change(1, SyncStore.RETIRED, ph, Stamp(w.t, 0, "evil"), "1")), emptyMap(), answers = h.fingerprint()), "evil")
        assertTrue(ph !in pc.store.retired())
        assertNotNull("still counted", pc.store.seen()[ph])
        // The phone decides for itself (within its budget); the PC follows once the phone has moved on.
        w.advance(MINUTE)
        phone.edit { playlists.rows["b"] = "2" }
        repeat(3) { sync(phone, pc) }
        assertEquals(picture(phone), picture(pc))
        assertEquals("2", pc.playlists.rows["b"])
    }

    @Test fun aRetiredIdIsNeverCountedOrAdvertised() {
        val h = pc.store.hello("x")
        val marker = Change(1, SyncStore.RETIRED, "old", Stamp(w.t, 0, "new"), "1")
        pc.engine.receive(SyncBatch("new", listOf(marker), mapOf("new" to 1L), answers = h.fingerprint()), "x")
        // A later exchange brings a change made under the retired id.
        val h2 = pc.store.hello("x")
        val under = Change(5, playlist, "p", Stamp(w.t, 0, "old"), "\"v\"")
        pc.engine.receive(SyncBatch("new", listOf(under), mapOf("old" to 5L, "new" to 1L), answers = h2.fingerprint()), "x")
        assertEquals("\"v\"", pc.playlists.rows["p"])
        assertNull(pc.store.seen()["old"])
        assertNull(pc.engine.answer(phone.engine.hello("pc"), peerKey = "phone").seen["old"])
    }

    // ---------------------------------------------------------------- 4. The phone's unknown-kinds cap

    @Test fun thePhoneKeepsAtMostFourMegabytesOfUnknownKinds() {
        assertEquals(4L * 1024 * 1024, SyncLimits.PHONE.maxUnknownBytes)
        assertEquals(32L * 1024 * 1024, SyncLimits.PHONE.maxStoreBytes)
    }

    // ---------------------------------------------------------------- 5. A clash found while the budget is spent is acted on later

    @Test fun aClashFoundWhileTheBudgetIsSpentIsActedOnLater() {
        forgeProof(phone, "tablet", "tablet", "a")
        val first = phone.store.device
        w.advance(HOUR)
        forgeProof(phone, "laptop", "laptop", "b") // today's new id is spent
        assertEquals(first, phone.store.device)
        phone.reopen()
        w.advance(DAY)
        sync(phone, pc) // nothing new to see: what was found yesterday is acted on now
        assertNotEquals(first, phone.store.device)
    }

    // ---------------------------------------------------------------- 6, 7. Unpairing is saved; a 17th peer pushes out the quietest

    @Test fun aForgottenPeerStaysForgottenAfterARestart() {
        sync(phone, pc)
        assertTrue("pc" in phone.store.peers())
        phone.store.forgetPeer("pc")
        phone.reopen()
        assertTrue("pc" !in phone.store.peers())
    }

    @Test fun theLeastRecentlyHeardPeerMakesRoom() {
        val vec = mapOf("d" to 0L)
        for (i in 1..17) {
            val h = pc.store.hello("key$i")
            pc.engine.receive(SyncBatch("dev$i", emptyList(), vec, answers = h.fingerprint()), "key$i")
            w.advance(MINUTE)
        }
        assertEquals(SyncStore.MAX_PEERS, pc.store.peers().size)
        assertTrue("key1" !in pc.store.peers() && "key17" in pc.store.peers())
        pc.reopen()
        assertTrue("key1" !in pc.store.peers())
    }

    // ---------------------------------------------------------------- 8. Two exchanges at once keep their own state

    @Test fun twoExchangesAtOnceKeepTheirOwnPages() {
        val ph = Device("ph", w, limits = SyncLimits(maxPages = 10))
        val tablet = Device("tablet", w)
        pc.edit { repeat(8) { playlists.rows["p$it"] = "$it" } }
        tablet.edit { repeat(8) { playlists.rows["t$it"] = "$it" } }
        var a: SyncBatch
        var b: SyncBatch
        do {
            a = pc.engine.answer(ph.engine.hello("pc"), maxChanges = 1, peerKey = "ph")
            b = tablet.engine.answer(ph.engine.hello("tablet"), maxChanges = 1, peerKey = "ph")
            ph.engine.receive(a, "pc")
            ph.engine.receive(b, "tablet")
        } while (a.more || b.more)
        assertEquals(16, ph.playlists.rows.size)
    }

    // ---------------------------------------------------------------- 9. Protocol 2

    @Test fun theProtocolIsTwo() { // since round 5 only this protocol is answered (HardeningFiveTest)
        assertEquals(2, SyncHello.PROTOCOL)
        pc.edit { playlists.rows["p"] = "1" }
        assertTrue(pc.store.batchFor(phone.store.hello("t").copy(protocol = 1), "t").changes.isEmpty())
    }

    // ---------------------------------------------------------------- A refusal says why, as a type

    @Test fun aRefusalSaysWhyAsAType() {
        fun reason(block: () -> Unit): SyncRefusedException.Reason? =
            try { block(); null } catch (e: SyncRefusedException) { e.reason }
        pc.edit { playlists.rows["big"] = big(100_000); repeat(30) { playlists.rows["p$it"] = "$it" } }
        val full = Device("full", w, limits = SyncLimits(maxStoreBytes = 50_000))
        assertEquals(SyncRefusedException.Reason.STORE_FULL, reason { pull(full, pc) })
        val few = Device("few", w, limits = SyncLimits(maxPages = 3))
        assertEquals(SyncRefusedException.Reason.TOO_MANY_PAGES, reason { pull(few, pc, maxChanges = 1) })
        val small = Device("small", w, limits = SyncLimits(maxPageBytes = 50_000))
        assertEquals(SyncRefusedException.Reason.PAGE_TOO_BIG, reason { pull(small, pc) })
        val h = phone.store.hello("x")
        val many = (1..SyncStore.MAX_SEEN + 1).map { Change(1, playlist, "d$it", Stamp(w.t, 0, "dev$it"), "1") }
        assertEquals(SyncRefusedException.Reason.TOO_MANY_DEVICES,
            reason { phone.engine.receive(SyncBatch("x", many, emptyMap(), answers = h.fingerprint()), "x") })
        assertEquals(SyncRefusedException.Reason.OTHER,
            reason { phone.engine.receive(SyncBatch("x", emptyList(), emptyMap(), answers = "not mine"), "x") })
        assertEquals("the message is unchanged", "too many devices",
            try { phone.engine.receive(SyncBatch("x", many, emptyMap(), answers = phone.store.hello("x").fingerprint()), "x"); null } catch (e: SyncRefusedException) { e.message })
    }

    // ---------------------------------------------------------------- p1. A list rebased once stays rebased across a restart

    @Test fun aListRebasedOnceStaysRebasedAcrossARestart() {
        phone.edit { playlists.rows["P"] = "list"; addSong("P", "s1"); addSong("P", "s2"); addSong("P", "s3") }
        sync(phone, pc)
        w.advance(MINUTE)
        pc.songs.failAlways = true
        phone.edit { order("P", "s3", "s1", "s2"); addSong("P", "s4") }
        sync(phone, pc)
        w.advance(MINUTE)
        pc.order("P", "s2", "s1", "s3")
        pc.engine.scan()
        w.advance(MINUTE)
        sync(phone, pc)
        w.advance(MINUTE)
        phone.edit { order("P", "s4", "s1", "s3", "s2") }
        w.advance(MINUTE) // a rebase written again now would be stamped after the phone's reorder
        pc.reopen()
        sync(phone, pc)
        w.advance(MINUTE)
        pc.engine.scan()
        pc.songs.failAlways = false
        sync(phone, pc); sync(phone, pc)
        assertEquals(listOf("s4", "s1", "s3", "s2"), phone.songs.ids("P"))
        assertEquals(listOf("s4", "s1", "s3", "s2"), pc.songs.ids("P"))
    }
}
