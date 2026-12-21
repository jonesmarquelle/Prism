package desktop.player

import android.content.SharedPreferences
import com.prism.music.data.SongTraits
import com.prism.music.data.TraitsSink
import com.prism.music.data.model.Song
import com.prism.music.playback.Downmix
import com.prism.music.playback.Energy
import com.prism.music.playback.MixTempo
import com.prism.music.playback.MusicKey
import com.prism.music.playback.Tempo
import java.io.Closeable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import kotlin.math.abs
import kotlin.math.max

/**
 * The song scan (milestone 5, B19): a song's tempo, beats, edges, key, loudness and energy, read with the phone's own
 * maths ([MixTempo.analyseStream]: the same bands, key detector, loudness and song shape) from sound decoded by the
 * desktop's own decoders. Crossfade places its blends by it, Automix picks its moves by it and DJ mode orders by it.
 *
 * What it finds is kept where the phone keeps it: the `mix_tempo`, `song_key`, `song_loudness` and `song_peak` prefs (the
 * same names and encodings, [prefs]) and the `song_traits` table ([traits]), which the desktop's smart playlists read.
 *
 * One song at a time on one thread at the lowest priority, and as the phone does ([MixTempo.ease]): it steps aside while
 * the listener is busy ([busy]: a song opening, the sound just run dry), and asks only for the songs worth it
 * ([MixTempo.worthScanning]). A song's end waiting for its scan ([want] with `urgent`) goes first.
 */
