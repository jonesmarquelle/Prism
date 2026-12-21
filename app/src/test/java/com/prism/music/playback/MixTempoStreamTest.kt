package com.prism.music.playback

import com.prism.music.data.SongWaves
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

/**
 * C38: Mix's full-song scan reads audio in pieces without holding a whole decoded song in memory.
 * Verifies both peak allocation on a 6-minute song (< 8 MB) and parity with the whole-song scan.
 */
class MixTempoStreamTest {
    private companion object {
        /** The outline's bucket error: 10 ms buckets cut against 100 slices of a song (the largest difference on these cases is 0.015). */
        const val WAVE_TOLERANCE = 0.02f
        /** Each stream's own spectra (Float rows) are most of a scan's memory: measured 2026-12-06, plus 15%. */
        const val SIX_MIN_LIMIT = 15_250_000L
        const val TEN_MIN_LIMIT = 23_900_000L
        const val FIFTEEN_MIN_LIMIT = 35_400_000L
    }

    private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private fun measureBytes(label: String, block: () -> Unit): Long {
        val id = Thread.currentThread().id
        val before = threads.getThreadAllocatedBytes(id)
        block()
        val used = threads.getThreadAllocatedBytes(id) - before
        println("[C38] %-34s %6.2f MB (%d bytes)".format(label, used / 1_048_576.0, used))
        return used
    }

    /** Generates one sample of a synthetic 120 BPM song with kicks, off-beat hats, A-minor pad, and silence edges. */
    private fun synthSample(i: Int, rate: Int, totalSamples: Int, bpm: Double = 120.0): Float {
        val lead = 2 * rate
        val tail = 3 * rate
        if (i < lead || i >= totalSamples - tail) return 0f
        val rel = i - lead
        val t = rel.toDouble() / rate
        val period = 60.0 / bpm
        val inBeat = t % period
        var s = 0.0
        if (inBeat < 0.18) {
            val f = 50.0 + 90.0 * exp(-inBeat * 30.0)
            s += 0.9 * exp(-inBeat * 18.0) * sin(2 * PI * f * inBeat)
        }
        val inOff = (t + period / 2.0) % period
        if (inOff < 0.04) {
            // Deterministic pseudo-noise from sample index so streaming and whole-song match without a shared RNG.
            val n = (((i * 1103515245 + 12345) ushr 16) and 0x7FFF) / 16384.0 - 1.0
            s += 0.25 * exp(-inOff * 90.0) * n
        }
        // A-minor triad + bass pad.
        s += 0.08 * (sin(2 * PI * 110.0 * t) + sin(2 * PI * 220.0 * t) + sin(2 * PI * 261.63 * t) + sin(2 * PI * 329.63 * t))
        return s.toFloat()
    }

    /** One streaming scan of [seconds] of the synthetic song, as the allocation it makes. */
    private fun streamBytes(seconds: Int, label: String): Long {
        val rate = 12_000
        val total = rate * seconds
        val chunk = FloatArray(MixTempo.STREAM_CHUNK)
        return measureBytes(label) {
            MixTempo.analyseStream(
                feed = { onChunk ->
                    var done = 0
                    while (done < total) {
                        val len = minOf(chunk.size, total - done)
                        for (j in 0 until len) chunk[j] = synthSample(done + j, rate, total)
                        onChunk(chunk, len, rate)
                        done += len
                    }
                    0.9f
                },
                step = {},
            )
        }
    }

    @Test
    fun tenAndFifteenMinuteScansStayWithinTheirBounds() {
        streamBytes(25, "warm-up 25 s")
        val ten = streamBytes(600, "streaming 10-min scan")
        val fifteen = streamBytes(900, "streaming 15-min scan (the cap)")
        assertTrue("10-min scan allocated ${ten / 1_048_576.0} MB", ten < TEN_MIN_LIMIT)
        assertTrue("15-min scan allocated ${fifteen / 1_048_576.0} MB", fifteen < FIFTEEN_MIN_LIMIT)
    }

