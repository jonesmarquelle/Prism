package desktop.player

import com.prism.music.playback.FxParam
import com.prism.music.playback.FxScript
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Automix's effects on one deck (milestone 5, B19): the phone's [com.prism.music.playback.TransitionFx] (the filters,
 * the bass cut and the echo of each move, [com.prism.music.playback.MixMoves.scripts]), worked on the deck's sound in
 * place on the render thread, sample for sample as the phone's (DeckFxTest holds it to the phone's own class).
 *
 * Made for the render thread: a script is turned into plain arrays when it's armed (on the caller's thread), the echo's
 * lines are allocated once here, the filters' coefficients are written into arrays, and nothing is allocated or locked
 * while sound goes through. Its time is each piece's own song time ([process]'s [us] and usPerFrame), so a beat-matched
 * move or a song at another speed stays on its marks.
 *
 * A script belongs to the song it started on: another song on the deck ends it at once (as the phone's flush into
 * another song does). Idle (nothing armed and nothing fading), the sound isn't touched and costs nothing.
 */
class DeckFx(private val rate: Int) {
    /** A script as arrays: for each [FxParam], its ramps in order (start, length, value reached). */
    internal class Compiled(val script: FxScript) {
        val count = IntArray(PARAMS)
        val at = arrayOfNulls<DoubleArray>(PARAMS)
        val over = arrayOfNulls<DoubleArray>(PARAMS)
        val to = arrayOfNulls<FloatArray>(PARAMS)
        val endMs = script.endMs
        val endsNeutral = script.endsNeutral
        val echoMs = script.echoMs

        init {
            for (p in FxParam.entries) {
                val ramps = script.ramps.filter { it.param == p }.sortedBy { it.atMs }
                count[p.ordinal] = ramps.size
                at[p.ordinal] = DoubleArray(ramps.size) { ramps[it].atMs }
                over[p.ordinal] = DoubleArray(ramps.size) { ramps[it].overMs }
                to[p.ordinal] = FloatArray(ramps.size) { ramps[it].to }
            }
        }

        /** Where [p] stands at [ms] (the phone's FxScript.value, without its lists). */
        fun value(p: FxParam, ms: Double): Float {
            val i = p.ordinal
            var v = p.neutral
            val a = at[i]!!; val o = over[i]!!; val t = to[i]!!
            for (k in 0 until count[i]) {
                if (ms < a[k]) return v
                if (o[k] > 0 && ms < a[k] + o[k]) return between(p, v, t[k], ((ms - a[k]) / o[k]).toFloat())
                v = t[k]
            }
            return v
        }
    }

    /** An ask from any thread: a script to run, or none (back to the dry sound). */
    private class Ask(val script: Compiled?)
    private val pending = AtomicReference<Ask?>(null)

    /** The script last armed and not disarmed since (any thread). */
    @Volatile var asked: FxScript? = null
        private set

    private var script: Compiled? = null
    /** The song the running script is for. */
    private var scriptKey = Long.MIN_VALUE

    private val fadeLength = (rate * FADE_MS / 1000).coerceAtLeast(1)
    private var fadeLeft = 0

    // Filter state per channel (high-pass ×2, low-pass ×2, bass shelf: z1, z2 each) and coefficients (b0, b1, b2, a1, a2).
    private val z = Array(2) { DoubleArray(10) }
    private val hp = DoubleArray(5); private val lp = DoubleArray(5); private val shelf = DoubleArray(5)
    private var hpHz = Float.NaN; private var lpHz = Float.NaN; private var bassDb = Float.NaN
    private var hpOn = false; private var lpOn = false; private var shelfOn = false
    /** The echo's lines, as long as the longest echo, made once. */
    private val delay = Array(2) { FloatArray(rate * MAX_ECHO_S) }
    private var delayAt = 0
    private var delayFrames = 0
    private var echoLevel = 0f
    private var dry = 1f; private var send = 0f; private var feedback = 0f

    /** A script is running or fading out (render thread). */
    val running: Boolean get() = script != null || fadeLeft > 0

    /** Runs [script] on this deck's song from its next sound (any thread; the arrays are made here, not on the render thread). */
    fun arm(script: FxScript) {
        asked = script
        pending.set(Ask(Compiled(script)))
    }

