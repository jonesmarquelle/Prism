package com.prism.music.sync

import com.prism.music.sync.World.Companion.HOUR
import com.prism.music.sync.World.Companion.MINUTE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Clocks hours off, both ways: an edit made after seeing another wins, and a fast clock doesn't spread. */
class ClockSkewTest {
    @Test fun clockNeverRunsBackward() {
        var now = 10_000L
        val c = HybridClock("a", { now }, floorMs = 0)
        val s1 = c.tick()
        now = 5_000L // the clock was set back
        val s2 = c.tick()
        val s3 = c.tick()
        assertTrue(s2 > s1 && s3 > s2)
        assertEquals(10_000L, s3.wall)
    }

    @Test fun stampsOrderByWallThenCounterThenDevice() {
        val list = listOf(Stamp(2, 0, "a"), Stamp(1, 5, "z"), Stamp(1, 5, "b"), Stamp(1, 0, "z"))
        assertEquals(listOf(Stamp(1, 0, "z"), Stamp(1, 5, "b"), Stamp(1, 5, "z"), Stamp(2, 0, "a")), list.sorted())
    }

    @Test fun anEditAfterSeeingAFastClocksEditWins() {
        val w = World()
        val phone = Device("phone", w)
        val pc = Device("pc", w, offset = 3 * HOUR)
        pc.edit { playlists.rows["p1"] = "from the PC" }
        sync(pc, phone)
        assertEquals("from the PC", phone.playlists.rows["p1"])

        w.advance(10 * MINUTE)
        phone.edit { playlists.rows["p1"] = "renamed on the phone" }
        sync(phone, pc)
        assertEquals("renamed on the phone", pc.playlists.rows["p1"])
        assertEquals("renamed on the phone", phone.playlists.rows["p1"])

        // And back: the fast PC's edit after seeing the phone's wins again (no one wins forever).
        w.advance(MINUTE)
        pc.edit { playlists.rows["p1"] = "the PC again" }
        sync(pc, phone)
        assertEquals("the PC again", phone.playlists.rows["p1"])
    }

    @Test fun anEditAfterSeeingWinsFromASlowClockToo() {
        val w = World()
        val phone = Device("phone", w)
        val pc = Device("pc", w, offset = -3 * HOUR)
        phone.edit { playlists.rows["p1"] = "from the phone" }
        sync(phone, pc)
        w.advance(MINUTE)
        pc.edit { playlists.rows["p1"] = "renamed on the slow PC" }
        sync(pc, phone)
        assertEquals("renamed on the slow PC", phone.playlists.rows["p1"])
        assertEquals(picture(phone), picture(pc))
    }

    @Test fun aFastClockDoesntDragTheOthersClock() {
        val w = World()
        val phone = Device("phone", w)
        val pc = Device("pc", w, offset = 5 * HOUR)
        pc.edit { playlists.rows["p1"] = "x" }
        sync(pc, phone)
        // The phone's own next change, on another item, is stamped by its own time, not five hours ahead.
        val c = phone.edit { playlists.rows["p2"] = "y" }.single()
        assertTrue("phone stamped ${c.stamp.wall - w.t} ms ahead", c.stamp.wall <= w.t + HybridClock.MAX_DRIFT_MS)
    }

    @Test fun aSmallSkewIsTakenIn() {
        val w = World()
        val phone = Device("phone", w)
        val pc = Device("pc", w, offset = 2 * MINUTE)
        pc.edit { playlists.rows["p1"] = "x" }
        sync(pc, phone)
        val c = phone.edit { playlists.rows["p2"] = "y" }.single()
        // Within the bound, the phone's clock moves up to the PC's (a normal hybrid clock).
        assertTrue(c.stamp.wall >= w.t + 2 * MINUTE)
    }

    @Test fun threeDevicesWithAFastOneInTheMiddle() {
        val w = World()
        val phone = Device("phone", w)
        val pc = Device("pc", w, offset = 4 * HOUR)
        val tablet = Device("tablet", w, offset = -2 * HOUR)
        pc.edit { playlists.rows["p1"] = "pc" }
        sync(pc, phone)
        sync(phone, tablet)
        assertEquals("pc", tablet.playlists.rows["p1"])
        w.advance(MINUTE)
        tablet.edit { playlists.rows["p1"] = "tablet, after seeing it" }
        sync(tablet, phone)
        sync(phone, pc)
        for (d in listOf(phone, pc, tablet)) assertEquals(d.name, "tablet, after seeing it", d.playlists.rows["p1"])
        assertEquals(picture(phone), picture(pc))
        assertEquals(picture(phone), picture(tablet))
    }

    @Test fun concurrentEditsTieBreakTheSameWayEverywhere() {
        val now = 1_000L
        val a = SyncStore.open(MemorySyncStorage(), { "a" }, { now })
        val b = SyncStore.open(MemorySyncStorage(), { "b" }, { now })
        a.put("playlist", "p", "from a")
        b.put("playlist", "p", "from b") // same ms, same counter: the device id decides
        a.apply(b.batchFor(a.hello("t"), "t"), "t")
        b.apply(a.batchFor(b.hello("t"), "t"), "t")
        assertEquals("from b", a.value("playlist", "p"))
        assertEquals("from b", b.value("playlist", "p"))
    }
}
