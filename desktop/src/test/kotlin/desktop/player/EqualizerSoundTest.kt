package desktop.player

import com.prism.music.data.prefs.EqSettings
import com.prism.music.playback.EqPresets
import com.prism.music.playback.EqProfile
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * The equalizer, headphone correction and Prism Spatial on the desktop's mix (desktop.player.SoundEffects), on generated
 * tones and noise: checked by their samples, never by ear (nothing here plays out loud).
 */
class EqualizerSoundTest {
    private val rate = 48000
    private val block = 480

    private fun sine(seconds: Double, freq: Double, amp: Double = 0.1): FloatArray {
        val n = (seconds * rate).toInt()
        return FloatArray(n * 2) { i -> (amp * sin(2 * PI * freq * (i / 2) / rate)).toFloat() }
    }

    /** White noise, the same on both sides ([stereo] false) or apart. */
    private fun noise(seconds: Double, amp: Double, stereo: Boolean = true, seed: Int = 7): FloatArray {
        val r = Random(seed)
        val n = (seconds * rate).toInt()
        val out = FloatArray(n * 2)
        for (i in 0 until n) {
            val l = ((r.nextDouble() * 2 - 1) * amp).toFloat()
            out[2 * i] = l
            out[2 * i + 1] = if (stereo) ((r.nextDouble() * 2 - 1) * amp).toFloat() else l
        }
        return out
    }

    /** Runs [pcm] through [stage] a block at a time, as the engine does; [before] is called before each block (its index). */
    private fun run(stage: SoundStage, pcm: FloatArray, before: (Int) -> Unit = {}): FloatArray {
        val out = pcm.copyOf()
        val frames = out.size / 2
        var f = 0; var b = 0
        val buf = FloatArray(block * 2)
        while (f < frames) {
            val n = minOf(block, frames - f)
            before(b++)
            System.arraycopy(out, f * 2, buf, 0, n * 2)
            stage.process(buf, n, rate)
            System.arraycopy(buf, 0, out, f * 2, n * 2)
            f += n
        }
        return out
    }

    private fun rms(pcm: FloatArray, from: Int = rate / 2, to: Int = pcm.size / 2, side: Int = 0): Double {
        var s = 0.0
        for (i in from until to) { val v = pcm[2 * i + side].toDouble(); s += v * v }
        return sqrt(s / (to - from))
    }

    private fun db(a: Double, b: Double) = 20 * log10(a / b)

    private fun eqWith(vararg bands: Pair<Int, Float>, preamp: Float = 0f, bass: Int = 0, loudness: Int = 0) =
        EqSettings(enabled = true, preset = "Custom", bands = List(10) { i -> bands.firstOrNull { it.first == i }?.second ?: 0f }, preampDb = preamp, bassBoost = bass, loudnessGainMb = loudness)

    /** The level change [eq] makes at [freq] Hz on a quiet tone (under the limiter), in dB. */
    private fun gainAt(eq: EqSettings, freq: Double): Double {
        val stage = EqualizerStage(rate).apply { set(eq) }
        val dry = sine(1.5, freq)
        return db(rms(run(stage, dry)), rms(dry))
    }

    // ------------------------------------------------------------ the 10 bands

    @Test fun sixDbAtOneKilohertzRaisesOneKilohertzBySixAndLeavesTheRest() {
        val eq = eqWith(5 to 6f)
        val at1k = gainAt(eq, 1000.0); val at100 = gainAt(eq, 100.0); val at10k = gainAt(eq, 10000.0)
        println("+6 dB at 1 kHz: 1 kHz %+.2f dB, 100 Hz %+.2f dB, 10 kHz %+.2f dB".format(at1k, at100, at10k))
        assertEquals("1 kHz up by 6 dB", 6.0, at1k, 0.3)
        assertEquals("100 Hz left alone", 0.0, at100, 0.3)
        assertEquals("10 kHz left alone", 0.0, at10k, 0.3)
    }

