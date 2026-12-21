package com.prism.music.sync

import com.prism.music.sync.World.Companion.DAY
import com.prism.music.sync.World.Companion.HOUR
import com.prism.music.sync.World.Companion.MINUTE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Two and three devices: deletions, a month away, the same changes twice, plays, relays, failures. */
class MergeTest {
    private val w = World()
    private val phone = Device("phone", w)
    private val pc = Device("pc", w)

    @Test fun twoDevicesConverge() {
        phone.edit { playlists.rows["p1"] = "one"; playlists.rows["p2"] = "two" }
        pc.edit { playlists.rows["p3"] = "three" }
        sync(phone, pc)
        assertEquals(mapOf("p1" to "one", "p2" to "two", "p3" to "three"), pc.playlists.rows.toSortedMap())
        assertEquals(pc.playlists.rows.toSortedMap(), phone.playlists.rows.toSortedMap())
        assertEquals(picture(phone), picture(pc))
        // Nothing left to send either way.
        assertEquals(emptyList<Change>(), pc.engine.answer(phone.engine.hello("t"), "t").changes)
        assertEquals(emptyList<Change>(), phone.engine.answer(pc.engine.hello("t"), "t").changes)
    }

    @Test fun aDeleteBeatsAnEarlierEditThatArrivesLater() {
        phone.edit { playlists.rows["p"] = "v1" }
        sync(phone, pc)
        w.advance(MINUTE)
        pc.edit { playlists.rows["p"] = "edited on the PC" } // earlier...
        w.advance(MINUTE)
        phone.edit { playlists.rows.remove("p") } // ...than this delete
        sync(phone, pc)
        assertNull(pc.playlists.rows["p"])
        assertNull(phone.playlists.rows["p"])
        assertTrue(phone.store.get(SyncKinds.PLAYLIST, "p")!!.deleted)
    }

    @Test fun aLaterEditBeatsADelete() {
        phone.edit { playlists.rows["p"] = "v1" }
        sync(phone, pc)
        w.advance(MINUTE)
        phone.edit { playlists.rows.remove("p") }
        w.advance(MINUTE)
        pc.edit { playlists.rows["p"] = "edited after the delete" }
        sync(phone, pc)
        assertEquals("edited after the delete", phone.playlists.rows["p"])
        assertEquals("edited after the delete", pc.playlists.rows["p"])
    }

    @Test fun aDeletionIsntBroughtBackByTheDeviceThatStillHasIt() {
        phone.edit { playlists.rows["p"] = "v1" }
        sync(phone, pc)
        phone.edit { playlists.rows.remove("p") }
        sync(phone, pc)
        sync(pc, phone)
        assertNull(phone.playlists.rows["p"])
        assertNull(pc.playlists.rows["p"])
    }

    @Test fun threeDevicesRelayAndConverge() {
        val tablet = Device("tablet", w)
        phone.edit { playlists.rows["a"] = "from phone" }
        sync(phone, pc)
        sync(pc, tablet) // the tablet hears of the phone's playlist through the PC
        assertEquals("from phone", tablet.playlists.rows["a"])
        tablet.edit { playlists.rows["b"] = "from tablet" }
        sync(tablet, pc)
        sync(pc, phone)
        // The phone and the tablet meet directly: only what's really missing goes.
        assertEquals(emptyList<Change>(), tablet.engine.answer(phone.engine.hello("t"), "t").changes)
        assertEquals(picture(phone), picture(tablet))
        assertEquals(picture(phone), picture(pc))
    }

    @Test fun aDeviceAwayForAMonthComesBack() {
        phone.edit { playlists.rows["keep"] = "k"; playlists.rows["gone"] = "g"; addSong("keep", "s1") }
        sync(phone, pc)
        // The PC goes away, with an edit of its own made before it left.
        w.advance(MINUTE)
        pc.edit { playlists.rows["gone"] = "renamed on the PC before it left"; addSong("keep", "pcSong") }
        // A month of the phone without it: a deletion, edits, plays; its store compacts along the way.
        for (day in 1..30) {
            w.advance(DAY)
            if (day == 2) phone.edit { playlists.rows.remove("gone") }
            if (day == 10) phone.edit { removeSong("keep", "s1"); addSong("keep", "s2") }
            phone.play("song$day", phone.now())
            phone.store.compact()
        }
        sync(pc, phone)
        assertNull(pc.playlists.rows["gone"])
        assertNull(phone.playlists.rows["gone"])
        assertEquals(listOf("pcSong", "s2"), phone.songs.ids("keep"))
        assertEquals(phone.songs.ids("keep"), pc.songs.ids("keep"))
        assertEquals(30, pc.plays.rows.size)
        assertEquals(picture(phone), picture(pc))
    }

    @Test fun deletionMarkersAreKeptFourHundredDaysThenDropped() {
        phone.edit { playlists.rows["p"] = "x"; addSong("p", "s1") }
        phone.edit { playlists.rows.remove("p") }
        w.advance(399 * DAY)
        phone.store.compact()
        assertNotNull(phone.store.get(SyncKinds.PLAYLIST, "p"))
        w.advance(2 * DAY)
        phone.store.compact()
        assertNull(phone.store.get(SyncKinds.PLAYLIST, "p"))
        // The deleted playlist's song entries go with it.
        assertEquals(emptyList<Change>(), phone.store.scan(SyncKinds.PLAYLIST_SONG, "p/"))
    }

