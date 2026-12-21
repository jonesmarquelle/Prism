package desktop.player

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import com.prism.music.playback.DjFlow
import com.prism.music.playback.DjSequencer
import com.prism.music.playback.DjTrack
import com.prism.music.playback.MusicKey
import com.prism.music.playback.Tempo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

/** DJ mode on the desktop (milestone 5, B20): the set's order over the queue, and the player blending it. Volume 0. */
class DjModeTest {
    /** Scans known by song id: (BPM, Camelot-ish key as tonic and minor). */
    class FakeScans : SongScans {
        val known = ConcurrentHashMap<String, Pair<Double, MusicKey?>>()
        val wanted = java.util.concurrent.CopyOnWriteArrayList<String>()
        override fun cached(id: String) = known[id]?.let { (bpm, _) -> Tempo(bpm, 6.0, 0, 0, 0, 0) }
        override fun key(id: String) = known[id]?.second
        override fun loudness(id: String) = known[id]?.let { -10f }
        override fun scanned(id: String) = known.containsKey(id)
        override fun want(songs: List<Song>, urgent: Boolean) { wanted += songs.map { it.id } }
    }

    private fun song(id: String, seconds: Int = 200, artist: String = "Artist $id") =
        Song(id, "Made-up $id", durationSec = seconds, artists = listOf(ArtistRef(artist, "a$id")))

    private fun key(tonic: Int, minor: Boolean = false) = MusicKey(tonic, minor, 0.5f)

    private fun queueOf(songs: List<Song>, index: Int = 0) = QueueModel().apply { set(songs, index, false) }

    /** The songs after the next one go in the sequencer's order; the playing song and the next stay. */
    @Test fun theSongsAheadGoInTheSetsOrder() {
        val scans = FakeScans()
        val songs = (0 until 8).map { song("s$it") }
        val keys = listOf(0, 0, 7, 2, 5, 9, 4, 11)
        val bpms = listOf(120.0, 121.0, 90.0, 124.0, 160.0, 122.0, 100.0, 119.0)
        songs.forEachIndexed { i, s -> scans.known[s.id] = bpms[i] to key(keys[i]) }
        val q = queueOf(songs)
        val r = DjSet.resequence(q.entries, 0, scans, DjFlow.STEADY)!!
        assertEquals("from the song after the next", 2, r.first)
        // The same as the phone's sequencer for these songs after song 1.
        val tracks = (2 until 8).mapIndexed { i, qi -> DjTrack(i.toString(), scans.key(songs[qi].id), bpms[qi], -10f, "Artist s$qi") }
        val anchor = DjTrack("anchor", scans.key("s1"), 121.0, -10f, "Artist s1")
        assertEquals(DjSequencer.order(anchor, tracks, DjFlow.STEADY).map { it.id.toInt() }, r.second)
        q.reorder(r.first, r.second)
        assertEquals("s0", q.entries[0].song.id)
        assertEquals("s1", q.entries[1].song.id)
        assertEquals(songs.drop(2).map { it.id }.toSet(), q.entries.drop(2).map { it.song.id }.toSet())
        assertEquals("already in order: nothing moves", null, DjSet.resequence(q.entries, 0, scans, DjFlow.STEADY))
    }

    /** Songs not scanned yet keep their places after the scanned ones; songs the listener queued keep theirs. */
    @Test fun unscannedAndQueuedSongsStayPut() {
        val scans = FakeScans()
        val songs = (0 until 7).map { song("s$it") }
        val q = queueOf(songs)
        q.insertNext(listOf(song("mine")))
        // Queue: s0, mine (queued), s1 … s6. As on the phone the window starts two after the playing song, past any
        // queued songs there: here the queued song is the next one, so it starts at s1 and follows on from "mine".
        for (id in listOf("s1", "s2", "s4", "s6")) scans.known[id] = 120.0 to key(listOf(0, 7, 2, 9)[listOf("s1", "s2", "s4", "s6").indexOf(id)])
        val r = DjSet.resequence(q.entries, 0, scans, DjFlow.STEADY)
        if (r != null) {
            assertEquals(2, r.first)
            val moved = r.second.map { q.entries[r.first + it].song.id }
            // s3 and s5 (not scanned) come last, in their order.
            assertEquals(listOf("s3", "s5"), moved.takeLast(2))
        }
        assertEquals("mine", q.entries[1].song.id)
    }

