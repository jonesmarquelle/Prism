package desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin

/**
 * The sound stages the Playback and Sound settings add to a deck (speed and pitch, skip silence) and volume leveling's
 * meter and numbers, on generated tones: checked by their samples, never by ear.
 */
class SoundStagesTest {
    private val rate = 48000

    /** [seconds] of a [freq] Hz sine at [amp] on both sides, from [t0] s into it (interleaved stereo). */
    private fun sine(seconds: Double, freq: Double = 440.0, amp: Double = 0.5, t0: Double = 0.0): FloatArray {
        val n = (seconds * rate).toInt()
        return FloatArray(n * 2) { i -> (amp * sin(2 * PI * freq * ((i / 2) / rate.toDouble() + t0))).toFloat() }
    }

    private fun silence(seconds: Double) = FloatArray((seconds * rate).toInt() * 2)

    /** Feeds [pcm] in decoder-sized chunks; returns every piece that came out, after the end. */
    private fun runSpeed(sp: SpeedPitch, pcm: FloatArray, key: Long = 1, startUs: Double = 0.0, chunk: Int = 960): List<TimedPiece> {
        val out = ArrayList<TimedPiece>()
        var f = 0
        val frames = pcm.size / 2
        while (f < frames) {
            val n = minOf(chunk, frames - f)
            sp.process(pcm.copyOfRange(f * 2, (f + n) * 2), n, key, startUs + f * 1e6 / rate) { out += it }
            f += n
        }
        sp.finish { out += it }
        return out
    }

    private fun joined(pieces: List<TimedPiece>): FloatArray {
        val b = FloatArrayBuilder()
        pieces.forEach { b.add(it.data, it.frames * 2) }
        return b.toArray()
    }

    /** The left side's frequency over frames [from] until [to], by zero crossings. */
    private fun frequency(pcm: FloatArray, from: Int, to: Int): Double {
        var crossings = 0
        var first = -1.0; var last = 0.0
        for (i in from + 1 until to) {
            val a = pcm[2 * (i - 1)]; val b = pcm[2 * i]
            if ((a < 0f) != (b < 0f)) {
                val at = i - 1 + a / (a - b).toDouble()
                if (first < 0) first = at
                last = at; crossings++
            }
        }
        return (crossings - 1) / 2.0 / ((last - first) / rate)
    }

    // ------------------------------------------------------------ speed and pitch

    @Test fun oneAndAHalfTimesIsAThirdShorterAtTheSamePitch() {
        val out = joined(runSpeed(SpeedPitch(rate, 1.5, 0), sine(6.0)))
        val frames = out.size / 2
        println("1.5x of 6 s: $frames frames (want 192000)")
        assertEquals("6 s at 1.5x lasts 4 s", 192000.0, frames.toDouble(), 2.0)
        val f = frequency(out, 24000, 168000)
        println("  pitch $f Hz (want 440)")
        assertEquals("the pitch stays", 440.0, f, 1.0)
    }

    @Test fun twelveSemitonesUpIsAnOctaveAtTheSameLength() {
        val out = joined(runSpeed(SpeedPitch(rate, 1.0, 12), sine(4.0)))
        assertEquals("the length stays", 192000.0, (out.size / 2).toDouble(), 2.0)
        assertEquals("an octave up", 880.0, frequency(out, 24000, 168000), 1.5)
    }

    @Test fun speedAndPitchTogether() {
        // 1.25x and three semitones down: 440 Hz → 370 Hz, 4 s → 3.2 s.
        val out = joined(runSpeed(SpeedPitch(rate, 1.25, -3), sine(4.0)))
        assertEquals(153600.0, (out.size / 2).toDouble(), 2.0)
        val want = 440.0 * 2.0.pow(-3 / 12.0)
        assertEquals("three semitones down (within a cent and a half)", want, frequency(out, 24000, 130000), want * 0.001)
    }

