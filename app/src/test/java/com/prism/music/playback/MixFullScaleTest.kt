package com.prism.music.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.data.prefs.EqSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.random.Random

/**
 * #610 / #581 (1.8.8.1): the crossfade faults reported on 1.8.8, as pure decisions.
 *
 * - "Audible clipping during the blend": Android adds the two players' sound together with no limiter, so a move's two
 *   volumes (with what the ending song's player really puts out) must stay within full scale together. The listening
 *   round's renders (MixListeningRender) had a limiter at -1 dBFS over both and songs at -14 LUFS, so what was judged there
 *   never clipped; on a phone, with loud songs (-9 LUFS, peaks at full scale) and no normalizing, a bass swap's 0.9 + 1.0
 *   did.
 * - The ending song sounding different, or out of step, at the cross with the equalizer on but flat (both reports): the
 *   second player had an audio session of its own, which other apps' and the phone maker's effects (they follow the main
 *   session, which Prism announces) never touch.
 * - The play button's spinner at the hand-over: the main player loads the next song while the second one carries the sound.
 */
class MixFullScaleTest {
    private val withEffects = listOf(Move.BASS_SWAP, Move.FILTER_OUT)

    /** Fails on the old code: a bass swap reached 1.9, a filter 2.0 (both songs held near full together). */
    @Test
    fun aMovesTwoVolumesNeverPassFullScaleTogether() {
        for (move in withEffects) for (pivot in listOf(0.3f, 0.5f, 0.7f)) for (i in 0..1000) {
            val p = i / 1000f
            val (incoming, outgoing) = MixMoves.fullScale(move, p, pivot, CrossfadeCurve.EQUAL_POWER)
            assertTrue("$move at $p (pivot $pivot): $incoming + $outgoing", incoming + outgoing <= 1.0001f)
        }
    }

    @Test
    fun aMoveKeepsItsShapeOnlyLower() {
        for (move in withEffects) for (i in 0..100) {
            val p = i / 100f
            val (a, b) = MixMoves.gains(move, p, 0.5f)
            val (x, y) = MixMoves.fullScale(move, p, 0.5f)
            // Never louder than the move's own law, and the two in the same balance.
            assertTrue(x <= a + 1e-5f && y <= b + 1e-5f)
            if (a + b > 1e-3f) assertEquals("$move at $p", a / (a + b), x / (x + y), 1e-3f)
        }
        // Each end as it was: the ending song alone, then the next song alone.
        for (move in Move.entries) {
            assertEquals(0f to 1f, MixMoves.fullScale(move, 0f).let { (a, b) -> (if (a < 1e-6f) 0f else a) to b })
            assertEquals(1f, MixMoves.fullScale(move, 1f).first, 1e-4f)
        }
    }

    /** The listener's own curve (a blend) and the DJ cut are as they were: only the moves that hold both songs up change. */
    @Test
    fun aBlendAndACutAreTheCurvesAsBefore() {
        for (curve in CrossfadeCurve.entries) for (i in 0..20) {
            val p = i / 20f
            assertEquals(MixMoves.gains(Move.BLEND, p, 0.5f, curve), MixMoves.fullScale(Move.BLEND, p, 0.5f, curve))
            assertEquals(MixMoves.gains(Move.CUT, p, 0.5f, curve), MixMoves.fullScale(Move.CUT, p, 0.5f, curve))
        }
    }

