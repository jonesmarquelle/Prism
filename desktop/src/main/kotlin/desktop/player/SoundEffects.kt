package desktop.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.prism.music.data.prefs.EqSettings
import com.prism.music.playback.Biquad
import com.prism.music.playback.EqFilter
import com.prism.music.playback.EqPresets
import com.prism.music.playback.EqProfile
import com.prism.music.playback.ParametricEqProcessor
import com.prism.music.playback.SpatialAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.pow

/**
 * One of the phone's own Media3 processors (headphone correction, Prism Spatial: shared as they are) run on the engine's
 * mixed blocks: the block goes in as 32-bit float PCM, as Media3 hands it to them on the phone, and what comes out is
 * written back in place. Configured for the engine's rate on the first block (and again if the rate ever changes).
 */
class ProcessorStage(val processor: BaseAudioProcessor) : SoundStage {
    private var rate = 0
    private var input: ByteBuffer = ByteBuffer.allocateDirect(0)

    override fun process(data: FloatArray, frames: Int, rate: Int) {
        if (frames <= 0) return
        if (rate != this.rate) {
            processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_FLOAT))
            processor.flush()
            this.rate = rate
        }
        val bytes = frames * 8
        if (input.capacity() < bytes) input = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder())
        input.clear()
        input.asFloatBuffer().put(data, 0, frames * 2)
        input.limit(bytes)
        processor.queueInput(input)
        val out = processor.getOutput()
        out.asFloatBuffer().get(data, 0, minOf(frames * 2, out.remaining() / 4))
    }
}

/**
 * The 10-band equalizer's curve (Settings → Sound & quality → Equalizer), as filters the phone's own [ParametricEqProcessor]
 * runs. On the phone the 10 bands are Android's DynamicsProcessing effect, which the desktop doesn't have; here each
 * band is a peak filter one octave wide at its frequency ([EqPresets.frequencies]), with the bands' gains solved so the
 * curve passes through every band's value (neighbors overlap, so +6 dB on two bands side by side isn't +9 between them).
 * Bass boost is Android's: up to +15 dB, centered at 90 Hz. Loudness (Android's LoudnessEnhancer, in millibels) and the
 * preamp are a gain before the limiter ([PeakLimiter]).
 */
object EqCurve {
    /** One octave per band. */
    const val Q = 1.41
    const val BASS_HZ = 90.0
    const val BASS_Q = 0.7
    /** Android's bass boost at its strongest (strength 1000): LVM's 15 dB. */
    const val BASS_MAX_DB = 15.0

    /**
     * Whether the equalizer shapes the sound at all: on, with a band, the preamp, bass boost or loudness away from 0
     * (the phone's rule: on but flat asks for nothing, so the sound passes through untouched).
     */
    fun asks(eq: EqSettings?): Boolean = eq != null && eq.enabled &&
        (eq.preampDb != 0f || eq.bands.any { it != 0f } || eq.bassBoost > 0 || eq.loudnessGainMb > 0)

    /** The filters for [eq] at [rate], or null when it [asks] nothing. */
    fun profile(eq: EqSettings, rate: Int): EqProfile? {
        if (!asks(eq)) return null
        val target = DoubleArray(10) { eq.bands.getOrElse(it) { 0f }.toDouble().coerceIn(-24.0, 24.0) }
        val gains = solve(target, rate)
        val filters = ArrayList<EqFilter>(11)
        for (i in 0 until 10) if (abs(gains[i]) > 1e-3) filters += EqFilter(EqFilter.Type.PEAK, EqPresets.frequencies[i].toDouble(), gains[i], Q)
        val bass = eq.bassBoost.coerceIn(0, 1000) / 1000.0 * BASS_MAX_DB
        if (bass > 0) filters += EqFilter(EqFilter.Type.PEAK, BASS_HZ, bass, BASS_Q)
        val preamp = eq.preampDb.toDouble() + eq.loudnessGainMb.coerceAtLeast(0) / 100.0
        return EqProfile("Equalizer", preamp, filters)
    }