    /** A steady tone stays steady: no clicks at the joins, no dips in its level. */
    @Test fun aStretchedToneHasNoClicksOrDips() {
        for (speed in listOf(0.75, 1.5, 2.0)) {
            val out = joined(runSpeed(SpeedPitch(rate, speed, 0), sine(4.0)))
            val frames = out.size / 2
            var step = 0f
            for (i in 4800 until frames - 4800) step = maxOf(step, abs(out[2 * i] - out[2 * (i - 1)]))
            val win = 960
            val levels = (4800 until frames - 4800 - win step win).map { Signal.rms(out, it, it + win) }
            val spread = 20 * log10(levels.max() / levels.min())
            println("${speed}x: biggest step $step (a 440 Hz sine's own is 0.029), level spread %.2f dB".format(spread))
            assertTrue("${speed}x: a click (step $step)", step < 0.04f)
            assertTrue("${speed}x: the level dips (%.2f dB)".format(spread), spread < 1.0)
        }
    }

    /** Every frame knows its song and moment: a gapless join of two songs stays exact in time. */
    @Test fun theTimeAndTheSongFollowTheSpeed() {
        val sp = SpeedPitch(rate, 1.5, 0)
        val out = ArrayList<TimedPiece>()
        val a = sine(2.0); val b = sine(2.0, t0 = 2.0)
        for (f in 0 until 96000 step 960) sp.process(a.copyOfRange(f * 2, (f + 960) * 2), 960, 1, f * 1e6 / rate) { out += it }
        for (f in 0 until 96000 step 960) sp.process(b.copyOfRange(f * 2, (f + 960) * 2), 960, 2, f * 1e6 / rate) { out += it }
        sp.finish { out += it }
        var at = 0
        var switchAt = -1
        for (p in out) {
            if (p.key == 2L && switchAt < 0) { switchAt = at; assertEquals("the second song starts at its start", 0.0, p.startUs, 40.0) }
            val wantUs = (if (p.key == 1L) at else at - switchAt) * 1.5e6 / rate
            assertEquals("piece at $at", wantUs, p.startUs, 40.0)
            assertEquals(1.5e6 / rate, p.usPerFrame, 1e-9)
            at += p.frames
        }
        assertEquals("the second song is heard from 2 s / 1.5", 64000.0, switchAt.toDouble(), 2.0)
    }

    /** Light enough: a four-minute song through speed and pitch, as a share of one core (the Opus path is 3–11 %). */
    @Test fun speedAndPitchAreLight() {
        val seconds = 240.0
        val n = (seconds * rate).toInt()
        val rnd = java.util.Random(1)
        // Something like music: chords that change, a beat of noise.
        val pcm = FloatArray(n * 2) { i ->
            val t = (i / 2) / rate.toDouble()
            val root = 110.0 * 2.0.pow(((t / 2).toInt() % 5) / 12.0)
            (0.2 * sin(2 * PI * root * t) + 0.15 * sin(2 * PI * root * 1.5 * t) + 0.1 * sin(2 * PI * root * 2.0 * t) +
                (if ((t * 2) % 1.0 < 0.05) 0.2 * (rnd.nextDouble() - 0.5) else 0.0)).toFloat()
        }
        val bean = ManagementFactory.getThreadMXBean()
        val report = StringBuilder()
        for ((speed, semis) in listOf(1.25 to 0, 1.0 to 2, 0.8 to -2)) {
            runSpeed(SpeedPitch(rate, speed, semis), pcm.copyOf(rate * 20)) // warm up the JIT
            val t0 = bean.currentThreadCpuTime
            val out = runSpeed(SpeedPitch(rate, speed, semis), pcm)
            val cpu = (bean.currentThreadCpuTime - t0) / 1e9
            val share = cpu / (seconds / speed) * 100
            val line = "speed $speed, pitch $semis: %.2f s of CPU for %.0f s of sound = %.2f %% of one core".format(cpu, seconds / speed, share)
            println(line); report.appendLine(line)
            assertTrue(out.isNotEmpty())
            assertTrue("too heavy: $line", share < 8.0)
        }
        File("build/reports").mkdirs()
        File("build/reports/speed-pitch-cpu.txt").writeText(report.toString())
    }

