package desktop.offline

import android.content.FilePrefs
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.AudioQuality
import desktop.data.DesktopDatabase
import java.io.File
import java.util.Calendar
import kotlin.math.exp
import kotlin.math.ln
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Copied word for word from the phone's app/.../download/SmartDownloads.kt (that file also holds its Android worker,
 * so it can't be shared whole): how likely you are to play a song soon, from your own listening.
 */
class PlayLikelihood(events: List<PlayEventEntity>, songs: Map<String, Song>, private val liked: Set<String>, now: Long = System.currentTimeMillis()) {
    private class Stats(var decayed: Double = 0.0, var completionSum: Double = 0.0, var n: Int = 0, var last: Long = 0, var atThisHour: Int = 0)

    private val bySong = HashMap<String, Stats>()
    private val artistWeight = HashMap<String, Double>()
    private val maxArtist: Double
    private val hour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)

    init {
        val cal = Calendar.getInstance()
        for (e in events) {
            val ageDays = (now - e.timestamp) / 86_400_000.0
            val dur = (songs[e.songId]?.durationSec ?: 0) * 1000.0
            val completion = if (dur > 0) (e.playedMs / dur).coerceIn(0.0, 1.0) else 0.7
            // A play only counts as much as it was listened to: a skip barely counts at all.
            val w = exp(-ageDays / 14.0) * ((completion - 0.15) / 0.55).coerceIn(0.05, 1.0)
            val st = bySong.getOrPut(e.songId) { Stats() }
            st.decayed += w
            st.completionSum += completion
            st.n++
            if (e.timestamp > st.last) st.last = e.timestamp
            cal.timeInMillis = e.timestamp
            val h = cal.get(Calendar.HOUR_OF_DAY)
            if (kotlin.math.abs(h - hour).let { minOf(it, 24 - it) } <= 2) st.atThisHour++
            songs[e.songId]?.primaryArtist?.takeIf { it.isNotBlank() }?.let { artistWeight.merge(it.lowercase(), w, Double::plus) }
        }
        maxArtist = artistWeight.values.maxOrNull()?.takeIf { it > 0 } ?: 1.0
    }

    /** How much the songs you play most are by this artist, 0..1. */
    fun artistAffinity(song: Song) = (artistWeight[song.primaryArtist.lowercase()] ?: 0.0) / maxArtist

    /** Probability-like score in 0..1. [recommendedFrom] is the seed song's score, for radio picks. */
    fun score(song: Song, recommendedFrom: Double = 0.0, rank: Int = 0): Double {
        val st = bySong[song.id]
        var z = -2.6
        if (st != null) {
            z += 1.5 * ln(1 + st.decayed)
            z += 2.2 * ((st.completionSum / st.n) - 0.55) // finishing it vs skipping it
            z += 0.6 * (st.atThisHour.toDouble() / st.n)
            val idleDays = (System.currentTimeMillis() - st.last) / 86_400_000.0
            if (idleDays > 60) z -= 0.8
        }
        if (song.id in liked) z += 1.1
        z += 1.7 * artistAffinity(song)
        if (recommendedFrom > 0) z += 1.4 * recommendedFrom * (1.0 - (rank / 60.0).coerceAtMost(0.8))
        return 1 / (1 + exp(-z))
    }
}

/**
 * The phone's SmartDownloadWorker rules, apart from where they run: which picks to add and which to take away this
 * run. Picks get [CacheRoom.PICK_SHARE] of the space; a run adds at most a slice (an eighth of the budget, 150 MB to
 * 1.5 GB) and only every 10 hours unless forced; picks no longer wanted rotate out, at most 25 a run.
 */
object SmartPlan {
    data class Plan(val target: Set<String>, val toAdd: List<Song>, val toRemove: List<String>, val budget: Long, val total: Long)

    /** The phone's slice size for a budget. */
    fun slice(budget: Long): Long = (budget / 8).coerceIn(150L * 1_048_576, 1_536L * 1_048_576)

    fun budget(offlineGb: Float, free: Long, smartBytes: Long): Long =
        minOf((offlineGb * CacheRoom.PICK_SHARE * CacheRoom.GB).toLong(), free + smartBytes).coerceAtLeast(0)

    fun plan(
        ranked: List<Song>,
        sizeOf: (Song) -> Long,
        budget: Long,
        /** A download's state now (null: none). */
        stateOf: (String) -> DownloadState?,
        smartIds: Set<String>,
        disliked: Set<String>,
        canAdd: Boolean,
    ): Plan {
        val target = LinkedHashMap<String, Song>()
        var total = 0L
        for (song in ranked) {
            val size = sizeOf(song)
            if (total + size > budget) continue
            target[song.id] = song
            total += size
        }
        val slice = if (!canAdd) 0L else slice(budget)
        val have = { id: String -> stateOf(id).let { it == DownloadState.DONE || it == DownloadState.DOWNLOADING } }
        val toAdd = ArrayList<Song>()
        var added = 0L
        for (song in target.values) {
            if (have(song.id) || added >= slice) continue
            toAdd += song
            added += sizeOf(song)
        }
        val addIds = toAdd.map { it.id }.toSet()
        val remove = ArrayList<String>()
        var rotated = 0
        for (id in smartIds) {
            val st = stateOf(id)
            when {
                id in disliked -> remove += id
                st == DownloadState.QUEUED && id !in addIds && canAdd -> remove += id
                st == DownloadState.QUEUED && id !in target -> remove += id
                st == DownloadState.DONE && id !in target && rotated < 25 -> { remove += id; rotated++ }
            }
        }
        return Plan(target.keys, toAdd, remove, budget, total)
    }

