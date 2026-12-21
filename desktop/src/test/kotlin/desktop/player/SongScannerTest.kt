package desktop.player

import android.content.MemoryPrefs
import com.prism.music.data.SongTraits
import com.prism.music.data.TraitsSink
import com.prism.music.data.model.Song
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/**
 * The song scan (milestone 5, B19) on synthetic songs at 48 kHz, decoded the desktop's way: a drum pattern at a known
 * tempo after a known silence, and a chord progression in a known key. Nothing is played.
 */
class SongScannerTest {
    /** A mono song as a stereo decoder at [rate]. */
    class ArrayDecoder(private val mono: FloatArray, override val sampleRate: Int = 48000) : Decoder {
        override val channels = 2
        override val durationFrames = mono.size.toLong()
        override val codec = "test"
        private var at = 0
        override fun seek(frame: Long) { at = frame.toInt().coerceIn(0, mono.size) }
        override fun read(): PcmChunk? {
            if (at >= mono.size) return null
            val n = minOf(4096, mono.size - at)
            val d = FloatArray(n * 2) { mono[at + it / 2] }
            return PcmChunk(d, n, at.toLong()).also { at += n }
        }
        override fun close() {}
    }

    private val rate = 48000

    /** Kicks on the beat and hats between, over a quiet hum ([MixTempoStreamTest]'s song, at 48 kHz). */
    private fun drums(bpm: Double, seconds: Int, lead: Double, tail: Double): FloatArray {
        val rnd = java.util.Random(3)
        val out = FloatArray(((lead + seconds + tail) * rate).toInt())
        val start = (lead * rate).toInt()
        val end = start + seconds * rate
        val period = 60.0 / bpm
        var beat = 0
        while (true) {
            val t0 = start + (beat * period * rate).toInt()
            if (t0 >= end) break
            for (i in 0 until (0.18 * rate).toInt()) {
                val idx = t0 + i; if (idx >= end) break
                val t = i.toDouble() / rate
                out[idx] += (0.9 * exp(-t * 18) * sin(2 * PI * (50 + 90 * exp(-t * 30)) * t)).toFloat()
            }
            val h0 = t0 + (period * rate / 2).toInt()
            for (i in 0 until (0.04 * rate).toInt()) {
                val idx = h0 + i; if (idx >= end) break
                out[idx] += (0.25 * exp(-i.toDouble() / rate * 90) * (rnd.nextDouble() * 2 - 1)).toFloat()
            }
            beat++
        }
        for (i in start until end) out[i] += (0.05 * sin(2 * PI * 220 * i / rate) + 0.02 * (rnd.nextDouble() * 2 - 1)).toFloat()
        return out
    }

    /** Chords (MIDI notes), 2 s each, as rich tones over a bass ([KeyDetectorTest]'s), repeated. */
    private fun chords(chords: List<List<Int>>, repeats: Int): FloatArray {
        val per = 2 * rate
        val out = FloatArray(per * chords.size * repeats)
        for (r in 0 until repeats) for ((ci, chord) in chords.withIndex()) {
            val start = (r * chords.size + ci) * per
            val notes = chord + (chord.first() - 24)
            for (i in 0 until per) {
                val t = i.toDouble() / rate
                var s = 0.0
                for (m in notes) {
                    val f = 440.0 * 2.0.pow((m - 69) / 12.0)
                    for (h in 1..6) if (f * h < 5000) s += sin(2 * PI * f * h * t) / h
                }
                val env = minOf(1.0, i / 200.0) * minOf(1.0, (per - i) / 200.0)
                out[start + i] = (0.08 * s * env).toFloat()
            }
        }
        return out
    }

    private fun triad(root: Int, minor: Boolean = false) = listOf(root, root + if (minor) 3 else 4, root + 7)

    @Test fun theTempoAndWhereTheMusicStarts() {
        for (bpm in listOf(96.0, 124.0)) {
            val s = SongScanner.scan(ArrayDecoder(drums(bpm, 40, lead = 2.0, tail = 1.5)))
            assertNotNull("scanned", s)
            val t = s!!.tempo
            assertNotNull("a clear beat at $bpm BPM", t)
            println("$bpm BPM read as ${t!!.bpm} (confidence ${t.confidence}), music ${t.firstSoundMs}–${t.lastSoundMs} ms, first beat ${t.firstBeatMs}")
            assertTrue("$bpm BPM read as ${t.bpm}", listOf(bpm, bpm * 2, bpm / 2).any { abs(it - t.bpm) < 1.5 })
            assertTrue("steady enough to match beats on", t.steady)
            assertEquals("the music starts after 2 s of silence", 2000.0, t.firstSoundMs.toDouble(), 150.0)
            assertEquals("and ends 1.5 s before the file does", 42_000.0, t.lastSoundMs.toDouble(), 250.0)
            assertNotNull(s.lufs)
        }
    }