class SongScanner(
    /** Where a scan's sound comes from: the song's whole audio, from its start (the player's own opener; closed after). */
    private val open: (Song) -> Track,
    /** The phone's prefs files, by name (FilePrefsContext on the desktop). */
    private val prefs: (String) -> SharedPreferences,
    private val traits: TraitsSink? = null,
    /** The listener is busy now: a scan waits (checked between pieces of a song). */
    private val busy: () -> Boolean = { false },
    private val log: (String) -> Unit = {},
    /** Where each song's outline goes (the phone's files/waves): Mix it yourself's waveforms, the waveform bar's. */
    val waves: com.prism.music.data.SongWaves? = null,
) : Closeable, SongScans {
    private val tempoPrefs = prefs("mix_tempo")
    private val loudPrefs = prefs("song_loudness")
    private val peakPrefs = prefs("song_peak")
    private val keyPrefs = prefs("song_key")
    private val failed = ConcurrentHashMap.newKeySet<String>()
    private val queue = LinkedBlockingDeque<Song>()
    private val queued = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var running = true
    /** The song being scanned now (its id), for tests and the diagnostics. */
    @Volatile var scanning: String? = null; private set
    /** Called on the scan thread after each song is done (found or not). */
    @Volatile var onScanned: (String, Tempo?) -> Unit = { _, _ -> }

    private val thread = Thread({ run() }, "prism-song-scan").apply { isDaemon = true; priority = Thread.MIN_PRIORITY; start() }

    /** A song's tempo and edges (the phone's MixTempo.cached), or null when it hasn't been scanned or has no clear beat. */
    override fun cached(id: String): Tempo? = tempoPrefs.getString(id, null)?.let(Tempo::decode)

    /** Its key (the phone's MixTempo.key), or null. */
    override fun key(id: String): MusicKey? = keyPrefs.getString(id, null)?.let(MusicKey::decode)

    override fun loudness(id: String): Float? = loudPrefs.getFloat(id, Float.NaN).takeIf { !it.isNaN() }

    /** Scanned the way this build scans (edges and key read), or found to have no clear music. */
    override fun scanned(id: String): Boolean = loudPrefs.contains(id) && tempoPrefs.getString(id, null)?.let(Tempo::isOld) != true &&
        keyPrefs.getString(id, null).let { it != null && (it.startsWith("${MusicKey.VERSION}|") || it == "none:${MusicKey.VERSION}") }

    /** Asks for [songs] to be scanned (those not yet), in order; [urgent] ones go before the rest. */
    override fun want(songs: List<Song>, urgent: Boolean) {
        val todo = songs.filter { it.id.isNotBlank() && !it.isLive && !it.isEpisode && !scanned(it.id) && it.id !in failed }
        val list = if (urgent) todo.reversed() else todo
        for (s in list) {
            if (!queued.add(s.id)) { if (urgent) { queue.removeIf { it.id == s.id }; queue.addFirst(s) }; continue }
            if (urgent) queue.addFirst(s) else queue.addLast(s)
        }
    }

    override fun pending(id: String): Boolean = id in queued || scanning == id

    override fun close() {
        running = false
        thread.interrupt()
    }

    private fun run() {
        while (running) {
            val song = try { queue.take() } catch (_: InterruptedException) { continue }
            // Marked as being scanned before it leaves the queue, so [pending] never reads false in between.
            scanning = song.id
            queued.remove(song.id)
            if (scanned(song.id) || song.id in failed) { scanning = null; continue }
            val started = System.nanoTime()
            val found = runCatching { scanNow(song) }
            scanning = null
            val ms = (System.nanoTime() - started) / 1_000_000
            found.onFailure {
                if (it is InterruptedException) return
                failed += song.id
                log("song scan of ${song.id} failed after $ms ms: $it")
            }
            // Too short (under 20 s of sound) or not read at all: kept as such, so it isn't fetched and read again each time.
            if (found.isSuccess && found.getOrNull() == null) { storeNone(song.id); log("scanned ${song.id} in $ms ms: too short to read") }
            found.getOrNull()?.let { s ->
                store(song.id, s)
                val t = s.tempo
                log("scanned ${song.id} in $ms ms: " + (if (t == null) "no clear beat" else "%.1f BPM (confidence %.1f), music %d–%d ms".format(t.bpm, t.confidence, t.firstSoundMs, t.lastSoundMs)) +
                    ", key ${s.key?.let { "${it.name} (${it.camelot})" } ?: "unclear"}")
            }
            runCatching { onScanned(song.id, found.getOrNull()?.tempo) }
        }
    }

    private fun scanNow(song: Song): MixTempo.Scan? {
        // Not even opened (a whole song fetched) while the listener is busy.
        waitWhileBusy()
        val t = open(song)
        try {
            return scan(t.decoder, onWave = { w -> waves?.let { runCatching { it.put(song.id, w) } } }) { waitWhileBusy() }
        } finally {
            runCatching { t.close() }
        }
    }

    /** Waits while the listener is busy (up to a minute at a time, as the phone's touches). */
    private fun waitWhileBusy() {
        var waited = 0
        while (running && waited < 60_000 && runCatching { busy() }.getOrDefault(false)) { Thread.sleep(100); waited += 100 }
        if (Thread.interrupted()) throw InterruptedException()
    }

    /** Read, and nothing to find (under 20 s of sound): no beat, no key, no loudness, but [scanned]. */
    private fun storeNone(id: String) {
        tempoPrefs.edit().putString(id, "none").apply()
        loudPrefs.edit().putFloat(id, Float.NaN).apply()
        keyPrefs.edit().putString(id, "none:${MusicKey.VERSION}").apply()
    }

    private fun store(id: String, s: MixTempo.Scan) {
        tempoPrefs.edit().putString(id, s.tempo?.encode() ?: "none").apply()
        loudPrefs.edit().putFloat(id, s.lufs ?: Float.NaN).apply()
        peakPrefs.edit().putFloat(id, s.peakDb ?: Float.NaN).apply()
        keyPrefs.edit().putString(id, s.key?.encode() ?: "none:${MusicKey.VERSION}").apply()
        runCatching { traits?.record(SongTraits(id, s.tempo, s.key, s.lufs, Energy.of(s.lufs, s.tempo?.confidence, s.brightness), whole = true)) }
    }

    companion object {
        /**
         * The app's scanner: prefs in [dataDir]`/prefs` (beside the others), traits in [database]'s `song_traits`, its
         * steps logged to the diagnostics.
         */
        fun create(dataDir: java.io.File, database: desktop.data.DesktopDatabase?, open: (Song) -> Track, busy: () -> Boolean): SongScanner {
            val ctx = android.content.FilePrefsContext(java.io.File(dataDir, "prefs"))
            val sink = database?.let { db ->
                TraitsSink { t -> runCatching { db.write { r -> r.traits().let { dao -> if (SongTraits.replaces(t, dao.get(t.id))) dao.put(t.entity()) } } } }
            }
            return SongScanner(open, { name -> ctx.getSharedPreferences(name, 0) }, sink, busy, { line ->
                com.prism.music.playback.AudioDiagnostics.log("background", line)
            }, runCatching { com.prism.music.data.SongWaves(android.content.Context(dataDir)) }.getOrNull())
        }

        /**
         * Reads a song from [d] (from its start) the way the phone's scan does: mono at about 11–12 kHz (every
         * rate/11025-th average, [Downmix]), at most 15 minutes, in [MixTempo.STREAM_CHUNK] pieces; [step] between
         * pieces. Null under 20 s of sound.
         */
        internal fun scan(d: Decoder, onWave: (FloatArray) -> Unit = {}, step: () -> Unit = {}): MixTempo.Scan? =
            if (d.sampleRate <= 0) null else MixTempo.analyseStream(
            feed = { onChunk ->
                val factor = max(1, d.sampleRate / 11025)
                val sr = d.sampleRate / factor
                val chunk = FloatArray(MixTempo.STREAM_CHUNK)
                var len = 0
                var count = 0L
                var peak = 0f
                val mono = Downmix()
                d.seek(0)
                while (true) {
                    val c = d.read() ?: break
                    step()
                    val data = c.data
                    for (f in 0 until c.frames) {
                        val l = data[2 * f]; val r = data[2 * f + 1]
                        val a = max(abs(l), abs(r)); if (a > peak) peak = a
                        mono.push((l + r) / 2)
                        if (mono.ready(factor)) {
                            chunk[len++] = mono.take(factor)
                            count++
                            if (len == chunk.size) { onChunk(chunk, len, sr); len = 0 }
                        }
                    }
                    if (count > MAX_SECONDS * sr) break
                }
                if (len > 0) onChunk(chunk, len, sr)
                if (count < sr * 20L) -1f else peak
            },
            onWave = onWave,
            step = {},
        )

        private const val MAX_SECONDS = 15 * 60L
    }
}
