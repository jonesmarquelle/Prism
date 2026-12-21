package com.prism.music.sync

import com.prism.music.sync.World.Companion.DAY
import com.prism.music.sync.World.Companion.HOUR
import com.prism.music.sync.World.Companion.MINUTE
import com.prism.music.sync.World.Companion.SECOND
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The re-review's findings on af9a8fd6 (fix round 2), numbered as there. */
class HardeningTwoTest {
    @get:Rule val tmp = TemporaryFolder()

    private val w = World()
    private val phone = Device("phone", w)
    private val pc = Device("pc", w)

    private fun change(origin: String, seq: Long, kind: String, id: String, value: String?, wall: Long = w.t) =
        Change(seq, kind, id, Stamp(wall, 0, origin), value)

    // ---------------------------------------------------------------- 1. Device cap on every page; unknown kinds capped; re-ids limited

    @Test fun aPageNamingTooManyDevicesIsRefusedEvenMidExchange() {
        val hello = pc.store.hello("t")
        val junk = (1..SyncStore.MAX_SEEN + 1).map { change("fake$it", 1, SyncKinds.PLAYLIST, "p$it", "x") }
        try { pc.store.apply(SyncBatch("evil", junk, emptyMap(), answers = hello.fingerprint(), more = true), "t"); fail() }
        catch (e: SyncRefusedException) { }
        assertTrue(pc.store.seen().size <= 1)
        // Sync with the real phone still works.
        phone.edit { playlists.rows["ok"] = "1" }
        sync(phone, pc)
        assertEquals("1", pc.playlists.rows["ok"])
    }

    @Test fun unknownKindsAreCappedOldestFirst() {
        val small = Device("small", w, limits = SyncLimits(maxUnknownBytes = 30_000))
        val v = "z".repeat(10_000)
        for (i in 1..5) {
            val hello = small.store.hello("t")
            small.store.apply(SyncBatch("newer", listOf(change("newer", i.toLong(), "future.kind", "f$i", v, wall = w.t + i)), emptyMap(), answers = hello.fingerprint()), "t")
        }
        val kept = small.store.live("future.kind").keys
        assertTrue("kept $kept", kept.size in 2..3)
        assertTrue("the newest stay", "f5" in kept && "f1" !in kept)
        // It survives a restart as it is.
        small.reopen()
        assertEquals(kept, small.store.live("future.kind").keys)
    }

    @Test fun aPeerCantForceAReidOnEveryExchange() {
        phone.edit { playlists.rows["a"] = "1" }
        sync(phone, pc)
        fun liar() { // the PC claims a different latest change of the phone's, every time
            pc.engine.scan()
            val h = phone.engine.hello("t")
            val real = pc.engine.answer(h, "t")
            val head = Head(h.seen[phone.store.device] ?: 0L, Stamp(1, 0, phone.store.device), "bogus")
            phone.engine.receive(real.copy(yourHead = head), "t")
        }
        val first = phone.store.device
        liar()
        assertEquals("one weak sign isn't enough", first, phone.store.device)
        liar()
        val second = phone.store.device
        assertNotEquals("the same sign twice is", first, second)
        repeat(4) { liar() }
        assertEquals("at most one a day per peer", second, phone.store.device)
        w.advance(DAY + MINUTE)
        liar(); liar()
        assertNotEquals(second, phone.store.device)
    }

    // ---------------------------------------------------------------- 2. A clone with three devices: nothing written under the shared id is lost

    @Test fun cloneWithThreeDevicesLosesNothing() {
        val a = phone
        val c = pc
        a.edit { playlists.rows["before"] = "0" }
        val copy = MemorySyncStorage().apply { snapshot = a.mem.readSnapshot(); appendLog(a.mem.readLog()) }
        val b = Device("clone", w, storage = copy) // same id as the phone
        b.playlists.rows.putAll(a.playlists.rows)
        w.advance(SECOND)
        a.edit { playlists.rows["a2"] = "from a" } // phone:2
        b.edit { playlists.rows["b2"] = "from b" } // phone:2 too
        b.edit { playlists.rows["b3"] = "from b" }
        b.edit { playlists.rows["b4"] = "from b" }
        sync(a, c) // C has phone:2 = a2
        sync(b, c) // C asks for phone:3 and up only: b2 is in the overlap
        sync(a, c) // the phone sees phone:3 and phone:4 it never made: new id, the old one retired
        sync(b, c) // C fetches everything under the old id again; the clone gets the marker and takes a new id too
        sync(a, c); sync(b, c); sync(a, c)
        for (d in listOf(a, b, c)) for (id in listOf("before", "a2", "b2", "b3", "b4")) assertTrue("${d.name} lacks $id", id in d.playlists.rows)
        assertNotEquals("phone", a.store.device)
        assertNotEquals("phone", b.store.device)
        assertNotEquals(a.store.device, b.store.device)
        assertEquals(picture(a), picture(c))
        assertEquals(picture(b), picture(c))
    }