    /**
     * The echo: the ending song's player keeps its volume up while its caught beat dies away, and the next song is there at
     * once. With loud songs (full-scale noise here), the echo through [TransitionFx] as the engine arms it, plus the next
     * song, at the volumes the engine sets, stay within full scale. Fails on the old code: 1 + 1 over the first repeats.
     */
    @Test
    fun anEchoAndTheNextSongStayWithinFullScaleTogether() {
        val beat = 500.0
        val start = 180_000L
        val place = MovePlace(Move.ECHO_OUT, start, 500, (MixMoves.ECHO_BEATS * beat).toLong(), 1f, beat, start)
        val (out, _) = MixMoves.scripts(place)
        val from = start - 3_000
        val rate = 48_000
        val fx = TransitionFx().also { it.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT)); it.flush(); it.arm(out, from) }
        val frames = ((place.lengthMs + 3_000) * rate / 1000).toInt()
        val r = Random(610)
        val sound = FloatArray(frames * 2) { (if (r.nextBoolean()) 1f else -1f) * (0.7f + 0.3f * r.nextFloat()) }
        val heard = FloatArray(frames * 2)
        val buf = ByteBuffer.allocateDirect(4096 * 2 * 4).order(ByteOrder.nativeOrder())
        var at = 0; var w = 0
        while (at < sound.size) {
            val n = minOf(4096 * 2, sound.size - at)
            buf.clear(); for (i in 0 until n) buf.putFloat(sound[at + i]); buf.flip()
            fx.queueInput(buf)
            val o = fx.output.order(ByteOrder.nativeOrder())
            while (o.remaining() >= 4 && w < heard.size) heard[w++] = o.float
            at += n
        }
        var worst = 0f
        val window = rate / 100
        var f = ((start - from) * rate / 1000).toInt()
        while (f + window < frames) {
            var peak = 0f
            for (k in f * 2 until (f + window) * 2) peak = maxOf(peak, abs(heard[k]))
            val ms = from + f * 1000L / rate
            val p = ((ms - start).toFloat() / place.lengthMs).coerceIn(0f, 1f)
            val (incoming, outgoing) = MixMoves.fullScale(Move.ECHO_OUT, p, place.pivot)
            // The next song at full scale, the ending song's player as it sounds.
            worst = maxOf(worst, incoming * 1f + outgoing * peak)
            f += window
        }
        assertTrue("the two together reached $worst", worst <= 1.0001f)
    }

    /**
     * Both reports had the equalizer on and flat: the second player got a session of its own all the same. With nothing of
     * Prism's on the main session, it shares that one, as with the equalizer off. Fails on the old code.
     */
    @Test
    fun theSecondPlayerHasItsOwnSessionOnlyWhenPrismsEffectsAreInUse() {
        assertFalse(AudioEffects.tailOwnSession(EqSettings(enabled = false)))
        assertFalse("on but flat", AudioEffects.tailOwnSession(EqSettings(enabled = true)))
        assertFalse("off with bands set", AudioEffects.tailOwnSession(EqSettings(enabled = false, bands = List(10) { 3f })))
        assertTrue(AudioEffects.tailOwnSession(EqSettings(enabled = true, bands = List(10) { if (it == 0) 4f else 0f })))
        assertTrue(AudioEffects.tailOwnSession(EqSettings(enabled = true, preampDb = -2f)))
        assertTrue(AudioEffects.tailOwnSession(EqSettings(enabled = true, bassBoost = 300)))
        assertTrue(AudioEffects.tailOwnSession(EqSettings(enabled = true, loudnessGainMb = 200)))
    }

    /** The hand-over: the main player loads the next song while the second player plays the ending one. Fails on the old code. */
    @Test
    fun whileTheSecondPlayerCarriesTheSoundThePlayButtonShowsPlaying() {
        assertEquals(true to false, shownPlayState(Player.STATE_BUFFERING, isPlaying = false, playWhenReady = true, carried = true))
        // Otherwise as the player says.
        assertEquals(false to true, shownPlayState(Player.STATE_BUFFERING, isPlaying = false, playWhenReady = true, carried = false))
        assertEquals(true to false, shownPlayState(Player.STATE_READY, isPlaying = true, playWhenReady = true, carried = false))
        // Paused at the hand-over: paused, not playing.
        assertEquals(false to false, shownPlayState(Player.STATE_BUFFERING, isPlaying = false, playWhenReady = false, carried = true))
    }
}
