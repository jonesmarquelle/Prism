package desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineTest {
    /** A tone, [chunk] frames at a time; after the first chunk it waits [stallMs] once (a range that ended too soon). */
    class StallingDecoder(private val totalFrames: Long, private val stallMs: Long, private val chunk: Int = 960) : Decoder {
        override val sampleRate = 48000
        override val channels = 2
        override val durationFrames = totalFrames
        override val codec = "test"
        private var at = 0L
        private var stalled = false
        override fun seek(frame: Long) { at = frame }
        override fun read(): PcmChunk? {
            if (at >= totalFrames) return null
            if (at > 0 && !stalled) { stalled = true; Thread.sleep(stallMs) }
            val n = minOf(chunk.toLong(), totalFrames - at).toInt()
            val data = FloatArray(n * 2) { 0.25f * kotlin.math.sin(2 * Math.PI * 440 * (at + it / 2) / 48000).toFloat() }
            return PcmChunk(data, n, at).also { at += n }
        }
        override fun close() {}
    }

    /** After a new song or a seek, sound starts only once 200 ms are ready, so a slow second read doesn't stutter. */
    @Test fun aSlowStartDoesntStutter() {
        val engine = AudioEngine(NullOutput(paced = true)).apply { volume = 0f }
        try {
            engine.flush(1, 0.0)
            engine.decks[0].load(Track(1, StallingDecoder(48000, stallMs = 300)))
            engine.play()
            val until = System.currentTimeMillis() + 5_000
            while (engine.framesRendered < 24000 && System.currentTimeMillis() < until) Thread.sleep(10)
            assertTrue(engine.framesRendered >= 24000)
            assertEquals("underruns", 0, engine.underruns)
        } finally { engine.close() }
    }

    /**
     * Casting's silence (desktop/devices, review #6): with [AudioEngine.silent] nothing comes out, whatever the volume
     * says, and the volume itself is left alone. (A NullOutput: no sound device is opened.)
     */
    @Test fun silentForCastingSendsNothingOutAndKeepsTheVolume() {
        val out = NullOutput(paced = true)
        val engine = AudioEngine(out).apply { volume = 1f; silent = true }
        try {
            engine.flush(3, 0.0)
            engine.decks[0].load(Track(3, StallingDecoder(48000, stallMs = 0)))
            engine.play()
            val until = System.currentTimeMillis() + 5_000
            while (engine.framesRendered < 12000 && System.currentTimeMillis() < until) Thread.sleep(10)
            assertTrue(engine.framesRendered >= 12000)
            assertEquals(0f, out.peak, 0f)
            assertEquals(1f, engine.volume, 0f)
        } finally { engine.close() }
    }

    /** The position follows the frame the device is playing, not what was decoded or written. */
    @Test fun thePositionIsWhatTheDeviceIsPlaying() {
        val out = NullOutput(paced = true, bufferFrames = 4800)
        val engine = AudioEngine(out).apply { volume = 0f }
        try {
            engine.flush(7, 5_000_000.0)
            val d = StallingDecoder(10 * 48000L, stallMs = 0).apply { seek(5 * 48000L) }
            engine.decks[0].load(Track(7, d))
            engine.play()
            Thread.sleep(600)
            val p = engine.position()!!
            val played = out.framesPlayed()
            assertEquals(7L, p.first)
            // 5 s plus what the device has played since the sound began (within one block).
            val heard = p.second - 5_000_000.0
            assertEquals(played * 1e6 / 48000, heard, 10_500.0)
            assertTrue("written ahead of played", out.written > played)
        } finally { engine.close() }
    }

    /** A stage on the mix (the equalizer's place) changes what the taps hear, before the volume. */
    @Test fun aStageWorksOnTheMix() {
        val engine = AudioEngine(NullOutput(paced = false)).apply { volume = 0f }
        var peak = 0f
        try {
            engine.stages += SoundStage { d, n, _ -> for (i in 0 until n * 2) d[i] *= 0.5f }
            engine.taps += SoundTap { d, n, _ -> peak = maxOf(peak, Signal.peak(d, 0, n)) }
            engine.flush(1, 0.0)
            engine.decks[0].load(Track(1, StallingDecoder(24000, stallMs = 0)))
            engine.play()
            val until = System.currentTimeMillis() + 5_000
            while (engine.framesRendered < 24000 && System.currentTimeMillis() < until) Thread.sleep(10)
            assertEquals(0.125, peak.toDouble(), 0.005)
        } finally { engine.close() }
    }

    /**
     * Paused at some volume, the volume set to 0, Play: the first block used to ramp down from the old volume, so
     * 10 ms leaked out. (The only test that sets a volume above 0, into an output with no device behind it.)
     */
    @Test fun volumeZeroAfterAPauseIsSilentFromTheFirstSample() {
        val out = NullOutput(paced = true, keep = true)
        val engine = AudioEngine(out).apply { volume = 1f }
        try {
            engine.flush(1, 0.0)
            engine.decks[0].load(Track(1, StallingDecoder(48000 * 5L, stallMs = 0)))
            engine.play()
            val until = System.currentTimeMillis() + 5_000
            while (engine.framesRendered < 9600 && System.currentTimeMillis() < until) Thread.sleep(5)
            engine.pause()
            Thread.sleep(50)
            val from = synchronized(out.kept) { out.kept.size }
            engine.volume = 0f
            engine.play()
            val more = engine.framesRendered + 9600
            while (engine.framesRendered < more && System.currentTimeMillis() < until + 5_000) Thread.sleep(5)
            engine.pause()
            val after = synchronized(out.kept) { out.kept.toArray().copyOfRange(from, out.kept.size) }
            assertTrue(after.size >= 9600)
            assertEquals("peak after Play at volume 0", 0f, Signal.peak(after), 0f)
        } finally { engine.close() }
    }

    /** An output whose writes wait for [release]; played = what finished writing. */
    class GatedOutput : AudioOutput {
        override val rate = 48000
        override var isOpen = false
        val gate = java.util.concurrent.Semaphore(0)
        @Volatile var inWrite = false
        @Volatile private var done = 0L
        override val deviceName = "gated"
        override fun open() { isOpen = true }
        override fun write(data: FloatArray, frames: Int) { inWrite = true; gate.acquire(); done += frames; inWrite = false }
        override fun framesPlayed() = done
        override fun queuedFrames() = 0
        override fun flush() {}
        override fun pause() {}
        override fun resume() {}
        override fun close() { isOpen = false; gate.release(100) }
    }

    /** The last block is on its way to the device: everything isn't played yet (the end mustn't cut it). */
    @Test fun theLastBlockInFlightIsNotPlayedYet() {
        val out = GatedOutput()
        val engine = AudioEngine(out).apply { volume = 0f }
        try {
            engine.flush(1, 0.0)
            engine.decks[0].load(Track(1, StallingDecoder(480, stallMs = 0)))
            engine.play()
            val until = System.currentTimeMillis() + 5_000
            while (!out.inWrite && System.currentTimeMillis() < until) Thread.sleep(2)
            assertTrue(out.inWrite)
            assertTrue("the deck gave everything", engine.decks[0].drained)
            assertTrue("all played while the last block is still being written", !engine.allPlayed())
            out.gate.release()
            while (!engine.allPlayed() && System.currentTimeMillis() < until) Thread.sleep(2)
            assertTrue(engine.allPlayed())
        } finally { engine.close() }
    }

    /**
     * The render thread takes the last block off the deck and only then marks it in flight: [AudioEngine.allPlayed]
     * read in between said everything was played while the last block hadn't been written (the end cut it off). A
     * thread asking all the time (so it waits on the deck's lock while the block is taken) hits that gap.
     */
    @Test fun allPlayedNeverRunsAheadOfTheLastBlock() {
        val out = NullOutput(paced = false)
        val engine = AudioEngine(out).apply { volume = 0f }
        val frames = 12_000 // over the 200 ms gathered after a flush, so each round starts at once
        var early = 0
        try {
            engine.play()
            for (i in 1..300L) {
                val base = out.written
                engine.flush(i, 0.0)
                engine.decks[0].load(Track(i, StallingDecoder(frames.toLong(), stallMs = 0)))
                val until = System.currentTimeMillis() + 5_000
                while (!engine.allPlayed()) check(System.currentTimeMillis() < until) { "round $i never ended" }
                if (out.written - base < frames) early++
            }
            assertEquals("rounds that said all played before the last block was written", 0, early)
        } finally { engine.close() }
    }
}