    @Test fun aCloneThatIsGoneForGoodLosesNothingEither() {
        val a = phone
        val c = pc
        val d = Device("tablet", w)
        a.edit { playlists.rows["before"] = "0" }
        val copy = MemorySyncStorage().apply { snapshot = a.mem.readSnapshot(); appendLog(a.mem.readLog()) }
        val b = Device("clone", w, storage = copy)
        b.playlists.rows.putAll(a.playlists.rows)
        w.advance(SECOND)
        a.edit { playlists.rows["a2"] = "from a" } // phone:2
        b.edit { playlists.rows["b2"] = "from b"; playlists.rows["b3"] = "from b"; playlists.rows["b4"] = "from b" }
        sync(a, c)    // C: phone:2 = a2
        sync(b, d)    // D: phone:1..4 of the clone
        sync(d, c)    // C asks D for phone:3 and up: b2 stays behind on D
        // The clone is wiped and never comes back.
        sync(a, c)    // the phone re-ids; C gets the marker and forgets its count for the old id
        sync(c, d)    // so C fetches everything under it from D again, b2 included
        sync(a, c); sync(c, d); sync(a, c)
        for (dev in listOf(a, c, d)) for (id in listOf("before", "a2", "b2", "b3", "b4")) assertTrue("${dev.name} lacks $id", id in dev.playlists.rows)
    }

    // ---------------------------------------------------------------- 3. Quarantine per item; local edits made while waiting win

    @Test fun oneItemTheAppRejectsDoesntStopTheRest() {
        pc.playlists.rejects += "bad"
        phone.edit { playlists.rows["bad"] = "{\"v\":99}"; playlists.rows["good1"] = "1"; playlists.rows["good2"] = "2" }
        sync(phone, pc)
        assertEquals("1", pc.playlists.rows["good1"])
        assertEquals("2", pc.playlists.rows["good2"])
        assertEquals(setOf(ItemKey(SyncKinds.PLAYLIST, "bad")), pc.engine.quarantinedItems().keys)
        // The kind still scans and syncs everything else.
        pc.edit { playlists.rows["mine"] = "made on the PC" }
        sync(pc, phone)
        assertEquals("made on the PC", phone.playlists.rows["mine"])
        assertNull("not deleted on the phone for being missing on the PC", null.also { assertEquals("{\"v\":99}", phone.playlists.rows["bad"]) })
    }

    /**
     * Review S-1: an app that quietly skips an incoming item (returns as if it took it) gets it marked delivered, and the
     * next scan reads it as deleted here and sends that deletion back. One that throws keeps it pending and held
     * (APP_REFUSED): no deletion, and the kind's other items still land. The adapters now throw; this pins the contract.
     */
    @Test fun anItemTheAppRefusesIsHeldNotDeleted() {
        val skipper = object : RegisterKind {
            override val name = SyncKinds.ALBUM
            val rows = LinkedHashMap<String, String>()
            override fun rows(): Map<String, String> = LinkedHashMap(rows)
            // The old adapters' way: a value it can't read is left out, and the call returns normally.
            override fun applyIncoming(changed: Map<String, String?>) {
                for ((id, v) in changed) if (v == null) rows.remove(id) else if (!v.startsWith("bad")) rows[id] = v
            }
        }
        phone.edit { playlists.rows["bad"] = "bad value"; playlists.rows["good"] = "1" }
        // The PC refuses "bad" by throwing: held, never deleted.
        pc.playlists.rejects += "bad"
        sync(phone, pc)
        assertEquals("1", pc.playlists.rows["good"])
        val scanned = pc.engine.scan()
        assertTrue("no deletion written for the refused item", scanned.none { it.kind == SyncKinds.PLAYLIST && it.id == "bad" })
        assertEquals(HeldReason.APP_REFUSED, pc.engine.heldItems()[ItemKey(SyncKinds.PLAYLIST, "bad")]?.reason)
        assertTrue(ItemKey(SyncKinds.PLAYLIST, "bad") in pc.store.pending())
        sync(pc, phone)
        assertEquals("still on the phone", "bad value", phone.playlists.rows["bad"])
        // Once this build can read it, it lands.
        pc.playlists.rejects.clear()
        pc.engine.scan()
        assertEquals("bad value", pc.playlists.rows["bad"])
        // The quiet skip, for contrast (a third device of its own): delivered, then the scan sends the deletion.
        val third = Device("third", w)
        val quiet = SyncEngine(third.store, listOf(skipper))
        val h = third.store.hello("x")
        quiet.receive(SyncBatch("x", listOf(Change(1, SyncKinds.ALBUM, "MPREb_a", Stamp(w.t, 0, "x"), "bad album")), mapOf("x" to 1L), answers = h.fingerprint()), "x")
        val quietScan = quiet.scan()
        assertTrue("a quiet skip is sent back as a deletion", quietScan.any { it.kind == SyncKinds.ALBUM && it.id == "MPREb_a" && it.value == null })
    }