    // ------------------------------------------------------------ skip silence

    private fun runTrim(trim: SilenceTrim, pcm: FloatArray, key: Long = 1, startUs: Double = 0.0): List<TimedPiece> {
        val out = ArrayList<TimedPiece>()
        val frames = pcm.size / 2
        var f = 0
        while (f < frames) {
            val n = minOf(960, frames - f)
            trim.process(pcm.copyOfRange(f * 2, (f + n) * 2), n, key, startUs + f * 1e6 / rate) { out += it }
            f += n
        }
        trim.finish { out += it }
        return out
    }

    private fun trimFor(kind: SilenceTrim.Kind, lengthUs: Long) = SilenceTrim(rate).apply { kindOf = { kind }; lengthUsOf = { lengthUs } }

    @Test fun aSongLosesTheSilenceAtItsStartAndEndOnly() {
        // 1 s silence, 1 s tone, half a second's pause, 1 s tone, 1.5 s silence.
        val pcm = silence(1.0) + sine(1.0) + silence(0.5) + sine(1.0, t0 = 1.5) + silence(1.5)
        val trim = trimFor(SilenceTrim.Kind.SONG, 5_000_000)
        val out = runTrim(trim, pcm)
        val frames = out.sumOf { it.frames }
        assertEquals("the tones and the pause inside the song stay", 2.5 * rate, frames.toDouble(), 1.0)
        assertEquals("its sound starts at 1 s of the song", 1_000_000.0, out.first().startUs, 21.0)
        assertEquals((1.0 + 1.5) * rate, trim.skippedFrames.toDouble(), 1.0)
        // The pause inside is still there, at its own time.
        val pause = out.first { it.startUs >= 1_999_000 }
        assertEquals(2_000_000.0, pause.startUs, 21.0)
    }

    @Test fun aLongQuietIntroIsPlayedWhole() {
        val pcm = silence(11.0) + sine(1.0)
        val out = runTrim(trimFor(SilenceTrim.Kind.SONG, 12_000_000), pcm)
        assertEquals("over ten seconds of quiet is an intro", 12.0 * rate, out.sumOf { it.frames }.toDouble(), 1.0)
    }

    @Test fun aSongJoinedPartWayInIsLeftAsItIs() {
        val pcm = silence(0.5) + sine(1.0)
        val out = runTrim(trimFor(SilenceTrim.Kind.SONG, 30_000_000), pcm, startUs = 10_000_000.0)
        assertEquals("after a seek nothing is left out", 1.5 * rate, out.sumOf { it.frames }.toDouble(), 1.0)
    }

    @Test fun anEpisodesLongPauseIsShortened() {
        val pcm = sine(1.0, amp = 0.3) + silence(2.0) + sine(1.0, amp = 0.3, t0 = 3.0) + silence(0.05) + sine(0.5, amp = 0.3, t0 = 4.05)
        val out = runTrim(trimFor(SilenceTrim.Kind.EPISODE, 0), pcm)
        // The 2 s pause keeps a fifth of itself; the 50 ms one stays whole. (The tones' first and last few samples are
        // under the pause level too and join it: a few frames.)
        assertEquals((1.0 + 0.4 + 1.0 + 0.05 + 0.5) * rate, out.sumOf { it.frames }.toDouble(), 8.0)
        // What's kept of it: its first and last fifth-of-a-second, each at its own time (within the few edge frames);
        // the speech after it at 3 s.
        assertTrue(out.any { abs(it.startUs - 1_000_000.0) < 200 })
        assertTrue(out.any { abs(it.startUs - 2_800_000.0) < 200 })
        assertTrue("the speech after it is at its own time", out.any { abs(it.startUs - 3_000_000.0) < 200 })
    }

