package desktop.recognize

import com.prism.music.R
import com.prism.music.data.db.RecognitionDao
import com.prism.music.data.db.RecognitionEntity
import com.prism.music.data.model.Song
import com.prism.music.data.recognize.ShazamResult
import com.prism.music.data.recognize.ShazamSignature
import com.prism.music.tr
import desktop.player.Resampler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Base64
import kotlin.math.sqrt

/**
 * Song recognition on the desktop (B45), the phone's Recognizer: listens through this computer's microphone (up to 12 s,
 * asking Shazam with what's heard at 4, 8 and 12 s and stopping at the first match), then finds the song on YouTube
 * Music. The sound never leaves this computer: only its fingerprint ([ShazamSignature]) goes, the phone's way (the
 * shared Shazam client, with its fixed stand-in place and time zone). Offline, the fingerprint is kept and looked up
 * the next time Prism can ([lookUpPending]).
 */
class DesktopRecognizer(
    private val microphone: Microphone,
    /** Shazam (the shared client), or tests' stand-in. Blocking (network). */
    private val lookup: (ShazamSignature) -> ShazamResult,
    /** The song on YouTube Music for a match (the phone's youtubeSong), or null. */
    private val findSong: suspend (ShazamResult.Match) -> Song?,
    /** Where found songs and kept fingerprints go (null: kept nowhere). */
    private val history: () -> RecognitionDao?,
    private val scope: CoroutineScope,
    /** Prism's own playing: paused while listening (it would only hear itself), and played again after. */
    private val playing: () -> Boolean = { false },
    private val setPlaying: (Boolean) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    /** How many samples count as nothing heard at all (Windows hands silence to blocked apps). */
    private val silentAfterMs: Long = 2_000,
) {
    sealed interface State {
        data object Idle : State
        /** [heardMs] of up to [MAX_MS]; [level] 0..1, how loud it is. */
        data class Listening(val heardMs: Long, val level: Float) : State
        /** [offsetMs]: where in the song the recording began; [heardAt]: when it began (so playing carries on from there). */
        data class Found(val recognition: RecognitionEntity, val song: Song?, val offsetMs: Long? = null, val heardAt: Long = 0) : State {
            fun startAt(now: Long): Long = startMs(offsetMs, heardAt, now, (song?.durationSec ?: 0) * 1000L)
        }
        data object NotFound : State
        /** Offline: the fingerprint is kept and looked up later. */
        data object Saved : State
        data object RateLimited : State
        /** [blocked]: Windows' privacy settings keep the microphone off (the page offers Windows' settings). */
        data class Failed(val message: String, val blocked: Boolean = false) : State
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state
    private var job: Job? = null
    @Volatile private var resumeAfter = false

    fun reset() { if (job?.isActive != true) _state.value = State.Idle }

    val listening: Boolean get() = job?.isActive == true

    /** Starts listening ([pausePrism]: Prism's own playing pauses meanwhile, and plays again after). */
    fun start(pausePrism: Boolean = true) {
        if (job?.isActive == true) return
        resumeAfter = pausePrism && playing()
        if (resumeAfter) setPlaying(false)
        _state.value = State.Listening(0, 0f)
        job = scope.launch {
            try {
                _state.value = listen()
            } catch (e: CancellationException) {
                _state.value = State.Idle
                throw e
            } catch (e: MicProblem) {
                _state.value = State.Failed(e.message ?: tr(R.string.couldn_t_listen), blocked = e is MicProblem.Blocked)
            } catch (e: Exception) {
                _state.value = State.Failed(e.message ?: tr(R.string.couldn_t_listen))
            } catch (e: Throwable) {
                // Never left showing "Listening" after something went badly wrong.
                _state.value = State.Failed(tr(R.string.couldn_t_listen))
                throw e
            } finally {
                if (resumeAfter) { resumeAfter = false; withContext(NonCancellable) { setPlaying(true) } }
            }
        }
    }

    fun cancel() { job?.cancel() }

    private suspend fun listen(): State = withContext(Dispatchers.IO) {
        val mic = microphone.open()
        // A read waiting on the microphone doesn't see a cancel: the microphone is closed the moment this is cancelled
        // (Cancel, or Prism quitting), which lets the read go. Closed once, here, either way.
        val closer = launch(start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { runCatching { mic.close() } } }
        val rate = mic.rate
        val all = ShortArray((rate * MAX_MS / 1000).toInt())
        var have = 0
        val chunk = ShortArray(rate / 10)
        val tries = ArrayList<Deferred<ShazamResult?>>()
        var nextTry = 0
        val offline = AtomicBoolean(false)
        var rateLimited = false
        var loudest = 0
        var heardAt = now()
        try {
            heardAt = now()
            while (isActive && have < all.size) {
                val n = mic.read(chunk, 0, minOf(chunk.size, all.size - have))
                if (n < 0) break
                if (n == 0) { kotlinx.coroutines.delay(10); continue }
                System.arraycopy(chunk, 0, all, have, n)
                have += n
                var sum = 0.0
                for (i in 0 until n) { sum += chunk[i] * chunk[i].toDouble(); loudest = maxOf(loudest, kotlin.math.abs(chunk[i].toInt())) }
                _state.value = State.Listening(have * 1000L / rate, (sqrt(sum / n) / 6000).toFloat().coerceIn(0f, 1f))
                // Nothing at all, not even a microphone's hiss: Windows is handing over silence (a privacy switch).
                if (loudest == 0 && have * 1000L / rate >= silentAfterMs) return@withContext State.Failed(tr(R.string.d_mic_silent), blocked = true)
                if (nextTry < TRIES_MS.size && have * 1000L / rate >= TRIES_MS[nextTry]) {
                    nextTry++
                    val samples = to16k(all, have, rate)
                    tries += async {
                        try {
                            runInterruptible { lookup(ShazamSignature.of(samples)) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            offline.set(true); null
                        }
                    }
                }
                matched(tries)?.let { m -> tries.forEach { it.cancel() }; return@withContext found(m, heardAt) }
                if (tries.any { it.isCompleted && it.getCompleted() == ShazamResult.RateLimited }) { rateLimited = true; break }
            }
        } finally {
            closer.cancel()
        }
        // The tries still out: the first match wins (the others are called off); a slow one doesn't hold up a found one.
        while (true) {
            matched(tries)?.let { m -> tries.forEach { it.cancel() }; return@withContext found(m, heardAt) }
            if (tries.all { it.isCompleted }) break
            kotlinx.coroutines.delay(20)
        }
        if (tries.any { it.getCompleted() == ShazamResult.RateLimited }) rateLimited = true
        when {
            rateLimited -> State.RateLimited
            offline.get() && have >= rate * 3 -> {
                // Kept for later: only the fingerprint.
                val sig = ShazamSignature.of(to16k(all, have, rate))
                history()?.insert(RecognitionEntity(at = now(), status = "pending", signature = Base64.getEncoder().encodeToString(sig.encode())))
                State.Saved
            }
            else -> State.NotFound
        }
    }

    private fun matched(tries: List<Deferred<ShazamResult?>>): ShazamResult.Match? =
        tries.firstNotNullOfOrNull { t -> if (t.isCompleted && !t.isCancelled) t.getCompleted() as? ShazamResult.Match else null }

    private suspend fun found(m: ShazamResult.Match, heardAt: Long): State {
        val song = runCatching { findSong(m) }.getOrNull()
        val row = RecognitionEntity(
            at = now(), status = "found", title = m.title, artist = m.artist, album = m.album,
            cover = m.cover, shazamKey = m.key, videoId = song?.id,
        )
        val id = history()?.insert(row) ?: 0
        return State.Found(row.copy(id = id), song, m.offsetMs, heardAt)
    }

    /** Fingerprints kept while offline, looked up now (at start, and each time the Recognize window opens). How many were found. */
    suspend fun lookUpPending(): Int = withContext(Dispatchers.IO) {
        val dao = history() ?: return@withContext 0
        var found = 0
        for (p in dao.pending()) {
            val sig = runCatching { ShazamSignature.decode(Base64.getDecoder().decode(p.signature ?: continue)) }.getOrNull()
            if (sig == null) { dao.delete(p.id); continue }
            val r = runCatching { lookup(sig) }.getOrElse { return@withContext found }
            when (r) {
                is ShazamResult.Match -> {
                    val song = runCatching { findSong(r) }.getOrNull()
                    dao.put(p.copy(status = "found", title = r.title, artist = r.artist, album = r.album, cover = r.cover, shazamKey = r.key, videoId = song?.id, signature = null))
                    found++
                }
                ShazamResult.NoMatch -> dao.put(p.copy(status = "none", signature = null))
                ShazamResult.RateLimited -> return@withContext found
            }
        }
        found
    }

    /** Audio at 16 kHz, as the fingerprint wants it. */
    private fun to16k(all: ShortArray, have: Int, rate: Int): ShortArray {
        if (rate == ShazamSignature.RATE) return all.copyOf(have)
        val stereo = FloatArray(have * 2) { all[it / 2] / 32768f }
        val r = Resampler(rate, ShazamSignature.RATE)
        val a = r.process(stereo, have)
        val b = r.flush()
        val frames = (a.size + b.size) / 2
        return ShortArray(frames) { i ->
            val v = if (i * 2 < a.size) a[i * 2] else b[i * 2 - a.size]
            (v * 32767).toInt().coerceIn(-32768, 32767).toShort()
        }
    }

    companion object {
        const val MAX_MS = 12_000L
        private val TRIES_MS = longArrayOf(4_000, 8_000, 12_000)
        private const val END_ROOM_MS = 5_000L

        /**
         * Where a recognized song starts so it carries on from what was heard (the phone's Recognizer.startMs, #215):
         * Shazam's [offsetMs] plus the time since it began, kept a few seconds short of the end; from the start
         * without an offset.
         */
        fun startMs(offsetMs: Long?, heardAt: Long, now: Long, durationMs: Long): Long {
            if (offsetMs == null || offsetMs < 0 || (durationMs > 0 && offsetMs >= durationMs)) return 0
            val at = offsetMs + (now - heardAt).coerceAtLeast(0)
            return if (durationMs > 0) at.coerceAtMost((durationMs - END_ROOM_MS).coerceAtLeast(0)) else at
        }

        /** The phone's Recognizer.norm: a title or artist reduced to its letters and digits, without brackets or "- ...". */
        fun norm(s: String) = java.text.Normalizer.normalize(s.lowercase().replace(Regex("""\s*[(\[][^)\]]*[)\]]"""), "").substringBefore(" - "), java.text.Normalizer.Form.NFD)
            .filter { it.isLetterOrDigit() }

        /** The best of [results] for [m] (the phone's youtubeSong): title and artist agreeing, else the first. */
        fun pick(m: ShazamResult.Match, results: List<Song>): Song? {
            val title = norm(m.title)
            val artists = m.artist.split(",", "&", " feat. ", " ft. ", " x ").map { norm(it) }.filter { it.isNotEmpty() }
            fun score(s: Song): Int {
                var p = 0
                val t = norm(s.title)
                if (t == title) p += 3 else if (t.startsWith(title) || title.startsWith(t)) p += 2
                if (s.artists.any { a -> artists.any { norm(a.name) == it || norm(a.name).contains(it) || it.contains(norm(a.name)) } }) p += 3
                return p
            }
            return results.maxByOrNull { score(it) }?.takeIf { score(it) >= 3 } ?: results.firstOrNull()
        }
    }
}
