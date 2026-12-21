package com.prism.music

import com.prism.music.data.PrismLibrary
import com.prism.music.data.SavedAlbum
import com.prism.music.data.SmartField
import com.prism.music.data.SmartMatch
import com.prism.music.data.SmartRule
import com.prism.music.data.SmartRules
import com.prism.music.data.SmartSort
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** Playlists and saved albums kept on the phone (no account): edits, and that they're still there next time. */
class PrismLibraryTest {
    private fun song(id: String) = Song(id, "Song $id", listOf(ArtistRef("Artist")), durationSec = 200)

    @Test
    fun playlistsAreMadeEditedAndKept() {
        val dir = Files.createTempDirectory("prismlib").toFile()
        val lib = PrismLibrary(dir)
        val id = lib.create("Road trip", listOf(song("a"), song("b"), song("a")))
        assertTrue(PrismLibrary.isPrismList(id))
        assertEquals(listOf("a", "b"), lib.list(id)!!.songs.map { it.id })

        assertEquals("only the new one is added", 1, lib.add(id, listOf(song("b"), song("c"))))
        lib.remove(id, "a")
        lib.reorder(id, listOf(song("c"), song("b")))
        lib.rename(id, "  Summer  ", "Windows down")
        lib.create("Second")

        // A fresh store reads what the first one wrote.
        val again = PrismLibrary(dir)
        val l = again.list(id)!!
        assertEquals("Summer", l.title)
        assertEquals("Windows down", l.description)
        assertEquals(listOf("c", "b"), l.songs.map { it.id })
        assertEquals(2, again.lists.value.size)
        assertEquals("the last one changed comes first", "Second", again.lists.value.first().title)

        again.delete(id)
        assertNull(PrismLibrary(dir).list(id))
        dir.deleteRecursively()
    }

    @Test
    fun albumsAreSavedOnThePhone() {
        val dir = Files.createTempDirectory("prismlib").toFile()
        val lib = PrismLibrary(dir)
        lib.saveAlbum(SavedAlbum("MPREb_1", "Hot Fuss", "Album • The Killers • 2004", null, "OLAK5uy_1", 1L))
        lib.saveAlbum(SavedAlbum("MPREb_2", "Sam's Town", "Album • The Killers • 2006", null, null, 2L))
        lib.saveAlbum(SavedAlbum("MPREb_1", "Hot Fuss", "Album • The Killers • 2004", null, "OLAK5uy_1", 3L))
        assertEquals(listOf("MPREb_1", "MPREb_2"), PrismLibrary(dir).albums.value.map { it.id })
        lib.unsaveAlbum("MPREb_1")
        assertFalse(PrismLibrary(dir).isSaved("MPREb_1"))
        assertTrue(PrismLibrary(dir).isSaved("MPREb_2"))
        dir.deleteRecursively()
    }

    /**
     * A smart playlist's rules are kept in prism.json (so a Library backup carries them); songs can't be added by hand,
     * and what it found is kept without moving it up the list.
     */
    @Test
    fun smartPlaylistsKeepTheirRules() {
        val dir = Files.createTempDirectory("prismlib").toFile()
        val lib = PrismLibrary(dir)
        val rules = SmartRules(
            listOf(SmartRule(SmartField.BPM, min = 120.0, max = 140.0), SmartRule(SmartField.TAG, not = true, text = "gym")),
            SmartMatch.ANY, SmartSort.ENERGY, null,
        )
        val id = lib.createSmart("Fast", rules)
        val plain = lib.create("Plain")
        assertEquals("nothing added by hand", 0, lib.add(id, listOf(song("a"))))
        lib.keepFound(id, listOf(song("b"), song("c")))
        assertEquals("finding songs doesn't move it up", plain, lib.lists.value.first().id)

        val again = PrismLibrary(dir).list(id)!!
        assertEquals(rules, again.smart)
        assertEquals(listOf("b", "c"), again.songs.map { it.id })
        assertNull("a plain playlist has no rules", PrismLibrary(dir).list(plain)!!.smart)

        lib.setSmart(id, "Faster", rules.copy(limit = 25))
        assertEquals(25, PrismLibrary(dir).list(id)!!.smart!!.limit)
        assertEquals("Faster", PrismLibrary(dir).list(id)!!.title)
        dir.deleteRecursively()
    }

