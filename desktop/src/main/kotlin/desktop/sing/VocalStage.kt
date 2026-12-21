package desktop.sing

import com.prism.music.playback.sing.Fft
import com.prism.music.playback.sing.StemStore
import desktop.player.SongStage
import java.io.Closeable
import java.lang.invoke.VarHandle
import java.util.concurrent.locks.LockSupport
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * Sing's step on one deck's sound: the phone's VocalStemProcessor, on the deck's song before skip silence and speed &
 * pitch ([SongStage]), so Sing's key and the listener's speed change the music with the voice already out. It takes the
 * song's separated vocals ([StemStore], 16-bit stereo at [rate], the deck's rate) out of the music, as much as the level
 * says (output = music − (1 − level) × vocals); where they don't reach yet, the quick way's stand-ins instead.
 *
 * Subtracting only works when the vocals line up with the music to the sample, so nothing is assumed: the stage's own
 * thread keeps the last seconds of the song as decoded and finds where they match the vocals best (cross-correlation
 * over ±150 ms); only once they clearly match does the subtraction glide in, and it glides out again if they stop
 * matching. Each piece the deck hands over says which song and which moment it is, so seeks and gapless joins need no
 * telling.
 *
 * The deck's side ([process], on its decode thread) never waits, opens a file or allocates: that thread's own thread
 * reads the vocals ahead into memory and sets up every buffer while Sing is on, and lets go of them all once it's off.
 * What the deck reads and what that thread writes are handed over without locks (a version count on each window of
 * vocals, a generation and an end on the ring of music). With Sing off the step is a straight pass-through. One stage
 * per deck: a stage follows one song at a time.
 */
