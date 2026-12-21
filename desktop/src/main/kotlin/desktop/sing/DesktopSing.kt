package desktop.sing

import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.SING_ROOM_UNLIMITED
import com.prism.music.playback.sing.Separation
import com.prism.music.playback.sing.SingPace
import com.prism.music.playback.sing.Spleeter
import com.prism.music.playback.sing.StemStore
import com.prism.music.tr
import desktop.player.Decoder
import desktop.player.Resampler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Properties
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Sing on the desktop (B44): the phone's Sing, karaoke with the song's own backing. Each song's voice is separated on
 * this computer (Spleeter, the phone's own code, on ONNX Runtime) from the very stream the player plays, kept in
 * [store], and taken out of the music as it plays ([VocalStage]) as much as [level] says; [semitones] moves the key
 * (the player's own speed & pitch, see desktop.app's prefs).
 *
 * Songs are separated one at a time, the playing one first, then the next: each first the quick way (seconds a song,
 * so Sing takes effect at once), then its own separation, the best way this computer keeps up with ([SingPace]). The
 * vocals are written as they're worked out.
 */
class DesktopSing(
    dataDir: File,
    private val audio: SongAudio,
    private val networks: SingNetworks,
    /** Sing's settings now: "Get songs ready while Sing is off" and the room for separated vocals (MB). */
    private val prefs: () -> Prefs = { Prefs() },
    /** The song playing now (its id), or null. */
    private val playingId: () -> String? = { null },
    /** The rate the player's decks run at: the vocals are kept at it ([VocalStage]). */
    val rate: Int = 48_000,
) : VocalStage.Source, Closeable {
    data class Prefs(val alwaysReady: Boolean = false, val roomMb: Int = 1024)

    private val root = File(dataDir, "sing")
    override val store = StemStore(root)
    override val quickStore: StemStore get() = store.quick!!

    private val _on = MutableStateFlow(false)
    /** Sing is on (for this run; it's switched on from the player). */
    val on: StateFlow<Boolean> = _on
    private val _level = MutableStateFlow(0f)
    /** How much of the lead vocals stays in: 0 = none (karaoke), 1 = all. */
    val level: StateFlow<Float> = _level
    private val _semitones = MutableStateFlow(0)
    /** The key, moved up or down (−6…+6 semitones). */
    val semitones: StateFlow<Int> = _semitones
    private val _progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    /** Songs being separated: song id → how far, 0..1. */
    val progress: StateFlow<Map<String, Float>> = _progress
    private val _problem = MutableStateFlow<String?>(null)
    /** Why the last song couldn't be got ready, if it couldn't. */
    val problem: StateFlow<String?> = _problem

    @Volatile override var levelNow = 0f
        private set
    @Volatile override var onNow = false
        private set

    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread(r, "prism-sing").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private val dispatcher = worker.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
    private val wanted = ArrayDeque<Song>()
    private var job: Job? = null
    private var releaseJob: Job? = null

    /** The engine failed to load in this run: the quick way stands in till Prism starts again. */
    @Volatile private var engineFailedNow = false

    /** The full separation can run here: its model is downloaded and the engine didn't fail. */
    val fullEngine: Boolean get() = networks.available && !engineFailedNow

    /** Sing can start: its model is on this computer (the quick way alone needs nothing, but Sing asks for the model first, as the phone does). */
    fun engineReady(): Boolean = networks.available || engineFailedNow

    // How fast each network way has gone here ([SingPace]), kept between runs.
    private val paceFile = File(root, "pace.properties")
    private val pace = Properties().apply { runCatching { paceFile.inputStream().use { load(it) } } }
    private fun paceOf(way: Separation): Double? = pace.getProperty(way.name)?.toDoubleOrNull()?.takeIf { it > 0 }
    private fun keepPace(way: Separation, speed: Double, blend: Boolean = true) = synchronized(pace) {
        pace.setProperty(way.name, (if (blend) SingPace.blend(paceOf(way), speed) else speed).toString())
        runCatching { root.mkdirs(); paceFile.outputStream().use { pace.store(it, null) } }
    }

    /** The full and light ways' speeds here (seconds of song a second), null till timed. */
    fun pace(): Pair<Double?, Double?> = paceOf(Separation.FULL) to paceOf(Separation.LIGHT)

    private val _method = MutableStateFlow(choose())
    /** The way songs are separated here now, the best this computer keeps up with. */
    val method: StateFlow<Separation> = _method

    private fun choose(): Separation = SingPace.choose(fullEngine, paceOf(Separation.FULL), paceOf(Separation.LIGHT))

    /** The model downloaded since (or the engine reset): the way is chosen again. */
    fun rechoose() { _method.value = choose() }

    private val working: Boolean get() = onNow || (prefs().alwaysReady && !heldBack)
    @Volatile private var offAt = 0L
    private val stillWorking: Boolean get() = !letGo && !closed && (working || System.nanoTime() - offAt < GRACE_NS)
    @Volatile private var letGo = false
    @Volatile private var heldBack = false
    @Volatile private var closed = false

    fun setOn(on: Boolean) {
        _on.value = on
        onNow = on
        if (on) heldBack = false
        if (!on) offAt = System.nanoTime()
        if (!on && !prefs().alwaysReady) {
            synchronized(wanted) { wanted.clear() }
            scheduleRelease()
        }
    }

    fun setLevel(v: Float) {
        _level.value = v.coerceIn(0f, 1f)
        levelNow = _level.value
    }

    fun setSemitones(v: Int) { _semitones.value = v.coerceIn(-6, 6) }

    /** Songs Sing works with: not live streams, not podcast episodes. */
    fun canSing(song: Song) = !song.isLive && !song.isEpisode && song.id.isNotBlank()

    /** What Sing has for a song now, for the words on screen (the phone's Sing.Status). */
    sealed interface Status {
        data class Starting(val done: Float) : Status
        data class QuickWhileOwn(val done: Float) : Status
        data object Quick : Status
        data object Out : Status
    }

    fun status(id: String): Status = when {
        store.complete(id) && store.meta(id)?.method != Separation.QUICK.name -> Status.Out
        quickStore.complete(id) || store.complete(id) -> if (needsOwn(id)) Status.QuickWhileOwn(store.progress(id)) else Status.Quick
        else -> Status.Starting(quickStore.progress(id))
    }

    private fun done(id: String): Boolean =
        store.complete(id) && (store.meta(id)?.method != Separation.QUICK.name || _method.value == Separation.QUICK)

    private fun quickDone(id: String): Boolean = done(id) || quickStore.complete(id)

    private fun needsOwn(id: String): Boolean = _method.value != Separation.QUICK && fullEngine && !done(id)

    /** Separates [songs] (the playing one first, then the ones coming up), skipping what's done or can't be done. */
    fun prepare(songs: List<Song>) {
        if (!working || !engineReady() || closed) return
        val todo = songs.filter { canSing(it) && (!quickDone(it.id) || needsOwn(it.id)) }
        synchronized(wanted) {
            wanted.removeAll { w -> todo.none { it.id == w.id } }
            todo.asReversed().forEach { s -> wanted.removeAll { it.id == s.id }; wanted.addFirst(s) }
        }
        if (job?.isActive != true) job = scope.launch { drain() }
    }

    /** Downloads Sing's model (once); the way is chosen again after. */
    suspend fun downloadModel(model: SingModel): Boolean = model.download().also { rechoose() }

    private suspend fun drain() {
        while (true) {
            if (!working || closed) return
            val (next, quickPass) = synchronized(wanted) {
                nextPass(wanted.map { it.id }, ::quickDone, ::needsOwn)?.let { (id, q) -> wanted.first { it.id == id } to q }
                    ?: run { wanted.clear(); null }
            } ?: return
            runCatching { withContext(dispatcher) { separate(next, quickPass) } }
                .onSuccess {
                    _problem.value = it
                    if (quickPass && !quickDone(next.id)) synchronized(wanted) { wanted.removeAll { w -> w.id == next.id } }
                }
                .onFailure {
                    synchronized(wanted) { wanted.removeAll { w -> w.id == next.id } }
                    if (it !is SingStopped) _problem.value = failure(it)
                    // Nothing more of it to do: its fetched copy goes.
                    letGoOf(next.id)
                }
            _progress.update { it - next.id }
        }
    }

    /** What the listener's told when a song couldn't be got ready: why, and that it plays on as it is. */
    private fun failure(t: Throwable): String {
        val why = if (t is EngineFailed) tr(R.string.sing_engine_didn_t_start) else t.message?.takeIf { it.isNotBlank() } ?: tr(R.string.couldn_t_get_this_song_ready)
        return why + "\n" + tr(R.string.sing_song_plays_as_it_is)
    }

    private class EngineFailed(cause: Throwable) : IOException(cause)
    private class SteppedDown : IOException()

    // The song in hand, fetched once for both its passes.
    private var held: Pair<String, SongAudio.Fetched>? = null

    private fun fetched(song: Song): SongAudio.Fetched {
        held?.let { (id, f) -> if (id == song.id) return f else { runCatching { f.close() }; held = null } }
        return audio.fetch(song) { !stillWorking }.also { held = song.id to it }
    }

    private fun letGoOf(id: String) {
        held?.let { (h, f) -> if (h == id) { runCatching { f.close() }; held = null } }
    }

    /** The networks for [way], or the quick way from now on (this run) if the engine won't load. */
    private fun networksFor(way: Separation): Networks = try {
        networks.load(way)
    } catch (t: Throwable) {
        engineFailedNow = true
        runCatching { networks.close() }
        _method.value = choose()
        throw EngineFailed(t)
    }

    /**
     * Works out [song]'s vocals and writes them as it goes: with [quickPass], the quick way's stand-in into the quick
     * store; otherwise its own vocals into [store], each chunk the best way this computer keeps up with, stopping if it
     * falls back to the quick way (the stand-in is there already). What to tell the listener about it, if anything.
     */
    private fun separate(song: Song, quickPass: Boolean): String? {
        val id = song.id
        if (if (quickPass) quickDone(id) else !needsOwn(id)) return null
        val target = if (quickPass) quickStore else store
        val started = System.nanoTime()
        letGo = false
        _progress.update { it + (id to 0f) }
        val src = fetched(song)
        val way = if (quickPass) Separation.QUICK else choose()
        if (!quickPass) _method.value = way
        if (way == Separation.QUICK && !quickPass) { letGoOf(id); return null }
        val nets = networksFor(way)
        var least = way
        var steppedDown = false
        var quickChunks = 0
        var monoChunks = 0
        try {
            target.delete(id)
            val written = src.decoder().use { dec ->
                val expected = if (dec.durationFrames > 0) Math.round(dec.durationFrames.toDouble() * rate / dec.sampleRate) else Long.MAX_VALUE
                target.writeMeta(id, StemStore.Meta(rate, expected.coerceIn(1, Long.MAX_VALUE / 2)))
                target.pcm(id).createNewFile()
                val spleeter = Spleeter(nets.env, nets.vocals, nets.accompaniment).also { it.method = way }
                if (!quickPass) spleeter.onChunk = { _, ms ->
                    val ran = spleeter.ran
                    if (ran != Separation.QUICK) keepPace(ran, SingPace.speed(Spleeter.CHUNK_SECONDS, ms))
                    if (ran.ordinal > least.ordinal) least = ran
                    val next = choose()
                    if (next == Separation.QUICK) steppedDown = true else spleeter.method = next
                    _method.value = next
                }
                val back = Resampler(Spleeter.RATE, rate)
                val reader = PieceReader(dec, Resampler(dec.sampleRate, Spleeter.RATE))
                var count = 0L
                BufferedOutputStream(FileOutputStream(target.pcm(id)), 1 shl 16).use { out ->
                    val bytes = ByteArray(16 * 1024)
                    fun write(v: FloatArray, cap: Long) {
                        val frames = minOf(v.size / 2L, cap - count).toInt().coerceAtLeast(0)
                        var i = 0
                        while (i < frames * 2) {
                            var n = 0
                            while (n < bytes.size && i < frames * 2) {
                                val s = (v[i] * 32767f).toInt().coerceIn(-32768, 32767)
                                bytes[n] = s.toByte(); bytes[n + 1] = (s shr 8).toByte()
                                n += 2; i++
                            }
                            out.write(bytes, 0, n)
                        }
                        count += frames
                    }
                    try {
                        while (true) {
                            if (!stillWorking) throw SingStopped(tr(R.string.sing_was_switched_off))
                            if (steppedDown) throw SteppedDown()
                            val in44 = reader.next() ?: break
                            val v = spleeter.feed(in44)
                            if (v.isNotEmpty()) {
                                write(back.process(v, v.size / 2), expected)
                                out.flush()
                                if (expected != Long.MAX_VALUE) _progress.update { it + (id to (count.toFloat() / expected).coerceAtMost(0.99f)) }
                            }
                        }
                    } finally {
                        reader.stop()
                    }
                    // Exactly as long as the song as decoded (the resampling round trip can be a sample out).
                    val decoded = Math.round(reader.decoded.toDouble() * rate / dec.sampleRate)
                    val rest = spleeter.finish()
                    write(back.process(rest, rest.size / 2), decoded)
                    write(back.flush(), decoded)
                    if (count < decoded) write(FloatArray(((decoded - count) * 2).toInt()), decoded)
                }
                quickChunks = spleeter.quickChunks
                monoChunks = spleeter.monoChunks
                count
            }
            // Marked complete only once every byte is in the file.
            target.writeMeta(id, StemStore.Meta(rate, written, complete = true, method = least.name))
            if (!quickPass) { quickStore.delete(id); letGoOf(id) }
            // Stepped down from the full way: the backing's network isn't needed any more.
            if (_method.value != Separation.FULL) networks.dropBacking()
            lastSeconds = (System.nanoTime() - started) / 1e9
            // The quick pass with no own separation to come: the fetched copy isn't needed either.
            if (quickPass && !needsOwn(id)) letGoOf(id)
            val mono = quickChunks > 0 && monoChunks == quickChunks
            return if (mono && !needsOwn(id)) tr(R.string.sing_mono_song) else null
        } catch (_: SteppedDown) {
            target.delete(id)
            letGoOf(id)
            return null
        } catch (t: Throwable) {
            target.delete(id)
            throw t
        } finally {
            val room = prefs().roomMb
            if (room < SING_ROOM_UNLIMITED) store.trim(room * 1_048_576L, setOfNotNull(id, playingId()))
        }
    }

    /** How long the last pass took, in seconds (diagnostics and the speed check). */
    @Volatile var lastSeconds = 0.0
        private set

    /** The networks take ~100 MB: let go of them a few minutes after Sing is switched off. */
    private fun scheduleRelease() {
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(RELEASE_MS)
            withContext(dispatcher) { if (!working) networks.close() }
        }
    }

    /** Lets go of the song in hand at once (Sing switched off for good, or Prism quitting). */
    fun letGoNow() {
        letGo = true
        synchronized(wanted) { wanted.clear() }
    }

    /** Clears every song's separated vocals (Settings). */
    fun clearStore() = store.clear()

    /**
     * Sing's model removed (Settings): Sing switched off, the song in hand let go and the networks closed on Sing's own
     * thread (never under a separation that's using them), and only then the files deleted.
     */
    suspend fun removeModel(model: SingModel) {
        setOn(false)
        letGoNow()
        withContext(dispatcher) { letGoOfHeld(); networks.close() }
        model.delete()
        rechoose()
    }

    private fun letGoOfHeld() {
        held?.second?.let { runCatching { it.close() } }
        held = null
    }

    override fun close() {
        closed = true
        letGoNow()
        releaseJob?.cancel()
        // Handed to Sing's thread before it's told to stop, so it runs (after a separation still under way stops).
        runCatching { worker.execute { letGoOfHeld(); runCatching { networks.close() } } }
        worker.shutdown()
        runCatching { worker.awaitTermination(2, TimeUnit.SECONDS) }
        scope.cancel()
    }

    companion object {
        /** How long the song in hand is still finished after Sing is switched off. */
        private const val GRACE_NS = 90_000_000_000L
        internal var RELEASE_MS = 3 * 60_000L

        /**
         * Which song to work on next, and whether it's its quick pass (the phone's Sing.nextPass): the playing song's
         * and the next one's quick stand-ins first, then each song's own separation in order, any later song's
         * stand-in just before its own. Null when there's nothing left to do.
         */
        fun nextPass(ids: List<String>, quickDone: (String) -> Boolean, needsOwn: (String) -> Boolean): Pair<String, Boolean>? {
            ids.take(2).firstOrNull { !quickDone(it) }?.let { return it to true }
            for (id in ids) {
                if (!quickDone(id)) return id to true
                if (needsOwn(id)) return id to false
            }
            return null
        }
    }
}