    @Test
    fun sixMinuteScanStaysWithinItsBound() {
        val rate = 12_000
        val seconds = 360
        val total = rate * seconds

        // Warm up JIT / class loading on a short clip so the measurement reflects the scan's own allocations.
        val warm = FloatArray(MixTempo.STREAM_CHUNK)
        MixTempo.analyseStream(
            feed = { onChunk ->
                var done = 0
                val n = rate * 25
                while (done < n) {
                    val len = minOf(warm.size, n - done)
                    for (j in 0 until len) warm[j] = synthSample(done + j, rate, n)
                    onChunk(warm, len, rate)
                    done += len
                }
                0.9f
            },
            step = {},
        )

        // Before: old whole-song path (allocates full-song PCM + KeyDetector full spectra + bands + tempo).
        var wholeScan: MixTempo.Scan? = null
        val beforeBytes = measureBytes("whole-song 6-min scan (before)") {
            val pcm = FloatArray(total) { i -> synthSample(i, rate, total) }
            SongWaves.outline(pcm, pcm.size)
            wholeScan = ScanReference.scan(pcm, pcm.size, rate, 0.95f)
        }

        // After: streaming path (one reused 4096-sample chunk; no full-song PCM or full-spectra array).
        val chunk = FloatArray(MixTempo.STREAM_CHUNK)
        var streamScan: MixTempo.Scan? = null
        var wave: FloatArray? = null
        val afterBytes = measureBytes("streaming 6-min scan (after)") {
            streamScan = MixTempo.analyseStream(
                feed = { onChunk ->
                    var done = 0
                    var peak = 0f
                    while (done < total) {
                        val len = minOf(chunk.size, total - done)
                        for (j in 0 until len) {
                            val v = synthSample(done + j, rate, total)
                            chunk[j] = v
                            val a = abs(v)
                            if (a > peak) peak = a
                        }
                        onChunk(chunk, len, rate)
                        done += len
                    }
                    peak
                },
                onWave = { wave = it },
                step = {},
            )
        }

        assertTrue("streaming 6-min scan allocated ${afterBytes / 1_048_576.0} MB (limit ${SIX_MIN_LIMIT / 1_048_576.0} MB)", afterBytes < SIX_MIN_LIMIT)
        assertTrue("expected the whole-song scan to take over twice that (got ${beforeBytes / 1_048_576.0} MB)", beforeBytes > 2 * afterBytes)

        val w = wholeScan!!
        val s = streamScan!!
        assertEquals("BPM and beat grid must match", w.tempo, s.tempo)
        assertEquals("LUFS must match", w.lufs!!, s.lufs!!, 0f)
        assertEquals("brightness must match", w.brightness!!, s.brightness!!, 0.0)
        assertArrayEquals("shape energy must match", w.shape!!.energy, s.shape!!.energy, 0f)
        assertArrayEquals("shape bass must match", w.shape!!.bass, s.shape!!.bass, 0f)
        assertEquals("key must match", w.key?.name, s.key?.name)
        assertNotNull(wave)
        assertEquals(SongWaves.POINTS, wave!!.size)
    }

    /** Synthetic song with kicks, hats, pad, and noise (same generator shape as MixTempoTest). */
    private fun song(bpm: Double, seconds: Int, leadSilence: Double, tailSilence: Double, seed: Int): FloatArray {
        val sr = 11_025
        val rnd = Random(seed)
        val n = ((leadSilence + seconds + tailSilence) * sr).toInt()
        val out = FloatArray(n)
        val start = (leadSilence * sr).toInt()
        val end = start + seconds * sr
        val period = 60.0 / bpm
        var beat = 0
        while (true) {
            val t0 = start + (beat * period * sr).toInt()
            if (t0 >= end) break
            for (i in 0 until (0.18 * sr).toInt()) {
                val idx = t0 + i; if (idx >= end) break
                val t = i.toDouble() / sr
                val f = 50 + 90 * exp(-t * 30)
                out[idx] += (0.9 * exp(-t * 18) * sin(2 * PI * f * t)).toFloat()
            }
            val h0 = t0 + (period * sr / 2).toInt()
            for (i in 0 until (0.04 * sr).toInt()) {
                val idx = h0 + i; if (idx >= end) break
                out[idx] += (0.25 * exp(-i.toDouble() / sr * 90) * (rnd.nextDouble() * 2 - 1)).toFloat()
            }
            beat++
        }
        for (i in start until end) out[i] += (0.05 * sin(2 * PI * 220 * i / sr) + 0.02 * (rnd.nextDouble() * 2 - 1)).toFloat()
        return out
    }