    /**
     * Each band's own filter gain, so the whole curve is at [target] dB at every band's frequency: the filters' sum is
     * measured there and each gain moved by what's still missing, until it's within a hundredth of a dB.
     */
    fun solve(target: DoubleArray, rate: Int): DoubleArray {
        val g = target.copyOf()
        if (target.all { it == 0.0 }) return g
        val f = EqPresets.frequencies
        repeat(40) {
            val filters = Array(10) { j -> Biquad.of(EqFilter(EqFilter.Type.PEAK, f[j].toDouble(), g[j], Q), rate) }
            var worst = 0.0
            val miss = DoubleArray(10) { i ->
                val at = filters.sumOf { it?.responseDb(f[i].toDouble(), rate) ?: 0.0 }
                (target[i] - at).also { worst = maxOf(worst, abs(it)) }
            }
            if (worst < 0.01) return g
            for (i in 0 until 10) g[i] = (g[i] + 0.8 * miss[i]).coerceIn(-36.0, 36.0)
        }
        return g
    }

    /** The curve's level in dB at [hz] (preamp, bands and bass boost): what the equalizer page draws. */
    fun responseDb(eq: EqSettings, hz: Double, rate: Int = 48_000): Double =
        profile(eq.copy(enabled = true), rate)?.filters?.sumOf { Biquad.of(it, rate)?.responseDb(hz, rate) ?: 0.0 } ?: 0.0
}

/**
 * The phone's limiter after its 10-band equalizer (DynamicsProcessing's: -1 dBFS, 10:1, 1 ms attack, 60 ms release,
 * both sides together), then a soft ceiling so what the attack lets through still never reaches full scale. Runs while
 * the equalizer is on; once it's off the limiter only lets go, at its release speed, so it never ends with a step.
 */
class PeakLimiter(
    rate: Int,
    thresholdDb: Double = -1.0,
    private val ratio: Double = 10.0,
    attackMs: Double = 1.0,
    releaseMs: Double = 60.0,
) {
    private val threshold = 10.0.pow(thresholdDb / 20)
    private val attack = exp(-1.0 / (attackMs / 1000 * rate))
    private val release = exp(-1.0 / (releaseMs / 1000 * rate))
    private var env = 0.0
    /** The gain it applied last (1: none). */
    var gain = 1.0; private set
    /** Still holding the sound down. */
    val busy: Boolean get() = env > threshold

    /** Limits [frames] frames of [data] in place; with [detect] false it only lets go (the equalizer was turned off). */
    fun process(data: FloatArray, frames: Int, detect: Boolean = true) {
        val slope = 1 - 1 / ratio
        for (i in 0 until frames) {
            val l = data[2 * i]; val r = data[2 * i + 1]
            val p = if (detect) maxOf(abs(l), abs(r)).toDouble() else 0.0
            env = p + (env - p) * (if (p > env) attack else release)
            val g = if (env > threshold) 10.0.pow(-20 * log10(env / threshold) * slope / 20) else 1.0
            gain = g
            data[2 * i] = SoftLimiter.apply((l * g).toFloat())
            data[2 * i + 1] = SoftLimiter.apply((r * g).toFloat())
        }
    }
}

/**
 * The 10-band equalizer as a step on the mix: [EqCurve]'s filters through the phone's [ParametricEqProcessor] (double
 * precision, a 20 ms crossfade from the old filters to the new at every change, so a drag never clicks), then the
 * [PeakLimiter]. With the equalizer off or flat the sound passes through untouched, bit for bit.
 *
 * A new setting is taken at most once per crossfade (20 ms): a drag sends many, and taking one mid-fade would cut the
 * fade short with a small step.
 */