class VocalStage(
    private val sing: Source,
    /** The song id a deck's key is, or null (not a song Sing works with). */
    private val songOf: (Long) -> String?,
    val rate: Int = 48_000,
) : SongStage, Closeable {
    /** What the step needs from Sing: whether it's on, how much voice to leave, and the vocals. */
    interface Source {
        val onNow: Boolean
        val levelNow: Float
        val store: StemStore
        /** The quick way's stand-ins, used wherever [store]'s vocals don't reach yet. */
        val quickStore: StemStore? get() = store.quick
    }

    // ------------------------------------------------------------------ The deck's side (its decode thread only)

    private var key = Long.MIN_VALUE
    private var songId: String? = null
    /** The song frame the next input frame is. */
    private var position = Long.MIN_VALUE
    private var fade = 0f
    @Volatile private var gain = 0f
    /** How much of the song's own vocals (rather than the quick way's) is subtracted, gliding between the two. */
    private var blend = 1f
    private var seen: Buffers? = null

    /** The offset the vocals are read at, and the song it was found for (null until they line up). */
    val alignment: Pair<String?, Long> get() = matchedFor to lag

    /** The gain the voice is taken out with now (0: none; 1 − level once lined up). */
    val gainNow: Float get() = gain

    override fun process(data: FloatArray, frames: Int, key: Long, startUs: Double) {
        if (frames <= 0) return
        val at = Math.round(startUs * rate / 1e6)
        // Another song (a gapless join, a new one) or a jump in this one (a seek): start afresh at its place.
        if (key != this.key || abs(at - position) > 2) {
            if (key != this.key) {
                this.key = key; songId = songOf(key)
                gain = 0f; blend = 1f; matchedFor = null
            }
            position = at
            fade = 0f
            recheck = true
        }
        // Sing is off and nothing is being taken out (or gliding out): the sound goes straight through, untouched.
        if (!sing.onNow && gain < 1e-5f && fade < 1e-4f) {
            gain = 0f; fade = 0f
            position += frames
            return
        }
        val on = sing.onNow
        val id = songId
        // The song's vocals stay wanted while Sing glides out after it's switched off.
        if (on && id != wantSong) wantSong = id
        if (on && id != null && parked) LockSupport.unpark(worker)
        val b = buffers
        if (b !== seen) { seen = b; b?.let { it.ringSong = null } }
        var done = 0
        while (done < frames) {
            val n = minOf(frames - done, BLOCK)
            step(data, done, n, on, id, b)
            done += n
        }
    }

    private fun step(data: FloatArray, off: Int, n: Int, on: Boolean, id: String?, b: Buffers?) {
        val shift = lag
        val vocalsAt = position + shift
        if (id != null) wantAt = vocalsAt
        var realFull = 0
        var realQuick = 0
        var total = -1L
        var haveAny = false
        if (id != null && b != null) {
            // The vocals read ahead for here, copied out and kept only if they weren't being rewritten meanwhile.
            val w = front
            if (w != null) {
                val s1 = w.seq
                if (s1 and 1L == 0L && w.song == id) {
                    val from = (vocalsAt - w.start).toInt()
                    if (vocalsAt >= w.start && from < w.frames) {
                        realFull = (w.fullCount - from).coerceIn(0, n)
                        realQuick = (w.quickCount - from).coerceIn(0, n)
                        if (realFull > 0) System.arraycopy(w.full, from * 2, b.full, 0, realFull * 2)
                        if (realQuick > 0) System.arraycopy(w.quick, from * 2, b.quick, 0, realQuick * 2)
                    }
                    total = w.total
                    haveAny = w.hasFull || w.hasQuick
                    VarHandle.acquireFence()
                    if (w.seq != s1) { realFull = 0; realQuick = 0; haveAny = false }
                }
            }
            // Nothing read for here yet (a seek, a new song): the stage's thread is woken to read it now.
            if (realFull < n && realQuick < n) LockSupport.unpark(worker)
        }
        val matched = on && id != null && matchedFor == id
        // Subtract only where the vocals are there and known to line up; in the song's last moments, what's there.
        val nearEnd = total > 0 && vocalsAt + n + rate / 10 >= total
        fun reaches(real: Int) = real == n || (nearEnd && real > 0)
        val ownHere = reaches(realFull)
        val target = if (matched && (ownHere || reaches(realQuick))) 1f else 0f
        val blendTarget = if (ownHere) 1f else 0f
        val level = sing.levelNow
        val glide = 1f - exp(-1f / (0.03f * rate))
        val vf = b?.full
        val vq = b?.quick
        var g = gain; var fd = fade; var bl = blend
        for (f in 0 until n) {
            fd += (target - fd) * glide
            g += ((1f - level) * fd - g) * glide
            bl += (blendTarget - bl) * glide
            val i = (off + f) * 2
            val l = data[i]
            val r = data[i + 1]
            if (b != null) b.mono[f] = (l + r) * 0.5f
            if (vf != null && vq != null && g >= 1e-5f) {
                // Past what was read, the vocals are silent (the glide is already taking the step out there).
                val fl = if (f < realFull) vf[f * 2] else 0f; val fr = if (f < realFull) vf[f * 2 + 1] else 0f
                val ql = if (f < realQuick) vq[f * 2] else 0f; val qr = if (f < realQuick) vq[f * 2 + 1] else 0f
                data[i] = l - g * (bl * fl + (1 - bl) * ql)
                data[i + 1] = r - g * (bl * fr + (1 - bl) * qr)
            }
        }
        gain = g; fade = fd; blend = bl
        if (on && id != null && haveAny && b != null) remember(b, id, n, position)
        position += n
    }

    /** Keeps the music just played ([Buffers.mono], song frames from [start]) for the line-up; a jump starts afresh. */
    private fun remember(b: Buffers, id: String, count: Int, start: Long) {
        val ring = b.ring
        if (b.ringSong != id || b.ringEnd != start || start < 0) {
            b.ringGen++
            b.ringFilled = 0
            b.ringSong = id
        }
        for (i in 0 until count) ring[((start + i) % ring.size).toInt()] = b.mono[i]
        b.ringFilled = minOf(ring.size, b.ringFilled + count)
        b.ringEnd = start + count
    }

    // ------------------------------------------------------------------ Shared with the stage's thread

    /** Everything the deck's side writes into, set up ahead by the stage's thread while Sing is on. */
    private class Buffers(rate: Int) {
        val full = FloatArray(BLOCK * 2)
        val quick = FloatArray(BLOCK * 2)
        val mono = FloatArray(BLOCK)
        val ring = FloatArray(rate * RING_SECONDS)
        @Volatile var ringSong: String? = null
        @Volatile var ringGen = 0L
        @Volatile var ringFilled = 0
        @Volatile var ringEnd = Long.MIN_VALUE
    }

    /** Vocals read ahead: [frames] song frames from [start], as far as each store reached ([fullCount], [quickCount]). */
    private class Window(val frames: Int) {
        /** Odd while being rewritten. */
        @Volatile var seq = 0L
        var song: String? = null
        var start = 0L
        var fullCount = 0
        var quickCount = 0
        var total = -1L
        var hasFull = false
        var hasQuick = false
        var readAt = 0L
        val full = FloatArray(frames * 2)
        val quick = FloatArray(frames * 2)
    }

    @Volatile private var buffers: Buffers? = null
    @Volatile private var front: Window? = null
    @Volatile private var wantSong: String? = null
    @Volatile private var wantAt = Long.MIN_VALUE

    @Volatile private var lag = 0L
    @Volatile private var matchedFor: String? = null
    @Volatile private var recheck = false
    @Volatile private var closed = false
    @Volatile private var parked = false

    private val worker = Thread({ work() }, "prism-sing-vocals").apply { isDaemon = true; priority = Thread.NORM_PRIORITY; start() }

    override fun close() {
        closed = true
        worker.interrupt()
    }

    // ------------------------------------------------------------------ The stage's thread

    /** One store's vocals for the playing song, opened again every quarter second while they're missing or short. */
    private inner class Stems(private val store: () -> StemStore?) {
        var reader: StemStore.Reader? = null
        var readerFor: String? = null
        var openedAt = 0L

        fun open(id: String, now: Long, again: Boolean) {
            if (readerFor == id && !(again && now - openedAt >= REREAD_MS)) return
            reader?.close()
            reader = runCatching { store()?.reader(id)?.let { r -> if (r.meta.rate == rate) r else { r.close(); null } } }.getOrNull()
            readerFor = id
            openedAt = now
        }

        fun read(at: Long, frames: Int, out: FloatArray): Int = runCatching { reader?.read(at, frames, out) ?: 0 }.getOrDefault(0)

        fun close() { reader?.close(); reader = null; readerFor = null }
    }

    private val full = Stems { sing.store }
    private val quick = Stems { sing.quickStore }
    private var back: Window? = null

    private fun work() {
        var lastAlign = 0L
        var lastCheck = 0L
        var misses = 0
        while (!closed) {
            LockSupport.parkNanos(TICK_NS)
            if (closed || Thread.interrupted()) break
            // Off, and the deck's side has glided out: nothing held, asleep till Sing is on and a song plays here.
            if (!sing.onNow && gain < 1e-5f) {
                letGo()
                parked = true
                while (!closed && (!sing.onNow || wantSong == null)) {
                    LockSupport.parkNanos(PARK_NS)
                    if (Thread.interrupted()) break
                }
                parked = false
                continue
            }
            val id = wantSong ?: continue
            if (buffers == null) buffers = Buffers(rate)
            runCatching { readAhead(id) }
            val now = System.currentTimeMillis()
            if (now - lastAlign < (if (matchedFor == null) 250 else 400)) continue
            lastAlign = now
            val b = buffers ?: continue
            val music = copyRing(b) ?: continue
            val (song, samples, start) = music
            val locked = matchedFor == song
            if (locked && !recheck && now - lastCheck < RECHECK_MS) continue
            lastCheck = now
            recheck = false
            val result = runCatching { match(song, samples, start) }.getOrNull() ?: continue
            if (result.second >= MIN_MATCH) {
                misses = 0
                lag = result.first
                matchedFor = song
            } else if (result.second >= 0f && locked && ++misses >= 2) {
                matchedFor = null
            }
        }
        letGo()
    }

    /** Keeps a window of vocals around where the deck reads them, reading the next one ahead before it runs out. */
    private fun readAhead(id: String) {
        val at = wantAt
        if (at == Long.MIN_VALUE) return
        val now = System.currentTimeMillis()
        val w = front
        val frames = rate * WINDOW_SECONDS
        val fresh = w == null || w.song != id || at < w.start || at + rate * AHEAD_SECONDS > w.start + frames
        // A window that stops short of its end (vocals still being written, or not there yet) is read again now and then.
        fun complete(c: Int) = c == frames || (w!!.total > 0 && w.start + c >= w.total)
        val short = !fresh && !(complete(w!!.fullCount) && complete(w.quickCount))
        if (!fresh && !(short && now - w!!.readAt >= REREAD_MS)) return
        full.open(id, now, again = short || fresh)
        quick.open(id, now, again = short || fresh)
        val into = back?.takeIf { it.frames == frames } ?: Window(frames)
        into.seq++ // odd: being rewritten
        VarHandle.storeStoreFence()
        into.song = id
        into.start = (at - rate / 4).coerceAtLeast(0)
        into.fullCount = full.read(into.start, frames, into.full)
        into.quickCount = quick.read(into.start, frames, into.quick)
        into.total = full.reader?.meta?.totalFrames ?: quick.reader?.meta?.totalFrames ?: -1L
        into.hasFull = full.reader != null
        into.hasQuick = quick.reader != null
        into.readAt = now
        into.seq++ // even: ready
        back = front
        front = into
    }

    /** The last two seconds of music played here, copied out without stopping the deck, or null (not enough yet). */
    private fun copyRing(b: Buffers): Triple<String, FloatArray, Long>? {
        val n = rate * ALIGN_SECONDS
        val gen = b.ringGen
        val song = b.ringSong ?: return null
        val filled = b.ringFilled
        val end = b.ringEnd
        if (filled < n || end == Long.MIN_VALUE) return null
        val ring = b.ring
        val copy = FloatArray(n)
        for (i in 0 until n) copy[i] = ring[(((end - n + i) % ring.size) + ring.size).toInt() % ring.size]
        VarHandle.acquireFence()
        // Kept only if the deck didn't start afresh or write over what was copied meanwhile.
        if (b.ringGen != gen || b.ringEnd + BLOCK - (end - n) > ring.size) return null
        return Triple(song, copy, end - n)
    }

    private fun letGo() {
        full.close(); quick.close()
        front = null; back = null
        buffers = null
    }

    private fun match(id: String, music: FloatArray, start: Long): Pair<Long, Float>? =
        match(sing.store, id, music, start) ?: sing.quickStore?.let { match(it, id, music, start) }

    /**
     * Where [music] (mono, from song frame [start]) best matches [store]'s vocals: the offset to read them at, and how
     * strongly they match there (normalized cross-correlation; -1 when either is too quiet to say).
     */
    private fun match(store: StemStore, id: String, music: FloatArray, start: Long): Pair<Long, Float>? {
        val r = store.reader(id) ?: return null
        r.use { reader ->
            if (reader.meta.rate != rate) return null
            val maxLag = rate * MAX_LAG_MS / 1000
            val span = music.size + 2 * maxLag
            val stereo = FloatArray(span * 2)
            if (reader.read(start - maxLag, span, stereo) < span - maxLag) return null
            val vocals = FloatArray(span) { (stereo[it * 2] + stereo[it * 2 + 1]) * 0.5f }
            var ve = 0.0; for (v in vocals) ve += v * v
            var me = 0.0; for (m in music) me += m * m
            if (ve / span < 1e-6 || me / music.size < 1e-6) return 0L to -1f
            var size = 1
            while (size < span) size = size shl 1
            val fft = Fft(size)
            val ar = DoubleArray(size); val ai = DoubleArray(size)
            val br = DoubleArray(size); val bi = DoubleArray(size)
            for (i in music.indices) ar[i] = music[i].toDouble()
            for (i in vocals.indices) br[i] = vocals[i].toDouble()
            fft.transform(ar, ai); fft.transform(br, bi)
            // conj(A)·B: c[L] = Σ a[n]·b[n+L]
            for (k in 0 until size) {
                val re = ar[k] * br[k] + ai[k] * bi[k]
                val im = ar[k] * bi[k] - ai[k] * br[k]
                ar[k] = re; ai[k] = im
            }
            fft.transform(ar, ai, inverse = true)
            var best = 0; var bestV = Double.NEGATIVE_INFINITY
            for (l in 0..2 * maxLag) if (ar[l] > bestV) { bestV = ar[l]; best = l }
            var ve2 = 0.0; for (i in best until best + music.size) ve2 += vocals[i] * vocals[i]
            val rho = (bestV / sqrt(me * ve2.coerceAtLeast(1e-12))).toFloat()
            return (best - maxLag).toLong() to rho
        }
    }

    companion object {
        /** The most frames the deck's side works on at once (longer pieces are taken in turns). */
        private const val BLOCK = 8192
        private const val RING_SECONDS = 4
        /** How much vocals are read ahead at once, and how much must still be ahead before the next read. */
        private const val WINDOW_SECONDS = 4
        private const val AHEAD_SECONDS = 2
        /** How much of the song is matched against the vocals (2 s, as on the phone). */
        private const val ALIGN_SECONDS = 2
        private const val MAX_LAG_MS = 150
        /** How strongly the music must match the vocals to subtract them (the vocals are part of the music). */
        private const val MIN_MATCH = 0.2f
        private const val RECHECK_MS = 20_000L
        private const val REREAD_MS = 250L
        private const val TICK_NS = 50_000_000L
        private const val PARK_NS = 30_000_000_000L
    }
}