    @Test fun aLocalEditMadeWhileWaitingIsKept() {
        phone.edit { playlists.rows["p"] = "v0" }
        sync(phone, pc)
        w.advance(MINUTE)
        pc.playlists.failAlways = true
        phone.edit { playlists.rows["p"] = "from the phone" }
        sync(phone, pc) // waits on the PC
        w.advance(MINUTE)
        pc.playlists.rows["p"] = "edited on the PC meanwhile"
        pc.playlists.failAlways = false
        pc.engine.scan()
        assertEquals("edited on the PC meanwhile", pc.playlists.rows["p"])
        sync(pc, phone)
        assertEquals("edited on the PC meanwhile", phone.playlists.rows["p"])
    }

    @Test fun aSongAddedWhileAListWaitedIsKeptWithTheIncomingOne() {
        phone.edit { playlists.rows["P"] = "list"; addSong("P", "s1"); addSong("P", "s2") }
        sync(phone, pc)
        w.advance(MINUTE)
        pc.songs.failAlways = true
        phone.edit { addSong("P", "s3") }
        sync(phone, pc) // waits on the PC
        w.advance(MINUTE)
        pc.addSong("P", "s4") // added on the PC meanwhile
        pc.songs.failAlways = false
        pc.engine.scan()
        assertEquals(listOf("s1", "s2", "s3", "s4"), pc.songs.ids("P"))
        sync(pc, phone)
        assertEquals(listOf("s1", "s2", "s3", "s4"), phone.songs.ids("P"))
    }

    @Test fun anItemOnlyANewerPrismAllowsDoesntBlockTheExchange() {
        val hello = pc.store.hello("t")
        val huge = change("newer", 1, "future.kind", "big", "x".repeat(SyncStore.MAX_INCOMING_VALUE + 1))
        val fine = change("newer", 2, SyncKinds.PLAYLIST, "p", "ok")
        pc.engine.receive(SyncBatch("newer", listOf(huge, fine), mapOf("newer" to 2L), answers = hello.fingerprint()), "t")
        assertEquals("ok", pc.playlists.rows["p"])
        assertNull(pc.store.get("future.kind", "big"))
    }

    // ---------------------------------------------------------------- 4. A new id is written before it's used; a landed page never fails

    @Test fun aNewIdThatCantBeWrittenLeavesThePageLandedAndIsTriedAgain() {
        val flaky = FlakyStorage()
        val dev = Device("phone2", w, storage = flaky)
        dev.edit { playlists.rows["a"] = "1" }
        val oldSnap = flaky.inner.readSnapshot()!!.copyOf()
        val oldLog = flaky.inner.readLog()
        dev.edit { playlists.rows["b"] = "2" }
        sync(dev, pc)
        flaky.inner.snapshot = oldSnap
        flaky.inner.clearLog(); flaky.inner.appendLog(oldLog)
        dev.reopen()
        flaky.failSnapshots = true
        pull(dev, pc) // the clash shows; the new id can't be written: the page still lands, nothing throws
        assertEquals("phone2", dev.store.device)
        assertEquals("2", dev.store.value(SyncKinds.PLAYLIST, "b"))
        assertEquals("phone2", SyncStore.open(flaky, { "x" }, w::t).device)
        flaky.failSnapshots = false
        pull(dev, pc)
        assertNotEquals("phone2", dev.store.device)
        assertEquals(dev.store.device, SyncStore.open(flaky, { "x" }, w::t).device)
    }

    // ---------------------------------------------------------------- 5. Sizes in encoded bytes; a cap on the store; snapshots streamed

    @Test fun sizesCountEncodedBytes() {
        val euros = "€".repeat(400_000) // 400,000 characters, 1.2 MB in UTF-8
        try { phone.store.put("k", "e", euros); fail() } catch (e: IllegalArgumentException) { }
        val quotes = "\"".repeat(300_000) // 300,000 characters, 600 KB once escaped
        repeat(5) { phone.store.put("k", "q$it", quotes) }
        val page = phone.store.batchFor(pc.store.hello("t"), "t")
        assertTrue(page.more)
        assertTrue(page.changes.sumOf(SyncStore::sizeOf) <= SyncStore.PAGE_BYTES)
        assertEquals(1_200_000, SyncStore.jsonSize(euros))
        assertEquals(600_000, SyncStore.jsonSize(quotes))
        assertEquals(4, SyncStore.jsonSize("😀"))
    }

