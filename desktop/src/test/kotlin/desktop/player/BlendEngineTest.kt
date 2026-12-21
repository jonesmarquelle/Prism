package desktop.player

import com.prism.music.data.prefs.CrossfadeCurve
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/**
 * The engine's blends (milestone 5, B18) on synthetic sound: the outgoing song is a steady level on the left only, the
 * incoming one on the right only, so each frame of the mix reads both gains directly (left = 0.5 × outgoing gain,
 * right = 0.5 × incoming gain). Volume 0 throughout: the taps hear the mix before the volume.
 */
class BlendEngineTest {
    /** A steady level on one side: [frames] frames at 48 kHz (a song of known length, every frame the same). */
    class SideDecoder(private val totalFrames: Long, private val left: Float, private val right: Float, private val chunk: Int = 960) : Decoder {
        override val sampleRate = 48000
        override val channels = 2
        override val durationFrames = totalFrames
        override val codec = "test"
        @Volatile private var at = 0L
        override fun seek(frame: Long) { at = frame.coerceIn(0, totalFrames) }
        override fun read(): PcmChunk? {
            if (at >= totalFrames) return null
            val n = minOf(chunk.toLong(), totalFrames - at).toInt()
            val data = FloatArray(n * 2) { if (it % 2 == 0) left else right }
            return PcmChunk(data, n, at).also { at += n }
        }
        override fun close() {}
    }

    /** Every frame the taps heard, and each block's song. */
    class Heard(private val engine: AudioEngine) : SoundTap {
        val pcm = FloatArrayBuilder()
        val keys = ArrayList<Pair<Int, Long>>()
        /** Each block's first frame and its content time (µs). */
        val times = ArrayList<Pair<Int, Double>>()
        override fun onSound(data: FloatArray, frames: Int, rate: Int) = synchronized(this) {
            keys += pcm.size / 2 to engine.blockKey
            times += pcm.size / 2 to engine.blockStartUs
            pcm.add(data, frames * 2)
        }
        fun frames() = synchronized(this) { pcm.size / 2 }
        fun samples() = synchronized(this) { pcm.toArray() }
    }

    class Events : EngineListener {
        val started = CopyOnWriteArrayList<Triple<Long, Long, Long>>()
        val ended = CopyOnWriteArrayList<Pair<Int, Long>>()
        val dropped = CopyOnWriteArrayList<Pair<Long, Long>>()
        override fun onBlendStarted(fromKey: Long, toKey: Long, toDeck: Int, lateFrames: Long) { started += Triple(fromKey, toKey, lateFrames) }
        override fun onBlendEnded(fromDeck: Int, fromKey: Long) { ended += fromDeck to fromKey }
        override fun onBlendDropped(fromKey: Long, toKey: Long) { dropped += fromKey to toKey }
    }

    private val engines = ArrayList<AudioEngine>()
    @After fun close() = engines.forEach { it.close() }

    private fun engine(output: AudioOutput = NullOutput()) = AudioEngine(output).apply { volume = 0f }.also { engines += it }

    private fun await(what: String, timeoutMs: Long = 20_000, cond: () -> Boolean) {
        val until = System.currentTimeMillis() + timeoutMs
        while (!cond()) {
            if (System.currentTimeMillis() > until) throw AssertionError("timed out waiting for: $what")
            Thread.sleep(5)
        }
    }

    private fun left(pcm: FloatArray, f: Int) = pcm[2 * f]
    private fun right(pcm: FloatArray, f: Int) = pcm[2 * f + 1]

    /**
     * The blend starts on the very frame the outgoing song reaches its moment (here 1.0001 s, mid-block: frame 48005), and
     * the two gains follow the curve from there over exactly its length; then only the incoming song is heard, and the
     * song heard (the timeline, the lead deck) is the incoming one from that frame.
     */
    @Test fun aBlendStartsOnItsFrameAndFollowsTheCurve() {
        for (curve in CrossfadeCurve.entries) {
            val e = engine()
            val ev = Events().also { e.listener = it }
            val heard = Heard(e).also { e.taps += it }
            e.flush(1, 0.0)
            e.decks[0].load(Track(1, SideDecoder(48000L * 4, 0.5f, 0f)))
            e.decks[1].load(Track(2, SideDecoder(48000L * 4, 0f, 0.5f)))
            val length = 24_000L
            e.armBlend(BlendPlan(1, 2, atUs = 1_000_100.0, lengthFrames = length, law = BlendLaws.curve(curve)))
            e.play()
            await("$curve: the blend is over") { ev.ended.isNotEmpty() }
            await("$curve: well after it") { heard.frames() > 48005 + length + 4800 }
            val pcm = heard.samples()
            val at = 48005
            for (f in listOf(0, 1000, at - 2, at - 1)) {
                assertEquals("$curve: frame $f is the outgoing song alone (left)", 0.5f, left(pcm, f), 1e-6f)
                assertEquals("$curve: frame $f is the outgoing song alone (right)", 0f, right(pcm, f), 1e-6f)
            }
            // Along the curve: the gains at each frame within the error of easing across a 10 ms block.
            var worst = 0f
            for (k in 0 until length.toInt() step 97) {
                val (gi, go) = curve.gains((k + 1).toFloat() / length)
                worst = maxOf(worst, abs(right(pcm, at + k) - 0.5f * gi), abs(left(pcm, at + k) - 0.5f * go))
            }
            println("$curve: worst gain error along the blend $worst")
            assertTrue("$curve follows its curve (worst $worst)", worst < if (curve == CrossfadeCurve.DJ_CUT) 0.03f else 0.005f)
            val end = at + length.toInt()
            for (f in end + 10 until end + 4800 step 50) {
                assertEquals("$curve: after the blend the incoming song alone (frame $f)", 0.5f, right(pcm, f), 1e-6f)
                assertEquals("$curve: after the blend the outgoing song is gone (frame $f)", 0f, left(pcm, f), 1e-6f)
            }
            assertEquals(1, e.lead)
            assertEquals(Triple(1L, 2L, 0L), ev.started.single())
            assertEquals(0 to 1L, ev.ended.single())
            // The song heard changes at the moment: the first block after it is the incoming song's.
            val firstIn = synchronized(heard) { heard.keys.first { it.second == 2L }.first }
            assertTrue("$curve: the incoming song is the one heard from frame $firstIn", firstIn in at - 480..at + 480)
            e.close()
        }
    }

