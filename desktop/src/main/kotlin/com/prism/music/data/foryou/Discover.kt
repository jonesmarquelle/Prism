package com.prism.music.data.foryou

import android.content.Context
import android.util.Log
import com.prism.music.R
import com.prism.music.data.model.Song
import com.prism.music.tr
import desktop.data.DesktopDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

/*
 * Desktop version of the phone's Discover.kt: New to you and Deep cuts ([Discovery], made once a week, on the Monday),
 * with the phone's ids, names, colors and rest rules, and a tuned radio's signals ([radioSignals]). Not here yet: On this
 * day (no Replay on the desktop yet), starred artists, downloads and files in "heard", and the explicit filter.
 */
class Discover(
    private val database: DesktopDatabase,
    private val forYou: ForYou,
    /** What it asks YouTube; a fresh one per run. */
    private val sources: () -> Discovery.Sources,
    context: Context,
    private val disliked: () -> Set<String> = { emptySet() },
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val lock = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val offered = MapSerializer(String.serializer(), ListSerializer(String.serializer()))

    init { forYou.discover = this }

    /** The mixes made so far, by id. */
    val mixes: StateFlow<Map<String, Mix>> get() = forYou.discovered

    /** Makes the mix [id] when this week's isn't made yet. A week it can't be made keeps last week's. */
    suspend fun refresh(id: String) {
        lock.withLock {
            val week = Discovery.weekOf(Instant.ofEpochMilli(now()).atZone(zone()).toLocalDate())
            if (prefs.getString(WEEK + id, null) == week && withContext(Dispatchers.IO) { database.read { it.mixes().get(id) } } != null) return@withLock
            val now = now()
            // Asked each time Home opens: it doesn't try again for a while after a try that came to nothing.
            if (now - (prefs.getString(TRIED + id, null)?.toLongOrNull() ?: 0L) < RETRY_MS) return@withLock
            prefs.edit().putString(TRIED + id, now.toString()).apply()
            runCatching { make(id, week) }.onFailure { Log.w(TAG, "$id failed", it) }
        }
        forYou.reload()
    }

    /** The listener's history changed: the next look makes the mixes again. */
    fun markStale() {
        prefs.edit().apply { prefs.all.keys.filter { it.startsWith(WEEK) || it.startsWith(TRIED) }.forEach { remove(it) } }.apply()
    }

    private suspend fun make(id: String, week: String) {
        val l = withContext(Dispatchers.IO) { listener(id) } ?: return
        val maker = Discovery(sources())
        val made = if (id == NEW) maker.newToYou(l, week) else maker.deepCuts(l, week)
        Log.i(TAG, "$id for $week: ${made.songs.size} songs, ${made.songs.map { it.primaryArtist }.distinct().size} artists (${l.heard.size} heard)")
        if (made.songs.size < Discovery.MIN_SONGS) return
        val artists = made.songs.map { it.primaryArtist }.filter { it.isNotBlank() }.distinct()
        if (id == NEW) forYou.saveMix(NEW, tr(R.string.section_new_to_you), tr(R.string.new_to_you_line), artists.take(4), NEW_COLOR, made.songs)
        else forYou.saveMix(DEEP, tr(R.string.section_deep_cuts), tr(R.string.deep_cuts_line), artists.take(4), DEEP_COLOR, made.songs)
        forYou.recFeedback.served(made.songs.map { it.id })
        prefs.edit().putString(WEEK + id, week).apply()
        remember(id, week, made.songs)
    }

    /** What each mix offered lately (a few weeks), so next Monday's are other songs. */
    private fun offered(id: String): Map<String, List<String>> =
        runCatching { json.decodeFromString(offered, prefs.getString(OFFERED + id, null) ?: "{}") }.getOrDefault(emptyMap())

    private fun remember(id: String, week: String, songs: List<Song>) {
        val kept = (offered(id) + (week to songs.map { LocalRadio.sameSong(it) })).entries.sortedByDescending { it.key }.take(REST_WEEKS).associate { it.key to it.value }
        prefs.edit().putString(OFFERED + id, json.encodeToString(offered, kept)).apply()
    }

    private suspend fun listener(id: String): Discovery.Listener? = database.read { db -> listener(db, id) }

    private suspend fun listener(db: com.prism.music.data.db.PrismDatabase, id: String): Discovery.Listener? {
        val now = now()
        val events = db.plays().tasteEventsSince(now - YEAR)
        val liked = db.songs().liked().map { it.toSong() }
        if (events.isEmpty() && liked.isEmpty()) return null
        val songs = events.map { it.songId }.distinct().chunked(500).flatMap { db.songs().getAll(it) }.associate { it.id to it.toSong() }
        val favorites = Discovery.favorites(events, songs, liked, now)
        val fb = forYou.recFeedback
        val ex = forYou.exclusions
        val dislikes = disliked()
        return Discovery.Listener(
            favorites, Discovery.lovedArtists(favorites, emptyList()), heard(db),
            refused = { s -> s.id in dislikes || ex.blocks(s) || ex.isSongExcluded(s.id) || fb.turnedDown(s.id, known = false) },
            artistDoubt = fb::artistDoubt,
            servedDaysAgo = fb::servedDaysAgo,
            lastWeeks = offered(id).values.flatten().toSet(),
            albumsHeard = favorites.mapNotNull { it.song.album?.id }.toSet(),
        )
    }

    @Volatile private var heardNow: Heard? = null
    @Volatile private var heardRead = 0L
    /** Each artist's top songs (ids and names), as learned for a radio tuned by depth. */
    private val tops = java.util.concurrent.ConcurrentHashMap<String, Set<String>>()

    /**
     * What's known of [songs] for a radio tuned by [tune] (the phone's radioSignals): whether each was heard before
     * (newness), whether it's on its artist's top list (depth; up to four artists asked a batch, five seconds at most),
     * and its [energy] (from what's measured of it here).
     */
    suspend fun radioSignals(songs: List<Song>, tune: RadioTune, energy: (Song) -> Double? = { null }): RadioSignals {
        val known = if (tune.newness != 0f) runCatching { heardKept() }.getOrNull() else null
        if (tune.depth != 0f) learnTops(songs)
        return RadioSignals(
            heard = { s -> known?.has(s) },
            onTopList = { s -> s.artists.firstOrNull()?.id?.let { tops[it] }?.let { t -> s.id in t || Heard.key(s.title, s.primaryArtist) in t } },
            energy = { s -> if (tune.energy == 0f) null else energy(s) },
        )
    }

    /** [heard], kept a few minutes: a tuned radio asks at each top-up. */
    private suspend fun heardKept(): Heard {
        val now = now()
        heardNow?.takeIf { now - heardRead < HEARD_FOR_MS }?.let { return it }
        return withContext(Dispatchers.IO) { database.read { heard(it) } }.also { heardNow = it; heardRead = now }
    }

    private suspend fun learnTops(songs: List<Song>) {
        val ask = songs.mapNotNull { s -> s.artists.firstOrNull()?.let { a -> a.id?.let { it to a.name } } }
            .distinctBy { it.first }.filter { !tops.containsKey(it.first) }.take(TOPS_A_BATCH)
        if (ask.isEmpty()) return
        val src = sources()
        kotlinx.coroutines.withTimeoutOrNull(TOPS_WAIT_MS) {
            kotlinx.coroutines.coroutineScope {
                ask.map { (id, name) ->
                    async {
                        runCatching { src.artistTop(com.prism.music.data.model.ArtistItem(id, name, "", null)) }.getOrNull()?.let { list ->
                            tops[id] = list.flatMap { listOfNotNull(it.id, Heard.key(it.title, it.primaryArtist)) }.toSet()
                        }
                    }
                }.forEach { it.await() }
            }
        }
    }

    /** All the listener has ever heard on this computer, played, started, liked or imported ([Heard]). */
    private suspend fun heard(db: com.prism.music.data.db.PrismDatabase): Heard {
        val d = db.discover()
        val rows = d.heardSongs()
        val imported = d.importedSongs()
        return Heard.of(
            d.playedIds() + rows.map { it.id } + imported.mapNotNull { it.matchedId },
            rows.map { it.title to it.primaryArtist.ifBlank { it.artistName } } + imported.map { it.title to it.artist },
        )
    }

    companion object {
        const val NEW = "discover:new"
        const val DEEP = "discover:deep"
        fun isDiscover(id: String) = id.startsWith("discover:")
        const val PREFS = "discover"

        private const val TAG = "Discover"
        private const val WEEK = "week:"
        private const val TRIED = "tried:"
        private const val OFFERED = "offered:"
        private const val YEAR = 365 * 86_400_000L
        private const val RETRY_MS = 6 * 3_600_000L
        private const val HEARD_FOR_MS = 10 * 60_000L
        private const val TOPS_A_BATCH = 4
        private const val TOPS_WAIT_MS = 5_000L
        /** A song a mix offered stays out of it this many weeks (unless there's too little else). */
        private const val REST_WEEKS = 4
        private val NEW_COLOR = 0xFF2F7F9E.toInt()
        private val DEEP_COLOR = 0xFF7A4E9C.toInt()
    }
}
