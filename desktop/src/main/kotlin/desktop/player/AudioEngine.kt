package desktop.player

import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * A step on the mixed sound, in place, before the taps and the volume: where the equalizer, volume leveling and the like
 * go. (Speed and pitch change a song's length, so they belong on each deck before the mix.)
 */
fun interface SoundStage {
    fun process(data: FloatArray, frames: Int, rate: Int)
}

/** Hears the mixed sound before the player's volume (the visualizer, and tests that check samples). */
fun interface SoundTap {
    fun onSound(data: FloatArray, frames: Int, rate: Int)
}

/** What the engine tells the player. Called on the render thread. */
interface EngineListener {
    /**
     * The sound device stopped taking sound (gone, stalled, or after sleep) and was opened again. What was queued for it
     * is lost: [at] is the song and time that was being heard, to carry on from.
     */
    fun onOutputReopened(reason: String, at: Pair<Long, Double>?) {}
    /** The device can't be opened at all right now. */
    fun onOutputFailed(error: Exception) {}
    /** Sound ran out mid-song (the decks had nothing ready); [at] is what was being heard. */
    fun onUnderrun(at: Pair<Long, Double>?) {}
    /**
     * A blend began ([AudioEngine.armBlend]): from here on the song heard is [toKey], on deck [toDeck], while [fromKey]
     * fades out. [lateFrames]: how much later than planned it started (its incoming song wasn't ready), already taken
     * off its length.
     */
    fun onBlendStarted(fromKey: Long, toKey: Long, toDeck: Int, lateFrames: Long) {}
    /** A blend is over: deck [fromDeck] (song [fromKey]) is no longer mixed and can be emptied. */
    fun onBlendEnded(fromDeck: Int, fromKey: Long) {}
    /** An armed blend won't happen (too late to be worth it, or the song it was to leave was dropped). */
    fun onBlendDropped(fromKey: Long, toKey: Long) {}
}

/**
 * How a blend's two volumes cross: (incoming, outgoing) at [p] (0..1) of the way, into [out] (out[0] incoming, out[1]
 * outgoing). [outDb] and [inDb]: how loud each song is right now before its gain (dBFS over the last block; NaN when not
 * known), for a law that matches levels. Called on the render thread about a hundred times a second, so it makes nothing
 * ([table] samples a curve once, off that thread); the gains are eased across each block.
 */
fun interface BlendLaw {
    fun gains(p: Float, outDb: Float, inDb: Float, out: FloatArray)

    /** The same, as a pair (tests and callers off the render thread). */
    fun gains(p: Float, outDb: Float, inDb: Float): Pair<Float, Float> {
        val o = FloatArray(2)
        gains(p, outDb, inDb, o)
        return o[0] to o[1]
    }

    companion object {
        /** [f] (incoming, outgoing at p) sampled once here and read back along straight lines between the samples. */
        fun table(f: (Float) -> Pair<Float, Float>): GainTable = GainTable(f)
    }
}

/** A curve of (incoming, outgoing) gains sampled at [STEPS] + 1 points, read with nothing made ([BlendLaw.table]). */
class GainTable(f: (Float) -> Pair<Float, Float>) : BlendLaw {
    private val inG = FloatArray(STEPS + 1)
    private val outG = FloatArray(STEPS + 1)

    init {
        for (i in 0..STEPS) { val (a, b) = f(i.toFloat() / STEPS); inG[i] = a; outG[i] = b }
    }

    fun incoming(p: Float): Float = at(inG, p)
    fun outgoing(p: Float): Float = at(outG, p)

    override fun gains(p: Float, outDb: Float, inDb: Float, out: FloatArray) {
        out[0] = at(inG, p); out[1] = at(outG, p)
    }

    private fun at(t: FloatArray, p: Float): Float {
        val x = p.coerceIn(0f, 1f) * STEPS
        val i = x.toInt().coerceAtMost(STEPS - 1)
        val f = x - i
        return t[i] + (t[i + 1] - t[i]) * f
    }

    companion object { const val STEPS = 2048 }
}

/**
 * The pieces a deck gave for one block (where each starts in the block, its song and times), reused block after block
 * on the render thread: nothing is made per block once it has grown to the most pieces a block has had.
 */
class PieceList {
    var size = 0; private set
    var off = IntArray(8); private set
    var n = IntArray(8); private set
    var key = LongArray(8); private set
    var us = DoubleArray(8); private set
    var per = DoubleArray(8); private set

    fun clear() { size = 0 }

    fun add(at: Int, k: Long, startUs: Double, frames: Int, usPerFrame: Double) {
        if (size == off.size) {
            val c = size * 2
            off = off.copyOf(c); n = n.copyOf(c); key = key.copyOf(c); us = us.copyOf(c); per = per.copyOf(c)
        }
        off[size] = at; n[size] = frames; key[size] = k; us[size] = startUs; per[size] = usPerFrame
        size++
    }
}

/**
 * A blend for [AudioEngine.armBlend]: the song [fromKey] on the deck heard now fades out and [toKey], already loaded on
 * the other deck at the place it comes in, fades in, over [lengthFrames] of sound along [law].
 *
 * It starts the frame [fromKey]'s content reaches [atUs] (sample-exact), or with [atUs] negative as soon as the other
 * deck has sound. When the incoming deck isn't ready by then, it starts as soon as it is and that much shorter, ending
 * where it would have; with under [minFrames] left it's dropped and the song plays on alone.
 */
class BlendPlan(
    val fromKey: Long,
    val toKey: Long,
    val atUs: Double,
    val lengthFrames: Long,
    val law: BlendLaw,
    val minFrames: Long = 0,
)

/**
 * The sound chain: two decks (each its song, resampled to the output rate, through skip silence and speed & pitch) →
 * mixing step (the deck heard, [lead]; during a blend both, each at its gain, [armBlend]; each song's volume leveling,
 * [setSongGain]) → the fade
 * (fade on pause, the sleep timer's, [fadeTo]) → [stages] (the equalizer later) → [taps] (the visualizer) → the
 * player's volume → soft limiter → one long-lived output. A render thread pulls [blockFrames] at a
 * time and writes them to the output, which paces it.
 *
 * Every written piece is noted with its song and content time, so the position is exact to the frame the device is
 * playing ([position]), and the song shown changes the moment the next one is heard, not when it's decoded.
 */
class AudioEngine(
    val output: AudioOutput,
    val rate: Int = 48000,
    private val blockFrames: Int = 480,
    /** Sound gathered after a flush before it starts (200 ms). */
    private val prebufferFrames: Int = 9600,
) {
    val decks = arrayOf(Deck("A", rate), Deck("B", rate))
    /** Automix's effects on each deck's sound, before the two are mixed ([DeckFx]; untouched while none is armed). */
    val deckFx = arrayOf(DeckFx(rate), DeckFx(rate))

    /**
     * The deck heard: its song is the one playing ([position], the taps' [blockKey]); the other one only sounds during a
     * blend. It changes the frame a blend begins (to the incoming song's deck).
     */
    @Volatile var lead = 0; private set

    private enum class BlendPhase { ARMED, RUNNING, RELEASING }
    /** A blend: armed (waiting for its moment), running, or releasing (the outgoing song let go over a moment). */
    private class Blend(val plan: BlendPlan, val from: Int, val to: Int) {
        var phase = BlendPhase.ARMED
        /** How far through it is (0..1), and how much each frame moves it on. */
        var prog = 0.0
        var step = 0.0
        /** The gains it reached at the last frame mixed (where a release eases from). */
        var gIn = 0f
        var gOut = 1f
        var releaseIn = 0f
        var releaseOut = 1f
        var releaseFrames = 1L
        var releaseDone = 0L
        var rushing = false
    }
    private var blend: Blend? = null

    /** How far a blend is (0..1) and the song it's leaving, or null with none under way (the player's cover, the bar). */
    val blendNow: Pair<Long, Float>? get() { val p = blendProg; return if (p < 0f) null else blendFrom to p }
    // Written by the render thread without making anything: the song left, then how far (below 0: none).
    @Volatile private var blendFrom = 0L
    @Volatile private var blendProg = -1f
    private fun setBlendNow(from: Long, p: Float) { blendFrom = from; blendProg = p }

    @Volatile var listener: EngineListener? = null
    val taps = CopyOnWriteArrayList<SoundTap>()
    /** Steps on the mix, in order (the equalizer later). */
    val stages = CopyOnWriteArrayList<SoundStage>()

    /** The player's own volume, 0..1 (the system's is never touched). Changes ramp over one block. */
    @Volatile var volume: Float = 1f
    /** No sound out at all, whatever [volume] says (casting: the speaker plays instead). */
    @Volatile var silent: Boolean = false
    /**
     * The gain the last block ended at. After a start, Play or a flush it's unset, so the first block is at the volume
     * itself (volume 0 is silent from the first sample; nothing ramps down from an old volume).
     */
    private var gainNow = Float.NaN
    @Volatile private var resetGain = true

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    @Volatile private var playing = false
    @Volatile private var running = true
    private var pendingFlush = false
    /** While a seek's sound is on its way: the song and time to report. */
    @Volatile private var pending: Pair<Long, Double>? = null

    /** What has been written to the output and not yet been passed by the device, in order (reused: [timeline]'s pool). */
    private class Piece(var outStart: Long, var frames: Int, var key: Long, var startUs: Double, var usPerFrame: Double)

    // Volume leveling: each song's gain (by its key), eased to over [levelRampSec] of it.
    private class Level(val gain: Float, val rampSec: Float)
    private val levels = java.util.concurrent.ConcurrentHashMap<Long, Level>()
    /** Moves on with every change to [levels]: the render thread looks a song up again only then (a lookup boxes its key). */
    @Volatile private var levelsVersion = 0
    private val levelSeen = intArrayOf(-1, -1)
    private val levelOf = arrayOfNulls<Level>(2)
    /** Each deck's leveling gain the last block ended at, and the song it was for. */
    private val levelNow = floatArrayOf(1f, 1f)
    private val levelKey = longArrayOf(Long.MIN_VALUE, Long.MIN_VALUE)

    /**
     * Song [key]'s volume leveling, in dB. Its sound starts at this gain; a change later, once it plays, eases in over
     * [rampSec] (the phone's two seconds mid-song; a tenth before its sound starts).
     */
    fun setSongGain(key: Long, db: Float, rampSec: Float = 0.1f) { levels[key] = Level(Leveling.linear(db), rampSec); levelsVersion++ }
    fun forgetSongGain(key: Long) { levels.remove(key); levelsVersion++ }
    /** Forgets every song's leveling but [keys]'. */
    fun keepSongGains(keys: Set<Long>) { levels.keys.retainAll(keys); levelsVersion++ }
    /** The leveling gain being applied now to the song heard (diagnostics, tests). */
    val levelGain: Float get() = levelNow[lead]

    // The fade (fade on pause and play, the sleep timer's): a gain on the sound before the taps and the volume.
    @Volatile private var fadeTarget = 1f
    @Volatile private var fadeFramesLeft = 0L
    @Volatile private var fadeSquared = false
    private var fadeFrom = 1f
    private var fadeTotal = 0L
    @Volatile private var fadeNew = false
    /** The fade's gain now (1: none). */
    @Volatile var fadeGain = 1f; private set

    /**
     * Fades the sound to [target] (0..1) over [ms] of sound, on a squared curve as the phone's ([squared]: the gain
     * goes as the square of the way through; else straight). [ms] 0 sets it at once.
     */
    fun fadeTo(target: Float, ms: Long, squared: Boolean = true) {
        fadeTarget = target.coerceIn(0f, 1f)
        fadeSquared = squared
        fadeFramesLeft = ms * rate / 1000
        fadeNew = true
        if (ms <= 0) fadeGain = fadeTarget
    }
    private val timeline = ArrayDeque<Piece>()
    private val timelineLock = Any()
    /** Pieces the timeline is done with, for the next blocks (under [timelineLock]). */
    private val freePieces = ArrayDeque<Piece>()
    @Volatile private var written = 0L
    /** Frames of the block being written now (counted as not played until the write is done). */
    @Volatile private var inFlight = 0
    /** The last piece written (a copy, kept while the timeline empties), when [hasLast]. */
    private val lastPiece = Piece(0, 0, 0, 0.0, 0.0)
    private var hasLast = false

    private fun newPiece(outStart: Long, frames: Int, key: Long, startUs: Double, usPerFrame: Double): Piece {
        val p = freePieces.removeFirstOrNull() ?: Piece(0, 0, 0, 0.0, 0.0)
        p.outStart = outStart; p.frames = frames; p.key = key; p.startUs = startUs; p.usPerFrame = usPerFrame
        return p
    }

    private fun clearTimeline() { while (timeline.isNotEmpty()) freePieces.addLast(timeline.removeFirst()) }

    // Stats
    @Volatile var framesRendered = 0L; private set
    @Volatile var underruns = 0; private set
    @Volatile var reopens = 0; private set
    @Volatile var lastWriteStartNs = 0L; private set
    @Volatile var inWrite = false; private set
    /** Wall time the first frame of the current play went to the output (for time-to-first-sound). */
    @Volatile var firstWriteNs = 0L
    /** When sound after the last [flush] (a new song, a seek) first went to the output. */
    @Volatile var soundStartNs = 0L; private set

    /** The song and content time of the block the taps are hearing now (read inside a tap: the visualizer's sync). */
    @Volatile var blockKey = -1L; private set
    @Volatile var blockStartUs = 0.0; private set

    private val mix = FloatArray(blockFrames * 2)
    private val deckBuf = FloatArray(blockFrames * 2)
    /** The other deck's block during a blend. */
    private val deckBuf2 = FloatArray(blockFrames * 2)

    private val thread = Thread({ runRender() }, "prism-render").apply { isDaemon = true; priority = Thread.MAX_PRIORITY; start() }

    /** Starts (or carries on) sending sound to the output. */
    fun play() = lock.withLock {
        if (!output.isOpen) {
            val reopen = output.framesPlayed() > 0 || reopens > 0 || timeline.isNotEmpty() || hasLast
            if (reopen) reopenOutput("the sound output was closed while paused") else openOutput()
        }
        output.resume()
        if (!playing) resetGain = true
        playing = true
        changed.signalAll()
    }

    fun pause() = lock.withLock {
        playing = false
        output.pause()
        changed.signalAll()
    }

    val isPlaying get() = playing

    /**
     * Drops everything on its way to the device (a seek, a new song): from now on the position is [key] at [us] until
     * the new sound is heard.
     */
    fun flush(key: Long, us: Double) = lock.withLock {
        pending = key to us
        pendingFlush = true
        resetGain = true
        // The deck heard starts afresh: a blend being heard ends here, its outgoing song no longer mixed (what it had
        // queued is dropped with the rest; let go over the flush, it would come back over the new sound as a burst). One
        // that hasn't begun stays armed: after a seek in its song it still comes at its moment (or late, or not at all, as
        // the song now stands); another song can't reach it.
        blend?.let { b ->
            if (b.phase != BlendPhase.ARMED) {
                blend = null
                blendProg = -1f
                listener?.let { l -> runCatching { l.onBlendEnded(b.from, b.plan.fromKey) } }
            }
        }
        // While paused the render thread may be blocked in a write; flushing here frees it.
        if (!playing) runCatching { output.flush() }
        changed.signalAll()
    }

    /**
     * Arms a blend out of the song heard now ([lead]'s) into the one the other deck holds, at [BlendPlan.atUs] (see
     * [BlendPlan]). An earlier one that hadn't begun is replaced; false while one is being heard (it ends first).
     */
    fun armBlend(plan: BlendPlan): Boolean = lock.withLock {
        val b = blend
        if (b != null && b.phase != BlendPhase.ARMED) return false
        blend = Blend(plan, from = lead, to = 1 - lead)
        changed.signalAll()
        true
    }

    /** A blend that hasn't begun won't; one being heard lets its outgoing song go over [ms]. */
    fun cancelBlend(ms: Long = RELEASE_MS) = lock.withLock {
        val b = blend ?: return@withLock
        if (b.phase == BlendPhase.ARMED) blend = null
        else if (b.phase == BlendPhase.RUNNING) release(b, ms)
    }

    /**
     * Deck [d] is heard from now on, alone: a blend that hadn't begun won't, and one under way stops where it is (the
     * other deck's sound isn't mixed any more; the caller empties it). For a cut during a skip-blend's wait.
     */
    fun switchTo(d: Int) = lock.withLock {
        blend = null
        blendProg = -1f
        lead = d
        changed.signalAll()
    }

    /** A blend is armed (waiting for its moment) or being heard. */
    val blendArmed: Boolean get() = lock.withLock { blend?.phase == BlendPhase.ARMED }
    val blendHeard: Boolean get() = lock.withLock { blend.let { it != null && it.phase != BlendPhase.ARMED } }

    private fun dropBlend(b: Blend) {
        blend = null
        blendProg = -1f
        listener?.let { l -> runCatching { l.onBlendDropped(b.plan.fromKey, b.plan.toKey) } }
    }

    private fun release(b: Blend, ms: Long) {
        b.phase = BlendPhase.RELEASING
        b.releaseIn = b.gIn; b.releaseOut = b.gOut
        b.releaseFrames = (ms * rate / 1000).coerceAtLeast(1)
        b.releaseDone = 0
    }

    /** The song ([Pair.first], its key) and content time in µs the device is playing now, or null before anything. */
    fun position(): Pair<Long, Double>? {
        pending?.let { return it }
        val played = output.framesPlayed()
        synchronized(timelineLock) {
            while (timeline.size > 1 && timeline.first().let { it.outStart + it.frames <= played }) freePieces.addLast(timeline.removeFirst())
            val p = timeline.firstOrNull() ?: lastPiece.takeIf { hasLast } ?: return null
            val into = (played - p.outStart).coerceIn(0, p.frames.toLong())
            return p.key to p.startUs + into * p.usPerFrame
        }
    }

    /** Frames written and not played yet: the output latency, as an estimate in ms. */
    fun outputLatencyMs(): Double = (output.queuedFrames() + blockFrames) * 1000.0 / rate

    /**
     * Whether everything written has been played and no deck has more to give. Read under the engine's lock: the render
     * thread takes a block off a deck and marks it [inFlight] in one hold of it, so the last block is never between
     * the two (taken, so the deck reads as drained, but not counted yet). Lock order engine → deck, as the render thread.
     */
    fun allPlayed(): Boolean = lock.withLock {
        if (pending != null || !decks.all { it.drained }) return false
        // The block on its way first: read after the write ends, [written] already has it.
        val f = inFlight
        output.framesPlayed() >= written + f
    }

    /** Reopens the device (after it went away or the default device changed); queued sound is dropped by the caller. */
    fun reopenOutput(reason: String) = lock.withLock {
        val at = position()
        runCatching { output.close() }
        openOutput()
        reopens++
        if (playing) output.resume() else output.pause()
        at?.let { pending = it }
        listener?.let { l -> runCatching { l.onOutputReopened(reason, at) } }
    }

    /**
     * Closes the device from outside the render thread (the watch saw it stall, or the computer slept, or the devices
     * changed): a write blocked on it returns, and the render thread opens the device again ([reopenOutput]); while
     * paused, [play] does.
     */
    fun dropOutput() { runCatching { output.close() } }

    fun close() {
        running = false
        lock.withLock { changed.signalAll() }
        thread.interrupt()
        decks.forEach { it.close() }
        runCatching { output.close() }
    }

    /** Deck [d]'s frames [at] until [at] + [count] (in [buf]) are song [key]'s: its leveling gain, eased. */
    private fun level(d: Int, buf: FloatArray, at: Int, count: Int, key: Long) {
        val v = levelsVersion
        if (key != levelKey[d] || levelSeen[d] != v) { levelOf[d] = levels[key]; levelSeen[d] = v }
        val lv = levelOf[d]
        val target = lv?.gain ?: 1f
        // Another song: its own gain from its first frame (gapless, the join is where the songs meet).
        if (key != levelKey[d]) { levelKey[d] = key; levelNow[d] = target }
        if (levelNow[d] == target && target == 1f) return
        val from = levelNow[d]
        val k = if (from == target) 0f else minOf(1f, count / ((lv?.rampSec ?: 0.1f) * rate))
        val to = from + (target - from) * k
        val step = (to - from) / count
        for (i in 0 until count) {
            val g = from + step * (i + 1)
            buf[2 * (at + i)] *= g; buf[2 * (at + i) + 1] *= g
        }
        levelNow[d] = if (kotlin.math.abs(to - target) < 1e-4f) target else to
    }

    /**
     * An armed blend, in a block of [frames] the deck heard gave (in [deckBuf], its pieces in [piecesA] from output frame
     * [start]): begins at the frame its moment comes, when the incoming deck has sound enough for the rest of the block
     * (else it waits, and starts later and shorter). Under the engine's lock: it only takes the incoming deck's sound (into
     * [deckBuf] from the moment, its pieces in [piecesB]); the outgoing block moves to [deckBuf2]. Returns the frame of the
     * block it begins at, or -1 for not yet (or dropped).
     */
    private fun startBlend(b: Blend, frames: Int): Int {
        val plan = b.plan
        // The frame of the block where the moment comes (or came: a block after it, the start is late), and how late.
        var split = -1
        var late = 0L
        val a = piecesA
        for (i in 0 until a.size) {
            val off = a.off[i]; val pUs = a.us[i]; val pn = a.n[i]; val per = a.per[i]
            if (a.key[i] != plan.fromKey) { split = off; late = Long.MAX_VALUE; break }
            if (plan.atUs < 0) { split = off; break }
            val endUs = pUs + pn * per
            if (endUs <= plan.atUs) continue
            if (pUs >= plan.atUs) {
                split = off
                late = ((pUs - plan.atUs) / per).toLong()
            } else split = off + kotlin.math.ceil((plan.atUs - pUs) / per).toInt().coerceIn(0, pn)
            break
        }
        if (split < 0 || split > frames) return -1
        val incoming = decks[b.to]
        val need = frames - split
        if (incoming.readyFrames < maxOf(need, READY_FRAMES) && !(incoming.drained && incoming.readyFrames >= need)) return -1
        val left = if (late == Long.MAX_VALUE) -1 else plan.lengthFrames - late
        if (left <= 0 || left < plan.minFrames) {
            dropBlend(b)
            return -1
        }
        // Frames up to the moment are the outgoing song alone; from it, both. The outgoing block moves to [deckBuf2].
        System.arraycopy(deckBuf, 0, deckBuf2, 0, frames * 2)
        java.util.Arrays.fill(deckBuf, 0, frames * 2, 0f)
        incomingGot = incoming.pull(deckBuf, split, need, piecesB)
        b.phase = BlendPhase.RUNNING
        b.prog = 0.0
        b.step = 1.0 / left
        b.gIn = 0f; b.gOut = 1f
        lead = b.to
        listener?.let { l -> runCatching { l.onBlendStarted(plan.fromKey, plan.toKey, b.to, late) } }
        // (A short read, which the readiness check rules out, would leave silence after it; the next block carries on.)
        return split
    }
    private var incomingGot = 0

    /** How loud [buf]'s first [frames] frames are (dBFS, RMS of both sides); NaN for none. */
    private fun dbOf(buf: FloatArray, from: Int, frames: Int): Float {
        if (frames <= 0) return Float.NaN
        var s = 0.0
        for (i in from * 2 until (from + frames) * 2) s += buf[i] * buf[i]
        val rms = kotlin.math.sqrt(s / (frames * 2))
        return if (rms <= 1e-9) -180f else (20 * kotlin.math.log10(rms)).toFloat()
    }

    /**
     * Mixes a blend's frames [from] until [to] of the block: [deckBuf] holds the incoming deck's sound, [deckBuf2] the
     * outgoing one's; the gains go along [Blend.plan]'s law, eased linearly across the block (or the release's straight
     * line). Ends the blend when it's through.
     */
    private fun mixBlend(b: Blend, from: Int, to: Int, outFrames: Int) {
        val n = to - from
        if (n <= 0) return
        val outDb = dbOf(deckBuf2, from, minOf(n, outFrames - from))
        val inDb = dbOf(deckBuf, from, n)
        val g0In: Float; val g0Out: Float; val g1In: Float; val g1Out: Float
        // The gains ease over the frames left of it in this block ([k]; the blend may end part-way, sample-exact) and hold after.
        val k: Int
        if (b.phase == BlendPhase.RELEASING) {
            // From the gains it stood at, straight to the incoming song alone.
            val fi = b.releaseIn; val fo = b.releaseOut
            k = minOf(n.toLong(), (b.releaseFrames - b.releaseDone).coerceAtLeast(1)).toInt()
            b.releaseDone = minOf(b.releaseFrames, b.releaseDone + k)
            val x1 = b.releaseDone.toFloat() / b.releaseFrames
            g0In = b.gIn; g0Out = b.gOut
            g1In = fi + (1f - fi) * x1; g1Out = fo * (1f - x1)
        } else {
            k = minOf(n, kotlin.math.ceil((1.0 - b.prog) / b.step - 1e-6).toInt().coerceAtLeast(1))
            b.plan.law.gains(b.prog.toFloat().coerceIn(0f, 1f), outDb, inDb, lawOut)
            g0In = lawOut[0]; g0Out = lawOut[1]
            b.prog = if (k < n) 1.0 else minOf(1.0, b.prog + b.step * n)
            b.plan.law.gains(b.prog.toFloat(), outDb, inDb, lawOut)
            g1In = lawOut[0]; g1Out = lawOut[1]
        }
        for (i in 0 until n) {
            val x = minOf(1f, (i + 1).toFloat() / k)
            val gi = g0In + (g1In - g0In) * x
            val go = g0Out + (g1Out - g0Out) * x
            val j = 2 * (from + i)
            mix[j] = deckBuf[j] * gi + deckBuf2[j] * go
            mix[j + 1] = deckBuf[j + 1] * gi + deckBuf2[j + 1] * go
        }
        b.gIn = g1In; b.gOut = g1Out
        val over = if (b.phase == BlendPhase.RELEASING) b.releaseDone >= b.releaseFrames else b.prog >= 1.0
        if (over) blendProg = -1f else setBlendNow(b.plan.fromKey, if (b.phase == BlendPhase.RELEASING) 1f else b.prog.toFloat())
        if (over) {
            blend = null
            listener?.let { l -> runCatching { l.onBlendEnded(b.from, b.plan.fromKey) } }
        }
    }

    /** The fade on the mixed block. */
    private fun fade(frames: Int) {
        if (fadeNew) { fadeNew = false; fadeFrom = fadeGain; fadeTotal = fadeFramesLeft }
        val left = fadeFramesLeft
        if (left <= 0) {
            val g = fadeGain
            if (g != 1f) for (i in 0 until frames * 2) mix[i] *= g
            return
        }
        val total = fadeTotal.coerceAtLeast(1)
        val target = fadeTarget
        for (i in 0 until frames) {
            val done = (total - left + i + 1).coerceAtMost(total).toFloat() / total
            val w = if (fadeSquared) (if (target < fadeFrom) 1 - (1 - done) * (1 - done) else done * done) else done
            val g = fadeFrom + (target - fadeFrom) * w
            mix[2 * i] *= g; mix[2 * i + 1] *= g
        }
        val nowLeft = (left - frames).coerceAtLeast(0)
        fadeFramesLeft = nowLeft
        val done = (total - nowLeft).toFloat() / total
        val w = if (fadeSquared) (if (target < fadeFrom) 1 - (1 - done) * (1 - done) else done * done) else done
        fadeGain = if (nowLeft == 0L) target else fadeFrom + (target - fadeFrom) * w
    }

    private fun openOutput() {
        output.open()
        written = output.framesPlayed()
        synchronized(timelineLock) { clearTimeline() }
    }

    // ---------------------------------------------------------------- render thread

    // Reused every block (render thread): the two decks' pieces, a law's two gains.
    private val piecesA = PieceList()
    private val piecesB = PieceList()
    private val lawOut = FloatArray(2)

    /** Tests: called on the render thread where each deck's leveling and effects run (outside the engine's and decks' locks). */
    internal var onDeckWork: ((deck: Int) -> Unit)? = null
    /** Whether the calling thread holds the engine's lock (tests). */
    internal val lockHeldHere: Boolean get() = lock.isHeldByCurrentThread
    /** The render thread's id (tests: what it allocates). */
    internal val renderThreadId: Long get() = thread.id

    /** Deck [d]'s leveling and Automix's effects on its [list] of pieces in [buf]. Outside every lock. */
    private fun work(d: Int, buf: FloatArray, list: PieceList) {
        onDeckWork?.invoke(d)
        val fx = deckFx[d]
        for (i in 0 until list.size) {
            level(d, buf, list.off[i], list.n[i], list.key[i])
            fx.process(buf, list.off[i], list.n[i], list.key[i], list.us[i], list.per[i])
        }
    }

    /** The timeline gets [list]'s pieces before frame [limit] of the block (cut there), the block starting at [start]. */
    private fun note(list: PieceList, start: Long, limit: Int) {
        for (i in 0 until list.size) {
            val off = list.off[i]
            if (off >= limit) break
            val n = minOf(list.n[i], limit - off)
            timeline.addLast(newPiece(start + off, n, list.key[i], list.us[i], list.per[i]))
        }
    }

    private fun runRender() {
        var failures = 0
        var dry = false
        var prebufferSinceNs = 0L
        while (running) {
            var frames: Int
            // What this block is: the deck heard alone (ONE), a blend beginning at [split] (STARTED), or one under way.
            var mode = MODE_ONE
            var b: Blend? = null
            var split = 0
            var got = 0
            var l: Int
            var start: Long
            lock.lock()
            try {
                while (running && !playing) { try { changed.await() } catch (_: InterruptedException) {} }
                if (!running) return
                if (pendingFlush) {
                    pendingFlush = false
                    runCatching { output.flush() }
                    written = output.framesPlayed()
                    synchronized(timelineLock) { clearTimeline(); hasLast = false }
                }
                // After a flush (a new song, a seek), a little sound is gathered first, so the first range's end
                // doesn't make it stutter: [prebufferFrames] ready, or the song has no more, or a second has passed.
                if (pending != null) {
                    val d0 = decks[lead]
                    val ready = d0.readyFrames
                    if (ready == 0) prebufferSinceNs = 0
                    else if (ready < prebufferFrames && !d0.drained) {
                        if (prebufferSinceNs == 0L) prebufferSinceNs = System.nanoTime()
                        if (System.nanoTime() - prebufferSinceNs < 1_000_000_000L) {
                            try { changed.awaitNanos(5_000_000) } catch (_: InterruptedException) {}
                            continue
                        }
                    }
                }
                // Only the sound is taken here (each deck's own lock held just for the copy): leveling, the effects
                // and the mixing run after both locks are let go.
                java.util.Arrays.fill(mix, 0f)
                start = written
                l = lead
                piecesA.clear(); piecesB.clear()
                frames = decks[l].pull(deckBuf, 0, blockFrames, piecesA)
                b = blend
                if (b != null && b.phase == BlendPhase.ARMED && frames == 0 && decks[l].drained) {
                    // The song it was to leave ended before its moment came: the incoming one carries on at once.
                    lead = b.to
                    blend = null
                    listener?.let { li ->
                        runCatching { li.onBlendStarted(b.plan.fromKey, b.plan.toKey, b.to, b.plan.lengthFrames) }
                        runCatching { li.onBlendEnded(b.from, b.plan.fromKey) }
                    }
                    continue
                }
                if (frames > 0 && b != null) {
                    if (b.phase == BlendPhase.ARMED) {
                        split = startBlend(b, frames)
                        if (split >= 0) { mode = MODE_STARTED; got = incomingGot }
                    } else {
                        // The incoming song is in [deckBuf]; the outgoing one, as much as it has, under it.
                        java.util.Arrays.fill(deckBuf2, 0, frames * 2, 0f)
                        got = decks[b.from].pull(deckBuf2, 0, frames, piecesB)
                        // The outgoing song is over before the blend: the incoming one comes up the rest of the way now.
                        if (got < frames && b.phase == BlendPhase.RUNNING && !b.rushing && decks[b.from].drained) {
                            b.rushing = true
                            b.step = maxOf(b.step, (1.0 - b.prog) / (RUSH_MS * rate / 1000))
                        }
                        mode = MODE_RUNNING
                    }
                }
                if (frames == 0) {
                    // A seek to the end (or past it): the song ended with no sound after the flush. It's over.
                    if (pending != null && decks.all { it.drained } && decks.any { it.finished }) pending = null
                    // Nothing ready: the device runs dry (it plays silence and its position stops). Wait for a deck.
                    // An underrun is counted once, and only mid-sound (not while a song is still opening).
                    if (!dry && pending == null && decks.any { !it.drained }) {
                        underruns++
                        val at = if (hasLast) lastPiece.key to lastPiece.startUs + lastPiece.frames * 1e6 / rate else null
                        listener?.let { li -> runCatching { li.onUnderrun(at) } }
                    }
                    dry = true
                    try { changed.awaitNanos(5_000_000) } catch (_: InterruptedException) {}
                    continue
                }
                dry = false
                inFlight = frames
                if (pending != null) { pending = null; soundStartNs = System.nanoTime() }
            } finally { lock.unlock() }

            // Each deck's leveling and effects, then the mix: no lock held, so a decode thread never waits on them.
            when (mode) {
                MODE_STARTED -> {
                    val bl = b!!
                    work(l, deckBuf2, piecesA)
                    work(bl.to, deckBuf, piecesB)
                    System.arraycopy(deckBuf2, 0, mix, 0, split * 2)
                    lock.withLock { mixIf(bl, split, split + got, frames) }
                }
                MODE_RUNNING -> {
                    val bl = b!!
                    work(l, deckBuf, piecesA)
                    work(bl.from, deckBuf2, piecesB)
                    lock.withLock { mixIf(bl, 0, frames, got) }
                }
                else -> {
                    work(l, deckBuf, piecesA)
                    System.arraycopy(deckBuf, 0, mix, 0, frames * 2)
                }
            }

            if (mode == MODE_STARTED && split == 0) { blockKey = piecesB.key[0]; blockStartUs = piecesB.us[0] }
            else if (piecesA.size > 0) { blockKey = piecesA.key[0]; blockStartUs = piecesA.us[0] }
            fade(frames)
            run {
                val st = stages
                for (i in 0 until st.size) { val s = try { st[i] } catch (_: IndexOutOfBoundsException) { break }; runCatching { s.process(mix, frames, rate) } }
                val tp = taps
                for (i in 0 until tp.size) { val t = try { tp[i] } catch (_: IndexOutOfBoundsException) { break }; runCatching { t.onSound(mix, frames, rate) } }
            }
            // The player's volume, ramped across the block, then the limiter.
            val target = if (silent) 0f else volume.coerceIn(0f, 1f)
            if (resetGain) { resetGain = false; gainNow = Float.NaN }
            if (gainNow.isNaN()) gainNow = target
            val step = (target - gainNow) / frames
            for (i in 0 until frames) {
                val g = gainNow + step * (i + 1)
                mix[2 * i] = SoftLimiter.apply(mix[2 * i] * g)
                mix[2 * i + 1] = SoftLimiter.apply(mix[2 * i + 1] * g)
            }
            gainNow = target

            try {
                // The start time first: the watch reads inWrite, then the time.
                lastWriteStartNs = System.nanoTime(); inWrite = true
                if (firstWriteNs == 0L) firstWriteNs = lastWriteStartNs
                output.write(mix, frames)
                failures = 0
            } catch (e: Exception) {
                inWrite = false; inFlight = 0
                if (!running) return
                // Paused meanwhile: Play opens it again.
                if (!playing) continue
                // The device went away (unplugged, default changed, woke from sleep): open it again and carry on.
                failures++
                val ok = runCatching { reopenOutput("the sound output stopped (${e.message})") }
                if (ok.isFailure) {
                    listener?.let { li -> runCatching { li.onOutputFailed(ok.exceptionOrNull() as? Exception ?: e) } }
                    try { Thread.sleep(minOf(5000L, 500L * failures)) } catch (_: InterruptedException) {}
                }
                continue
            } finally { inWrite = false }
            val played = output.framesPlayed()
            synchronized(timelineLock) {
                // What the device has passed goes back to the pool (position() trims too, when it's asked).
                while (timeline.size > 1 && timeline.first().let { it.outStart + it.frames <= played }) freePieces.addLast(timeline.removeFirst())
                if (mode == MODE_STARTED) { note(piecesA, start, split); note(piecesB, start, frames) }
                else note(piecesA, start, frames)
                timeline.lastOrNull()?.let { p ->
                    lastPiece.outStart = p.outStart; lastPiece.frames = p.frames; lastPiece.key = p.key
                    lastPiece.startUs = p.startUs; lastPiece.usPerFrame = p.usPerFrame; hasLast = true
                }
            }
            written += frames
            inFlight = 0
            framesRendered += frames
        }
    }

    /** [b]'s frames [from] until [to], if it's still the blend (a flush or a cut may have ended it meanwhile: then the deck heard alone). */
    private fun mixIf(b: Blend, from: Int, to: Int, outFrames: Int) {
        if (blend === b) mixBlend(b, from, to, outFrames)
        else System.arraycopy(deckBuf, from * 2, mix, from * 2, (to - from) * 2)
    }

    companion object {
        /** A blend let go while heard ([cancelBlend]: its outgoing song failed): that song goes over this long (the phone's SKIP_FADE_MS). */
        const val RELEASE_MS = 150L
        /** The outgoing song over before its blend is: the incoming one comes up the rest of the way over this long (the phone's RUSH_MS). */
        const val RUSH_MS = 700L
        /** A blend begins only with this much of the incoming song ready (100 ms), so its first frames can't run dry. */
        const val READY_FRAMES = 4800
        private const val MODE_ONE = 0
        private const val MODE_STARTED = 1
        private const val MODE_RUNNING = 2
    }
}
