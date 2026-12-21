package desktop.player

/**
 * Skip silence, as on the phone (Settings → Sound & quality):
 * - Songs ([Kind.SONG], the phone's EdgeSilenceProcessor, #210): only the silence before a song's first sound and after
 *   its last is left out, never a pause inside it. A silent start is held back and dropped when sound comes within
 *   [EDGE_SECONDS] (a longer one is a quiet intro, played whole); in a song's last [EDGE_SECONDS], silence is held back
 *   and dropped if the song ends in it.
 * - Podcast episodes ([Kind.EPISODE], the phone's Media3 skipper): a pause longer than a tenth of a second is
 *   shortened to a fifth of its length (two seconds at most), faded at the cut.
 *
 * What's dropped just moves the song's time on: each piece that comes out carries the content time of its first frame,
 * so the position and the lyrics stay where the sound is. Stereo, interleaved, at [rate], at 1× (before any speed
 * change). Not thread-safe: the deck's decode thread is its only caller.
 */
class SilenceTrim(private val rate: Int) {
    enum class Kind { SONG, EPISODE, NONE }

    /** What each song is (by its key): set by the player. */
    @Volatile var kindOf: (Long) -> Kind = { Kind.SONG }
    /** Each song's length in µs (0: not known), for where its last [EDGE_SECONDS] begin. */
    @Volatile var lengthUsOf: (Long) -> Long = { 0L }

    private var key = Long.MIN_VALUE
    private var kind = Kind.NONE
    private var lengthFrames = 0L
    /** Before the song's first sound (and the song was started from its beginning). */
    private var leading = false

    /** Silence held back, contiguous, starting at content frame [heldFrom]. */
    private var held = FloatArray(0)
    private var heldFrames = 0
    private var heldFrom = 0L
    /** An episode's pause: how long in all, and its last second (the first is in [held]). */
    private var pauseFrames = 0L
    private val ring = FloatArray(rate * 2 * 1)
    private var ringAt = 0

    /** Frames left out since the last reset (tests, diagnostics). */
    var skippedFrames = 0L; private set

    private val edge = (EDGE_SECONDS * rate).toLong()
    private val minPause = rate / 10
    private val maxHead = rate // the first second of a pause is kept whole

    fun reset() {
        key = Long.MIN_VALUE; kind = Kind.NONE; leading = false
        heldFrames = 0; pauseFrames = 0; ringAt = 0; skippedFrames = 0
    }

    /** [frames] frames of [key], the first at [startUs]; what passes goes to [out]. */
    fun process(data: FloatArray, frames: Int, key: Long, startUs: Double, out: (TimedPiece) -> Unit) {
        val start = Math.round(startUs * rate / 1e6)
        if (key != this.key) {
            endOfSong(out)
            this.key = key
            kind = kindOf(key)
            lengthFrames = lengthUsOf(key) * rate / 1_000_000
            // From the start of a song only: a song joined part-way in (a seek) plays from there as it is.
            leading = kind == Kind.SONG && start < rate / 100
        }
        if (kind == Kind.NONE) { release(out); emit(data, 0, frames, start, out); return }
        val tailFrom = if (lengthFrames > 0) lengthFrames - edge else Long.MAX_VALUE
        val quiet = if (kind == Kind.SONG) SONG_SILENCE else EPISODE_SILENCE
        var runFrom = -1 // first frame of the run passing now
        for (i in 0 until frames) {
            val l = data[2 * i]; val r = data[2 * i + 1]
            val sound = l > quiet || l < -quiet || r > quiet || r < -quiet
            val pos = start + i
            val passes: Boolean
            if (kind == Kind.SONG) {
                passes = when {
                    leading && !sound && pos < edge -> false
                    leading && !sound -> { flushRun(data, runFrom, i, start, out); runFrom = -1; release(out); true }
                    sound -> {
                        if (leading) { skippedFrames += heldFrames; heldFrames = 0 }
                        else if (heldFrames > 0) { flushRun(data, runFrom, i, start, out); runFrom = -1; release(out) }
                        true
                    }
                    pos >= tailFrom -> false
                    else -> true
                }
                if (passes) leading = false
            } else {
                passes = sound
                if (sound && pauseFrames > 0) endPause(out)
            }
            if (passes) {
                if (runFrom < 0) runFrom = i
            } else {
                flushRun(data, runFrom, i, start, out); runFrom = -1
                hold(data, i, pos)
            }
        }
        flushRun(data, runFrom, frames, start, out)
    }

    /** The end of the stream (nothing follows): a song's held silence is left out. */
    fun finish(out: (TimedPiece) -> Unit) {
        endOfSong(out)
        key = Long.MIN_VALUE
    }

