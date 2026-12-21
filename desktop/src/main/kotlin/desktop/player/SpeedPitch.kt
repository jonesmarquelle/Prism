package desktop.player

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * A piece of a deck's sound on its way to the mixer: [frames] stereo frames at the output rate, of the song [key],
 * the first at content time [startUs], each frame [usPerFrame] of the song further on (more than one frame's length
 * when the song plays faster).
 */
class TimedPiece(val data: FloatArray, val frames: Int, val key: Long, val startUs: Double, val usPerFrame: Double)

/**
 * Speed and pitch, apart, as the phone's Sonic does them (Settings → Playback, the default speed and pitch): the song
 * is stretched in time without changing its pitch ([TimeStretch], by speed ÷ pitch), then resampled by the pitch
 * (the deck's own polyphase [Resampler], so a tone stays a clean tone), which moves pitch and speed together. Both
 * together: the speed asked for, at the pitch asked for.
 *
 * Every frame that comes out knows which song and which moment of it it is ([TimedPiece]), from the marks the input
 * came with: the player's position, the lyrics and the song changing at a gapless join all stay exact. What comes out
 * is exactly as long as the input divided by the speed.
 *
 * Stereo, interleaved, at [rate]. Not thread-safe: the deck's decode thread is its only caller.
 */
class SpeedPitch(val rate: Int, speed: Double, val semitones: Int) {
    /** The speed asked for (where a [glideTo] is going). */
    var speed: Double = speed
        private set
    /** The pitch as a ratio, rounded to the resampler's steps of 1/[PITCH_STEPS] (under a cent off). */
    private val pitchSteps = (rate / 100.0 * 2.0.pow(semitones / 12.0)).roundToInt()
    private val pitchResampler: Resampler? = if (semitones == 0) null else Resampler(pitchSteps * 100, rate)
    /** The pitch ratio actually played (input frames per output frame of the resampler). */
    val pitch: Double = if (pitchResampler == null) 1.0 else pitchSteps * 100.0 / rate
    /** The speed playing now (on its way to [speed] during a [glideTo]). */
    private var speedNow = speed
    /** The stretch: input frames per stretched frame. */
    private val stretch: TimeStretch? = if (abs(speed / pitch - 1.0) < 1e-9) null else TimeStretch(rate, speed / pitch)

    /** Content µs per output frame. */
    val usPerFrame: Double get() = 1e6 / rate * speedNow

    private class Mark(val at: Long, val key: Long, val startUs: Double)
    /** Where each run of input came from (absolute input frames since the start). */
    private val marks = ArrayDeque<Mark>()
    private var inputFrames = 0L
    private var outputFrames = 0L
    /** The input frame the next output frame comes from (moved on at the speed playing as frames go out). */
    private var inAt = 0.0
    /** Input frames per output frame: the stretch times the resampler's own ratio, i.e. the speed playing. */
    private val inPerOut: Double get() = speedNow

    // A glide: from [glideFrom] to [speed] over [glideTotal] input frames, [glideLeft] of them still to go.
    private var glideFrom = speed
    private var glideTotal = 0L
    private var glideLeft = 0L

    /**
     * Eases the speed to [target] over [frames] of the song as it comes in, in place: nothing buffered is dropped and the
     * pitch stays (a beat-matched song going back to its own tempo after a blend, the phone's settle). Only with a
     * stretch ([canGlide]); the decode thread, under the deck's lock.
     */
    fun glideTo(target: Double, frames: Long) {
        if (stretch == null) return
        speed = target
        glideFrom = speedNow
        glideTotal = frames.coerceAtLeast(1)
        glideLeft = glideTotal
    }

    /** Whether the speed can be eased in place (it time-stretches). */
    val canGlide: Boolean get() = stretch != null

