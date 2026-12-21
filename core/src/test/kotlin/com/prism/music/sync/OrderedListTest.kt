package com.prism.music.sync

import com.prism.music.sync.World.Companion.MINUTE
import com.prism.music.sync.World.Companion.SECOND
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same playlist edited on two (and three) devices: adds both stay, removals stick, order follows the rule. */
class OrderedListTest {
    private val w = World()
    private val phone = Device("phone", w)
    private val pc = Device("pc", w)

    /** A playlist made on the phone with [songs], synced to the PC. */
    private fun start(vararg songs: String) {
        phone.edit { playlists.rows["P"] = "Road trip"; songs.forEach { addSong("P", it) } }
        sync(phone, pc)
        assertEquals(songs.toList(), pc.songs.ids("P"))
        w.advance(MINUTE)
    }

    @Test fun addsOnBothDevicesBothSurvive() {
        start("s1", "s2")
        phone.edit { addSong("P", "phoneSong") }
        w.advance(SECOND)
        pc.edit { addSong("P", "pcSong") }
        sync(phone, pc)
        assertEquals(listOf("s1", "s2", "phoneSong", "pcSong"), phone.songs.ids("P"))
        assertEquals(phone.songs.ids("P"), pc.songs.ids("P"))
    }

    @Test fun aRemovalIsntUndoneByTheOtherDevice() {
        start("s1", "s2", "s3")
        phone.edit { removeSong("P", "s2") }
        w.advance(SECOND)
        // The PC, not yet told, edits the same playlist: adds a song and reorders.
        pc.edit { addSong("P", "s4"); songs.lists["P"]!!.reverse() }
        sync(pc, phone)
        assertEquals(listOf("s4", "s3", "s1"), phone.songs.ids("P"))
        assertEquals(phone.songs.ids("P"), pc.songs.ids("P"))
        // And it stays removed after more rounds.
        sync(phone, pc); sync(pc, phone)
        assertTrue("s2" !in pc.songs.ids("P"))
    }

    @Test fun aSongAddedWhileTheOtherReorderedGoesAtTheEnd() {
        start("s1", "s2", "s3")
        phone.edit { songs.lists["P"] = songs.lists["P"]!!.sortedByDescending { it.id }.toMutableList() }
        w.advance(SECOND)
        pc.edit { addSong("P", "new") }
        sync(phone, pc)
        assertEquals(listOf("s3", "s2", "s1", "new"), pc.songs.ids("P"))
        assertEquals(pc.songs.ids("P"), phone.songs.ids("P"))
    }

    @Test fun concurrentReordersLastOneWinsAndNoSongIsLost() {
        start("a", "b", "c", "d")
        phone.edit { songs.lists["P"] = songs.lists["P"]!!.sortedByDescending { it.id }.toMutableList() }
        w.advance(SECOND)
        pc.edit { val l = songs.lists["P"]!!; l.add(0, l.removeAt(2)) } // c to the top
        sync(phone, pc)
        assertEquals(listOf("c", "a", "b", "d"), phone.songs.ids("P"))
        assertEquals(phone.songs.ids("P"), pc.songs.ids("P"))
    }

    @Test fun aSongAddedInTheMiddleKeepsItsPlace() {
        start("a", "b")
        phone.edit { songs.lists["P"]!!.add(1, Member("mid", "{}")) }
        sync(phone, pc)
        assertEquals(listOf("a", "mid", "b"), pc.songs.ids("P"))
    }

    @Test fun removeThenAddAgainGoesToTheEnd() {
        start("a", "b", "c")
        phone.edit { songs.lists["P"] = songs.lists["P"]!!.reversed().toMutableList() } // an order item naming a
        w.advance(SECOND)
        phone.edit { removeSong("P", "a") }
        w.advance(SECOND)
        phone.edit { addSong("P", "a") }
        sync(phone, pc)
        assertEquals(listOf("c", "b", "a"), pc.songs.ids("P"))
        phone.edit { removeSong("P", "c") }
        w.advance(SECOND)
        phone.edit { addSong("P", "c") }
        sync(phone, pc)
        assertEquals(listOf("b", "a", "c"), pc.songs.ids("P"))
    }

    @Test fun aNewCoverDoesntMoveTheSong() {
        start("a", "b", "c")
        phone.edit { songs.lists["P"]!![0] = Member("a", "{\"title\":\"a\",\"cover\":\"new\"}") }
        sync(phone, pc)
        assertEquals(listOf("a", "b", "c"), pc.songs.ids("P"))
        assertEquals("{\"title\":\"a\",\"cover\":\"new\"}", pc.songs.lists["P"]!![0].value)
    }

    @Test fun nothingIsWrittenWhenTheListIsAlreadySo() {
        start("a", "b")
        assertEquals(emptyList<Change>(), pc.engine.scan())
        assertEquals(emptyList<Change>(), phone.engine.scan())
    }

    @Test fun threeDevicesEditTheSamePlaylist() {
        val tablet = Device("tablet", w)
        start("a", "b", "c")
        sync(phone, tablet)
        phone.edit { removeSong("P", "a") }
        w.advance(SECOND)
        pc.edit { addSong("P", "pc1") }
        w.advance(SECOND)
        tablet.edit { addSong("P", "tab1"); removeSong("P", "c") }
        sync(phone, pc); sync(pc, tablet); sync(tablet, phone); sync(phone, pc)
        val expected = listOf("b", "pc1", "tab1")
        for (d in listOf(phone, pc, tablet)) assertEquals(d.name, expected, d.songs.ids("P"))
        assertEquals(picture(phone), picture(pc))
        assertEquals(picture(phone), picture(tablet))
    }

    @Test fun deletedPlaylistComesBackWholeWhenEditedLater() {
        start("a", "b")
        phone.edit { playlists.rows.remove("P") } // deleted on the phone (its songs' entries stay)
        w.advance(SECOND)
        pc.edit { playlists.rows["P"] = "Road trip 2" } // renamed on the PC, later
        sync(phone, pc)
        assertEquals("Road trip 2", phone.playlists.rows["P"])
        assertEquals(listOf("a", "b"), phone.songs.ids("P"))
    }

    @Test fun resolveIsTheSameWhateverOrderTheEntriesComeIn() {
        start("a", "b", "c", "d")
        pc.edit { addSong("P", "e") }
        val entries = pc.store.scan(SyncKinds.PLAYLIST_SONG, "P/")
        val order = pc.store.get(OrderedLists.orderKind(SyncKinds.PLAYLIST_SONG), "P")
        val values = pc.store.scan(OrderedLists.valueKind(SyncKinds.PLAYLIST_SONG), "P/")
        val one = OrderedLists.resolve(entries, values, order)
        assertEquals(one, OrderedLists.resolve(entries.reversed(), values.reversed(), order))
        assertEquals(one, OrderedLists.resolve(entries.shuffled(java.util.Random(7)), values.shuffled(java.util.Random(3)), order))
    }
}
