package com.prism.music.data.feed

import android.util.Log
import com.prism.music.AppContainer
import com.prism.music.data.foryou.Discover
import com.prism.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The swipe feed's songs, from what Prism already makes: New to you ([Discover]) when it's on Home, the songs new to the
 * listener in the Daily Mixes and the time-of-day mix, and YouTube Music's radios of a few of the listener's liked songs
 * (or, with no likes, songs they played). Nothing new is asked of any service beyond those radios. [FeedPicks] keeps
 * out what they've heard or keep, what they turned down, and explicit songs when the filter says so.
 */
class FeedSongs(private val c: AppContainer) {
    private val seedsUsed = HashSet<String>()
    private var mixesGiven = false

    /** Up to [limit] more cards, none of [seen] (keys, [FeedPicks.key]). Empty when nothing more can be found. */
    suspend fun more(seen: Set<String>, limit: Int = BATCH): List<Song> = withContext(Dispatchers.IO) {
        val rules = rules()
        val sources = ArrayList<List<Song>>()
        if (!mixesGiven) {
            mixesGiven = true
            attempt("New to you") { c.forYou.mix(Discover.NEW)?.songs }?.let { sources += it.shuffled() }
            val mixes = c.forYou.mixes.value.orEmpty()
            // A mix's known songs are left out by the rules; what's left are the new ones it found.
            sources += mixes.flatMap { it.songs }.shuffled()
        }
        val seeds = seeds()
        if (seeds.isNotEmpty()) {
            val radios = coroutineScope {
                seeds.map { seed ->
                    async {
                        withTimeoutOrNull(RADIO_WAIT_MS) { attempt("radio of ${seed.id}") { c.radio(seed.id, "RDAMVM${seed.id}").songs } }.orEmpty()
                            .filter { it.id != seed.id }
                    }
                }.awaitAll()
            }
            // The radios first: they change from batch to batch, the mixes don't.
            sources.addAll(0, radios)
        }
        var picked = FeedPicks.pick(sources, rules, seen, limit)
        if (picked.isEmpty()) {
            // Nothing from the listener's own taste (a new listener, or signed out with nothing the radios gave): YouTube
            // Music's own Home and the charts, under the same rules, so the feed doesn't open empty.
            val own = sources.size
            sources += startingSongs()
            picked = FeedPicks.pick(sources, rules, seen, limit)
            Log.i(TAG, "own taste gave nothing; ${picked.size} cards from Home and the charts (${sources.size - own} sources)")
        }
        return@withContext picked.also {
            Log.i(TAG, "${it.size} cards from ${sources.size} sources (${seeds.size} radios; sizes ${sources.map { l -> l.size }}, fit ${sources.sumOf { l -> l.count { s -> FeedPicks.fits(s, rules) } }})")
        }
    }

    /** Songs from YouTube Music's Home (quick picks and the rest, as asked signed out too), then the charts; songs before videos. */
    private suspend fun startingSongs(): List<List<Song>> {
        fun songsOf(shelves: List<com.prism.music.data.model.Shelf>) =
            shelves.flatMap { it.items }.filterIsInstance<com.prism.music.data.model.SongItem>().map { it.song }
                .sortedBy { it.isVideo } // stable: songs first, each group in YouTube's order
        // Two pages: signed out, YouTube's first page of Home can be all albums and playlists, the song rows on the next.
        val home = attempt("Home") { songsOf(c.ytm.fullHome(2)) }.orEmpty()
        val charts = attempt("charts") { songsOf(c.ytm.charts().shelves) }.orEmpty()
        return listOf(home, charts)
    }

    /** [block]'s answer, or null, with the failure in the log (a silent one hid why the feed came up empty). */
    private suspend fun <T> attempt(what: String, block: suspend () -> T): T? =
        try { block() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { Log.w(TAG, "$what failed: $e"); null }

    /** A few seeds not used yet: liked songs drawn at random, else songs the listener played. */
    private suspend fun seeds(): List<Song> {
        // A song that can't have a radio (a file on the phone, an episode, a live stream, an upload) is no seed. Liked songs
        // first; with none of them usable, the songs played (found on the A16: one liked file on the phone kept the plays out).
        fun usable(l: List<Song>) = l.filter { !it.isLocal && !it.isEpisode && !it.isLive && !it.isUpload }
        val liked = usable(attempt("liked songs") { c.db.songs().liked().map { it.toSong() } }.orEmpty())
        val pool = liked.ifEmpty {
            val ids = attempt("heard songs") { c.db.discover().heardSongs().map { it.id } }.orEmpty().take(HEARD_SEEDS)
            usable(attempt("heard songs' rows") { ids.chunked(500).flatMap { c.db.songs().getAll(it) }.map { it.toSong() } }.orEmpty())
        }
        if (pool.isEmpty()) Log.i(TAG, "no seeds: nothing liked or played that has a radio")
        // A listener with only a few songs (two plays, no likes) uses them all up in one batch: when every seed has had its
        // turn, they start over, so "try again" asks their radios again instead of nothing.
        if (pool.isNotEmpty() && pool.all { it.id in seedsUsed }) seedsUsed.clear()
        return pool.filter { it.id !in seedsUsed }
            .shuffled().distinctBy { it.primaryArtist.lowercase() }.take(SEEDS_A_BATCH)
            .also { list -> seedsUsed += list.map { it.id } }
    }

    private suspend fun rules(): FeedPicks.Rules {
        val heard = c.discover.heard()
        val fb = c.recFeedback
        return FeedPicks.Rules(
            heard = heard::has,
            refused = { s ->
                c.library.isDisliked(s.id) || c.library.isLiked(s.id) || c.exclusions.blocks(s) || c.exclusions.isSongExcluded(s.id) ||
                    fb.turnedDown(s.id, known = false)
            },
            explicit = c.settings.current.behavior.explicitContent,
        )
    }

    companion object {
        private const val TAG = "PrismFeed"
        const val BATCH = 12
        private const val SEEDS_A_BATCH = 3
        private const val HEARD_SEEDS = 200
        private const val RADIO_WAIT_MS = 12_000L
    }
}