    /** Adds [frames] frames of [key] starting at [startUs]; what can be made now goes to [out]. */
    fun process(data: FloatArray, frames: Int, key: Long, startUs: Double, out: (TimedPiece) -> Unit) {
        if (frames <= 0) return
        val last = marks.lastOrNull()
        val expectUs = last?.let { it.startUs + (inputFrames - it.at) * 1e6 / rate }
        if (last == null || last.key != key || abs(expectUs!! - startUs) > 1.0) marks.addLast(Mark(inputFrames, key, startUs))
        inputFrames += frames
        if (glideLeft > 0) {
            glideLeft = (glideLeft - frames).coerceAtLeast(0)
            speedNow = speed + (glideFrom - speed) * (glideLeft.toDouble() / glideTotal)
            stretch?.tempo = speedNow / pitch
        }
        emit(run(data, frames), out, limit = Long.MAX_VALUE)
    }

    /** The end of the stream: the rest goes out (no longer than the input asks for), and it starts afresh. */
    fun finish(out: (TimedPiece) -> Unit) {
        val tail = stretch?.flush()?.let { s -> pitchResampler?.let { r -> concat(r.process(s, s.size / 2), r.flush()) } ?: s }
            ?: pitchResampler?.flush() ?: FloatArray(0)
        emit(tail, out, limit = inputFrames)
        reset()
    }

    fun reset() {
        stretch?.reset()
        marks.clear(); inputFrames = 0; outputFrames = 0; inAt = 0.0
        // What a glide was going to: from here at once.
        if (glideLeft > 0) { glideLeft = 0; speedNow = speed; stretch?.tempo = speed / pitch }
    }

    private fun run(data: FloatArray, frames: Int): FloatArray {
        val s = stretch?.process(data, frames) ?: data.copyOf(frames * 2)
        return pitchResampler?.process(s, s.size / 2) ?: s
    }

    /** Hands [pcm] on split by the song each frame belongs to; frames past input frame [limit] (padding) are left out. */
    private fun emit(pcm: FloatArray, out: (TimedPiece) -> Unit, limit: Long) {
        var total = pcm.size / 2
        val per = inPerOut
        // Each output frame is [per] input frames on from the last; nothing at or past the input's end.
        if (limit != Long.MAX_VALUE) total = minOf(total.toLong(), maxOf(0L, Math.ceil((limit - inAt) / per - 1e-6).toLong())).toInt()
        var done = 0
        while (done < total) {
            val u = inAt + done * per
            while (marks.size > 1 && marks[1].at <= u) marks.removeFirst()
            val m = marks.firstOrNull() ?: break
            val next = marks.getOrNull(1)
            // Up to the next mark (another song, or a jump in time).
            val n = if (next == null) total - done
                else minOf(total - done, maxOf(1, Math.ceil((next.at - u) / per).toInt()))
            val us = m.startUs + (u - m.at) * 1e6 / rate
            out(TimedPiece(pcm.copyOfRange(done * 2, (done + n) * 2), n, m.key, us, usPerFrame))
            done += n
        }
        outputFrames += total
        inAt += total * per
    }

    private fun concat(a: FloatArray, b: FloatArray) = if (b.isEmpty()) a else if (a.isEmpty()) b else a + b

    companion object {
        /** Whether [speed] and [semitones] change the sound at all (1× and no shift: the stage is left out). */
        fun changes(speed: Double, semitones: Int) = abs(speed - 1.0) > 1e-9 || semitones != 0
        const val PITCH_STEPS = 480
    }
}

/**
 * Time stretching without a change of pitch: the song is cut into 40 ms pieces that overlap by 8 ms, each taken from
 * where it matches the end of the last one best (within 15 ms), so the joins fall in step with the music and don't
 * click (WSOLA, as SoundTouch and Sonic do it). [tempo] input frames go by for every frame that comes out.
 */