    private fun endOfSong(out: (TimedPiece) -> Unit) {
        when (kind) {
            Kind.SONG -> { skippedFrames += heldFrames; heldFrames = 0 }
            Kind.EPISODE -> if (pauseFrames > 0) endPause(out)
            Kind.NONE -> release(out)
        }
    }

    private fun flushRun(data: FloatArray, from: Int, to: Int, start: Long, out: (TimedPiece) -> Unit) {
        if (from >= 0 && to > from) emit(data, from, to - from, start + from, out)
    }

    private fun emit(data: FloatArray, from: Int, n: Int, pos: Long, out: (TimedPiece) -> Unit) {
        if (n <= 0) return
        out(TimedPiece(data.copyOfRange(from * 2, (from + n) * 2), n, key, pos * 1e6 / rate, 1e6 / rate))
    }

    private fun hold(data: FloatArray, i: Int, pos: Long) {
        if (kind == Kind.EPISODE) {
            if (pauseFrames == 0L) heldFrom = pos
            pauseFrames++
            ring[ringAt * 2] = data[2 * i]; ring[ringAt * 2 + 1] = data[2 * i + 1]
            ringAt = (ringAt + 1) % (ring.size / 2)
            if (heldFrames >= maxHead) return
        } else if (heldFrames == 0) heldFrom = pos
        if (held.size < (heldFrames + 1) * 2) held = held.copyOf(maxOf(held.size * 2, (heldFrames + 1) * 2, rate * 2))
        held[heldFrames * 2] = data[2 * i]; held[heldFrames * 2 + 1] = data[2 * i + 1]
        heldFrames++
    }

    /** A song's held silence goes out after all (sound came back, or a quiet intro). */
    private fun release(out: (TimedPiece) -> Unit) {
        if (heldFrames == 0) return
        out(TimedPiece(held.copyOf(heldFrames * 2), heldFrames, key, heldFrom * 1e6 / rate, 1e6 / rate))
        heldFrames = 0
    }

    /** An episode's pause ended: a short one goes out whole, a long one shortened (its start and end, faded at the cut). */
    private fun endPause(out: (TimedPiece) -> Unit) {
        val total = pauseFrames
        pauseFrames = 0
        if (total < minPause) { release(out); return }
        val keep = minOf((total * RETAIN).toLong(), (MAX_KEEP_SECONDS * rate).toLong()).toInt()
        val head = keep / 2
        val tail = keep - head
        val ringFrames = ring.size / 2
        val headPcm = held.copyOf(head * 2)
        val tailPcm = FloatArray(tail * 2)
        for (j in 0 until tail) {
            val at = ((ringAt - tail + j) % ringFrames + ringFrames) % ringFrames
            tailPcm[2 * j] = ring[2 * at]; tailPcm[2 * j + 1] = ring[2 * at + 1]
        }
        val fade = minOf(FADE_FRAMES, head, tail)
        for (j in 0 until fade) {
            val w = (j + 0.5f) / fade
            val h = head - 1 - j
            headPcm[2 * h] *= w; headPcm[2 * h + 1] *= w
            tailPcm[2 * j] *= w; tailPcm[2 * j + 1] *= w
        }
        heldFrames = 0
        if (head > 0) out(TimedPiece(headPcm, head, key, heldFrom * 1e6 / rate, 1e6 / rate))
        if (tail > 0) out(TimedPiece(tailPcm, tail, key, (heldFrom + total - tail) * 1e6 / rate, 1e6 / rate))
        skippedFrames += total - keep
    }

    companion object {
        /** Quieter than this (about -54 dBFS) counts as silence in a song (the phone's EdgeSilenceProcessor). */
        const val SONG_SILENCE = 0.002f
        /** Media3's skipper's level for a pause (1024 of 32768). */
        const val EPISODE_SILENCE = 1024f / 32768f
        /** The longest silent start that's skipped, and how near the end silence is held back. */
        const val EDGE_SECONDS = 10.0
        /** Of a long pause, this much is kept (Media3's 0.2), at most [MAX_KEEP_SECONDS]. */
        const val RETAIN = 0.2
        const val MAX_KEEP_SECONDS = 2.0
        private const val FADE_FRAMES = 96

        /** The phone's switches: songs follow "Skip silence", episodes "Skip silence in episodes". */
        fun kind(isEpisode: Boolean, songs: Boolean, episodes: Boolean): Kind = when {
            isEpisode -> if (episodes) Kind.EPISODE else Kind.NONE
            songs -> Kind.SONG
            else -> Kind.NONE
        }
    }
}