    /** The phone's rough size of a song at a quality (Downloads.estimatedSongBytes). */
    fun estimatedSongBytes(durationSec: Int, q: AudioQuality): Long {
        val kbps = when (q) { AudioQuality.HIGH -> 150; AudioQuality.NORMAL -> 128; AudioQuality.LOW -> 55 }
        return (durationSec.takeIf { it in 30..1200 } ?: 210) * kbps * 125L
    }
}

/**
 * Smart Downloads on this computer (Settings → Downloads & data): with the switch on, the songs you're most likely to
 * play are downloaded a slice at a time, about twice a day while online, as on the phone. Liked and played songs are
 * scored with [PlayLikelihood]; radio from your 12 strongest favourites adds candidates.
 */
class DesktopSmartDownloads(
    private val database: DesktopDatabase,
    private val downloads: DesktopDownloads,
    private val settings: () -> AppSettings,
    /** Radio from a song (YouTube Music's next with RDAMVM<id>); null when it can't be read. */
    private val radio: suspend (Song) -> List<Song>?,
    /** Whether a song's artist is left out of your taste (Exclusions). */
    private val blocked: (Song) -> Boolean,
    private val prefs: FilePrefs,
    private val mayFetch: () -> Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private var loop: Job? = null

    /** Checks every half hour; a run happens every 12 hours (the phone's periodic work). */
    fun start(scope: CoroutineScope) {
        loop = scope.launch(Dispatchers.IO) {
            delay(60_000)
            while (true) {
                runCatching { if (now() - prefs.getLong(LAST_RUN, 0) > 12 * 3_600_000L) run(force = false) }
                delay(30 * 60_000L)
            }
        }
    }

    /** One run now; [force] lets it add a slice even if one was added recently (the switch or the space changed). */
    suspend fun run(force: Boolean): SmartPlan.Plan? = lock.withLock {
        val s = settings()
        if (!s.smartDownloads || !mayFetch()) return null
        val t = now()
        val events = database.read { it.plays().tasteEventsSince(t - 120L * 86_400_000) }
        val ids = events.map { it.songId }.distinct()
        val known = database.read { db -> ids.chunked(500).flatMap { db.songs().getAll(it) } }.associate { it.id to it.toSong() }.toMutableMap()
        val liked = database.read { it.songs().liked() }.map { it.toSong() }
        liked.forEach { known.putIfAbsent(it.id, it) }
        val model = PlayLikelihood(events, known, liked.map { it.id }.toSet(), t)

        val scored = HashMap<String, Pair<Song, Double>>()
        fun consider(song: Song, score: Double) {
            if (song.durationSec > 1200 || song.isVideo || song.isLocal || song.isRss || blocked(song)) return
            val prev = scored[song.id]
            if (prev == null || prev.second < score) scored[song.id] = song to score
        }
        known.values.forEach { consider(it, model.score(it)) }
        val seeds = scored.values.sortedByDescending { it.second }.take(12)
        for ((seed, seedScore) in seeds) {
            runCatching { radio(seed) }.getOrNull()?.forEachIndexed { i, r -> consider(r, model.score(r, recommendedFrom = seedScore, rank = i)) }
        }
        val ranked = scored.values.sortedByDescending { it.second }.map { it.first }

        val sizeOf = { song: Song -> downloads.bytesOf(song.id) ?: SmartPlan.estimatedSongBytes(song.durationSec, s.audioQuality) }
        val free = downloads.folder.let { (it.takeIf(File::exists) ?: it.parentFile ?: it).usableSpace } - 1_073_741_824L
        val budget = SmartPlan.budget(s.offlineGb, free, downloads.smartBytes())
        val canAdd = force || t - prefs.getLong(LAST_ADDED, 0) > 10 * 3_600_000L
        val plan = SmartPlan.plan(ranked, sizeOf, budget, downloads::stateOf, downloads.smartIds(), emptySet(), canAdd)
        downloads.removeQuietly(plan.toRemove)
        plan.toAdd.forEach { downloads.download(it, smart = true) }
        val edit = prefs.edit().putLong(LAST_RUN, t)
        if (plan.toAdd.isNotEmpty()) edit.putLong(LAST_ADDED, t)
        edit.apply()
        plan
    }

    fun close() { loop?.cancel() }

    companion object {
        const val PREFS = "smart_downloads"
        private const val LAST_RUN = "last_run"
        private const val LAST_ADDED = "last_added"
    }
}
