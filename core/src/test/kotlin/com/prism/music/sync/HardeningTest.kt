package com.prism.music.sync

import com.prism.music.sync.World.Companion.DAY
import com.prism.music.sync.World.Companion.HOUR
import com.prism.music.sync.World.Companion.MINUTE
import com.prism.music.sync.World.Companion.SECOND
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** A storage whose next append writes only part of its bytes and then fails, or whose snapshot can't be written. */
class FlakyStorage(val inner: MemorySyncStorage = MemorySyncStorage()) : SyncStorage by inner {
    var tearNextAppend = false
    var failSnapshots = false
    var failClearLog = false

    override fun clearLog() {
        if (failClearLog) throw IOException("locked")
        inner.clearLog()
    }

    override fun appendLog(bytes: ByteArray) {
        if (tearNextAppend) {
            tearNextAppend = false
            inner.appendLog(bytes.copyOf(bytes.size / 2))
            throw IOException("disk pulled out")
        }
        inner.appendLog(bytes)
    }

    override fun writeSnapshot(bytes: ByteArray) {
        if (failSnapshots) throw IOException("no space")
        inner.writeSnapshot(bytes)
    }

    override fun writeSnapshotStream(write: (java.io.OutputStream) -> Unit) {
        if (failSnapshots) throw IOException("no space")
        inner.writeSnapshotStream(write)
    }
}

/** The second read's findings on 90a7b6d0, one or more tests each (numbers as in the fix round). */
class HardeningTest {
    private val w = World()
    private val phone = Device("phone", w)
    private val pc = Device("pc", w)

    // ---------------------------------------------------------------- 1. Large exchanges go in pages; a failed write changes nothing

    @Test fun aLargeExchangeGoesInPagesAndArrivesWhole() {
        val big = "x".repeat(20_000)
        phone.edit { repeat(300) { playlists.rows["p$it"] = "{\"t\":\"$it\",\"pad\":\"$big\"}" } } // about 6 MB
        val first = pc.engine.answer(pc.engine.hello("t"), "t") // nothing to send yet the other way
        assertTrue(!first.more)
        val page = phone.engine.answer(pc.engine.hello("t"), "t")
        assertTrue(page.more)
        assertTrue(page.changes.sumOf { (it.value?.length ?: 0) } <= SyncStore.PAGE_BYTES)
        assertEquals(emptyMap<String, Long>(), page.seen) // the vector goes with the last page only
        val pages = pull(pc, phone)
        assertTrue("$pages pages", pages >= 3)
        assertEquals(300, pc.playlists.rows.size)
        assertEquals(picture(phone), picture(pc))
        // Pages by count too: 300 changes, 30 a page.
        val tablet = Device("tablet", w)
        assertEquals(10, pull(tablet, phone, maxChanges = 30))
        assertEquals(picture(phone), picture(tablet))
    }

    @Test fun aFailedWriteOfAnIncomingPageChangesNothing() {
        val flaky = FlakyStorage()
        val app = FakeRegisters(SyncKinds.PLAYLIST)
        val pc2 = SyncStore.open(flaky, { "pc2" }, w::t)
        val engine = SyncEngine(pc2, listOf(app))
        phone.edit { playlists.rows["p"] = "x" }
        val batch = phone.engine.answer(engine.hello("t"), "t")
        flaky.tearNextAppend = true
        try { engine.receive(batch, "t"); fail() } catch (e: IOException) { }
        assertNull(pc2.get(SyncKinds.PLAYLIST, "p"))
        assertNull(app.rows["p"]) // the app got nothing
        assertTrue(pc2.pending().isEmpty())
        // The same page again lands, behind a fresh snapshot (never after the torn frame).
        engine.receive(phone.engine.answer(engine.hello("t"), "t"), "t")
        assertEquals("x", app.rows["p"])
        val reopened = SyncStore.open(flaky, { "other" }, w::t)
        assertEquals("x", reopened.value(SyncKinds.PLAYLIST, "p"))
        assertTrue(!Frames.read(flaky.readLog()).torn)
    }

    // ---------------------------------------------------------------- 2. A torn append is never followed by another frame

    @Test fun aFailedLocalWriteIsNeverFollowedByAHiddenFrame() {
        val flaky = FlakyStorage()
        val s = SyncStore.open(flaky, { "dev" }, w::t)
        s.put("k", "a", "1")
        flaky.tearNextAppend = true
        try { s.put("k", "b", "2"); fail() } catch (e: IOException) { }
        val c = s.put("k", "c", "3")
        assertEquals(2L, c.seq) // the failed change never existed anywhere, so its number is free
        val r = SyncStore.open(flaky, { "other" }, w::t)
        assertEquals("1", r.value("k", "a"))
        assertNull(r.get("k", "b"))
        assertEquals("3", r.value("k", "c")) // on 90a7b6d0 this frame sat behind the torn one and was lost
        assertEquals(2L, r.seen()["dev"])
    }

