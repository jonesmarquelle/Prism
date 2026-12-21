package desktop.player

import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.data.prefs.EqSettings
import com.prism.music.playback.FxParam
import com.prism.music.playback.FxRamp
import com.prism.music.playback.FxScript
import com.prism.music.playback.MixMoves
import com.prism.music.playback.Move
import com.prism.music.playback.MusicKey
import com.prism.music.playback.Tempo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

/** Automix on the desktop (milestone 5, B19): the phone's moves, placed and sounded on the two decks. Volume 0. */
class AutomixTest {
    private val steady = Tempo(120.0, 6.0, 0, 200_000, 250, 250, fadeOutMs = 0, quietIntroMs = 0)

    @Test fun aMoveIsPlacedOnTheBeatsWithItsEffects() {
        val key = MusicKey.decode("${MusicKey.VERSION}|9|1|0.9") // A minor, sure
        val plan = MixPlanner.automix(200_000, 200_000, steady, steady.copy(bpm = 122.0, firstBeatMs = 400), key, key, emptyList())
        assertNotNull(plan)
        val p = plan!!
        assertNotNull("a move", p.move)
        println("Automix picked ${p.move} at ${p.startMs} ms for ${p.lengthMs} ms, ratio ${p.ratio}")
        if (p.move != Move.ECHO_OUT && p.move != Move.CUT) {
            assertTrue("beats matched", p.beats)
            assertEquals(120.0 / 122.0, p.ratio.toDouble(), 1e-6)
            assertEquals("on one of the ending song's beats", 0L, (p.startMs - 250) % 500)
        }
        if (p.move!!.effect || p.move == Move.BASS_SWAP) assertNotNull("its effects", p.fx)
        // The same as the phone's own choice for the pair.
        val ending = com.prism.music.playback.MixSide(steady, key, null, 200_000)
        val coming = com.prism.music.playback.MixSide(steady.copy(bpm = 122.0, firstBeatMs = 400), key, null, 200_000)
        assertEquals(MixMoves.pick(ending, coming, emptyList()), p.move)
    }

    @Test fun noScanIsStillAMove() {
        val p = MixPlanner.automix(200_000, 200_000, null, null, null, null, emptyList())
        assertNotNull(p)
        assertTrue(!p!!.beats)
    }

    @Test fun theMovesVolumesAreThePhones() {
        for (m in Move.entries) {
            val law = BlendLaws.move(m, 0.5f, CrossfadeCurve.EQUAL_POWER)
            // Sampled into a table where it's made (nothing made on the render thread): the phone's within a hair.
            for (p in listOf(0f, 0.3f, 0.5f, 0.8f, 1f)) {
                val (wi, wo) = MixMoves.fullScale(m, p, 0.5f); val (gi, go) = law.gains(p, -20f, -20f)
                assertEquals("$m in at $p", wi, gi, 1e-3f); assertEquals("$m out at $p", wo, go, 1e-3f)
            }
        }
    }

    private fun rms(buf: FloatArray, from: Int, to: Int): Double {
        var s = 0.0
        for (i in from until to) s += buf[2 * i] * buf[2 * i]
        return sqrt(s / (to - from))
    }

    /** A deck's effects: untouched while idle; the bass cut takes a low tone away at its time in the song, and lets go after. */
    @Test fun theDecksEffectsWorkInTheSongsTime() {
        val fx = DeckFx(48000)
        val n = 48000
        val tone = FloatArray(n * 2) { (0.5 * sin(2 * PI * 60 * (it / 2) / 48000.0)).toFloat() }
        val idle = tone.copyOf()
        fx.process(idle, 0, n, 7, 10_000_000.0, 1e6 / 48000)
        assertTrue("idle: untouched", idle.contentEquals(tone))
        // The bass cut at 10.5 s into the song, over 10 ms; the piece starts at 10 s.
        fx.arm(FxScript(listOf(FxRamp(FxParam.BASS_DB, 10_500.0, 10.0, -30f))))
        val worked = tone.copyOf()
        fx.process(worked, 0, n, 7, 10_000_000.0, 1e6 / 48000)
        val before = rms(worked, 4800, 19200); val after = rms(worked, 33600, 48000)
        println("bass cut: %.3f before, %.3f after".format(before, after))
        assertEquals("before its time, as it was", rms(tone, 4800, 19200), before, 0.02)
        assertTrue("after it, the bass is mostly gone ($after)", after < before * 0.25)
        fx.disarm()
        val back = tone.copyOf()
        fx.process(back, 0, n, 7, 11_000_000.0, 1e6 / 48000)
        assertEquals("let go, the dry sound again", rms(tone, 24000, 48000), rms(back, 24000, 48000), 0.01)
    }