    @Test fun skipSilenceFollowsBothSwitches() {
        assertEquals(SilenceTrim.Kind.SONG, SilenceTrim.kind(isEpisode = false, songs = true, episodes = false))
        assertEquals("songs only leaves episodes alone", SilenceTrim.Kind.NONE, SilenceTrim.kind(isEpisode = true, songs = true, episodes = false))
        assertEquals(SilenceTrim.Kind.EPISODE, SilenceTrim.kind(isEpisode = true, songs = false, episodes = true))
        assertEquals(SilenceTrim.Kind.NONE, SilenceTrim.kind(isEpisode = false, songs = false, episodes = true))
    }

    // ------------------------------------------------------------ volume leveling

    @Test fun theMeterReadsLufs() {
        // A 997 Hz sine at 0.5 on both sides is -6.02 LUFS (the K-weighting is 0 dB there by design).
        val m = LoudnessMeter(rate).apply { val p = sine(10.0, freq = 997.0); feed(p, p.size / 2) }.result()!!
        println("997 Hz at 0.5: ${m.lufs} LUFS, peak ${m.peakDb} dBFS")
        assertEquals(-6.02, m.lufs.toDouble(), 0.1)
        assertEquals(-6.02, m.peakDb!!.toDouble(), 0.02)
        // 20 dB quieter reads 20 dB lower; silence reads nothing.
        val q = LoudnessMeter(rate).apply { val p = sine(10.0, freq = 997.0, amp = 0.05); feed(p, p.size / 2) }.result()!!
        assertEquals(-26.02, q.lufs.toDouble(), 0.1)
        assertNull(LoudnessMeter(rate).apply { val p = silence(5.0); feed(p, p.size / 2) }.result())
    }

    @Test fun theGainIsThePhones() {
        // Loud songs come down; quiet ones go up only as far as their peaks allow; YouTube's figure only turns down.
        assertEquals(-6f, Leveling.gainFor(-14f, -8f), 1e-4f)
        assertEquals(6f, Leveling.gainFor(-14f, -20f, peakDb = -3f), 1e-4f)
        assertEquals("8 dB wanted, the peak's room is -1 - (-2) + 6", 7f, Leveling.gainFor(-14f, -22f, peakDb = -2f), 1e-4f)
        assertEquals(-3f, Leveling.gainForYouTube(-14f, 3f), 1e-4f)
        assertEquals("YouTube's figure never lifts", 0f, Leveling.gainForYouTube(-14f, -5f), 1e-4f)
        assertEquals("another target", -2f, Leveling.gainFor(-10f, -8f), 1e-4f)
        assertEquals("off", 0f, Leveling.gainDb(false, -14f, Measured(-8f, -1f), null, null), 0f)
        assertEquals("measured over YouTube's", -6f, Leveling.gainDb(true, -14f, Measured(-8f, null), 3f, null), 1e-4f)
        assertEquals(-3f, Leveling.gainDb(true, -14f, null, 3f, null), 1e-4f)
        // Albums as they are: the loudest measured song sets every song's gain.
        val album = Leveling.album(listOf(Measured(-12f, -3f), Measured(-8f, -1f), null))!!
        assertEquals(-8f, album.lufs, 0f)
        assertNull("a peak unknown while a song isn't measured", album.peakDb)
        assertEquals(-6f, Leveling.gainDb(true, -14f, Measured(-12f, -3f), null, album), 1e-4f)
        assertEquals(10f.pow(-6f / 20f), Leveling.linear(-6f), 1e-6f)
    }

    @Test fun measuredSongsAreKept() {
        val f = File.createTempFile("loudness", ".properties").apply { delete(); deleteOnExit() }
        LoudnessStore(f).apply { putMeasured("abc", Measured(-9.5f, -0.4f)); putYouTube("xyz", 2.5f); putMeasured("n", Measured(-20f, null)) }
        val again = LoudnessStore(f)
        assertEquals(Measured(-9.5f, -0.4f), again.measured("abc"))
        assertEquals(Measured(-20f, null), again.measured("n"))
        assertEquals(2.5f, again.youtube("xyz"))
        assertNotNull(again)
    }
}