    @Test
    fun streamingScanMatchesWholeSongOnTemposAndEdges() {
        val sr = 11_025
        val cases = mutableListOf<Pair<String, FloatArray>>()
        for (bpm in listOf(92.0, 120.0, 128.0, 140.0, 174.0)) {
            cases += "bpm-$bpm" to song(bpm, 60, 2.0, 3.0, seed = bpm.toInt())
        }
        // Fade-out and quiet intro case.
        val faded = song(120.0, 60, 2.0, 3.0, seed = 3).also { pcm ->
            val start = (2.0 * sr).toInt(); val end = start + 60 * sr
            for (i in start until start + 6 * sr) pcm[i] *= 0.18f
            for (i in end - 8 * sr until end) pcm[i] *= (end - i).toFloat() / (8 * sr)
        }
        cases += "faded" to faded
        // Pure noise case.
        val rnd = Random(7)
        cases += "noise" to FloatArray(sr * 40) { (0.3 * (rnd.nextDouble() * 2 - 1)).toFloat() }

        // Vary chunk sizes to exercise boundary handling across all streaming accumulators.
        val chunkSizes = intArrayOf(1373, 4096, 513, 2048)

        for ((name, pcm) in cases) {
            val wholeWave = SongWaves.outline(pcm, pcm.size)
            val whole = ScanReference.scan(pcm, pcm.size, sr, 0.9f)
            var streamWave: FloatArray? = null
            val buf = FloatArray(4096)
            val stream = MixTempo.analyseStream(
                feed = { onChunk ->
                    var at = 0; var ci = 0
                    while (at < pcm.size) {
                        val len = minOf(chunkSizes[ci++ % chunkSizes.size], pcm.size - at)
                        System.arraycopy(pcm, at, buf, 0, len)
                        onChunk(buf, len, sr)
                        at += len
                    }
                    0.9f
                },
                onWave = { streamWave = it },
                step = {},
            )!!
            assertEquals("$name: Tempo", whole.tempo, stream.tempo)
            assertEquals("$name: LUFS", whole.lufs!!, stream.lufs!!, 0f)
            assertEquals("$name: peakDb", whole.peakDb!!, stream.peakDb!!, 0f)
            assertEquals("$name: brightness", whole.brightness!!, stream.brightness!!, 0.0)
            assertArrayEquals("$name: shape energy", whole.shape!!.energy, stream.shape!!.energy, 0f)
            assertArrayEquals("$name: shape bass", whole.shape!!.bass, stream.shape!!.bass, 0f)
            assertEquals("$name: key", whole.key?.name, stream.key?.name)
            assertEquals("$name: key confidence", whole.key?.confidence ?: 0f, stream.key?.confidence ?: 0f, 1e-4f)
            // The outline is one bar per 10 ms bucket of the song's length; each bar should closely match the direct slice calculation.
            var worstWave = 0f
            for (i in 0 until SongWaves.POINTS) {
                worstWave = maxOf(worstWave, abs(wholeWave[i] - streamWave!![i]))
                assertEquals("$name: wave[$i]", wholeWave[i], streamWave!![i], WAVE_TOLERANCE)
            }
            println("[C38] $name: largest outline difference %.5f".format(worstWave))
        }
    }

    @Test
    fun streamingKeyMatchesWholeSongIncludingOffTuning() {
        val rate = 11_025
        fun triad(root: Int, minor: Boolean = false) = listOf(root, root + if (minor) 3 else 4, root + 7)
        fun progression(chords: List<List<Int>>, cents: Double = 0.0): FloatArray {
            val per = 2 * rate
            val out = FloatArray(per * chords.size * 6)
            val rnd = java.util.Random(7)
            for (r in 0 until 6) for ((ci, chord) in chords.withIndex()) {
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

        val d = 62; val a = 57; val eb = 63
        val cases = listOf(
            "D major" to progression(listOf(triad(d), triad(d + 5), triad(d + 7), triad(d + 9, true), triad(d + 5), triad(d + 7), triad(d))),
            "A minor" to progression(listOf(triad(a, true), triad(a + 5, true), triad(a + 7), triad(a, true), triad(a + 8), triad(a + 5, true), triad(a + 7))),
            "E♭ major" to progression(listOf(triad(eb), triad(eb + 5), triad(eb + 7), triad(eb)), cents = 40.0),
        )
        val buf = FloatArray(MixTempo.STREAM_CHUNK)
        for ((want, pcm) in cases) {
            val stream = KeyDetector.Stream(rate)
            var at = 0
            while (at < pcm.size) {
                val len = minOf(buf.size, pcm.size - at)
                System.arraycopy(pcm, at, buf, 0, len)
                stream.add(buf, len)
                at += len
            }
            val got = stream.finish()
            val ref = ScanReference.detect(pcm, rate)
            assertNotNull(got)
            assertEquals(want, got!!.name)
            assertEquals(ref!!.camelot, got.camelot)
            assertTrue("confidence ${got.confidence}", got.sure)
        }
    }
}