    /**
     * The incoming song isn't ready at the moment: the blend starts once it is, that much shorter, and ends where it would
     * have ([BlendPlan]); the listener hears how late.
     */
    @Test fun aLateBlendIsShorterAndEndsOnTime() {
        val e = engine(NullOutput(paced = true, speed = 4.0))
        val ev = Events().also { e.listener = it }
        val heard = Heard(e).also { e.taps += it }
        e.flush(1, 0.0)
        e.decks[0].load(Track(1, SideDecoder(48000L * 8, 0.5f, 0f)))
        val length = 96_000L
        e.armBlend(BlendPlan(1, 2, atUs = 500_000.0, lengthFrames = length, law = BlendLaws.curve(CrossfadeCurve.LINEAR)))
        e.play()
        await("past the moment") { heard.frames() > 48000 }
        e.decks[1].load(Track(2, SideDecoder(48000L * 8, 0f, 0.5f)))
        await("the blend is over") { ev.ended.isNotEmpty() }
        await("a little after") { heard.frames() > 24000 + length + 9600 }
        val late = ev.started.single().third
        assertTrue("it started late ($late frames)", late > 24000)
        val pcm = heard.samples()
        val planEnd = 24000 + length.toInt()
        // Where the outgoing song is gone: within a block of the planned end.
        val gone = (0 until pcm.size / 2).first { f -> f > 24000 + late && left(pcm, f) == 0f }
        assertEquals("it ends where it would have", planEnd.toDouble(), gone.toDouble(), 480.0)
        // And it took the shorter way: half-way through what was left, the gains are about even (linear).
        val mid = (24000 + late + planEnd) / 2
        assertEquals(0.25f, right(pcm, mid.toInt()), 0.01f)
    }

    /** With less than its least worth hearing left by the time the incoming song is ready, the blend is dropped. */
    @Test fun aBlendTooLateIsDropped() {
        val e = engine(NullOutput(paced = true, speed = 4.0))
        val ev = Events().also { e.listener = it }
        val heard = Heard(e).also { e.taps += it }
        e.flush(1, 0.0)
        e.decks[0].load(Track(1, SideDecoder(48000L * 4, 0.5f, 0f)))
        e.armBlend(BlendPlan(1, 2, atUs = 200_000.0, lengthFrames = 48_000, law = BlendLaws.curve(CrossfadeCurve.LINEAR), minFrames = 36_000))
        e.play()
        await("past most of it") { heard.frames() > 9600 + 20_000 }
        e.decks[1].load(Track(2, SideDecoder(48000L * 4, 0f, 0.5f)))
        await("dropped") { ev.dropped.isNotEmpty() }
        await("the song plays on") { heard.frames() > 96_000 }
        val pcm = heard.samples()
        assertTrue("the incoming song was never heard", (0 until pcm.size / 2).all { right(pcm, it) == 0f })
        assertEquals(0, e.lead)
        assertTrue(ev.started.isEmpty())
    }