    // ---------------------------------------------------------------- 3. One failing kind doesn't block the rest

    @Test fun aKindThatAlwaysFailsDoesntHoldUpTheRest() {
        phone.edit { playlists.rows["p"] = "x" }
        phone.play("s1", w.t - HOUR)
        pc.playlists.failAlways = true
        sync(phone, pc)
        sync(phone, pc)
        assertEquals(1, pc.plays.rows.size)
        assertEquals(phone.store.seen()["phone"], pc.store.seen()["phone"])
        val q = pc.engine.quarantined().single { it.kind == SyncKinds.PLAYLIST }
        assertTrue(q.failures >= 2)
        assertEquals("disk full", q.error)
        // While it waits, the PC writes nothing for it (it would write the app's empty list back as deletions).
        assertEquals(emptyList<Change>(), pc.engine.scan())
        assertEquals("x", phone.playlists.rows["p"])
        pc.playlists.failAlways = false
        pc.engine.scan()
        assertEquals("x", pc.playlists.rows["p"])
        assertTrue(pc.engine.quarantined().isEmpty())
    }

    @Test fun songsOfADeletedPlaylistAreSkippedNotRetriedForever() {
        phone.edit { playlists.rows["P"] = "gone soon"; addSong("P", "s1") }
        phone.edit { playlists.rows.remove("P") } // deleted before the PC ever saw it; its songs' entries stay
        sync(phone, pc)
        assertTrue(pc.engine.quarantined().isEmpty())
        assertTrue(pc.store.pending().isEmpty())
        assertNull(pc.songs.lists["P"])
        // Renamed later on the phone: the playlist comes back with its songs.
        w.advance(MINUTE)
        phone.edit { playlists.rows["P"] = "back" }
        sync(phone, pc)
        assertEquals(listOf("s1"), pc.songs.ids("P"))
    }

    // ---------------------------------------------------------------- 4. Two devices with one id

    @Test fun aClonedDeviceIsFoundAndTakesANewId() {
        phone.edit { playlists.rows["shared"] = "before the copy" }
        sync(phone, pc)
        // A new phone set up from the old one's backup: same sync folder, same id.
        val copy = MemorySyncStorage().apply { snapshot = phone.mem.readSnapshot(); appendLog(phone.mem.readLog()) }
        val clone = Device("clone", w, storage = copy)
        clone.playlists.rows.putAll(phone.playlists.rows)
        assertEquals("phone", clone.store.device)
        w.advance(SECOND)
        phone.edit { playlists.rows["fromPhone"] = "1" }
        clone.edit { playlists.rows["fromClone"] = "2" } // the same change number under the same id
        sync(phone, pc)
        sync(clone, pc)
        sync(clone, pc) // the same sign on two exchanges in a row
        assertNotEquals("phone", clone.store.device)
        sync(clone, pc); sync(phone, pc); sync(clone, pc)
        for (d in listOf(phone, pc, clone)) {
            assertEquals(d.name, "1", d.playlists.rows["fromPhone"])
            assertEquals(d.name, "2", d.playlists.rows["fromClone"])
        }
        assertEquals(picture(phone), picture(pc))
        assertEquals(picture(clone), picture(pc))
    }

    // ---------------------------------------------------------------- 5. Deletion markers: kept by receive time and until peers have them

    @Test fun aMarkerGotLateIsKeptFourHundredDaysFromThen() {
        val tablet = Device("tablet", w, offset = -500 * DAY) // a clock far behind: its stamps look old
        tablet.edit { playlists.rows["p"] = "x" }
        tablet.edit { playlists.rows.remove("p") }
        sync(tablet, phone)
        w.advance(399 * DAY)
        phone.store.compact()
        assertNotNull(phone.store.get(SyncKinds.PLAYLIST, "p")) // 90a7b6d0 dropped it at once (its stamp was 500 days old)
    }

    @Test fun aMarkerWaitsUntilEveryPeerHasSeenIt() {
        val tablet = Device("tablet", w)
        phone.edit { playlists.rows["p"] = "x" }
        sync(phone, tablet); sync(phone, pc)
        phone.edit { playlists.rows.remove("p") }
        sync(phone, pc)
        w.advance(300 * DAY)
        pull(phone, tablet) // the phone hears from the tablet, which hasn't got the deletion
        w.advance(101 * DAY)
        phone.store.compact()
        assertNotNull("kept: the tablet hasn't seen it", phone.store.get(SyncKinds.PLAYLIST, "p"))
        sync(tablet, phone)
        phone.store.compact()
        assertNull(phone.store.get(SyncKinds.PLAYLIST, "p"))
    }