    @Test fun theCurvePassesThroughEveryBandsValue() {
        val curves = EqPresets.presets.values + listOf(List(10) { if (it % 2 == 0) 12f else -12f }, List(10) { 12f }, List(10) { -12f })
        for (bands in curves) {
            val eq = EqSettings(enabled = true, bands = bands)
            for (i in 0 until 10) {
                val at = EqCurve.responseDb(eq, EqPresets.frequencies[i].toDouble(), rate)
                assertEquals("$bands at ${EqPresets.labels[i]}", bands[i].toDouble(), at, 0.05)
            }
        }
        // And the sound itself, a preset at three of its bands.
        val rock = EqSettings(enabled = true, preset = "Rock", bands = EqPresets.presets.getValue("Rock"))
        for (i in listOf(1, 5, 8)) assertEquals("Rock at ${EqPresets.labels[i]}", EqPresets.presets.getValue("Rock")[i].toDouble(), gainAt(rock, EqPresets.frequencies[i].toDouble()), 0.3)
    }

    @Test fun flatOrOffIsBitIdentical() {
        val dry = noise(2.0, 0.5)
        val flatOn = EqSettings(enabled = true, bands = List(10) { 0f })
        val offWithBands = eqWith(0 to 12f, 5 to -6f, preamp = 3f).copy(enabled = false)
        for (eq in listOf(EqSettings(), flatOn, offWithBands)) {
            val wet = run(EqualizerStage(rate).apply { set(eq) }, dry)
            assertArrayEquals("$eq passes the sound through untouched", dry, wet, 0f)
        }
        // The whole chain with everything off (correction none, spatial off): untouched as well.
        assertArrayEquals(dry, run(SoundEffects(rate).apply { setEq(flatOn) }, dry), 0f)
        // Turned off after being on: once the fade and the limiter's release are over, untouched again.
        val stage = EqualizerStage(rate)
        val back = run(stage, dry) { b -> stage.set(if (b < 20) eqWith(5 to 6f) else flatOn) }
        val from = 30 * block
        for (i in from * 2 until dry.size) assertEquals(dry[i], back[i], 1e-6f)
    }

    @Test fun allBandsAtTheTopNeverClip() {
        // Everything at its top: about 33 dB more on noise that already peaks at 0.9. The phone's 10:1 limiter can't
        // hold that at -1 dBFS (on the phone it then clips at full scale); here the soft ceiling keeps it under.
        val loudest = EqSettings(enabled = true, bands = List(10) { 12f }, preampDb = 6f, bassBoost = 1000, loudnessGainMb = 1500)
        val dry = noise(3.0, 0.9)
        val wet = run(EqualizerStage(rate).apply { set(loudest) }, dry)
        val peak = wet.maxOf { abs(it) }
        println("all bands +12, preamp +6, bass and loudness at full, on noise peaking at 0.9: peak %.4f".format(peak))
        assertTrue("never at full scale ($peak)", peak < 1f)
        // A loud everyday setting (all bands +6) on the same noise, peaks at +5 dBFS before the limiter: 10:1 brings them
        // to about -0.4 dBFS, and the soft ceiling shapes the few the 1 ms attack lets past (1.6 % of samples here).
        val everyday = run(EqualizerStage(rate).apply { set(EqSettings(enabled = true, bands = List(10) { 6f })) }, dry)
        fun share(level: Float) = everyday.count { abs(it) > level }.toDouble() / everyday.size * 100
        println("all bands +6 on the same noise: peak %.4f; %.3f %% of samples over 0.95, %.3f %% over 0.98".format(everyday.maxOf { abs(it) }, share(0.95f), share(0.98f)))
        assertTrue("never at full scale", everyday.maxOf { abs(it) } < 1f)
        assertTrue("the limiter holds it near -1 dBFS (${share(0.98f)} % over 0.98)", share(0.98f) < 3.0)
    }

    @Test fun preampBassBoostAndLoudnessDoWhatTheySay() {
        assertEquals("preamp -6 dB", -6.0, gainAt(eqWith(preamp = -6f), 1000.0), 0.1)
        assertEquals("loudness 300 mB is +3 dB", 3.0, gainAt(eqWith(loudness = 300), 1000.0), 0.1)
        val bassAt90 = gainAt(eqWith(bass = 1000), 90.0)
        val bassAt2k = gainAt(eqWith(bass = 1000), 2000.0)
        println("bass boost 100 %%: 90 Hz %+.2f dB, 2 kHz %+.2f dB".format(bassAt90, bassAt2k))
        assertEquals("bass boost at full: Android's +15 dB at 90 Hz", 15.0, bassAt90, 0.3)
        assertEquals("and the mids left alone", 0.0, bassAt2k, 0.5)
    }