class EqualizerStage(rate: Int) : SoundStage {
    private val processor = ParametricEqProcessor()
    private val stage = ProcessorStage(processor)
    private val limiter = PeakLimiter(rate)
    private val fadeFrames = (rate * 0.02).toInt()
    @Volatile private var wanted: EqSettings? = null
    private var applied: EqSettings? = null
    private var appliedProfile: EqProfile? = null
    private var sinceChange = Int.MAX_VALUE

    /** Sets the equalizer (any thread); it reaches the sound with the next block. */
    fun set(eq: EqSettings) { wanted = eq }

    /** The settings now on the sound (tests). */
    val current: EqSettings? get() = applied

    override fun process(data: FloatArray, frames: Int, rate: Int) {
        val want = wanted
        if (want != null && want != applied && sinceChange >= fadeFrames) {
            val profile = EqCurve.profile(want, rate)
            // Same filters (a change that shapes nothing, like the preset's name): nothing to fade.
            if (applied == null || profile != appliedProfile) {
                processor.configure(profile, 1f)
                sinceChange = 0
            }
            applied = want
            appliedProfile = profile
        }
        if (sinceChange != Int.MAX_VALUE) sinceChange = (sinceChange.toLong() + frames).coerceAtMost(Int.MAX_VALUE - 1L).toInt()
        stage.process(data, frames, rate)
        val on = EqCurve.asks(applied)
        if (on || limiter.busy) limiter.process(data, frames, detect = on)
    }
}

/**
 * Prism's own sound effects on the desktop's mix, in the phone's order (PlaybackService's chain): headphone correction
 * first (the spatializer and the limiter work on the corrected sound), then Prism Spatial, then the 10-band equalizer
 * with its limiter (on the phone the session's effect, after everything Prism does itself). On [AudioEngine.stages]:
 * after each song's volume leveling and the decks' speed and pitch, before the visualizer and the player's volume.
 */
class SoundEffects(rate: Int = 48_000) : SoundStage {
    private val correction = ParametricEqProcessor()
    private val correctionStage = ProcessorStage(correction)
    private val spatial = SpatialAudioProcessor()
    private val spatialStage = ProcessorStage(spatial)
    val equalizer = EqualizerStage(rate)

    @Volatile private var wantedCorrection: Pair<EqProfile?, Float> = null to 1f
    private var appliedCorrection: Pair<EqProfile?, Float>? = null
    @Volatile private var wantedSpatial: Pair<Boolean, Float> = false to 0.75f
    private var appliedSpatial: Pair<Boolean, Float>? = null

    /** The equalizer's settings (Settings → Sound & quality → Equalizer). Any thread. */
    fun setEq(eq: EqSettings) = equalizer.set(eq)

    /** Prism Spatial on or off, and its intensity (0.1..1). Any thread; it glides in over ~50 ms. */
    fun setSpatial(on: Boolean, amount: Float) { wantedSpatial = on to amount }

    /** The headphone correction ([profile] null: none) at [strength] 0..1. Any thread; it crossfades in over 20 ms. */
    fun setCorrection(profile: EqProfile?, strength: Float) { wantedCorrection = profile to strength.coerceIn(0f, 1f) }

    /** Whether Prism Spatial is shaping the sound now (or still gliding out). */
    val spatialEngaged: Boolean get() = spatial.engaged

    override fun process(data: FloatArray, frames: Int, rate: Int) {
        val c = wantedCorrection
        if (c != appliedCorrection) { correction.configure(c.first, c.second); appliedCorrection = c }
        val s = wantedSpatial
        if (s != appliedSpatial) { spatial.configure(s.first, s.second); appliedSpatial = s }
        correctionStage.process(data, frames, rate)
        spatialStage.process(data, frames, rate)
        equalizer.process(data, frames, rate)
    }

    companion object {
        /** Puts [effects] on [engine]'s mix (once). */
        fun attach(engine: AudioEngine, effects: SoundEffects) {
            if (engine.stages.none { it === effects }) engine.stages += effects
        }
    }
}