    /** A playlist copied from YouTube Music again is brought up to date: new songs in, removed ones out, no repeats. */
    @Test
    fun aCopiedPlaylistIsReplacedNotAddedTo() {
        val dir = Files.createTempDirectory("prismlib").toFile()
        val lib = PrismLibrary(dir)
        val id = lib.create("Road trip", listOf(song("a"), song("b")), "From YouTube Music")
        lib.replace(id, listOf(song("b"), song("c"), song("c")))
        assertEquals(listOf("b", "c"), PrismLibrary(dir).list(id)!!.songs.map { it.id })
        assertEquals("From YouTube Music", PrismLibrary(dir).list(id)!!.description)
        dir.deleteRecursively()
    }

    /** The YouTube mirror writes back only onto the playlist it read: an edit made in between is never written over. */
    @Test
    fun aMirrorWriteOnlyLandsOnThePlaylistItRead() {
        val dir = Files.createTempDirectory("prismlib").toFile()
        val lib = PrismLibrary(dir)
        val id = lib.create("Road trip", listOf(song("a")))
        val read = lib.list(id)!!
        lib.add(id, listOf(song("b")))
        val stale = lib.fromMirrorIf(id, { it.songs.map { s -> s.id } == read.songs.map { s -> s.id } }, "Road trip", "", listOf(song("a"), song("c")))
        assertFalse("the playlist changed after the read", stale)
        assertEquals(listOf("a", "b"), lib.list(id)!!.songs.map { it.id })
        val now = lib.list(id)!!
        assertTrue(lib.fromMirrorIf(id, { it.songs.map { s -> s.id } == now.songs.map { s -> s.id } }, "Road trip", "", listOf(song("a"), song("b"), song("c"))))
        assertEquals(listOf("a", "b", "c"), PrismLibrary(dir).list(id)!!.songs.map { it.id })
        dir.deleteRecursively()
    }

    /**
     * Review B1: the mirror's "written only if unchanged" said it wrote when another change won the race and nothing was
     * written (the old CAS retry ran the check again, found it false, but kept `wrote = true`). Another thread renames
     * the playlist while the check runs; whatever the order, the answer must match what the file holds.
     */
    @Test
    fun fromMirrorIfNeverReportsAWriteItDidNotMake() {
        val dir = Files.createTempDirectory("prismlib").toFile()
        val lib = PrismLibrary(dir)
        val id = lib.create("A", listOf(song("a")))
        val renamed = java.util.concurrent.CountDownLatch(1)
        var first = true
        val other = Thread { lib.rename(id, "X", ""); renamed.countDown() }
        val wrote = lib.fromMirrorIf(id, {
            if (first) {
                first = false
                other.start()
                // The old code lets the rename land here; with the write lock it waits until this write is done.
                renamed.await(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            }
            it.title == "A"
        }, "A", "", listOf(song("a"), song("m")))
        other.join(5_000)
        val songs = lib.list(id)!!.songs.map { it.id }
        if (wrote) assertEquals("it said it wrote: the mirror's songs are there", listOf("a", "m"), songs)
        else assertEquals("it said it didn't write: the songs are as they were", listOf("a"), songs)
        assertEquals("the rename is kept either way", "X", lib.list(id)!!.title)
        assertEquals(lib.lists.value, PrismLibrary(dir).lists.value)
        dir.deleteRecursively()
    }

    /**
     * Review B1: home sync and the UI write the library at once. After every round the file is there, reads, and holds
     * exactly what the library shows (no lost, stale or deleted write).
     */
    @Test
    fun concurrentWritersNeverLoseOrDeleteTheFile() {
        val dir = Files.createTempDirectory("prismlib").toFile()
        val lib = PrismLibrary(dir)
        val a = lib.create("A", listOf(song("a")))
        val b = lib.create("B", listOf(song("b")))
        val file = java.io.File(dir, "prism.json")
        repeat(700) { round ->
            val gate = java.util.concurrent.CyclicBarrier(2)
            val sync = Thread {
                gate.await()
                lib.syncSongs(mapOf(a to listOf(song("a"), song("s$round"))))
            }
            val ui = Thread {
                gate.await()
                // The list stays small (five songs at most), so a round costs little: every call still writes.
                if (round % 2 == 0) lib.rename(b, "B$round", "") else lib.add(b, listOf(song("u${round % 5}")))
            }
            sync.start(); ui.start(); sync.join(); ui.join()
            assertTrue("round $round: prism.json is there", file.isFile)
            val again = PrismLibrary(dir)
            assertTrue("round $round: prism.json reads", again.readable)
            assertEquals("round $round: the file is what the library shows", lib.lists.value, again.lists.value)
        }
        dir.deleteRecursively()
    }
}
