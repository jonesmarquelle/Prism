package desktop.player

import java.io.InterruptedIOException
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** An opened song on its way to a deck: its decoder (already at its start position) and what to call it. */
class Track(
    /** Unique per opening; the player maps it to the queue entry. */
    val key: Long,
    val decoder: Decoder,
    /** For Stats for nerds: "itag 251 opus 160 kbps 48 kHz". */
    val format: String = decoder.codec,
    /** Called once when the deck is done with it (closes the network reader). */
    private val onClose: () -> Unit = {},
) {
    @Volatile private var closed = false
    fun close() {
        if (closed) return
        closed = true
        runCatching { decoder.close() }
        runCatching { onClose() }
    }
}

/**
 * A step on one song's own sound, in place, before skip silence and speed & pitch (Sing takes the song's voice out
 * here, desktop.sing.VocalStage): [frames] stereo frames of song [key], the first at content time [startUs], at the
 * deck's rate. Called on the deck's decode thread, outside the deck's lock (the mixer never waits for it).
 */
fun interface SongStage {
    fun process(data: FloatArray, frames: Int, key: Long, startUs: Double)
}

/** What a deck tells its owner. Called on the deck's decode thread. */
interface DeckListener {
    /** [key]'s decoder reached its end (the sound may still be on its way out). */
    fun onDecodedToEnd(deck: Deck, key: Long) {}
    /** Decoding moved on from one song to [key] (gapless). */
    fun onNextTaken(deck: Deck, key: Long) {}
    /** [key] failed while decoding, after [decodedUs] of it was decoded. */
    fun onDecodeError(deck: Deck, key: Long, error: Exception, decodedUs: Long) {}
    /** [key] was decoded whole, from its start to its end, and measured ([LoudnessMeter]). */
    fun onMeasured(deck: Deck, key: Long, loudness: Measured) {}
}

/**
 * One deck: a decode thread that turns its song (and then the next one, gaplessly) into stereo float at the output
 * rate and keeps up to [capacityFrames] of it ready for the mixer. The player has two (A and B), so a later crossfade
 * or Mix can run two songs at once; today one plays.
 *
 * Gapless: when a song's decoder ends and the next song is set ([setNext]), decoding carries straight on into it. At
 * the same sample rate the two run through one resampler as one stream, so the join has no gap and no overlap.
 */
class Deck(val name: String, val outRate: Int = 48000, private val capacityFrames: Int = 48000 * 3 / 2) {
    /**
     * A piece of sound for the mixer: [frames] frames of [key], the first at content time [startUs], each frame
     * [usPerFrame] of the song further on (more than a frame's length when it plays faster).
     */
    class Block(val data: FloatArray, val frames: Int, val key: Long, val startUs: Double, val usPerFrame: Double) {
        var read = 0
    }

    /** Where an input frame range of the resampler came from. */
    private class Segment(val inputStart: Long, val key: Long, val contentStart: Long, val rate: Int)

    @Volatile var listener: DeckListener? = null
    /** The step on each song's own sound ([SongStage]; Sing), or null. */
    @Volatile var songStage: SongStage? = null
    /** While the decode thread is in the lock with a [songStage]: the pieces it collects for it, taken outside the lock. */
    private var staged: ArrayList<Staged>? = null
    private class Staged(val data: FloatArray, val n: Int, val key: Long, val us: Double)
    /** Sound is out at the [songStage] and comes back to the queue next: the deck isn't drained meanwhile. */
    private var inStage = false
    /** A next song set after the current one ended ([setNext]): the decode thread takes it (Sing's step lives there). */
    private var takeLate = false

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val blocks = ArrayDeque<Block>()
    private var queued = 0
    private var current: Track? = null
    private var next: Track? = null
    private var currentEnded = false
    private var failed = false
    private var gen = 0L
    private var resampler: Resampler? = null
    private val segments = ArrayList<Segment>()
    /** Content frame the next decoded chunk of the current song should start at (a gap in it starts a segment). */
    private var expectFrame = Long.MIN_VALUE
    /** Where decoding of the current song has got to (its own rate); -1: not known yet (a song loaded part-way in). */
    private var decodedEndFrame = -1L
    /** A song the deck took as its next one that mustn't be heard after all ([stopBefore]). */
    private var fenced: Long? = null
    /** A seek of the current song the decode thread still has to do. */
    private var pendingSeek: Long? = null
    @Volatile private var running = true