    @Test fun aPeerSilentForFourHundredDaysStopsHoldingMarkersAndIsForgotten() {
        val tablet = Device("tablet", w)
        tablet.edit { playlists.rows["t"] = "from tablet" }
        sync(phone, tablet)
        phone.edit { playlists.rows.remove("t") }
        w.advance(401 * DAY)
        phone.store.compact()
        assertNull(phone.store.get(SyncKinds.PLAYLIST, "t"))
        assertNull(phone.store.seen()["tablet"])
        assertTrue("tablet" !in phone.store.peers())
    }

    @Test fun aClockYearsSlowIsHeldUpAtTheFloor() {
        val dead = Device("dead", w, offset = -w.t) // its clock says 1970
        val c = dead.edit { playlists.rows["p"] = "x" }.single()
        assertTrue(c.stamp.wall >= HybridClock.FLOOR_MS)
    }

    // ---------------------------------------------------------------- 6. A song's info doesn't bring it back; same meaning, no ping-pong

    @Test fun aNewCoverDoesntBringBackARemovedSong() {
        phone.edit { playlists.rows["P"] = "list"; addSong("P", "s1"); addSong("P", "s2") }
        sync(phone, pc)
        w.advance(MINUTE)
        phone.edit { removeSong("P", "s2") }
        w.advance(MINUTE)
        pc.edit { songs.lists["P"]!![1] = Member("s2", "{\"title\":\"s2\",\"cover\":\"new\"}") } // later, without seeing it
        sync(phone, pc)
        assertEquals(listOf("s1"), phone.songs.ids("P"))
        assertEquals(listOf("s1"), pc.songs.ids("P"))
    }

    @Test fun theSameValueSpelledDifferentlyIsntWrittenBack() {
        phone.edit { playlists.rows["p"] = "{\"title\":\"Mix\",\"note\":null,\"n\":1}"; addSong("p", "s1") }
        sync(phone, pc)
        // The desktop's app writes the same things in its own spelling.
        pc.playlists.rows["p"] = "{\"n\":1,\"title\":\"Mix\"}"
        pc.songs.lists["p"] = mutableListOf(Member("s1", "{ \"title\" : \"s1\" }"))
        assertEquals(emptyList<Change>(), pc.engine.scan())
    }

    // ---------------------------------------------------------------- 7. Writing items again keeps other devices' newer edits

    @Test fun takingANewIdKeepsNewerEditsMadeElsewhere() {
        val tablet = Device("tablet", w)
        phone.edit { playlists.rows["x"] = "phone, early" }
        sync(phone, pc); sync(tablet, pc)
        val oldSnap = phone.mem.readSnapshot()!!.copyOf()
        val oldLog = phone.mem.readLog()
        phone.edit { playlists.rows["y"] = "y" }
        sync(phone, pc)
        w.advance(HOUR)
        tablet.edit { playlists.rows["x"] = "tablet, later" } // offline: nobody has it yet
        w.advance(HOUR)
        phone.mem.snapshot = oldSnap
        phone.mem.clearLog(); phone.mem.appendLog(oldLog)
        phone.reopen()
        pull(phone, pc); pull(phone, pc) // the clash, twice: takes a new id, writes its items again
        assertNotEquals("phone", phone.store.device)
        sync(tablet, pc); sync(phone, pc); sync(tablet, pc)
        for (d in listOf(phone, pc, tablet)) assertEquals(d.name, "tablet, later", d.playlists.rows["x"])
    }

    // ---------------------------------------------------------------- 8. Changes this build can't use are kept and passed on

    @Test fun aNewerPrismsBigValueIsKeptAndPassedOn() {
        val hello = phone.store.hello("t")
        val big = "y".repeat(2_000_000) // past this build's own 1 MB, within what it carries
        val c = Change(1, "future.kind", "f", Stamp(w.t, 0, "newer"), big)
        phone.store.apply(SyncBatch("newer", listOf(c), mapOf("newer" to 1L), answers = hello.fingerprint()), "t")
        pull(pc, phone)
        assertEquals(big, pc.store.value("future.kind", "f"))
    }

