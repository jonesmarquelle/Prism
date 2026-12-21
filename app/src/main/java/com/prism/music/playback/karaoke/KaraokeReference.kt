package com.prism.music.playback.karaoke

import com.prism.music.playback.sing.Resampler
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * 1.9.0 Karaoke: the song's own vocal pitch, the reference a singer is scored against. Worked out once per song from
 * Sing's separated vocals (never from the plain mix or the quick way: the trial found both useless for this), cleaned,
 * and kept as one 16-bit value per 20 ms frame, gzipped (2 to 11 KB a song).
 *
 * MIDI per frame; NaN = unvoiced. Frame i is centred at i × [KaraokePitch.HOP] + [KaraokePitch.LEN] / 2 samples (16 kHz)
 * into the song.
 */
object KaraokeReference {
    /** Bumped when the way a reference is made changes, so older ones are made again. */
    const val VERSION = 1
    /** Under this many of the tune's steps a minute (rap: 10 to 18 in the trial, sung songs 31 to 102), the song isn't scored for pitch. */
    const val MIN_STEPS_PER_MINUTE = 20.0

    /**
     * The clean-up (the trial's `clean_reference`): a median over 5 frames of the voiced frames (a frame stays unvoiced
     * where most of its window is), then voiced runs under [minRun] frames (100 ms) dropped.
     */
    fun clean(midi: FloatArray, minRun: Int = 5, k: Int = 5): FloatArray {
        val h = k / 2
        val out = FloatArray(midi.size) { Float.NaN }
        val w = FloatArray(k)
        for (i in midi.indices) {
            if (midi[i].isNaN()) continue
            var n = 0
            for (j in maxOf(0, i - h)..minOf(midi.size - 1, i + h)) if (!midi[j].isNaN()) w[n++] = midi[j]
            if (n > h) {
                java.util.Arrays.sort(w, 0, n)
                out[i] = if (n % 2 == 1) w[n / 2] else (w[n / 2 - 1] + w[n / 2]) / 2
            }
        }
        var i = 0
        while (i < out.size) {
            if (out[i].isNaN()) { i++; continue }
            var j = i
            while (j < out.size && !out[j].isNaN()) j++
            if (j - i < minRun) for (q in i until j) out[q] = Float.NaN
            i = j
        }
        return out
    }

    /**
     * The voicing gate relative to the track's own loud parts (the trial's `yin_rel`): [relDb] under its 95th-percentile
     * frame level, never below [floorDb]. Frames under it become unvoiced, in place.
     */
    fun gateRelative(hz: FloatArray, db: FloatArray, relDb: Float = 30f, floorDb: Float = -60f) {
        if (db.isEmpty()) return
        val sorted = db.copyOf().also { it.sort() }
        // numpy's percentile (linear between the two nearest ranks).
        val pos = 0.95 * (sorted.size - 1)
        val lo = pos.toInt(); val hi = minOf(lo + 1, sorted.size - 1)
        val p95 = sorted[lo] + (sorted[hi] - sorted[lo]) * (pos - lo).toFloat()
        val gate = maxOf(floorDb, p95 - relDb)
        for (i in hz.indices) if (db[i] < gate) hz[i] = 0f
    }

    /**
     * The reference from separated vocals: [read] fills its array with the next stereo frames at [rate] (interleaved
     * floats) and says how many it gave, 0 at the end; [stop] is asked between pieces (true: give up, null comes back).
     * Mono, down to 16 kHz, YIN at [KaraokePitch.REFERENCE_THRESHOLD], the relative gate, then [clean].
     */
    fun fromVocals(rate: Int, read: (FloatArray) -> Int, stop: () -> Boolean = { false }): FloatArray? {
        val block = 4096
        val stereo = FloatArray(block * 2)
        val mono = FloatArray(block)
        val down = Resampler(1, rate, KaraokePitch.RATE)
        val pitch = KaraokePitch(KaraokePitch.REFERENCE_THRESHOLD, gateDb = -200f)
        var hz = FloatArray(16_384); var db = FloatArray(16_384); var n = 0
        fun take(x: FloatArray) = pitch.feed(x) { f ->
            if (n == hz.size) { hz = hz.copyOf(n * 2); db = db.copyOf(n * 2) }
            hz[n] = f; db[n] = pitch.lastDb; n++
        }
        while (true) {
            if (stop()) return null
            val got = read(stereo)
            if (got <= 0) break
            for (k in 0 until got) mono[k] = (stereo[2 * k] + stereo[2 * k + 1]) * 0.5f
            take(down.push(if (got == block) mono else mono.copyOf(got)))
        }
        take(down.finish())
        val f = hz.copyOf(n); val d = db.copyOf(n)
        gateRelative(f, d)
        return clean(FloatArray(n) { KaraokePitch.midi(f[it]) })
    }

    /** The cache: version, frame count, then MIDI × 64 per frame as 16 bits (0 = unvoiced), gzipped. */
    fun encode(ref: FloatArray): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(VERSION)
            out.writeInt(ref.size)
            for (v in ref) out.writeShort(if (v.isNaN()) 0 else Math.round(v * 64).coerceIn(1, Short.MAX_VALUE.toInt()))
        }
        return bytes.toByteArray()
    }

    /** [encode]'s bytes back, or null if they aren't a reference of this [VERSION]. */
    fun decode(bytes: ByteArray): FloatArray? = runCatching {
        DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { input ->
            if (input.readInt() != VERSION) return null
            val n = input.readInt()
            if (n < 0 || n > 2_000_000) return null
            FloatArray(n) { val v = input.readShort().toInt(); if (v == 0) Float.NaN else v / 64f }
        }
    }.getOrNull()

    /** A note of the reference: [start] frame, [length] frames, [midi] its median. */
    data class Note(val start: Int, val length: Int, val midi: Float)

    /** The reference in notes (the trial's `ref_notes`): runs of voiced frames within ±[maxDev] of their median, at least [minLen] long. */
    fun notes(ref: FloatArray, maxDev: Float = 0.6f, minLen: Int = 5): List<Note> {
        val out = ArrayList<Note>()
        val vals = FloatArray(ref.size.coerceAtLeast(1))
        var i = 0
        while (i < ref.size) {
            if (ref[i].isNaN()) { i++; continue }
            var j = i
            var n = 0
            var med = 0f
            while (j < ref.size && !ref[j].isNaN() && (n == 0 || kotlin.math.abs(ref[j] - med) <= maxDev)) {
                vals[n++] = ref[j]
                med = median(vals, n)
                j++
            }
            if (j - i >= minLen) out += Note(i, j - i, med)
            i = j
        }
        return out
    }

    /** Neighboring notes a step apart (at least a semitone, at most [maxGap] frames, 0.5 s, between them): the tune's shape. */
    fun steps(notes: List<Note>, maxGap: Int = 25): List<Pair<Note, Note>> =
        notes.zipWithNext().filter { (a, b) -> kotlin.math.abs(b.midi - a.midi) >= 1f && b.start - (a.start + a.length) <= maxGap }

    /** How many of the tune's steps a minute: under [MIN_STEPS_PER_MINUTE], it's mostly spoken (rap) and not scored. */
    fun stepsPerMinute(ref: FloatArray): Double {
        val minutes = ref.size * KaraokePitch.FRAME_MS / 60_000.0
        return if (minutes <= 0) 0.0 else steps(notes(ref)).size / minutes
    }

    internal fun median(v: FloatArray, n: Int): Float {
        val w = v.copyOf(n).also { it.sort() }
        return if (n % 2 == 1) w[n / 2] else (w[n / 2 - 1] + w[n / 2]) / 2
    }
}
