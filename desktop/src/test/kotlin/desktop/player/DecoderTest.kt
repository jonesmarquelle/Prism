package desktop.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The decoders, checked by their samples: right sound at the claimed time, exact seeks, exact lengths, right scale. */
class DecoderTest {
    private val chirps: List<Pair<String, () -> File>> = listOf(
        "webm/opus" to TestMedia::chirpWebm,
        "m4a plain" to TestMedia::chirpPlain,
        "m4a faststart" to TestMedia::chirpFaststart,
        "m4a fragmented + edit list" to TestMedia::chirpFragEdited,
        "m4a DASH + edit list" to TestMedia::chirpDashEdited,
    )

    /**
     * FFmpeg writes no edit list into fragmented files, so nothing says how much priming there is: it plays, as Android's
     * Media3 plays it, and the sound is exactly AAC's 1024 frames late. Everything else about them is right.
     */
    @Test fun fragmentedWithoutAnEditListPlaysItsPrimingAsTheFileSays() {
        for (f in listOf(TestMedia.chirpFrag(), TestMedia.chirpDash())) {
            TestMedia.open(f).use { d ->
                val (pcm, _) = TestMedia.decodeAll(d)
                val probe = ChirpProbe(d.sampleRate).apply { feed(pcm, pcm.size / 2, 0.0) }
                val late = 1024.0 / 44100
                val off = probe.errors.drop(1) // the first window holds the priming's own ramp
                assertTrue("${f.name}: ${off.min()}..${off.max()} s late, want $late", off.all { kotlin.math.abs(it - late) < 0.002 })
                assertEquals(TestMedia.CHIRP_SECONDS.toDouble(), d.durationUs / 1e6, 0.03)
            }
        }
    }

    @Test fun everyShapeDecodesTheRightSoundAtTheClaimedTime() {
        for ((name, file) in chirps) {
            val d = TestMedia.open(file())
            val (pcm, first) = TestMedia.decodeAll(d)
            val probe = ChirpProbe(d.sampleRate).apply { feed(pcm, pcm.size / 2, first.toDouble() / d.sampleRate) }
            println("$name: ${d.codec} ${d.sampleRate} Hz, ${pcm.size / 2} frames from $first, duration ${d.durationUs} us, content error ${"%.4f".format(probe.maxError())} s")
            assertEquals("$name starts at its first frame", 0L, first)
            assertTrue("$name: the sound is ${probe.maxError()} s from the claimed time", probe.maxError() < 0.004)
            d.close()
        }
    }

    /** The spike's DASH file said 0; a fragmented file without sidx or mehd did too. */
    @Test fun everyShapeKnowsItsLength() {
        for ((name, file) in chirps) {
            TestMedia.open(file()).use { d ->
                val s = d.durationUs / 1e6
                assertEquals("$name's length", TestMedia.CHIRP_SECONDS.toDouble(), s, 0.03)
            }
        }
    }

    @Test fun aSeekLandsOnTheExactFrame() {
        for ((name, file) in chirps) {
            TestMedia.open(file()).use { d ->
                for (sec in listOf(7.3, 0.5, 15.02, 2.0)) {
                    val target = (sec * d.sampleRate).toLong()
                    d.seek(target)
                    val c = d.read()!!
                    assertEquals("$name: seek to $sec s starts at", target, c.startFrame)
                    // Two seconds after it: the sound is the sound of that moment.
                    val b = FloatArrayBuilder().apply { add(c.data, c.frames * 2) }
                    while (b.size < 2 * 2 * d.sampleRate) { val n = d.read() ?: break; b.add(n.data, n.frames * 2) }
                    val probe = ChirpProbe(d.sampleRate).apply { feed(b.toArray(), b.size / 2, sec) }
                    assertTrue("$name: after a seek to $sec s the sound is ${probe.maxError()} s off", probe.maxError() < 0.004)
                }
            }
        }
    }

    /**
     * Gapless needs each song to be exactly its real length: the encoder's priming (Opus pre-skip, AAC's edit list) cut
     * at the start and its padding (DiscardPadding / the edit's length) at the end.
     */
    @Test fun aSongIsExactlyItsRealLength() {
        for ((codec, rate) in listOf("opus" to 48000, "aac" to 44100)) {
            for (seconds in listOf(2.0, 1.5)) {
                val f = TestMedia.sine("len_${codec}_$seconds", rate, 0.0, seconds, codec)
                TestMedia.open(f).use { d ->
                    val (pcm, first) = TestMedia.decodeAll(d)
                    val frames = pcm.size / 2
                    println("$codec $seconds s: $frames frames (want ${(seconds * d.sampleRate).toLong()}), duration ${d.durationFrames}")
                    assertEquals(0L, first)
                    assertEquals("$codec $seconds s, frames", (seconds * d.sampleRate).toLong(), frames.toLong())
                    // What it says before playing: AAC's edit list is exact; WebM's Info duration is FFmpeg's rounding
                    // (2.008 s for 2 s), so only the end padding (DiscardPadding) makes it exact.
                    assertEquals("$codec $seconds s, the length it says", seconds * d.sampleRate, d.durationFrames.toDouble(), if (codec == "aac") 0.0 else 0.01 * d.sampleRate)
                    // The first and last frames are the tone, not silence or a ramp of padding.
                    val err = Signal.maxSineError(pcm, d.sampleRate, 440.0, 0.0, 200, frames - 200)
                    assertTrue("$codec: the tone is off by $err", err < 0.03)
                }
            }
        }
    }

    /**
     * JAAD's floats are always on the 16-bit scale. The spike guessed the scale from the first frame: with a quiet intro
     * (a first frame of near-silence: no sample above 2.0 in 16-bit units) it took them as -1..1 already and played everything 32768 times too loud.
     */
    @Test fun aacScaleIsRightWithAQuietIntro() {
        TestMedia.open(TestMedia.quietIntroM4a()).use { d ->
            val (pcm, _) = TestMedia.decodeAll(d)
            val r = d.sampleRate
            val quiet = Signal.rms(pcm, (0.6 * r).toInt(), (0.95 * r).toInt())
            val loud = Signal.peak(pcm, (1.2 * r).toInt(), (2.8 * r).toInt())
            println("quiet intro: rms ${"%.6f".format(quiet)} (want ~0.000707), loud peak $loud (want ~0.5)")
            assertEquals(0.001 / Math.sqrt(2.0), quiet, 0.0003)
            assertEquals(0.5, loud.toDouble(), 0.05)
        }
    }
}