    @Test fun aFullStoreRefusesMoreFromPeers() {
        val small = Device("small", w, limits = SyncLimits(maxStoreBytes = 50_000))
        phone.edit { repeat(10) { playlists.rows["p$it"] = "y".repeat(10_000) } }
        try { pull(small, phone); fail() } catch (e: SyncRefusedException) { }
        assertTrue(small.store.bytes() <= 50_000)
    }

    /**
     * Storage that fails if the store ever reads or writes its snapshot as one array, and records the size of every
     * write the stream gets: a store that built the whole snapshot in memory first would fail here.
     */
    private class StreamOnly(val inner: FileSyncStorage) : SyncStorage by inner {
        val writes = ArrayList<Int>()
        var reads = 0
        override fun readSnapshot(): ByteArray? = throw AssertionError("the snapshot was read whole")
        override fun writeSnapshot(bytes: ByteArray) = throw AssertionError("the snapshot was written whole")
        override fun writeSnapshotStream(write: (java.io.OutputStream) -> Unit) = inner.writeSnapshotStream { out ->
            write(object : java.io.FilterOutputStream(out) {
                override fun write(b: Int) { writes += 1; out.write(b) }
                override fun write(b: ByteArray, off: Int, len: Int) { writes += len; out.write(b, off, len) }
            })
        }
        override fun openSnapshot(): java.io.InputStream? = inner.openSnapshot()?.let { input ->
            object : java.io.FilterInputStream(input) {
                override fun read(b: ByteArray, off: Int, len: Int): Int { reads++; return super.read(b, off, len) }
            }
        }
    }

    @Test fun theSnapshotIsWrittenAndReadAsAStream() {
        val dir = tmp.newFolder("sync")
        val storage = StreamOnly(FileSyncStorage(dir))
        val s = SyncStore.open(storage, { "dev" }, w::t)
        repeat(40) { s.put("k", "id$it", "v".repeat(100_000) + it) } // a 4 MB snapshot
        s.compact()
        val total = storage.writes.sum()
        assertTrue("4 MB written: $total", total > 4_000_000)
        assertTrue("in pieces, the biggest ${storage.writes.max()} bytes", storage.writes.max() < total / 16)
        val r = SyncStore.open(storage, { "other" }, w::t)
        assertTrue("read in pieces: ${storage.reads}", storage.reads > 16)
        assertEquals(40, r.live("k").size)
        assertEquals(s.bytes(), r.bytes())
    }

    // ---------------------------------------------------------------- 6. Stamps far ahead are skipped

    @Test fun aStampFarAheadIsSkipped() {
        val hello = pc.store.hello("t")
        val ahead = change("newer", 1, SyncKinds.PLAYLIST, "far", "x", wall = w.t + 2 * 366 * DAY)
        val near = change("newer", 2, SyncKinds.PLAYLIST, "near", "y", wall = w.t + HOUR)
        pc.engine.receive(SyncBatch("newer", listOf(ahead, near), emptyMap(), answers = hello.fingerprint()), "t")
        assertNull(pc.store.get(SyncKinds.PLAYLIST, "far"))
        assertEquals("y", pc.playlists.rows["near"])
    }

    // ---------------------------------------------------------------- 7. A peer that never stops saying "more" is cut off

    @Test fun aPeerThatNeverStopsSayingMoreIsCutOff() {
        phone.edit { repeat(SyncStore.MAX_PAGES + 50) { playlists.rows["p$it"] = "$it" } }
        try { pull(pc, phone, maxChanges = 1); fail() } catch (e: SyncRefusedException) { }
        assertEquals(SyncStore.MAX_PAGES, pc.playlists.rows.size)
        // The next exchange starts counting again and finishes.
        pull(pc, phone, maxChanges = 1)
        assertEquals(SyncStore.MAX_PAGES + 50, pc.playlists.rows.size)
    }

    // ---------------------------------------------------------------- 8. Numbers compare by value

    @Test fun numbersCompareByValue() {
        assertTrue(Canonical.same("{\"a\":1.0,\"b\":[2.50]}", "{\"b\":[2.5],\"a\":1}"))
        assertTrue(Canonical.same("100", "1e2"))
        assertTrue(Canonical.same("{\"n\":0.0}", "{\"n\":-0}"))
        assertTrue(!Canonical.same("\"1.0\"", "1"))
        assertTrue(!Canonical.same("{\"a\":1}", "{\"a\":2}"))
        assertTrue(Canonical.same("{\"t\":true}", "{ \"t\" : true }"))
    }
}