    // After the resampler: skip silence and speed & pitch (each left out while it changes nothing), and the meter.
    /** Skip silence: what each song is, and whether it's on at all ([setSilence]). */
    val trim = SilenceTrim(outRate)
    private var trimOn = false
    private var speedPitch: SpeedPitch? = null
    private var meter: LoudnessMeter? = null
    private var meterKey = Long.MIN_VALUE
    private var meterWhole = false
    /**
     * The current song was decoded to its end with nothing next: what skip silence and speed & pitch still hold goes
     * out only once the queue runs low ([pull]), so a next song set late still joins the same stream, gaplessly.
     */
    private var endPending = false

    private val thread = Thread({ runDecoder() }, "prism-deck-$name").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1; start() }

    /** The song decoding now. */
    val currentKey: Long? get() = lock.withLock { current?.key }
    val nextKey: Long? get() = lock.withLock { next?.key }
    val currentTrack: Track? get() = lock.withLock { current }

    /** Nothing more will come: the last song was decoded to its end (or failed) and all of it was taken. */
    val drained: Boolean get() = lock.withLock {
        if (fenced != null) blocks.all { it.key == fenced }
        else (current == null || (currentEnded || failed) && next == null) && blocks.isEmpty() && !endPending && !inStage
    }

    /** The current song was decoded to its end, nothing follows, and all of it was taken (not just an empty deck). */
    val finished: Boolean get() = lock.withLock { current != null && currentEnded && next == null && blocks.isEmpty() && !endPending && !inStage }

    /** Frames ready for the mixer. */
    val readyFrames: Int get() = lock.withLock { if (fenced == null) queued else blocks.filter { it.key != fenced }.sumOf { it.frames - it.read } }

    /** Plays [track] from where its decoder stands, dropping everything else on this deck. */
    fun load(track: Track) = command {
        current?.close(); next?.close()
        current = track; next = null
        restart()
        decodedEndFrame = -1
    }

    /** The song to carry on with when the current one ends (null: none). An earlier next is closed. */
    fun setNext(track: Track?) = lock.withLock {
        if (next === track) return
        next?.close()
        next = track
        if (track != null && current != null && currentEnded && !failed && fenced == null) {
            // Late: the current one already ended; the decode thread takes it now (the mixer is waiting), where a song
            // step runs. Not behind a song that was let go ([stopBefore]): its sound stays fenced, so this one stays next
            // and the player starts it from there.
            takeLate = true
        }
        changed.signalAll()
    }

    /** Takes the next song back off the deck without closing it (to play it at once instead), or null. */
    fun detachNext(): Track? = lock.withLock { next.also { next = null } }

    /**
     * Seeks the current song to content frame [frame] (at the decoder's own rate). The decoder itself is moved on the
     * decode thread (it may wait for the network there, and a decoder is only ever touched by one thread).
     */
    fun seek(frame: Long) = command {
        restart()
        pendingSeek = frame
        decodedEndFrame = frame
    }

    /**
     * The deck already took [key] as its next song (it's decoding it behind the current one), and it isn't next any
     * more: the current song's sound is let out, and [key]'s isn't. The deck then reads as drained, and the player
     * starts what is next now.
     */
    fun stopBefore(key: Long) = lock.withLock {
        if (current?.key != key) return
        fenced = key
        changed.signalAll()
    }

    /**
     * After the current song failed mid-way: carry on with [track] (the same song opened again, already positioned
     * where decoding stopped), keeping the sound already queued so nothing is heard.
     */
    fun continueWith(track: Track) = lock.withLock {
        val old = current
        current = track
        if (old !== track) old?.close()
        failed = false; currentEnded = false
        gen++
        expectFrame = Long.MIN_VALUE
        changed.signalAll()
    }

    /**
     * The speed and pitch for what is decoded from now on (sound already decoded keeps the old ones: the player seeks
     * to where it is to hear the change at once). 1× and no shift: left out of the chain.
     */
    fun setSpeedPitch(speed: Double, semitones: Int) = lock.withLock {
        val now = speedPitch
        if (now == null && !SpeedPitch.changes(speed, semitones)) return@withLock
        if (now != null && now.speed == speed && now.semitones == semitones) return@withLock
        speedPitch = if (SpeedPitch.changes(speed, semitones)) SpeedPitch(outRate, speed, semitones) else null
    }

    /**
     * Eases the speed to [speed] over [overMs] of the song, in place, keeping what is buffered (a beat-matched song back
     * to its own tempo after a blend); where it can't ease (no stretch running, another pitch), as [setSpeedPitch].
     */
    fun glideSpeed(speed: Double, semitones: Int, overMs: Long) = lock.withLock {
        val now = speedPitch
        if (now != null && now.semitones == semitones && now.canGlide) now.glideTo(speed, overMs * outRate / 1000)
        else setSpeedPitch(speed, semitones)
    }

    /** Skip silence on or off for what is decoded from now on (what each song is: [SilenceTrim.kindOf]). */
    fun setSilence(on: Boolean) = lock.withLock {
        if (trimOn == on) return@withLock
        trimOn = on
        trim.reset()
    }

    /** Empties the deck. */
    fun clear() = command {
        current?.close(); next?.close()
        current = null; next = null
        restart()
    }

    /** Where decoding of the current song has got to, in microseconds. */
    fun decodedUs(): Long = lock.withLock {
        val r = current?.decoder?.sampleRate ?: return 0
        if (decodedEndFrame < 0) -1 else decodedEndFrame * 1_000_000L / r
    }

    /**
     * Takes up to [frames] frames into [dst] (interleaved, from [offset] frames in) for the mixer; [onPiece] hears each
     * piece's key, content time and frame count, in order. Returns the frames taken (0: nothing ready).
     */
    fun pull(dst: FloatArray, offset: Int, frames: Int, onPiece: (key: Long, startUs: Double, frames: Int, usPerFrame: Double) -> Unit): Int =
        pullEach(dst, offset, frames) { _, key, us, n, per -> onPiece(key, us, n, per) }

    /**
     * The same for the render thread: each piece goes in [into] (where it starts in [dst], counted in frames), with
     * nothing made; the deck's lock is held only while the sound is copied.
     */
    fun pull(dst: FloatArray, offset: Int, frames: Int, into: PieceList): Int =
        pullEach(dst, offset, frames) { at, key, us, n, per -> into.add(at, key, us, n, per) }

    private inline fun pullEach(dst: FloatArray, offset: Int, frames: Int, onPiece: (at: Int, key: Long, startUs: Double, frames: Int, usPerFrame: Double) -> Unit): Int {
        lock.withLock {
            // The last of the song: what the stages still hold comes out now (nothing came to follow it).
            if (endPending && next == null && queued < frames && !inStage) { endPending = false; endStream() }
            var got = 0
            val f = fenced
            while (got < frames && blocks.isNotEmpty()) {
                val b = blocks.first()
                if (f != null && b.key == f) break
                val n = minOf(frames - got, b.frames - b.read)
                System.arraycopy(b.data, b.read * 2, dst, (offset + got) * 2, n * 2)
                onPiece(offset + got, b.key, b.startUs + b.read * b.usPerFrame, n, b.usPerFrame)
                b.read += n; got += n
                if (b.read == b.frames) blocks.removeFirst()
            }
            queued -= got
            if (got > 0) changed.signalAll()
            return got
        }
    }

    /** Whether the calling thread holds the deck's lock (tests: the mixer's work and a song step run outside it). */
    internal val lockHeldHere: Boolean get() = lock.isHeldByCurrentThread

    fun close() {
        running = false
        lock.withLock { current?.close(); next?.close(); current = null; next = null; changed.signalAll() }
        thread.interrupt()
    }

    // ---------------------------------------------------------------- inside the lock

    private inline fun command(block: () -> Unit) {
        lock.withLock { block() }
        // A decode thread waiting on the network for the old position is woken (its result is dropped by [gen]).
        thread.interrupt()
    }

    private fun restart() {
        pendingSeek = null
        takeLate = false
        blocks.clear(); queued = 0
        trim.reset(); speedPitch?.reset()
        // A stretch eased back to 1× and no shift ([glideSpeed]) has nothing left to do: out of the chain from here.
        speedPitch?.let { if (!SpeedPitch.changes(it.speed, it.semitones)) speedPitch = null }
        meter = null; meterKey = Long.MIN_VALUE
        endPending = false
        currentEnded = false; failed = false
        resampler = null; segments.clear()
        expectFrame = Long.MIN_VALUE
        fenced = null
        gen++
        changed.signalAll()
    }

    private fun takeNext() {
        val n = next ?: return
        val old = current
        current = n; next = null
        currentEnded = false; failed = false; pendingSeek = null
        expectFrame = Long.MIN_VALUE
        decodedEndFrame = 0
        // A song set late carries on the same stream through skip silence and speed & pitch.
        endPending = false
        if (old !== n) old?.close()
        val r = resampler
        if (r != null && r.inRate != n.decoder.sampleRate) { push(r.flush()); resampler = null; segments.clear() }
        listener?.let { l -> runCatching { l.onNextTaken(this, n.key) } }
    }

    /** Adds resampled frames to the queue, split by the songs they came from. */
    private fun push(out: FloatArray) {
        val r = resampler ?: return
        val frames = out.size / 2
        if (frames == 0) return
        var o0 = r.outputFrames - frames
        var done = 0
        while (done < frames) {
            val t = r.inputTimeOf(o0)
            val segIndex = segments.indexOfLast { it.inputStart <= Math.floor(t).toLong() }.coerceAtLeast(0)
            val seg = segments[segIndex]
            val nextSeg = segments.getOrNull(segIndex + 1)
            val limit = nextSeg?.let { (r.firstOutputAt(it.inputStart) - o0).toInt() } ?: (frames - done)
            val n = minOf(frames - done, maxOf(1, limit))
            val data = out.copyOfRange(done * 2, (done + n) * 2)
            val us = (t - seg.inputStart + seg.contentStart) * 1e6 / seg.rate
            feed(data, n, seg.key, us)
            done += n; o0 += n
        }
        // Segments no output needs any more.
        val now = r.inputTimeOf(r.outputFrames)
        while (segments.size > 1 && segments[1].inputStart <= now) segments.removeAt(0)
    }

    /** Resampled sound on to the meter, then through skip silence and speed & pitch (when on) into the queue. */
    private fun feed(data: FloatArray, n: Int, key: Long, us: Double) {
        measure(data, n, key, us)
        staged?.let { it += Staged(data, n, key, us); return }
        songStage?.let { st -> runCatching { st.process(data, n, key, us) } }
        onward(data, n, key, us)
    }

    /** Through skip silence and speed & pitch (when on) into the queue. */
    private fun onward(data: FloatArray, n: Int, key: Long, us: Double) {
        val sp = speedPitch
        if (!trimOn && sp == null) { add(data, n, key, us, 1e6 / outRate); return }
        val onward: (TimedPiece) -> Unit = if (sp == null) { p -> add(p) } else { p -> sp.process(p.data, p.frames, p.key, p.startUs) { add(it) } }
        if (trimOn) trim.process(data, n, key, us, onward) else onward(TimedPiece(data, n, key, us, 1e6 / outRate))
    }

    private fun add(p: TimedPiece) = add(p.data, p.frames, p.key, p.startUs, p.usPerFrame)

    private fun add(data: FloatArray, n: Int, key: Long, us: Double, usPerFrame: Double) {
        if (n <= 0) return
        blocks.addLast(Block(data, n, key, us, usPerFrame))
        queued += n
    }

    /** Nothing follows on this deck: what skip silence and speed & pitch still hold goes out (and the meter's song is done). */
    private fun endStream() {
        endMeter()
        val sp = speedPitch
        val onward: (TimedPiece) -> Unit = if (sp == null) { p -> add(p) } else { p -> sp.process(p.data, p.frames, p.key, p.startUs) { add(it) } }
        if (trimOn) trim.finish(onward)
        sp?.finish { add(it) }
    }

    private fun measure(data: FloatArray, n: Int, key: Long, us: Double) {
        if (key != meterKey) {
            endMeter()
            meterKey = key
            // Only a song decoded from its start is measured whole.
            meterWhole = us < 10_000.0
            meter = if (meterWhole) LoudnessMeter(outRate) else null
        }
        meter?.feed(data, n)
    }

    private fun endMeter() {
        val m = meter ?: return
        meter = null
        val key = meterKey
        meterKey = Long.MIN_VALUE
        if (!meterWhole) return
        m.result()?.let { r -> listener?.let { l -> runCatching { l.onMeasured(this, key, r) } } }
    }

    // ---------------------------------------------------------------- decode thread

    private fun runDecoder() {
        val pieces = ArrayList<Staged>()
        while (running) {
            var track: Track
            var myGen: Long
            var seekTo: Long?
            lock.lock()
            try {
                while (running && !takeLate && (current == null || currentEnded || failed || queued >= capacityFrames || current?.key == fenced)) {
                    try { changed.await() } catch (_: InterruptedException) {}
                }
                if (!running) return
                if (takeLate) {
                    // The next song set late ([setNext]): taken here, a rate change's last resampled sound staged like any.
                    takeLate = false
                    val g = gen
                    val st = songStage
                    if (next != null && current != null && currentEnded && !failed && fenced == null) {
                        if (st != null) staged = pieces
                        try { takeNext() } finally { staged = null }
                    }
                    if (st != null && pieces.isNotEmpty()) {
                        inStage = true
                        lock.unlock()
                        try { for (p in pieces) runCatching { st.process(p.data, p.n, p.key, p.us) } } finally { lock.lock() }
                        inStage = false
                        if (gen == g) for (p in pieces) onward(p.data, p.n, p.key, p.us)
                        pieces.clear()
                    }
                    changed.signalAll()
                    continue
                }
                track = current!!
                myGen = gen
                seekTo = pendingSeek
            } finally { lock.unlock() }
            Thread.interrupted() // a command's wake-up meant for the wait above
            val chunk = try {
                if (seekTo != null) {
                    track.decoder.seek(seekTo)
                    lock.withLock { if (gen == myGen && pendingSeek == seekTo) pendingSeek = null }
                    continue
                }
                track.decoder.read()
            } catch (e: InterruptedIOException) {
                continue // a command changed things; look again
            } catch (e: Exception) {
                lock.withLock {
                    if (gen != myGen) return@withLock
                    failed = true
                    val at = if (decodedEndFrame < 0) -1 else decodedEndFrame * 1_000_000L / track.decoder.sampleRate
                    listener?.let { l -> runCatching { l.onDecodeError(this, track.key, e, at) } }
                }
                continue
            }
            val stage = songStage
            lock.withLock {
                if (gen != myGen || current !== track) return@withLock
                if (chunk == null) {
                    currentEnded = true
                    listener?.let { l -> runCatching { l.onDecodedToEnd(this, track.key) } }
                    // The resampler's last sound (a rate change, or the end) goes through the song step outside the lock too.
                    if (stage != null) { staged = pieces; inStage = true }
                    try {
                        // A let-go song's end doesn't take the next one either (see [setNext]).
                        if (next != null && fenced == null) takeNext()
                        else {
                            resampler?.let { push(it.flush()); resampler = null; segments.clear() }
                            endMeter()
                            // Left in the stages until the queue runs low ([pull]): a late next song still joins gaplessly.
                            if (trimOn || speedPitch != null) endPending = true
                        }
                    } finally { staged = null; if (pieces.isEmpty()) inStage = false }
                    return@withLock
                }
                val rate = track.decoder.sampleRate
                val r = resampler ?: Resampler(rate, outRate).also { resampler = it }
                if (chunk.startFrame != expectFrame || segments.isEmpty()) segments += Segment(r.inputFrames, track.key, chunk.startFrame, rate)
                expectFrame = chunk.startFrame + chunk.frames
                decodedEndFrame = expectFrame
                if (stage != null) { staged = pieces; inStage = true }
                try { push(r.process(chunk.data, chunk.frames)) } finally { staged = null; if (pieces.isEmpty()) inStage = false }
            }
            // The song step runs outside the lock; what it hands back goes on only if nothing moved meanwhile (a seek).
            // (Not [current]: the song's end may have taken the next one, and its last sound is still this song's.)
            if (stage != null && pieces.isNotEmpty()) {
                for (p in pieces) runCatching { stage.process(p.data, p.n, p.key, p.us) }
                lock.withLock {
                    if (gen == myGen) for (p in pieces) onward(p.data, p.n, p.key, p.us)
                    inStage = false
                    changed.signalAll()
                }
                pieces.clear()
            }
        }
    }
}
