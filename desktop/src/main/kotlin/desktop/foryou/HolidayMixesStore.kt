package desktop.foryou

import com.prism.music.data.foryou.Mix
import com.prism.music.data.model.Song
import com.prism.music.data.seasonal.HolidayMix
import com.prism.music.data.seasonal.HolidayMixes
import com.prism.music.tr
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Clock
import java.time.LocalDate
import java.time.temporal.IsoFields
import java.util.concurrent.ConcurrentHashMap

/**
 * Prism's holiday mixes on this computer (the phone's SeasonalMixes, 1.8.0, by the same rules): made when one is opened
 * in its season, or ahead while Home's row of them shows, kept in the data folder's `seasonal` for the season and made
 * again about once a week, from YouTube Music signed out ([build]: the phone's own HolidayMixMaker). Nothing about the
 * listener goes into them.
 */
class HolidayMixesStore(
    private val dir: File,
    private val scope: CoroutineScope,
    /** Makes a mix's songs for a week (YouTube Music's searches, HolidayMixMaker.build); a test makes its own. */
    private val build: suspend (HolidayMix, String) -> List<Song>,
    /** How long Home's row is shown before making ahead starts: Home's own loading goes first. */
    private val aheadAfterMs: Long = AHEAD_AFTER_MS,
) {
    /** The clock the season is read from; a test sets a date of its own. */
    @Volatile var clock: Clock? = null

    fun today(): LocalDate = LocalDate.now(clock ?: Clock.systemDefaultZone())

    @Serializable
    data class Kept(val id: String, val season: String, val made: Long, val songs: List<Song>)

    private val json = Json { ignoreUnknownKeys = true }
    private val memory = ConcurrentHashMap<String, Kept>()
    private val building = ConcurrentHashMap<String, Deferred<Kept?>>()
    private val background = Mutex()
    @Volatile private var ahead: Job? = null

    private fun file(mix: HolidayMix) = File(dir, mix.key + ".json")
    private fun season(mix: HolidayMix, date: LocalDate = today()) = "${date.year}-${mix.holiday.name}"
    private fun week(date: LocalDate = today()) = "${date.get(IsoFields.WEEK_BASED_YEAR)}-W${date.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR)}"

    /** [mix] as kept for this season, if it is (no network). */
    suspend fun kept(mix: HolidayMix): Kept? {
        val want = season(mix)
        memory[mix.id]?.takeIf { it.season == want }?.let { return it }
        return withContext(Dispatchers.IO) {
            val f = file(mix)
            val k = runCatching { json.decodeFromString(Kept.serializer(), f.readText()) }.getOrNull()
            if (k != null && k.season != want) { f.delete(); null } else k?.also { memory[mix.id] = it }
        }
    }

    private fun fresh(k: Kept?) = k != null && System.currentTimeMillis() - k.made <= WEEK_MS

    /** Mix [id] for its page or a pinned section: the kept one (made again behind it once a week old), else made now. */
    suspend fun mix(id: String): Mix? {
        val def = HolidayMixes.byId(id) ?: return null
        if (!def.shownOn(today())) return null
        val k = kept(def)
        if (k != null) {
            if (!fresh(k)) scope.launch { runCatching { remake(def) } }
            return toMix(def, k)
        }
        return making(def).await()?.let { toMix(def, it) }
    }

    private suspend fun remake(mix: HolidayMix) {
        background.withLock {
            if (fresh(kept(mix))) return
            making(mix).await()
        }
    }

    /** Makes Home's holiday [mixes] ahead while their row shows, one at a time; calling again while it runs changes nothing. */
    @Synchronized fun makeAhead(mixes: List<HolidayMix>): Job {
        ahead?.takeIf { it.isActive }?.let { return it }
        val todo = mixes.filter { it.shownOn(today()) }.distinctBy { it.id }
        return scope.launch {
            if (todo.isEmpty()) return@launch
            delay(aheadAfterMs)
            for (mix in todo) {
                if (kept(mix) != null) continue
                background.withLock {
                    if (kept(mix) == null) runCatching { making(mix).await() }.onFailure { if (it is CancellationException) throw it }
                }
            }
        }.also { ahead = it }
    }

    private fun making(mix: HolidayMix): Deferred<Kept?> {
        building[mix.id]?.let { return it }
        val job = scope.async(start = CoroutineStart.LAZY) { make(mix) }
        building.putIfAbsent(mix.id, job)?.let { job.cancel(); return it }
        job.invokeOnCompletion { building.remove(mix.id, job) }
        job.start()
        return job
    }

    private suspend fun make(mix: HolidayMix): Kept? {
        val songs = withContext(Dispatchers.IO) {
            try { build(mix, week()) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                System.err.println("holiday mix ${mix.key} not made: $e")
                emptyList()
            }
        }
        if (songs.size < MIN_SONGS) return kept(mix)
        return put(mix, songs)
    }

    /** [songs] kept as [id] for this season, made now (also how a test puts one in place). */
    suspend fun keep(id: String, songs: List<Song>) { HolidayMixes.byId(id)?.let { put(it, songs) } }

    private suspend fun put(mix: HolidayMix, songs: List<Song>): Kept {
        val k = Kept(mix.id, season(mix), System.currentTimeMillis(), songs)
        memory[mix.id] = k
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            runCatching { file(mix).writeText(json.encodeToString(Kept.serializer(), k)) }
        }
        return k
    }

    fun toMix(mix: HolidayMix, k: Kept): Mix {
        val artists = k.songs.map { it.primaryArtist }.filter { it.isNotBlank() }.distinct()
        return Mix(mix.id, tr(mix.name), tr(mix.blurb), artists.take(4), mix.top, k.made, k.songs)
    }

    companion object {
        const val WEEK_MS = 7 * 86_400_000L
        /** Fewer than this and the mix isn't kept (YouTube answered badly): the last one stays. */
        const val MIN_SONGS = 20
        private const val AHEAD_AFTER_MS = 8_000L
    }
}