    /** Back to the dry sound over a moment (any thread). */
    fun disarm() {
        asked = null
        pending.set(Ask(null))
    }

    /** Whether anything is armed or still fading out. */
    val active: Boolean get() = asked != null || running || pending.get() != null

    /**
     * The deck's [frames] frames at [at] in [buf] are song [key] from [us] (µs, [usPerFrame] apart in the song): worked
     * on in place. Render thread.
     */
    fun process(buf: FloatArray, at: Int, frames: Int, key: Long, us: Double, usPerFrame: Double) {
        if (frames <= 0) return
        pending.getAndSet(null)?.let { ask ->
            val s = ask.script
            if (s == null) { if (script != null) { script = null; fadeLeft = fadeLength } }
            else start(s, key)
        }
        // Another song on this deck: what ran for the last one ends there (no fade: it isn't that song any more).
        if (key != scriptKey && running) stop()
        val s = script
        if (s == null && fadeLeft <= 0) return
        var peakEcho = 0f
        for (f in 0 until frames) {
            val ms = (us + f * usPerFrame) / 1000.0
            if (s != null) {
                if (f % COEFF_EVERY == 0) filtersAt(s, ms)
                dry = s.value(FxParam.DRY, ms)
                send = if (delayFrames > 0) s.value(FxParam.ECHO_SEND, ms) else 0f
                feedback = if (delayFrames > 0) s.value(FxParam.ECHO_FEEDBACK, ms).coerceIn(0f, MAX_FEEDBACK) else 0f
            }
            // While fading back to the dry sound: the worked sound's share, down to 0.
            val wet = if (s == null) fadeLeft.toFloat() / fadeLength else 1f
            val j = 2 * (at + f)
            for (ch in 0 until 2) {
                val x = buf[j + ch].toDouble()
                var y = x
                val st = z[ch]
                if (hpOn) { y = stage(hp, y, st, 0); y = stage(hp, y, st, 2) }
                if (lpOn) { y = stage(lp, y, st, 4); y = stage(lp, y, st, 6) }
                if (shelfOn) y = stage(shelf, y, st, 8)
                var v = y * dry
                if (delayFrames > 0) {
                    val line = delay[ch]
                    val d = line[delayAt]
                    line[delayAt] = (send * y + feedback * d).toFloat()
                    v += d
                    val a = abs(d); if (a > peakEcho) peakEcho = a
                }
                if (wet < 1f) v = v * wet + x * (1 - wet)
                buf[j + ch] = v.toFloat()
            }
            if (delayFrames > 0 && ++delayAt >= delayFrames) delayAt = 0
            // The fade is over: the rest goes as it came.
            if (s == null && fadeLeft > 0 && --fadeLeft == 0) { clearState(); break }
        }
        echoLevel = peakEcho
        // The script is over and has left everything as it was (and its echo has died away): back to the dry sound.
        if (s != null && (us + frames * usPerFrame) / 1000.0 > s.endMs && s.endsNeutral && (delayFrames == 0 || echoLevel < ECHO_GONE)) {
            script = null
            fadeLeft = fadeLength
        }
    }

    /** Lets go of everything at once (the deck emptied). Any thread: taken on the render thread at the next sound. */
    fun reset() = disarm()

    private fun start(s: Compiled, key: Long) {
        clearState()
        script = s
        scriptKey = key
        fadeLeft = 0
        delayFrames = if (s.echoMs > 0) (s.echoMs * rate / 1000).roundToInt().coerceIn(1, rate * MAX_ECHO_S) else 0
    }

    private fun stop() {
        script = null; fadeLeft = 0
        clearState()
    }

    private fun clearState() {
        for (s in z) s.fill(0.0)
        if (delayFrames > 0) for (d in delay) d.fill(0f, 0, delayFrames)
        delayAt = 0; echoLevel = 0f; delayFrames = 0
        dry = 1f; send = 0f; feedback = 0f
        hpHz = Float.NaN; lpHz = Float.NaN; bassDb = Float.NaN
        hpOn = false; lpOn = false; shelfOn = false
    }

