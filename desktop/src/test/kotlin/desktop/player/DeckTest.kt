package desktop.player

import desktop.player.EngineTest.StallingDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

class DeckTest {
    /** [frames] of a tone, then the read that finds the end waits for [gate] (a network read still on its way). */
    private class GatedEndDecoder(private val frames: Int) : Decoder {
        override val sampleRate = 48000
        override val channels = 2
        override val durationFrames = frames.toLong()
        override val codec = "test"
        val atEnd = CountDownLatch(1)
        val gate = Semaphore(0)
        private var at = 0L
        override fun seek(frame: Long) { at = frame }
        override fun read(): PcmChunk? {
            if (at >= frames) { atEnd.countDown(); gate.acquire(); return null }
            val n = minOf(960L, frames - at).toInt()
            return PcmChunk(FloatArray(n * 2) { 0.1f }, n, at).also { at += n }
        }
        override fun close() { gate.release(100) }
    }

    /** Pulls everything the deck lets out (waiting a little for more), and the keys it came from. */
    private fun pullAll(deck: Deck): Pair<Int, Set<Long>> {
        val buf = FloatArray(4800 * 2)
        val keys = HashSet<Long>()
        var got = 0
        var idle = 0
        while (idle < 20) {
            val n = deck.pull(buf, 0, 4800) { key, _, _, _ -> keys += key }
            if (n == 0) { idle++; Thread.sleep(10) } else { idle = 0; got += n }
        }
        return got to keys
    }

    /** One 440 Hz tone at 0.5, cut into songs: [fromFrame] is where this piece starts in the whole tone. */
    private class ToneDecoder(private val frames: Int, private val fromFrame: Long) : Decoder {
        override val sampleRate = 48000
        override val channels = 2
        override val durationFrames = frames.toLong()
        override val codec = "test"
        private var at = 0L
        override fun seek(frame: Long) { at = frame }
        override fun read(): PcmChunk? {
            if (at >= frames) return null
            val n = minOf(960L, frames - at).toInt()
            val data = FloatArray(n * 2)
            for (i in 0 until n) {
                val v = (0.5 * Math.sin(2 * Math.PI * 440.0 * (fromFrame + at + i) / 48000.0)).toFloat()
                data[2 * i] = v; data[2 * i + 1] = v
            }
            return PcmChunk(data, n, at).also { at += n }
        }
        override fun close() {}
    }

    /**
     * At 1.5x, the next song is set only after the current one was decoded to its end (the player was late): it still
     * joins the same stream, with no click at the join, and nothing of the first song is lost.
     */
    @Test fun aNextSongSetLateStillJoinsGaplesslyAtSpeed() {
        val deck = Deck("T")
        val aEnded = CountDownLatch(1)
        deck.listener = object : DeckListener {
            override fun onDecodedToEnd(deck: Deck, key: Long) { if (key == 1L) aEnded.countDown() }
        }
        try {
            deck.setSpeedPitch(1.5, 0)
            deck.load(Track(1, ToneDecoder(48000, 0)))
            assertTrue("A decoded to its end", aEnded.await(5, TimeUnit.SECONDS))
            Thread.sleep(50)
            assertTrue("A's last sound waits for what comes next", !deck.drained)
            deck.setNext(Track(2, ToneDecoder(48000, 48000)))
            val out = ArrayList<Float>()
            val buf = FloatArray(4800 * 2)
            var idle = 0
            while (idle < 20) {
                val n = deck.pull(buf, 0, 4800) { _, _, _, _ -> }
                if (n == 0) { idle++; Thread.sleep(10) } else { idle = 0; for (i in 0 until n) out += buf[2 * i] }
            }
            assertEquals("2 s at 1.5x", 64000.0, out.size.toDouble(), 2.0)
            var step = 0f
            for (i in 1000 until out.size - 1000) step = maxOf(step, Math.abs(out[i] - out[i - 1]))
            assertTrue("a click at the join ($step)", step < 0.045f)
            assertTrue("drained at the end", deck.drained)
        } finally { deck.close() }
    }

    /** With nothing set next, the last of the stretched song still comes out in full, and the deck then drains. */
    @Test fun theLastSongAtSpeedComesOutWhole() {
        val deck = Deck("T")
        try {
            deck.setSpeedPitch(1.5, 0)
            deck.load(Track(1, ToneDecoder(48000, 0)))
            val (got, _) = pullAll(deck)
            assertEquals("1 s at 1.5x", 32000.0, got.toDouble(), 2.0)
            assertTrue(deck.drained)
            assertTrue(deck.finished)
        } finally { deck.close() }
    }

    /**
     * The deck took B and decoded all of it; B is then let go ([Deck.stopBefore]) and C becomes next. C mustn't be
     * taken behind B's fenced sound: the deck would never read as drained and playback would hang at A's end.
     */
    @Test fun aNextSongSetAfterAFencedOneEndedWaitsForThePlayer() {
        val deck = Deck("T")
        val bEnded = CountDownLatch(1)
        deck.listener = object : DeckListener {
            override fun onDecodedToEnd(deck: Deck, key: Long) { if (key == 2L) bEnded.countDown() }
        }
        try {
            deck.load(Track(1, StallingDecoder(4800, stallMs = 0)))
            deck.setNext(Track(2, StallingDecoder(4800, stallMs = 0)))
            assertTrue("B decoded to its end", bEnded.await(5, TimeUnit.SECONDS))
            assertEquals(2L, deck.currentKey)
            deck.stopBefore(2)
            deck.setNext(Track(3, StallingDecoder(4800, stallMs = 0)))
            Thread.sleep(100) // time to decode C if it had been taken
            val (got, keys) = pullAll(deck)
            assertEquals("only A is let out", setOf(1L), keys)
            assertEquals(4800, got)
            assertTrue("drained once A is out", deck.drained)
            assertEquals("C is left for the player to start", 3L, deck.nextKey)
        } finally { deck.close() }
    }

    /** The same, when B's last read was still on its way as B was let go: its end mustn't take C either. */
    @Test fun aFencedSongReachingItsEndDoesntTakeTheNextOne() {
        val deck = Deck("T")
        val b = GatedEndDecoder(4800)
        try {
            deck.load(Track(1, StallingDecoder(4800, stallMs = 0)))
            deck.setNext(Track(2, b))
            assertTrue("B's last read started", b.atEnd.await(5, TimeUnit.SECONDS))
            deck.stopBefore(2)
            deck.setNext(Track(3, StallingDecoder(4800, stallMs = 0)))
            b.gate.release()
            Thread.sleep(100)
            val (got, keys) = pullAll(deck)
            assertEquals("only A is let out", setOf(1L), keys)
            assertEquals(4800, got)
            assertTrue("drained once A is out", deck.drained)
            assertEquals("C is left for the player to start", 3L, deck.nextKey)
        } finally { deck.close() }
    }
}