    @Test fun theSameBatchTwiceChangesNothing() {
        phone.edit { playlists.rows["p"] = "x"; addSong("p", "s1") }
        phone.play("s1", w.t - HOUR)
        val batch = phone.engine.answer(pc.engine.hello("t"), "t")
        val first = pc.engine.receive(batch, "t")
        assertTrue(first.isNotEmpty())
        val before = picture(pc)
        val deliveries = pc.playlists.deliveries
        val log = pc.mem.logSize()
        assertEquals(emptyList<Change>(), pc.engine.receive(batch, "t"))
        assertEquals(before, picture(pc))
        assertEquals(deliveries, pc.playlists.deliveries)
        assertEquals("nothing written the second time", log, pc.mem.logSize())
        assertEquals(1, pc.plays.rows.size)
    }

    @Test fun playsFromBothDevicesMergeWithNoLossOrDoubleCount() {
        val t = w.t - DAY
        phone.play("song1", t)
        phone.play("song2", t + 200_000)
        pc.play("song3", t + 400_000)
        pc.play("song1", t) // the same play on both (brought over earlier with Bring)
        sync(phone, pc)
        sync(pc, phone)
        val expected = setOf(Plays.id("song1", t), Plays.id("song2", t + 200_000), Plays.id("song3", t + 400_000))
        assertEquals(expected, phone.plays.rows.keys)
        assertEquals(expected, pc.plays.rows.keys)
        assertEquals(expected, phone.store.live(SyncKinds.PLAY).keys)
        // A play recorded again is not a new one.
        assertNull(Plays.record(phone.store, "song1", t, "{}"))
    }

    @Test fun localFilesNeverSync() {
        assertNull(Plays.record(phone.store, "local:/music/a.mp3", w.t, "{}"))
        assertTrue(!SyncKinds.syncable("local:42"))
        assertTrue(SyncKinds.syncable("abcdefghijk"))
    }

    @Test fun aKindThatFailsKeepsItsChangesUntilItWorks() {
        phone.edit { playlists.rows["p"] = "x"; addSong("p", "s1") }
        phone.play("s1", w.t - HOUR)
        pc.playlists.failAlways = true
        sync(phone, pc)
        // The page landed: the play reached the app, the vector moved on, the playlist waits in the store.
        assertEquals(1, pc.plays.rows.size)
        assertEquals("x", pc.store.value(SyncKinds.PLAYLIST, "p"))
        assertTrue(pc.store.pending().isNotEmpty())
        // The playlists failed, so their songs had no playlist to go into: both wait, and say so.
        assertEquals(setOf(SyncKinds.PLAYLIST, SyncKinds.PLAYLIST_SONG), pc.engine.quarantined().map { it.kind }.toSet())
        pc.playlists.failAlways = false
        // Its next scan delivers it, and never writes the app's old state back over it.
        val written = pc.engine.scan()
        assertEquals(emptyList<Change>(), written)
        assertEquals("x", pc.playlists.rows["p"])
        assertEquals(listOf("s1"), pc.songs.ids("p"))
        assertTrue(pc.store.pending().isEmpty())
        assertEquals(emptyList<Quarantined>(), pc.engine.quarantined())
        assertEquals(picture(phone), picture(pc))
    }

    @Test fun kindsThisAppDoesntKnowArePassedOn() {
        val tablet = Device("tablet", w)
        phone.store.put("future.kind", "f1", "from a newer Prism")
        sync(phone, pc)
        sync(pc, tablet)
        assertEquals("from a newer Prism", tablet.store.value("future.kind", "f1"))
    }

    @Test fun aNewerProtocolIsLeftAlone() { // since round 5 a newer page is refused (NEWER_PROTOCOL), not ignored
        phone.edit { playlists.rows["p"] = "x" }
        val hello = pc.engine.hello("t").copy(protocol = SyncHello.PROTOCOL + 1)
        assertEquals(emptyList<Change>(), phone.engine.answer(hello, "t").changes)
        val batch = phone.engine.answer(pc.engine.hello("t"), "t").copy(protocol = SyncHello.PROTOCOL + 1)
        try { pc.engine.receive(batch, "t"); org.junit.Assert.fail() } catch (e: SyncRefusedException) {
            assertEquals(SyncRefusedException.Reason.NEWER_PROTOCOL, e.reason)
        }
        assertNull(pc.playlists.rows["p"])
    }

    @Test fun aStoreRestoredFromAnOldCopyTakesANewIdAndLosesNothing() {
        phone.edit { playlists.rows["a"] = "1" }
        val old = phone.mem.readSnapshot()!!.copyOf()
        val oldLog = phone.mem.readLog()
        phone.edit { playlists.rows["b"] = "2" }
        sync(phone, pc)
        // The phone's sync data goes back to the old copy (it should never be restored, but if it is).
        phone.mem.snapshot = old
        phone.mem.clearLog(); phone.mem.appendLog(oldLog)
        phone.reopen()
        assertEquals(1L, phone.store.seen()["phone"])
        // Its first exchange: the PC has seen more of "phone" than the phone holds, so it takes a new id.
        pull(phone, pc); pull(phone, pc)
        assertTrue(phone.store.device != "phone")
        phone.edit { playlists.rows["b"] = "2b"; playlists.rows["c"] = "3" }
        sync(phone, pc)
        assertEquals("2b", pc.playlists.rows["b"])
        assertEquals("3", pc.playlists.rows["c"])
        assertEquals(picture(phone), picture(pc))
    }

    @Test fun localEditsAreScannedIntoChanges() {
        val made = phone.edit { playlists.rows["p"] = "x" }
        assertEquals(1, made.size)
        assertEquals("phone", made.single().origin)
        assertEquals(1L, made.single().seq)
        val deleted = phone.edit { playlists.rows.remove("p") }
        assertTrue(deleted.single().deleted)
        assertEquals(2L, deleted.single().seq)
        assertEquals(emptyList<Change>(), phone.engine.scan())
    }
}