    @Test fun tooFewKnownSongsLeaveTheQueue() {
        val scans = FakeScans()
        val q = queueOf((0 until 6).map { song("s$it") })
        scans.known["s3"] = 120.0 to key(0)
        assertNull(DjSet.resequence(q.entries, 0, scans, DjFlow.STEADY))
    }

    @Test fun aNewSetPutsAnotherSongNext() {
        val scans = FakeScans()
        val songs = (0 until 10).map { song("s$it") }
        songs.forEachIndexed { i, s -> scans.known[s.id] = (100.0 + i) to key(i % 12) }
        val q = queueOf(songs)
        val r = DjSet.newSet(q.entries, 0, scans, DjFlow.BUILD, java.util.Random(3))!!
        assertEquals("from the song right after the playing one", 1, r.first)
        q.reorder(r.first, r.second)
        assertEquals(songs.drop(1).map { it.id }.toSet(), q.entries.drop(1).map { it.song.id }.toSet())
    }

    private val players = ArrayList<DesktopPlayer>()
    @After fun close() = players.forEach { it.close() }

    private fun await(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(10)
        }
    }

    /**
     * The player: DJ mode turns shuffle off, asks for the songs ahead to be scanned and orders them as scans land; it
     * blends songs (Crossfade off), and a new queue starts with it off.
     */
    @Test fun thePlayerInDjMode() {
        val scans = FakeScans()
        val ids = (0 until 6).map { "d$it" }
        val sides = ids.associateWith { if (it.removePrefix("d").toInt() % 2 == 0) Triple(0.5f, 0f, 40.0) else Triple(0f, 0.5f, 40.0) }
        val prefs = PlayerPrefs(spatial = false)
        val p = DesktopPlayer(
            CrossfadePlayerTest.SideOpener(sides), NullOutput(paced = true, speed = 4.0), initialVolume = 0f, tickMs = 50, watch = false,
            prefs = { prefs }, scans = scans,
        ).also { players += it; assertEquals("tests are silent", 0f, it.engine.volume) }
        val cap = PlayerTest.Capture(p.engine).also { p.engine.taps += it }
        p.playQueue(ids.map { song(it, 40) })
        await("playing") { p.state.value.playing && p.positionNow() > 100 }
        p.setShuffle(true)
        await("shuffled") { p.state.value.shuffle }
        p.setDjMode(true)
        await("DJ mode on") { p.state.value.djOn }
        assertFalse("shuffle off", p.state.value.shuffle)
        await("the songs ahead asked for") { scans.wanted.containsAll(ids) }
        assertEquals("none known yet", 0, p.state.value.djProgress!!.looked)
        // The scans land: tempos that pair d5 with d1 best, then the rest.
        val keys = mapOf("d0" to 0, "d1" to 0, "d2" to 6, "d3" to 3, "d4" to 1, "d5" to 0)
        for (id in ids) scans.known[id] = (if (id == "d5") 121.0 else if (id == "d2") 165.0 else 120.0 + ids.indexOf(id) * 7) to key(keys.getValue(id))
        p.scanLanded()
        await("all read") { p.state.value.djProgress?.looked == 6 }
        val order = p.state.value.queue.map { it.id }
        println("DJ order: $order")
        assertEquals(listOf("d0", "d1"), order.take(2))
        assertNotEquals("put in order", ids, order)
        // Crossfade is off; DJ mode blends anyway.
        p.seekTo(30_000)
        await("a blend planned") { p.state.value.crossfadeAtMs > 0 }
        await("on the next song") { p.state.value.index == 1 && p.positionNow() > 1_000 }
        val pcm = cap.samples()
        assertTrue("the two songs were heard together", (0 until pcm.size / 2).any { pcm[2 * it] > 1e-3f && pcm[2 * it + 1] > 1e-3f })
        // A new queue: DJ mode is off.
        p.playQueue(listOf(song("d0", 40)))
        await("off for a new queue") { !p.state.value.djOn && p.state.value.djProgress == null }
    }
}