    @Test fun aKindLearnedLaterGetsWhatCameBeforeAndDeletesNothing() {
        phone.edit { playlists.rows["p"] = "x" }
        // The PC runs a build that doesn't know playlists yet.
        val old = SyncEngine(pc.store, listOf(pc.plays))
        val batch = phone.engine.answer(old.hello("t"), "t")
        old.receive(batch, "t")
        assertTrue(pc.store.pending().isNotEmpty())
        // Updated: the new build registers the kind; its first scan delivers before it compares.
        val updated = SyncEngine(pc.store, listOf(pc.playlists, pc.songs, pc.plays))
        assertEquals(emptyList<Change>(), updated.scan())
        assertEquals("x", pc.playlists.rows["p"])
        assertEquals("x", pc.store.value(SyncKinds.PLAYLIST, "p"))
    }

    // ---------------------------------------------------------------- 9. A snapshot that can't be written keeps the log

    @Test fun aSnapshotThatCantBeWrittenKeepsTheLog() {
        val flaky = FlakyStorage()
        val s = SyncStore.open(flaky, { "dev" }, w::t)
        s.put("k", "a", "1")
        flaky.failSnapshots = true
        try { s.compact(); fail() } catch (e: IOException) { }
        flaky.failSnapshots = false
        val r = SyncStore.open(flaky, { "other" }, w::t)
        assertEquals("1", r.value("k", "a"))
    }

    // ---------------------------------------------------------------- 10. Counters can't wrap

    @Test fun countersCantWrap() {
        val t = World.START
        val c = HybridClock("d", { t }, last = Stamp(t, HybridClock.MAX_COUNTER, "d"))
        val s = c.tick()
        assertEquals(Stamp(t + 1, 0, "d"), s)
        assertEquals(Stamp(t + 6, 0, "d"), HybridClock("d", { t }).tickAfter(Stamp(t + 5, HybridClock.MAX_COUNTER, "x")))
        assertTrue(Stamp(t + 5, HybridClock.MAX_COUNTER, "x").next("d") > Stamp(t + 5, HybridClock.MAX_COUNTER, "x"))
    }

    // ---------------------------------------------------------------- 11. A batch must answer this device's own hello

    @Test fun aBatchForAnotherHelloIsRefused() {
        val tablet = Device("tablet", w)
        phone.edit { playlists.rows["p"] = "x" }
        val forTablet = phone.engine.answer(tablet.engine.hello("t"), "t")
        try { pc.engine.receive(forTablet, "t"); fail() } catch (e: SyncRefusedException) { }
        assertNull(pc.store.get(SyncKinds.PLAYLIST, "p"))
        try { pc.engine.receive(phone.engine.answer(pc.engine.hello("t"), "t").copy(answers = null), "t"); fail() } catch (e: SyncRefusedException) { }
        try { pc.engine.receive(phone.engine.answer(pc.engine.hello("t"), "t").copy(protocol = 0), "t"); fail() } catch (e: SyncRefusedException) { }
        // An answer to one of this device's latest hellos is fine, even after a newer hello.
        val h = pc.engine.hello("t")
        pc.engine.hello("t")
        pc.engine.receive(phone.engine.answer(h, "t"), "t")
        assertEquals("x", pc.playlists.rows["p"])
    }

    @Test fun overTheLimitsIsRefused() {
        val hello = pc.store.hello("t")
        val many = (1..SyncStore.MAX_BATCH_CHANGES + 1).map { Change(it.toLong(), "k", "i$it", Stamp(w.t, 0, "x"), "v") }
        try { pc.store.apply(SyncBatch("x", many, emptyMap(), answers = hello.fingerprint()), "t"); fail() } catch (e: SyncRefusedException) { }
        val devices = (1..SyncStore.MAX_SEEN + 1).associate { "d$it" to 1L }
        try { pc.store.apply(SyncBatch("x", emptyList(), devices, answers = hello.fingerprint()), "t"); fail() } catch (e: SyncRefusedException) { }
        assertEquals(emptyList<Change>(), phone.store.batchFor(SyncHello("x", devices), "t").changes)
        assertTrue(pc.store.size() == 0)
    }

    @Test fun pendingSurvivesARestartBetweenLandingAndDelivering() {
        phone.edit { playlists.rows["p"] = "x"; addSong("p", "s1") }
        // The page lands in the store, then the app dies before handing it on.
        pc.store.apply(phone.store.batchFor(pc.store.hello("t"), "t"), "t")
        pc.reopen()
        assertEquals(emptyList<Change>(), pc.engine.scan()) // delivers first; writes nothing back
        assertEquals("x", pc.playlists.rows["p"])
        assertEquals(listOf("s1"), pc.songs.ids("p"))
    }
}
