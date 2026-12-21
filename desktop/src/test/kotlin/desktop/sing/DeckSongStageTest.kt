package desktop.sing

import desktop.player.Deck
import desktop.player.SongStage
import desktop.player.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The deck's hook for Sing ([Deck.songStage]): each song's own sound passes through it before speed and pitch, with the
 * song's key and the moment it is, so Sing's key change moves music the voice is already out of.
 */
class DeckSongStageTest {
    private fun pullAll(deck: Deck, want: Int): FloatArray {
        val out = FloatArray(want * 2)
        var got = 0
        val end = System.currentTimeMillis() + 10_000
        while (got < want && System.currentTimeMillis() < end) {
            val n = deck.pull(out, got, minOf(4800, want - got)) { _, _, _, _ -> }
            if (n == 0) Thread.sleep(5) else got += n
        }
        assertEquals("all of it came", want, got)
        return out
    }

    @Test fun eachSongsSoundGoesThroughTheStageBeforeSpeedAndPitch() {
        val seen = Collections.synchronizedList(ArrayList<Pair<Long, Double>>())
        val deck = Deck("S")
        try {
            // A stage that halves the sound, and notes which song and moment each piece is.
            deck.songStage = SongStage { data, frames, key, startUs ->
                seen += key to startUs
                for (i in 0 until frames * 2) data[i] *= 0.5f
            }
            deck.load(Track(5, SingTestAudio.GenDecoder(48_000, left = { 0.4f }, right = { -0.4f })))
            val out = pullAll(deck, 48_000)
            assertTrue("halved", out.all { kotlin.math.abs(kotlin.math.abs(it) - 0.2f) < 1e-4f })
            assertTrue(seen.all { it.first == 5L })
            assertEquals("from the song's start", 0.0, seen.first().second, 1e-6)
            assertTrue("in order", seen.zipWithNext().all { (a, b) -> b.second > a.second })
        } finally { deck.close() }
    }

    @Test fun withSpeedAndPitchTheStageStillSeesTheSongsOwnTime() {
        val seen = Collections.synchronizedList(ArrayList<Double>())
        val deck = Deck("P")
        try {
            deck.songStage = SongStage { _, frames, _, startUs -> seen += startUs + frames * 1e6 / 48_000 }
            deck.setSpeedPitch(1.0, 3)
            deck.load(Track(6, SingTestAudio.GenDecoder(48_000, left = { 0.1f }, right = { 0.1f })))
            pullAll(deck, 40_000)
            // The stage hears the song before the pitch: its pieces end at song time, never past the song's 1 s.
            assertTrue(seen.isNotEmpty() && seen.all { it <= 1_000_000.0 + 1 })
        } finally { deck.close() }
    }

    @Test fun aStageThatTakesItsTimeNeverHoldsUpThePlayersSound() {
        val inStage = CountDownLatch(1)
        val letGo = CountDownLatch(1)
        val deck = Deck("B")
        try {
            // The first piece is let through at once; the second waits in the stage (Sing reading a slow disk, say).
            var pieces = 0
            deck.songStage = SongStage { _, _, _, _ -> if (++pieces == 2) { inStage.countDown(); letGo.await(10, TimeUnit.SECONDS) } }
            deck.load(Track(7, SingTestAudio.GenDecoder(48_000 * 4, left = { 0.1f }, right = { 0.1f })))
            assertTrue("the stage is busy", inStage.await(10, TimeUnit.SECONDS))
            // The mixer's pull (every 10 ms on the sound thread) still answers at once, with what was ready.
            val out = FloatArray(480 * 2)
            val t0 = System.nanoTime()
            deck.pull(out, 0, 480) { _, _, _, _ -> }
            deck.readyFrames
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("pull waited $ms ms on the stage", ms < 50)
        } finally { letGo.countDown(); deck.close() }
    }
}
