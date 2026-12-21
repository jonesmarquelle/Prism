package com.prism.music.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

/** The change log: a write cut short is dropped, never misread; compaction; reopening; the real files. */
class ChangeLogTest {
    @get:Rule val tmp = TemporaryFolder()

    private var now = 1_800_000_000_000L
    private fun open(storage: SyncStorage) = SyncStore.open(storage, { "dev" }, { now })

    @Test fun aLogCutShortMidRecordDropsOnlyTheTornChange() {
        val storage = MemorySyncStorage()
        val s = open(storage)
        s.put("playlist", "p1", "one")
        s.put("playlist", "p2", "two")
        s.put("playlist", "p3", "three")
        storage.cutLog(5) // the last write lost its last 5 bytes
        val again = open(storage)
        assertEquals("one", again.value("playlist", "p1"))
        assertEquals("two", again.value("playlist", "p2"))
        assertNull(again.get("playlist", "p3"))
        assertEquals(2L, again.seen()["dev"])
        // New writes after the tear read back fine (the torn tail was folded away at open).
        again.put("playlist", "p4", "four")
        val third = open(storage)
        assertEquals("four", third.value("playlist", "p4"))
        assertEquals(3L, third.seen()["dev"])
    }

    @Test fun everyCutPointReadsBackAPrefixNeverGarbage() {
        val full = MemorySyncStorage()
        val s = open(full)
        val written = (1..6).map { s.put("k", "id$it", "value $it ".repeat(it)) }
        val log = full.readLog()
        for (cut in 0..log.size) {
            val storage = MemorySyncStorage()
            storage.snapshot = full.readSnapshot()
            storage.appendLog(log.copyOf(cut))
            val r = open(storage)
            val held = (1..6).filter { r.get("k", "id$it") != null }
            assertEquals("cut at $cut", (1..held.size).toList(), held)
            for (i in held) assertEquals(written[i - 1], r.get("k", "id$i"))
        }
    }

    @Test fun aGarbledFrameEndsTheRead() {
        val storage = MemorySyncStorage()
        val s = open(storage)
        s.put("k", "a", "first")
        val good = storage.logSize()
        s.put("k", "b", "second")
        val bytes = storage.readLog()
        bytes[good + 12] = (bytes[good + 12] + 1).toByte() // a flipped byte in the second frame's payload
        storage.clearLog(); storage.appendLog(bytes)
        val r = open(storage)
        assertEquals("first", r.value("k", "a"))
        assertNull(r.get("k", "b"))
    }

    @Test fun framesRoundTrip() {
        val payloads = listOf("a", "", "ü and 😀", "x".repeat(100_000)).map { it.toByteArray() }
        val bytes = payloads.map(Frames::encode).reduce { a, b -> a + b }
        val read = Frames.read(bytes)
        assertEquals(payloads.map { it.toList() }, read.payloads.map { it.toList() })
        assertTrue(!read.torn)
    }

    @Test fun compactionKeepsEverythingAndEmptiesTheLog() {
        val storage = MemorySyncStorage()
        val s = open(storage)
        repeat(50) { s.put("k", "id$it", "v$it") }
        s.delete("k", "id3")
        val before = (0 until 50).associate { "id$it" to s.get("k", "id$it") }
        s.compact()
        assertEquals(0, storage.logSize())
        val r = open(storage)
        for ((id, c) in before) assertEquals(c, r.get("k", id))
        assertEquals(s.seen(), r.seen())
    }

    @Test fun theLogFoldsIntoTheSnapshotByItself() {
        val storage = MemorySyncStorage()
        val s = open(storage)
        val big = "x".repeat(10_000)
        repeat(60) { s.put("k", "id$it", big + it) } // past 256 KB of log
        assertTrue("log ${storage.logSize()}", storage.logSize() < SyncStore.MIN_LOG_BYTES)
        val r = open(storage)
        assertEquals(60, r.live("k").size)
    }

    @Test fun reopeningKeepsTheDeviceIdAndTheClockNeverRunsBackward() {
        val storage = MemorySyncStorage()
        val s = open(storage)
        val first = s.put("k", "a", "1")
        now -= 3_600_000 // the computer's clock was set back an hour between runs
        val r = SyncStore.open(storage, { "a different id" }, { now })
        assertEquals("dev", r.device)
        val next = r.put("k", "b", "2")
        assertTrue(next.stamp > first.stamp)
        assertEquals(2L, next.seq)
    }

    @Test fun aSnapshotFromANewerPrismIsntOpened() {
        val storage = MemorySyncStorage()
        open(storage)
        storage.snapshot = storage.snapshot!!.decodeToString().replace("\"format\":${SyncStore.FORMAT}", "\"format\":99").toByteArray()
        try { open(storage); fail() } catch (e: SyncStoreException) { }
    }

    @Test fun theRealFilesSurviveACutAndAReopen() {
        val dir = tmp.newFolder("sync")
        val s = open(FileSyncStorage(dir))
        s.put("playlist", "p1", "one")
        s.put("playlist", "p2", "two")
        val log = dir.resolve("sync.log")
        RandomAccessFile(log, "rw").use { it.setLength(it.length() - 3) }
        val r = open(FileSyncStorage(dir))
        assertEquals("one", r.value("playlist", "p1"))
        assertNull(r.get("playlist", "p2"))
        r.put("playlist", "p3", "three")
        r.compact()
        r.put("playlist", "p4", "four")
        val again = open(FileSyncStorage(dir))
        assertEquals(setOf("p1", "p3", "p4"), again.live("playlist").keys)
        assertTrue(!dir.resolve("sync.snapshot.tmp").exists())
    }

    @Test fun deleteOfSomethingNotThereWritesNothing() {
        val storage = MemorySyncStorage()
        val s = open(storage)
        val size = storage.logSize()
        assertNull(s.delete("k", "nothing"))
        assertEquals(size, storage.logSize())
    }

    @Test fun malformedChangesAreSkippedAndTheRestLands() {
        val s = open(MemorySyncStorage())
        val ok = Change(1, "k", "a", Stamp(now, 0, "other"), "v")
        val bad = listOf(
            Change(0, "k", "b", Stamp(now, 0, "other"), "v"),
            Change(2, "", "c", Stamp(now, 0, "other"), "v"),
            Change(3, "k", "d", Stamp(now, 0, ""), "v"),
            Change(4, "k", "e", Stamp(now, 0, "other"), "x".repeat(SyncStore.MAX_INCOMING_VALUE + 1)),
            Change(5, "k", "f", Stamp(now, HybridClock.MAX_COUNTER + 1, "other"), "v"),
            Change(6, "k", "g", Stamp(now + 2 * 366L * 24 * 3_600_000, 0, "other"), "v"),
        )
        s.apply(SyncBatch("other", bad + ok, mapOf("other" to 9L), answers = s.hello("t").fingerprint()), "t")
        assertEquals(mapOf("a" to "v"), s.live("k"))
        assertEquals(bad.size, s.skipped)
    }
}
