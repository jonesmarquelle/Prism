package com.prism.music.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/**
 * C38: the key detector reads a song in pieces but keeps the old whole-song math (Float spectra, Double arithmetic).
 * Each case is held to a verbatim copy of main's old detector ([ScanReference]): the chromagram within 1e-5 a note, the
 * same key, the confidence within 1e-4.
 */
class KeyParityTest {
    private val rate = 11_025

    private fun triad(root: Int, minor: Boolean = false) = listOf(root, root + if (minor) 3 else 4, root + 7)

    /** Chords of two seconds each, six rounds, at [cents] off A = 440, with a little noise. */
    private fun progression(chords: List<List<Int>>, cents: Double = 0.0, rounds: Int = 6, seed: Long = 7): FloatArray {
        val per = 2 * rate
        val out = FloatArray(per * chords.size * rounds)
        val rnd = java.util.Random(seed)
        for (r in 0 until rounds) for ((ci, chord) in chords.withIndex()) {
            val start = (r * chords.size + ci) * per
            val notes = chord + (chord.first() - 24)
            for (i in 0 until per) {
                val t = i.toDouble() / rate
                var s = 0.0
                for (m in notes) {
                    val f = 440.0 * 2.0.pow((m - 69 + cents / 100) / 12)
                    for (h in 1..6) if (f * h < rate / 2) s += sin(2 * PI * f * h * t) / h
                }
                val env = minOf(1.0, i / 200.0) * minOf(1.0, (per - i) / 200.0)
                out[start + i] = (0.08 * s * env + 0.02 * rnd.nextGaussian()).toFloat()
            }
        }
        return out
    }

    private fun dMajor(cents: Double) = progression(listOf(triad(62), triad(67), triad(69), triad(71, true), triad(67), triad(69), triad(62)), cents)
    private fun aMinor(cents: Double) = progression(listOf(triad(57, true), triad(62, true), triad(64), triad(57, true), triad(65), triad(62, true), triad(64)), cents)

    private fun streamChroma(pcm: FloatArray, piece: Int): DoubleArray? {
        val s = KeyDetector.Stream(rate)
        val buf = FloatArray(piece)
        var at = 0
        while (at < pcm.size) {
            val len = minOf(piece, pcm.size - at)
            System.arraycopy(pcm, at, buf, 0, len)
            s.add(buf, len)
            at += len
        }
        return s.finishChroma()
    }

    private fun check(name: String, pcm: FloatArray) {
        val ref = ScanReference.chroma(pcm, rate)
        val got = KeyDetector.chroma(pcm, rate)
        val viaStream = streamChroma(pcm, 1373)
        if (ref == null) {
            assertNull("$name: chroma", got); assertNull("$name: streamed chroma", viaStream)
            println("[C38] parity %-16s no chroma (both)".format(name))
            return
        }
        assertNotNull("$name: chroma", got); assertNotNull("$name: streamed chroma", viaStream)
        var worst = 0.0
        for (i in 0 until 12) {
            worst = maxOf(worst, abs(ref[i] - got!![i]), abs(ref[i] - viaStream!![i]))
        }
        val want = ScanReference.detect(pcm, rate)
        val key = KeyDetector.detect(pcm, rate)
        println("[C38] parity %-16s max chroma diff %.2e  key %s/%s  confidence %.6f/%.6f".format(
            name, worst, want?.name, key?.name, want?.confidence ?: 0f, key?.confidence ?: 0f))
        assertTrue("$name: chroma differs by $worst", worst < 1e-5)
        assertEquals("$name: key", want?.name, key?.name)
        assertEquals("$name: confidence", want?.confidence ?: 0f, key?.confidence ?: 0f, 1e-4f)
    }

    @Test fun tonesAndChordsAtOffTunings() {
        for (cents in listOf(0.0, 15.0, 25.0, -35.0)) {
            check("D major %+.0fc".format(cents), dMajor(cents))
            check("A minor %+.0fc".format(cents), aMinor(cents))
        }
    }

    @Test fun aSingleSteadyTone() {
        for (cents in listOf(0.0, 15.0, 25.0, -35.0)) {
            val f = 440.0 * 2.0.pow(cents / 1200)
            check("A tone %+.0fc".format(cents), FloatArray(rate * 30) { (0.3 * sin(2 * PI * f * it / rate)).toFloat() })
        }
    }

    @Test fun noiseAndSilence() {
        val rnd = java.util.Random(3)
        check("noise", FloatArray(rate * 40) { (0.3 * rnd.nextGaussian()).toFloat() })
        check("silence", FloatArray(rate * 20))
    }

    @Test fun aFadeOutAndAQuietIntro() {
        val pcm = dMajor(25.0)
        val fadeFrom = pcm.size - 12 * rate
        for (i in fadeFrom until pcm.size) pcm[i] *= (pcm.size - i).toFloat() / (pcm.size - fadeFrom)
        for (i in 0 until 6 * rate) pcm[i] *= 0.1f
        check("fade + quiet intro", pcm)
    }

    @Test fun tooShortIsNothing() {
        assertNull(KeyDetector.detect(FloatArray(rate * 2), rate))
        assertNull(streamChroma(FloatArray(rate * 2), 4096))
    }

    @Test fun pieceSizesDontChangeTheAnswer() {
        val pcm = aMinor(15.0)
        val a = streamChroma(pcm, 1)!!
        val b = streamChroma(pcm, 4096)!!
        val c = streamChroma(pcm, pcm.size)!!
        for (i in 0 until 12) { assertEquals(a[i], b[i], 0.0); assertEquals(a[i], c[i], 0.0) }
    }
}