    @Test fun theKey() {
        // A minor: i – iv – V – i – VI – iv – V, and D major: I – IV – V – vi – IV – V – I.
        val a = 57
        val am = SongScanner.scan(ArrayDecoder(chords(listOf(triad(a, true), triad(a + 5, true), listOf(a + 7, a + 11, a + 14), triad(a, true),
            triad(a + 8), triad(a + 5, true), listOf(a + 7, a + 11, a + 14)), 3)))!!.key
        assertEquals("A minor", am?.name)
        assertEquals("8A", am?.camelot)
        val d = 62
        val dm = SongScanner.scan(ArrayDecoder(chords(listOf(triad(d), triad(d + 5), triad(d + 7), triad(d + 9, true), triad(d + 5), triad(d + 7), triad(d)), 3)))!!.key
        assertEquals("D major", dm?.name)
        assertEquals("10B", dm?.camelot)
    }

    @Test fun underTwentySecondsIsNoScan() {
        assertNull(SongScanner.scan(ArrayDecoder(drums(120.0, 15, 0.5, 0.5))))
    }

    private val scanners = ArrayList<SongScanner>()
    @After fun close() = scanners.forEach { it.close() }

    /**
     * The scanner in the background: what it finds is kept as the phone keeps it (the prefs' encodings) and recorded for
     * the song_traits table; it waits while the listener is busy; live streams and podcasts aren't scanned.
     */
    @Test fun scansInTheBackgroundAndKeepsWhatItFinds() {
        val prefs = HashMap<String, MemoryPrefs>()
        val recorded = CopyOnWriteArrayList<SongTraits>()
        val done = CopyOnWriteArrayList<String>()
        val busy = java.util.concurrent.atomic.AtomicBoolean(true)
        val opened = CopyOnWriteArrayList<String>()
        val song = drums(124.0, 40, 2.0, 1.5)
        val scanner = SongScanner(
            open = { s -> opened += s.id; Track(1, ArrayDecoder(song)) },
            prefs = { name -> prefs.getOrPut(name) { MemoryPrefs() } },
            traits = TraitsSink { recorded += it },
            busy = { busy.get() },
        ).also { scanners += it }
        scanner.onScanned = { id, _ -> done += id }
        scanner.want(listOf(Song("a", "Made-up a"), Song("live", "Made-up live", isLive = true), Song("ep", "Made-up ep", isEpisode = true)))
        // Busy: it waits, without even opening the song (a whole song fetched while the listener is busy).
        Thread.sleep(500)
        assertTrue("it waits while the listener is busy", done.isEmpty())
        assertTrue("not even opened meanwhile", opened.isEmpty())
        assertTrue("still to come", scanner.pending("a"))
        busy.set(false)
        val until2 = System.currentTimeMillis() + 30_000
        while (done.isEmpty() && System.currentTimeMillis() < until2) Thread.sleep(10)
        assertEquals(listOf("a"), done.toList())
        assertEquals("only the song is opened", listOf("a"), opened.toList())
        val t = scanner.cached("a")
        assertNotNull(t)
        assertEquals(124.0, t!!.bpm, 1.5)
        assertTrue(scanner.scanned("a"))
        assertTrue("its loudness is kept", scanner.loudness("a") != null)
        assertTrue("the phone's encoding", prefs.getValue("mix_tempo").getString("a", null)!!.startsWith("3|"))
        val row = recorded.single()
        assertEquals("a", row.id)
        assertEquals(124.0, row.entity().bpm!!, 1.5)
        assertTrue(row.whole)
        // Asked again, it isn't scanned again.
        scanner.want(listOf(Song("a", "Made-up a")))
        Thread.sleep(200)
        assertEquals(1, opened.size)
    }

    /**
     * A song under 20 s has nothing to read, and is kept as such: asked again it isn't fetched again, and Mix it
     * yourself's editor stops waiting for it ([SongScanner.pending]). A decoder with no rate is no scan, not a crash.
     */
    @Test fun aShortSongIsReadOnce() {
        val prefs = HashMap<String, MemoryPrefs>()
        val opened = CopyOnWriteArrayList<String>()
        val done = CopyOnWriteArrayList<String>()
        val scanner = SongScanner(
            open = { s -> opened += s.id; Track(1, ArrayDecoder(drums(120.0, 15, 0.5, 0.5))) },
            prefs = { name -> prefs.getOrPut(name) { MemoryPrefs() } },
        ).also { scanners += it }
        scanner.onScanned = { id, _ -> done += id }
        scanner.want(listOf(Song("short", "Made-up short")))
        val until = System.currentTimeMillis() + 10_000
        while (done.isEmpty() && System.currentTimeMillis() < until) Thread.sleep(10)
        assertTrue("read, nothing found, and kept as such", scanner.scanned("short"))
        assertTrue("not waited for any more", !scanner.pending("short"))
        assertNull(scanner.cached("short")); assertNull(scanner.key("short")); assertNull(scanner.loudness("short"))
        scanner.want(listOf(Song("short", "Made-up short")))
        Thread.sleep(300)
        assertEquals("not fetched again", 1, opened.size)
        assertNull(SongScanner.scan(ArrayDecoder(drums(120.0, 30, 0.5, 0.5), sampleRate = 0)))
    }
}
