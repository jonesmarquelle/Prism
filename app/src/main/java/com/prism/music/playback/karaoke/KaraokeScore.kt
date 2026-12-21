package com.prism.music.playback.karaoke

/**
 * 1.9.0 Karaoke: the score, live (the trial's formula E). The singer's frames come in by where they fall in the song
 * (frame index of the reference, from the player's position), so pauses and seeks are fine: only the stretches the
 * microphone actually heard count.
 *
 * - Pitch, P: for each heard reference frame that's voiced, the singer's frame within ±[tolerance] frames (±140 ms) that's
 *   closest, octave-agnostic: full credit within [full] semitones, none past [zero], linear between; unsung = 0.
 * - Tune shape, I: for neighboring reference notes a step apart ([KaraokeReference.steps]), whether the singer moved by
 *   the same interval (within 1 semitone, mod 12).
 * - Score = 100 × P × (0.5 + 0.5 × I); 100 × P while fewer than [MIN_STEPS] steps were heard.
 *
 * A reference frame is settled once the singer is [tolerance] frames past it (140 ms behind what's shown), or at once
 * when what's heard jumps (a seek). Sing's key shift ([key], semitones) is added to the reference.
 */
class KaraokeScore(
    val ref: FloatArray,
    private val tolerance: Int = 7,
    private val full: Float = 0.5f,
    private val zero: Float = 1.0f,
) {
    @Volatile var key: Float = 0f

    /** The singer's pitch per reference frame (MIDI, NaN = unvoiced or not heard). */
    val sung = FloatArray(ref.size) { Float.NaN }
    private val heard = BooleanArray(ref.size)
    /** Each settled frame's credit (NaN where unsettled or the reference is unvoiced). */
    val credit = FloatArray(ref.size) { Float.NaN }
    private val pending = IntArray(ref.size)
    private var head = 0
    private var tail = 0
    private var last = -1
    private var sum = 0.0
    private var counted = 0
    private val steps = KaraokeReference.steps(KaraokeReference.notes(ref))

    /** The last frame heard, -1 before any. */
    val lastIndex: Int get() = last

    /** Reference frames heard so far that are voiced (the score's weight). */
    val countedFrames: Int get() = counted

    /** The singer's frame heard at reference frame [index] (MIDI, NaN = unvoiced). */
    fun add(index: Int, midi: Float) {
        if (index < 0 || index >= ref.size) return
        val jump = last >= 0 && (index < last || index - last > 3)
        if (jump) settleAll()
        // A frame or two skipped by the clock's wobble counts as heard (unvoiced).
        if (!jump && last >= 0) for (g in last + 1 until index) hear(g)
        hear(index)
        sung[index] = midi
        last = index
        while (head < tail && pending[head] + tolerance <= index) settle(pending[head++])
    }

    private fun hear(i: Int) {
        if (heard[i]) return
        heard[i] = true
        if (!ref[i].isNaN() && tail < pending.size) pending[tail++] = i
    }

    private fun settleAll() { while (head < tail) settle(pending[head++]) }

    private fun settle(i: Int) {
        val r = ref[i] + key
        var best = 6f
        for (j in maxOf(0, i - tolerance)..minOf(ref.size - 1, i + tolerance)) {
            val s = sung[j]
            if (s.isNaN()) continue
            val dd = chroma(s - r)
            if (dd < best) best = dd
        }
        val c = if (best >= 6f) 0f else (1f - (best - full) / (zero - full)).coerceIn(0f, 1f)
        credit[i] = c
        sum += c
        counted++
    }

    /** Settles what's left (the song ended, or the singer stopped). */
    fun finish(): Double { settleAll(); return score() }

    /** P, 0..1 (NaN before anything's settled). */
    fun pitch(): Double = if (counted == 0) Double.NaN else sum / counted

    /** I, 0..1, and how many steps it's over (heard whole and settled). */
    fun shape(): Pair<Double, Int> {
        var hits = 0
        var total = 0
        for ((a, b) in steps) {
            if (!whole(a) || !whole(b)) continue
            total++
            val sa = sungOver(a) ?: continue
            val sb = sungOver(b) ?: continue
            if (chroma(sb - sa - (b.midi - a.midi)) <= 1f) hits++
        }
        return (if (total == 0) Double.NaN else hits.toDouble() / total) to total
    }

    /** The score so far, 0..100 (NaN before anything's settled). */
    fun score(): Double {
        val p = pitch()
        if (p.isNaN()) return p
        val (i, n) = shape()
        return if (n < MIN_STEPS || i.isNaN()) 100 * p else 100 * p * (0.5 + 0.5 * i)
    }

    /** All of [n] was heard and settled. */
    private fun whole(n: KaraokeReference.Note): Boolean = !credit[n.start].isNaN() && !credit[n.start + n.length - 1].isNaN()

    /** The singer's median over [n] (late by up to [tolerance] frames allowed), or null with under two voiced frames. */
    private fun sungOver(n: KaraokeReference.Note): Float? {
        val end = minOf(ref.size, n.start + n.length + tolerance)
        val w = FloatArray(end - n.start)
        var k = 0
        for (j in n.start until end) if (!sung[j].isNaN()) w[k++] = sung[j]
        return if (k >= 2) KaraokeReference.median(w, k) else null
    }

    companion object {
        const val MIN_STEPS = 5

        /** Octave-agnostic distance of an interval in semitones, 0..6. */
        fun chroma(d: Float): Float {
            var x = d % 12f
            if (x < 0) x += 12f
            return if (x > 6f) 12f - x else x
        }

        /** The grade shown with a score (the trial: a real singer scores about 83). */
        fun grade(score: Double): Grade = when {
            score >= 80 -> Grade.SUPERSTAR
            score >= 60 -> Grade.GREAT
            score >= 40 -> Grade.GOOD
            else -> Grade.KEEP_GOING
        }
    }

    enum class Grade { SUPERSTAR, GREAT, GOOD, KEEP_GOING }
}