    /** The filters as the script has them at [ms]: worked out again only when a value moved. */
    private fun filtersAt(s: Compiled, ms: Double) {
        val h = s.value(FxParam.HIGH_PASS_HZ, ms)
        if (h != hpHz) {
            hpHz = h
            if (h != FxParam.HIGH_PASS_HZ.neutral || hpOn) hpOn = coefficients(hp, HIGH_PASS, h.toDouble().coerceAtLeast(1.0), 0.0)
        }
        val l = s.value(FxParam.LOW_PASS_HZ, ms)
        if (l != lpHz) {
            lpHz = l
            // At or past the top of what the rate carries, the low-pass takes nothing new: it stays at its last setting.
            if (l != FxParam.LOW_PASS_HZ.neutral || lpOn) { if (coefficients(lp, LOW_PASS, l.toDouble(), 0.0)) lpOn = true }
        }
        val b = s.value(FxParam.BASS_DB, ms)
        if (b != bassDb) {
            bassDb = b
            if (b != FxParam.BASS_DB.neutral || shelfOn) shelfOn = coefficients(shelf, LOW_SHELF, BASS_SHELF_HZ, b.toDouble())
        }
    }

    /**
     * The phone's Biquad.of for the three kinds used here, written into [c] (b0, b1, b2, a1, a2, over a0); false (and
     * [c] untouched) at or past the top of what the rate carries.
     */
    private fun coefficients(c: DoubleArray, type: Int, hz: Double, gainDb: Double): Boolean {
        if (hz >= rate * 0.49) return false
        val a = 10.0.pow(gainDb / 40)
        val w0 = 2 * PI * hz / rate
        val cw = cos(w0)
        val alpha = sin(w0) / (2 * Q)
        val b0: Double; val b1: Double; val b2: Double; val a0: Double; val a1: Double; val a2: Double
        when (type) {
            LOW_SHELF -> {
                val s = 2 * sqrt(a) * alpha
                b0 = a * ((a + 1) - (a - 1) * cw + s); b1 = 2 * a * ((a - 1) - (a + 1) * cw); b2 = a * ((a + 1) - (a - 1) * cw - s)
                a0 = (a + 1) + (a - 1) * cw + s; a1 = -2 * ((a - 1) + (a + 1) * cw); a2 = (a + 1) + (a - 1) * cw - s
            }
            LOW_PASS -> { b0 = (1 - cw) / 2; b1 = 1 - cw; b2 = (1 - cw) / 2; a0 = 1 + alpha; a1 = -2 * cw; a2 = 1 - alpha }
            else -> { b0 = (1 + cw) / 2; b1 = -(1 + cw); b2 = (1 + cw) / 2; a0 = 1 + alpha; a1 = -2 * cw; a2 = 1 - alpha }
        }
        c[0] = b0 / a0; c[1] = b1 / a0; c[2] = b2 / a0; c[3] = a1 / a0; c[4] = a2 / a0
        return true
    }

    companion object {
        private val PARAMS = FxParam.entries.size
        /** The phone's TransitionFx constants. */
        const val BASS_SHELF_HZ = 150.0
        const val FADE_MS = 10
        private const val MAX_ECHO_S = 2
        private const val MAX_FEEDBACK = 0.9f
        private const val ECHO_GONE = 1e-4f
        /** Filters are worked out again at most this often (frames), as the phone's. */
        const val COEFF_EVERY = 64
        private const val Q = 0.707
        private const val HIGH_PASS = 0
        private const val LOW_PASS = 1
        private const val LOW_SHELF = 2

        private fun between(p: FxParam, a: Float, b: Float, f: Float): Float =
            if (p.logScale && a > 0 && b > 0) exp(ln(a) + (ln(b) - ln(a)) * f) else a + (b - a) * f

        /** One biquad stage, transposed direct form II, its state at [st][i], [st][i + 1]. */
        private fun stage(c: DoubleArray, x: Double, st: DoubleArray, i: Int): Double {
            val y = c[0] * x + st[i]
            st[i] = c[1] * x - c[3] * y + st[i + 1]
            st[i + 1] = c[2] * x - c[4] * y
            return y
        }
    }
}