    /**
     * The cost of the heaviest case: two decks at once through a blend with Automix's filters and echo on both, the
     * equalizer, headphone-free spatial and the limiter. CPU of the engine's own threads over the sound made.
     */
    @Test fun twoDecksWithEffectsCost() {
        val bean = ManagementFactory.getThreadMXBean()
        val before = Thread.getAllStackTraces().keys.map { it.id }.toSet()
        val e = AudioEngine(NullOutput(paced = false)).apply { volume = 0f }
        try {
            val fxs = SoundEffects(e.rate).also { SoundEffects.attach(e, it) }
            fxs.setEq(EqSettings(enabled = true, preset = "Rock", bands = List(10) { it.toFloat() - 4f }, preampDb = -2f))
            fxs.setSpatial(true, 1f)
            val seconds = 60L
            e.flush(1, 0.0)
            val tone = { f: Double -> object : Decoder {
                override val sampleRate = 48000; override val channels = 2; override val durationFrames = 48000 * seconds; override val codec = "test"
                var at = 0L
                override fun seek(frame: Long) { at = frame }
                override fun read(): PcmChunk? {
                    if (at >= durationFrames) return null
                    val k = minOf(960L, durationFrames - at).toInt()
                    val d = FloatArray(k * 2) { (0.3 * sin(2 * PI * f * (at + it / 2) / 48000.0)).toFloat() }
                    return PcmChunk(d, k, at).also { at += k }
                }
                override fun close() {}
            } }
            e.decks[0].load(Track(1, tone(220.0)))
            e.decks[1].load(Track(2, tone(330.0)))
            e.deckFx[0].arm(FxScript(listOf(FxRamp(FxParam.HIGH_PASS_HZ, 0.0, 50_000.0, 800f), FxRamp(FxParam.ECHO_SEND, 0.0, 10.0, 0.5f),
                FxRamp(FxParam.ECHO_FEEDBACK, 0.0, 10.0, 0.5f)), echoMs = 500.0))
            e.deckFx[1].arm(FxScript(listOf(FxRamp(FxParam.LOW_PASS_HZ, 0.0, 50_000.0, 400f), FxRamp(FxParam.BASS_DB, 0.0, 10.0, -20f))))
            e.armBlend(BlendPlan(1, 2, -1.0, 48000L * seconds, BlendLaws.move(Move.FILTER_OUT, 0.5f, CrossfadeCurve.EQUAL_POWER)))
            val mine = { Thread.getAllStackTraces().keys.filter { it.id !in before } }
            val cpuOf = { mine().sumOf { t -> bean.getThreadCpuTime(t.id).coerceAtLeast(0) } }
            val t0 = cpuOf()
            val f0 = e.framesRendered
            e.play()
            val until = System.currentTimeMillis() + 120_000
            while (e.framesRendered - f0 < 48000L * 40 && System.currentTimeMillis() < until) Thread.sleep(20)
            val cpu = (cpuOf() - t0) / 1e9
            val sound = (e.framesRendered - f0) / 48000.0
            val share = cpu / sound * 100
            val line = "two decks in a blend + Automix effects on both + equalizer + spatial: %.2f s of CPU for %.1f s of sound = %.2f %% of one core (threads: %s)"
                .format(cpu, sound, share, mine().joinToString { it.name })
            println(line)
            File("build/reports").mkdirs()
            File("build/reports/two-decks-cpu.txt").writeText(line + "\n")
            assertTrue("rendered", sound > 30)
            assertTrue("within a modest share of a core ($share %)", share < 25)
        } finally { e.close() }
    }
}