    /** The largest jump from one sample to the next on the left side, frames [from] until [to]. */
    private fun biggestStep(pcm: FloatArray, from: Int = 1, to: Int = pcm.size / 2): Float {
        var worst = 0f
        for (i in maxOf(1, from) until to) worst = maxOf(worst, abs(pcm[2 * i] - pcm[2 * (i - 1)]))
        return worst
    }

    @Test fun aChangeMidSongFadesWithoutAStep() {
        // A 1 kHz tone at 0.25: a sample-to-sample step of 2π·1000/48000·A at most, 0.131 even at full scale. Switched
        // straight from flat to +12 dB, the tone would jump by up to 0.75 in one sample.
        val dry = sine(2.0, 1000.0, amp = 0.25)
        val stage = EqualizerStage(rate)
        val wet = run(stage, dry) { b -> stage.set(if (b < 50) EqSettings() else eqWith(5 to 12f)) }
        val step = biggestStep(wet)
        println("switched on at +12 dB mid-tone: biggest step %.4f (the tone's own at full scale: 0.131)".format(step))
        assertTrue("no step ($step)", step < 0.15f)
        // A drag: the band moved every block, up and down, for a second.
        val drag = EqualizerStage(rate)
        val dragged = run(drag, dry) { b -> drag.set(eqWith(5 to (if ((b / 10) % 2 == 0) 12f else -12f) * ((b % 10) / 10f))) }
        val dragStep = biggestStep(dragged)
        println("dragged up and down every block: biggest step %.4f".format(dragStep))
        assertTrue("no step while dragging ($dragStep)", dragStep < 0.15f)
    }

    // ------------------------------------------------------------ headphone correction

    @Test fun aParametricEqFileCorrectsTheSound() {
        val text = "Preamp: -6.0 dB\nFilter 1: ON PK Fc 1000 Hz Gain 6.0 dB Q 1.00\nFilter 2: OFF PK Fc 3000 Hz Gain 9.0 dB Q 1.00\n"
        val profile = EqProfile.parse("Made-up Phones", text, "Imported")!!
        assertEquals(1, profile.filters.size)
        fun through(strength: Float, freq: Double): Double {
            val fx = SoundEffects(rate).apply { setCorrection(profile, strength) }
            val dry = sine(1.5, freq)
            return db(rms(run(fx, dry)), rms(dry))
        }
        assertEquals("1 kHz: +6 dB filter after -6 dB preamp", 0.0, through(1f, 1000.0), 0.2)
        assertEquals("100 Hz: just the preamp", -6.0, through(1f, 100.0), 0.2)
        assertEquals("half strength", -3.0, through(0.5f, 100.0), 0.2)
        // None: untouched.
        val dry = noise(1.0, 0.5)
        assertArrayEquals(dry, run(SoundEffects(rate).apply { setCorrection(null, 1f) }, dry), 0f)
    }

    // ------------------------------------------------------------ Prism Spatial

    private fun width(pcm: FloatArray, from: Int = rate): Double {
        var mid = 0.0; var side = 0.0
        for (i in from until pcm.size / 2) {
            val l = pcm[2 * i].toDouble(); val r = pcm[2 * i + 1].toDouble()
            mid += (l + r) * (l + r) / 4; side += (l - r) * (l - r) / 4
        }
        return sqrt(side / mid)
    }

    private fun spatial(pcm: FloatArray, amount: Float) = run(SoundEffects(rate).apply { setSpatial(true, amount) }, pcm)