class TimeStretch(rate: Int, tempo: Double) {
    /** Input frames per output frame; may change as it goes (a glide), taking effect from the next piece. */
    var tempo: Double = tempo
        set(v) { field = v; nominalSkip = v * step }
    private val seq = rate * 40 / 1000
    private val overlap = rate * 8 / 1000
    private val seek = rate * 15 / 1000
    /** Input frames per piece: what comes out of each piece, minus its overlap. */
    private val step = seq - overlap
    private var nominalSkip = tempo * step

    private var buf = FloatArray(0)
    private var len = 0 // frames in buf
    private var skipFract = 0.0
    private var first = true
    private val mid = FloatArray(overlap * 2)
    private val fadeIn = FloatArray(overlap) { (it + 0.5f) / overlap }

    fun reset() { len = 0; skipFract = 0.0; first = true; mid.fill(0f) }

    fun process(input: FloatArray, frames: Int): FloatArray {
        append(input, frames)
        return produce()
    }

    /** The input's end: the pieces still owed, with silence after the last frames. */
    fun flush(): FloatArray {
        val pad = seq + seek + 2 * step + Math.ceil(nominalSkip).toInt()
        append(FloatArray(pad * 2), pad)
        return produce()
    }

    private fun append(input: FloatArray, frames: Int) {
        if ((len + frames) * 2 > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, (len + frames) * 2 + 4096))
        System.arraycopy(input, 0, buf, len * 2, frames * 2)
        len += frames
    }

    /** What [produce] makes, reused (a decode chunk at a time). */
    private var outBuf = FloatArray(0)
    private val piece = FloatArray(step * 2)

    private fun produce(): FloatArray {
        var outLen = 0
        val need = maxOf(seq + seek, Math.ceil(nominalSkip).toInt() + seq)
        while (len >= need) {
            val off = if (first) 0 else bestOffset()
            if (first) {
                // The very start: no piece before it to fade from.
                System.arraycopy(buf, 0, piece, 0, step * 2)
                first = false
            } else {
                for (i in 0 until overlap) {
                    val w = fadeIn[i]
                    val b = (off + i) * 2
                    piece[2 * i] = mid[2 * i] * (1 - w) + buf[b] * w
                    piece[2 * i + 1] = mid[2 * i + 1] * (1 - w) + buf[b + 1] * w
                }
                System.arraycopy(buf, (off + overlap) * 2, piece, overlap * 2, (step - overlap) * 2)
            }
            System.arraycopy(buf, (off + step) * 2, mid, 0, overlap * 2)
            if (outBuf.size < outLen + step * 2) outBuf = outBuf.copyOf(maxOf(outBuf.size * 2, outLen + step * 2))
            System.arraycopy(piece, 0, outBuf, outLen, step * 2)
            outLen += step * 2
            skipFract += nominalSkip
            val skip = skipFract.toInt()
            skipFract -= skip
            System.arraycopy(buf, skip * 2, buf, 0, (len - skip) * 2)
            len -= skip
        }
        return outBuf.copyOf(outLen)
    }

    /** Where in the next [seek] frames the input matches the last piece's end best (normalized, on L+R). */
    private fun bestOffset(): Int {
        fun corr(off: Int, stride: Int): Double {
            var dot = 0.0; var energy = 1e-9
            var i = 0
            while (i < overlap) {
                val b = (off + i) * 2
                val x = (buf[b] + buf[b + 1]).toDouble()
                dot += (mid[2 * i] + mid[2 * i + 1]) * x
                energy += x * x
                i += stride
            }
            return dot / sqrt(energy)
        }
        var best = 0; var bestC = Double.NEGATIVE_INFINITY
        var off = 0
        while (off < seek) { val c = corr(off, 2); if (c > bestC) { bestC = c; best = off }; off += 4 }
        val from = maxOf(0, best - 3); val to = minOf(seek - 1, best + 3)
        bestC = Double.NEGATIVE_INFINITY
        for (o in from..to) { val c = corr(o, 1); if (c > bestC) { bestC = c; best = o } }
        return best
    }
}
