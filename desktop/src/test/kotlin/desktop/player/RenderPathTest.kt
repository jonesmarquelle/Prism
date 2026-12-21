package desktop.player

import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.playback.FxParam
import com.prism.music.playback.FxRamp
import com.prism.music.playback.FxScript
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.sin

/**
 * The render thread under a blend with Automix's effects on both decks: nothing made block after block (no work for the
 * garbage collector in the middle of the sound), and the effects run with no lock held, so a deck's decode thread never
 * waits on them. Sing's step on a song's own sound runs on the deck's decode thread, outside its lock, also for the last
 * of a song and a next song set late. Speed eases in place. Every test that plays is silent.
 */
class RenderPathTest {
    private val engines = ArrayList<AudioEngine>()
    private val decks = ArrayList<Deck>()
    @After fun close() { engines.forEach { it.close() }; decks.forEach { it.close() } }

    private fun await(what: String, timeoutMs: Long = 30_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(5)
        }
    }

    private val heavy = FxScript(listOf(
        FxRamp(FxParam.HIGH_PASS_HZ, 0.0, 60_000.0, 900f), FxRamp(FxParam.LOW_PASS_HZ, 0.0, 60_000.0, 1_200f),
        FxRamp(FxParam.BASS_DB, 0.0, 60_000.0, -24f), FxRamp(FxParam.DRY, 0.0, 60_000.0, 0.4f),
        FxRamp(FxParam.ECHO_SEND, 0.0, 10.0, 0.5f), FxRamp(FxParam.ECHO_FEEDBACK, 0.0, 10.0, 0.6f),
    ), echoMs = 500.0)

    private fun blending(onDeckWork: ((AudioEngine, Int) -> Unit)? = null): AudioEngine {
        val e = AudioEngine(NullOutput(paced = true, speed = 8.0)).apply { volume = 0f }.also { engines += it }
        assertEquals("silent", 0f, e.volume)
        onDeckWork?.let { f -> e.onDeckWork = { d -> f(e, d) } }
        e.flush(1, 0.0)
        e.decks[0].load(Track(1, BlendEngineTest.SideDecoder(48_000L * 120, 0.5f, 0.2f)))
        e.decks[1].load(Track(2, BlendEngineTest.SideDecoder(48_000L * 120, 0.2f, 0.5f)))
        assertTrue(e.armBlend(BlendPlan(1, 2, atUs = 500_000.0, lengthFrames = 48_000L * 100, law = BlendLaws.curve(CrossfadeCurve.EQUAL_POWER))))
        e.deckFx[0].arm(heavy); e.deckFx[1].arm(heavy)
        e.play()
        return e
    }

    @Test fun aBlendWithEffectsMakesNothingBlockAfterBlock() {
        val e = blending()
        await("blending") { e.blendNow != null }
        // Warmed up (the code compiled, the lists grown to their size), then measured.
        await("warm") { e.framesRendered > 48_000L * 6 }
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = e.renderThreadId
        val b0 = mx.getThreadAllocatedBytes(id); val f0 = e.framesRendered
        await("500 more blocks") { e.framesRendered - f0 >= 480L * 500 }
        val b1 = mx.getThreadAllocatedBytes(id); val f1 = e.framesRendered
        val blocks = (f1 - f0) / 480
        val perBlock = (b1 - b0).toDouble() / blocks
        println("render thread during a blend with effects on both decks: ${b1 - b0} bytes over $blocks blocks (%.1f a block)".format(perBlock))
        assertTrue("still blending", e.blendNow != null)
        // A lock that has to wait for a decode thread may queue a node now and then; nothing per block.
        assertTrue("nothing made block after block (%.1f bytes a block)".format(perBlock), perBlock < 16.0)
    }

    @Test fun theEffectsRunWithNoLockHeld() {
        val calls = AtomicInteger()
        val held = AtomicInteger()
        val e = blending { en, _ ->
            calls.incrementAndGet()
            if (en.lockHeldHere || en.decks[0].lockHeldHere || en.decks[1].lockHeldHere) held.incrementAndGet()
        }
        await("blending a while") { e.blendNow != null && e.framesRendered > 48_000L * 2 }
        // A slow effect doesn't hold up a deck: its decode thread keeps filling it meanwhile.
        val slowDone = CountDownLatch(1)
        val readyDuring = AtomicInteger(-1)
        e.onDeckWork = { d ->
            if (d == 1 && slowDone.count > 0L) {
                val t = Thread { readyDuring.set(e.decks[1].readyFrames) }.apply { start() }
                t.join(1_000)
                slowDone.countDown()
            }
        }
        assertTrue(slowDone.await(10, TimeUnit.SECONDS))
        println("effects ran ${calls.get()} times, with a lock held ${held.get()}; a deck read from another thread meanwhile: ${readyDuring.get()} frames")
        assertTrue(calls.get() > 100)
        assertEquals("never with the engine's or a deck's lock held", 0, held.get())
        assertTrue("the deck answered while the effects ran", readyDuring.get() >= 0)
    }

    /** A decoder at [rate] of [frames] frames, a steady level. */
    class RateDecoder(override val sampleRate: Int, private val frames: Long, private val level: Float) : Decoder {
        override val channels = 2
        override val durationFrames = frames
        override val codec = "test"
        private var at = 0L
        override fun seek(frame: Long) { at = frame.coerceIn(0, frames) }
        override fun read(): PcmChunk? {
            if (at >= frames) return null
            val n = minOf(1_000L, frames - at).toInt()
            return PcmChunk(FloatArray(n * 2) { level }, n, at).also { at += n }
        }
        override fun close() {}
    }

    /**
     * Sing's step ([SongStage]) sees every piece on the deck's own decode thread with the deck's lock free: the
     * resampler's last sound at a song's end, and at a next song set late at another rate ([Deck.setNext] after the end).
     */
    @Test fun aSongStepRunsOnTheDecodeThreadOutsideTheLock() {
        val deck = Deck("S").also { decks += it }
        val calls = Collections.synchronizedList(ArrayList<String>())
        val wrong = Collections.synchronizedList(ArrayList<String>())
        deck.songStage = SongStage { _, frames, key, _ ->
            val t = Thread.currentThread().name
            calls += "$key:$frames"
            if (t != "prism-deck-S" || deck.lockHeldHere) wrong += "$key on $t, lock held ${deck.lockHeldHere}"
        }
        val ended = CountDownLatch(1)
        deck.listener = object : DeckListener { override fun onDecodedToEnd(deck: Deck, key: Long) { if (key == 1L) ended.countDown() } }
        // A song at 44.1 kHz; the next one, set only after it ended, at 48 kHz (so the first one's resampler is flushed).
        deck.load(Track(1, RateDecoder(44_100, 44_100, 0.3f)))
        assertTrue(ended.await(10, TimeUnit.SECONDS))
        deck.setNext(Track(2, RateDecoder(48_000, 24_000, 0.6f)))
        val out = FloatArray(48_000 * 2 * 2)
        var got = 0
        val until = System.currentTimeMillis() + 10_000
        while (!deck.drained && System.currentTimeMillis() < until) {
            val n = deck.pull(out, got, minOf(4_800, out.size / 2 - got)) { _, _, _, _ -> }
            if (n == 0) Thread.sleep(5) else got += n
        }
        println("song step: ${calls.size} pieces, ${got} frames out")
        assertEquals("never off its thread or under the lock: $wrong", 0, wrong.size)
        assertEquals("both songs whole: 1 s and 0.5 s at 48 kHz", 72_000.0, got.toDouble(), 64.0)
        assertTrue("the second song came through the step too", calls.any { it.startsWith("2:") })

        // The same with the next song set in time: taken at the first one's end, its resampler's last sound staged too.
        val deck2 = Deck("S").also { decks += it }
        deck2.songStage = SongStage { _, _, _, _ ->
            val t = Thread.currentThread().name
            if (t != "prism-deck-S" || deck2.lockHeldHere) wrong += "on $t, lock held ${deck2.lockHeldHere}"
        }
        calls.clear()
        deck2.load(Track(3, RateDecoder(44_100, 44_100, 0.3f)))
        deck2.setNext(Track(4, RateDecoder(48_000, 24_000, 0.6f)))
        var got2 = 0
        val until2 = System.currentTimeMillis() + 10_000
        while (!deck2.drained && System.currentTimeMillis() < until2) {
            val n = deck2.pull(out, 0, 4_800) { _, _, _, _ -> }
            if (n == 0) Thread.sleep(5) else got2 += n
        }
        assertEquals("never off its thread or under the lock: $wrong", 0, wrong.size)
        assertEquals("both songs whole", 72_000.0, got2.toDouble(), 64.0)
    }

    /**
     * Speed eases in place ([Deck.glideSpeed], a beat-matched song back to its own tempo): nothing buffered is dropped
     * (the sound out is as long as the song at the speeds it went through), and the song's time runs on without a jump.
     */
    @Test fun speedEasesWithoutDroppingSound() {
        val sp = SpeedPitch(48_000, 1.06, 0)
        val tone = FloatArray(4_800 * 2) { (0.4 * sin(2 * PI * 330 * (it / 2) / 48_000.0)).toFloat() }
        var outFrames = 0L
        var lastEnd = Double.NaN
        var worstJumpUs = 0.0
        val sink: (TimedPiece) -> Unit = { p ->
            if (!lastEnd.isNaN()) worstJumpUs = maxOf(worstJumpUs, kotlin.math.abs(p.startUs - lastEnd))
            lastEnd = p.startUs + p.frames * p.usPerFrame
            outFrames += p.frames
        }
        var inFrames = 0L
        // 2 s at 1.06×, then eased to 1× over 4 s, then 4 s at 1×.
        repeat(20) { sp.process(tone, 4_800, 1, inFrames * 1e6 / 48_000, sink); inFrames += 4_800 }
        sp.glideTo(1.0, 48_000L * 4)
        repeat(80) { sp.process(tone, 4_800, 1, inFrames * 1e6 / 48_000, sink); inFrames += 4_800 }
        sp.finish(sink)
        // At 1.06× for 2 s, an average of 1.03× for 4 s, then 1×.
        val expect = 96_000 / 1.06 + 192_000 / 1.03 + 192_000
        println("glide: $outFrames frames out for $inFrames in (about ${expect.toLong()} expected), worst jump in song time %.0f µs".format(worstJumpUs))
        assertEquals("nothing dropped", expect, outFrames.toDouble(), 2_400.0)
        assertTrue("the song's time runs on ($worstJumpUs µs)", worstJumpUs < 5_000.0)
        assertEquals(1.0, sp.speed, 0.0)
    }
}