    /** The outgoing song ends before its blend does: the incoming one comes up the rest of the way over [AudioEngine.RUSH_MS]. */
    @Test fun theIncomingSongComesUpWhenTheOutgoingOneEndsEarly() {
        val e = engine()
        val ev = Events().also { e.listener = it }
        val heard = Heard(e).also { e.taps += it }
        e.flush(1, 0.0)
        // 1.5 s of song; the blend from 1 s for 2 s would outlast it.
        e.decks[0].load(Track(1, SideDecoder(72_000, 0.5f, 0f)))
        e.decks[1].load(Track(2, SideDecoder(48000L * 6, 0f, 0.5f)))
        e.armBlend(BlendPlan(1, 2, atUs = 1_000_000.0, lengthFrames = 96_000, law = BlendLaws.curve(CrossfadeCurve.LINEAR)))
        e.play()
        await("the blend is over") { ev.ended.isNotEmpty() }
        await("a little after") { heard.frames() > 72_000 + 33_600 + 4800 }
        val pcm = heard.samples()
        val full = (72_000 until pcm.size / 2).first { right(pcm, it) >= 0.4999f }
        println("the incoming song was full ${(full - 72_000) * 1000 / 48000} ms after the outgoing one ended")
        assertTrue("full within the rush (at frame $full)", full <= 72_000 + 33_600 + 480)
        // It went straight up from where it was (no jump back): monotonic.
        for (f in 48_000 until full - 1) assertTrue("never down at $f", right(pcm, f + 1) >= right(pcm, f) - 1e-6f)
    }

    /**
     * The song heard starts afresh mid-blend (a skip, a seek: a flush): the blend ends there. What the outgoing song had
     * queued went with the flush, so letting it go over the new sound would bring it back as a burst: from the new place
     * on only the song heard, at full, and the player is told the outgoing deck can be emptied.
     */
    @Test fun aFlushMidBlendEndsIt() {
        val e = engine(NullOutput(paced = true, speed = 4.0))
        val ev = Events().also { e.listener = it }
        val heard = Heard(e).also { e.taps += it }
        e.flush(1, 0.0)
        e.decks[0].load(Track(1, SideDecoder(48000L * 10, 0.5f, 0f)))
        e.decks[1].load(Track(2, SideDecoder(48000L * 10, 0f, 0.5f)))
        e.armBlend(BlendPlan(1, 2, atUs = 200_000.0, lengthFrames = 48000L * 6, law = BlendLaws.curve(CrossfadeCurve.LINEAR)))
        e.play()
        await("blending") { ev.started.isNotEmpty() && heard.frames() > 9600 + 48000 }
        val before = heard.frames()
        e.decks[1].seek(48000L * 4)
        e.flush(2, 4_000_000.0)
        assertEquals("ended at the flush", listOf(0 to 1L), ev.ended.toList())
        assertEquals(null, e.blendNow)
        await("after") { heard.frames() > before + 48000 }
        val pcm = heard.samples()
        // From the first frame of the incoming song's new place (4 s in): it alone, at full. The render thread goes on
        // adding blocks, so the check stops where the copy taken above ends.
        val restart = synchronized(heard) { heard.times.first { it.first >= before && it.second >= 3_999_000.0 }.first }
        assertTrue("the copy reaches past the restart", pcm.size / 2 > restart)
        for (f in restart until pcm.size / 2) {
            assertEquals("the outgoing song not heard again (frame ${f - restart})", 0f, left(pcm, f), 0f)
            assertEquals("the song heard at full", 0.5f, right(pcm, f), 1e-6f)
        }
    }

    /** "Blend when I skip"'s law: the song left held full for its first 35 %, the chosen one matched to its level at first. */
    @Test fun theSkipLawHoldsTheSongLeftAndMatchesLevels() {
        val law = BlendLaws.Skip(CrossfadeCurve.EQUAL_POWER)
        val (i0, o0) = law.gains(0f, -20f, -10f)
        assertEquals(0f, i0, 1e-6f)
        assertEquals(1f, o0, 1e-6f)
        val (_, o35) = law.gains(0.35f, -20f, -10f)
        assertEquals("held full for its first 35 %", 1f, o35, 1e-6f)
        // A chosen song 10 dB louder comes in turned down to the level of the one it leaves, rising to its own by the end.
        val law2 = BlendLaws.Skip(CrossfadeCurve.LINEAR)
        val (i50, _) = law2.gains(0.5f, -20f, -10f)
        val match = Math.pow(10.0, -10 / 20.0).toFloat()
        assertEquals(0.5f * (match + (1 - match) * 0.5f), i50, 1e-4f)
        val (i100, o100) = law2.gains(1f, -20f, -10f)
        assertEquals(1f, i100, 1e-4f)
        assertEquals(0f, o100, 1e-6f)
    }

    /** Without a blend, nothing changed: deck A alone, bit for bit (the engine before B18). */
    @Test fun withoutABlendOnlyTheLeadDeckIsHeard() {
        val e = engine()
        val heard = Heard(e).also { e.taps += it }
        e.flush(1, 0.0)
        e.decks[0].load(Track(1, SideDecoder(48000, 0.5f, 0.25f)))
        // Something on deck B that isn't armed is never mixed.
        e.decks[1].load(Track(2, SideDecoder(48000, 0.1f, 0.1f)))
        e.play()
        await("all of it") { heard.frames() >= 48000 }
        val pcm = heard.samples()
        for (f in 0 until 48000 step 7) {
            assertEquals(0.5f, left(pcm, f), 0f)
            assertEquals(0.25f, right(pcm, f), 0f)
        }
    }
}