    @Test fun spatialWidensStereoMoreTheStrongerItIs() {
        // Partly correlated stereo: a shared noise plus each side's own.
        val common = noise(4.0, 0.3, stereo = false, seed = 1)
        val apart = noise(4.0, 0.15, stereo = true, seed = 2)
        val dry = FloatArray(common.size) { common[it] + apart[it] }
        val w0 = width(dry); val w3 = width(spatial(dry, 0.3f)); val w10 = width(spatial(dry, 1f))
        println("stereo side/mid: dry %.3f, spatial 30 %% %.3f, 100 %% %.3f".format(w0, w3, w10))
        assertTrue("wider at 30 %", w3 > w0 * 1.1)
        assertTrue("wider still at 100 %", w10 > w3 * 1.1)
        // The loudness is matched to the dry sound (the phone's rule: switching it on never just sounds quieter).
        val change = db((rms(spatial(dry, 1f)) + rms(spatial(dry, 1f), side = 1)) / 2, (rms(dry) + rms(dry, side = 1)) / 2)
        println("  level change at 100 %%: %+.2f dB".format(change))
        assertEquals(0.0, change, 2.0)
    }

    @Test fun spatialGivesMonoARoomButKeepsItCentered() {
        val dry = noise(4.0, 0.3, stereo = false)
        assertEquals("mono has no side", 0.0, width(dry), 0.0)
        val wet = spatial(dry, 1f)
        val w = width(wet)
        println("mono side/mid at 100 %%: %.3f".format(w))
        // Widening has no side to work on: only the room's reflections and tail, different in each ear, give it any.
        assertTrue("some room around it", w > 0.02)
        assertTrue("still centered", w < 0.5)
    }

    @Test fun spatialOffIsUntouchedAndTogglesWithoutAClick() {
        val dry = sine(3.0, 1000.0, amp = 0.25)
        assertArrayEquals(dry, run(SoundEffects(rate).apply { setSpatial(false, 1f) }, dry), 0f)
        val fx = SoundEffects(rate)
        val toggled = run(fx, dry) { b -> fx.setSpatial(b in 40..199, 1f) }
        val step = biggestStep(toggled)
        println("spatial on and off mid-tone: biggest step %.4f".format(step))
        assertTrue("no click ($step)", step < 0.15f)
        // Off again and settled: untouched.
        val tail = 260 * block
        for (i in tail * 2 until dry.size) assertEquals(dry[i], toggled[i], 1e-6f)
    }

    // ------------------------------------------------------------ cost

    @Test fun theirCostOnThisComputer() {
        val seconds = 30.0
        val dry = noise(seconds, 0.3)
        val profile = EqProfile.parse(
            "Made-up Phones",
            (1..10).joinToString("\n", "Preamp: -5.5 dB\n") { "Filter $it: ON PK Fc ${30 * (1 shl it)} Hz Gain ${if (it % 2 == 0) 3 else -2}.0 dB Q 1.20" },
        )!!
        val cases = listOf<Pair<String, () -> SoundEffects>>(
            "everything off" to { SoundEffects(rate) },
            "equalizer (Rock)" to { SoundEffects(rate).apply { setEq(EqSettings(enabled = true, preset = "Rock", bands = EqPresets.presets.getValue("Rock"), bassBoost = 300)) } },
            "headphone correction (10 filters)" to { SoundEffects(rate).apply { setCorrection(profile, 1f) } },
            "Prism Spatial" to { SoundEffects(rate).apply { setSpatial(true, 0.75f) } },
            "all three" to {
                SoundEffects(rate).apply {
                    setEq(EqSettings(enabled = true, preset = "Rock", bands = EqPresets.presets.getValue("Rock"), bassBoost = 300))
                    setCorrection(profile, 1f); setSpatial(true, 0.75f)
                }
            },
        )
        val bean = ManagementFactory.getThreadMXBean()
        val report = StringBuilder()
        // Warm up the JIT first, then measure.
        repeat(2) { cases.forEach { (_, make) -> run(make(), dry.copyOf(rate * 2 * 5)) } }
        for ((name, make) in cases) {
            val fx = make()
            val t0 = bean.currentThreadCpuTime
            run(fx, dry)
            val cpu = (bean.currentThreadCpuTime - t0) / 1e9
            val share = cpu / seconds * 100
            val line = "$name: %.3f s of CPU for %.0f s of sound = %.2f %% of one core".format(cpu, seconds, share)
            println(line); report.appendLine(line)
            assertTrue("$name costs $share % of a core", share < 3.0)
        }
        File("build/reports").mkdirs()
        File("build/reports/equalizer-cpu.txt").writeText(report.toString())
    }
}