/**
 * Decodes a song and brings it to Spleeter's 44.1 kHz on a thread of its own, up to [AHEAD] pieces ahead of [next]
 * (the phone's PieceReader). Ends with the resampler's tail; an error on that thread comes out of [next].
 */
internal class PieceReader(private val dec: Decoder, private val toModel: Resampler) {
    private val queue = ArrayBlockingQueue<FloatArray>(AHEAD)
    @Volatile private var stopped = false
    @Volatile private var error: Throwable? = null
    /** Frames decoded so far, at the decoder's rate. */
    @Volatile var decoded = 0L
        private set
    private val thread = Thread({
        try {
            while (!stopped) {
                val c = dec.read() ?: break
                decoded += c.frames
                put(toModel.process(c.data, c.frames))
            }
            if (!stopped) put(toModel.flush())
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            error = t
        } finally {
            if (!stopped) runCatching { put(END) }
        }
    }, "prism-sing-decode").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }

    private fun put(p: FloatArray) {
        while (!stopped) if (queue.offer(p, 100, TimeUnit.MILLISECONDS)) return
    }

    /** The next piece at 44.1 kHz, or null once the song is over. */
    fun next(): FloatArray? {
        val p = queue.take()
        error?.let { throw it }
        return if (p === END) null else p
    }

    fun stop() {
        stopped = true
        thread.interrupt()
        thread.join()
    }

    private companion object {
        const val AHEAD = 6
        val END = FloatArray(0)
    }
}
