package desktop.foryou

import com.prism.music.data.AutoplayLength
import com.prism.music.data.ExplicitFilter
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.GenreSource
import com.prism.music.data.foryou.LocalRadio
import com.prism.music.data.foryou.MadeForYou
import com.prism.music.data.foryou.RadioSignals
import com.prism.music.data.foryou.RadioTopUp
import com.prism.music.data.foryou.RadioTune
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.foryou.Variety
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.NextResult
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import com.prism.music.data.prefs.AutoplaySource
import com.prism.music.data.prefs.ExplicitContent
import com.prism.music.data.prefs.OwnInMix
import com.prism.music.download.PlayLikelihood
import com.prism.music.playback.SessionHeard
import desktop.data.DesktopDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import java.time.LocalDate

/** YouTube Music's radio of a song or a mix: one page of it, and a token for the next. */
fun interface RadioSource {
    suspend fun radio(videoId: String?, playlistId: String?, continuation: String?, keepFirst: Boolean): NextResult
}

/**
 * The phone's AppContainer.radio: YouTube's answer, songs rather than their videos ("Radio: songs only", on by default
 * there), and disliked songs left out (I38); the first song stays when the listener asked for it ([keepFirst]).
 */
class YouTubeRadio(
    private val ytm: YouTubeMusic,
    private val songsOnly: () -> Boolean = { true },
    private val disliked: () -> Set<String> = { emptySet() },
) : RadioSource {
    override suspend fun radio(videoId: String?, playlistId: String?, continuation: String?, keepFirst: Boolean): NextResult {
        val r = withContext(Dispatchers.IO) { ytm.next(videoId, playlistId, null, continuation) }
        val base = if (songsOnly()) r.songsOnly(keepFirst) else r
        return base.copy(songs = MadeForYou.filterRadio(base.songs, disliked(), keepFirst))
    }
}

/** Prism's own radio's picks to follow some songs (tests give their own). */
fun interface OwnPicks {
    /** Up to [count] of your songs to follow [seedIds] (the newest last), none of [inQueue]. */
    suspend fun picks(seedIds: List<String>, inQueue: Set<String>, count: Int): List<LocalRadio.Pick>
}

/**
 * Prism's own radio from this computer's music (the phone's YourMusic.radio): songs played around the seeds, by their
 * artists or in their genres, from a year of plays and the likes, nothing played in the last two hours. Read again
 * every few minutes at most.
 */
class OwnRadio(
    private val database: DesktopDatabase,
    private val recFeedback: RecFeedback,
    private val exclusions: Exclusions,
    private val disliked: () -> Set<String> = { emptySet() },
    private val genres: GenreSource = GenreSource.None,
    private val now: () -> Long = System::currentTimeMillis,
) : OwnPicks {
    private class Snapshot(
        val at: Long,
        val events: List<PlayEventEntity>,
        val songs: Map<String, Song>,
        val genres: Map<String, String>,
        val model: PlayLikelihood,
        val coListen: Map<String, Map<String, Double>>,
    ) {
        val lately: Map<String, Int> = events.filter { at - it.timestamp < Variety.LATELY_DAYS * DAY }.groupingBy { it.songId }.eachCount()
        val last: Map<String, Long> = HashMap<String, Long>().also { m -> events.forEach { e -> if (e.timestamp > (m[e.songId] ?: 0L)) m[e.songId] = e.timestamp } }
    }

    @Volatile private var snap: Snapshot? = null

    /** Forgets what was read (a phone's library came in): the next radio reads the new history. */
    fun forget() { snap = null }

    private fun ok(s: Song, dislikes: Set<String>) =
        !s.isEpisode && !s.isLive && s.id !in dislikes && !exclusions.blocks(s) && !exclusions.isSongExcluded(s.id)

    private suspend fun snapshot(): Snapshot {
        val now = now()
        snap?.takeIf { now - it.at < 5 * 60_000 }?.let { return it }
        return withContext(Dispatchers.IO) {
            val (events, liked, songs) = database.read { db ->
                val events = db.plays().tasteEventsSince(now - YEAR)
                val liked = db.songs().liked().map { it.toSong() }
                val songs = HashMap<String, Song>()
                events.map { it.songId }.distinct().chunked(500).flatMap { db.songs().getAll(it) }.forEach { songs[it.id] = it.toSong() }
                Triple(events, liked, songs)
            }
            liked.forEach { songs.putIfAbsent(it.id, it) }
            val dislikes = disliked()
            val g = runCatching { genres.cachedGenres(songs.values.filter { ok(it, dislikes) }) }.getOrDefault(emptyMap())
            val model = PlayLikelihood(events, songs, liked.map { it.id }.toSet(), now)
            val co = LocalRadio.coListen(events.map { LocalRadio.Play(it.songId, it.timestamp) })
            Snapshot(now, events, songs, g, model, co).also { snap = it }
        }
    }

    /** Up to [count] of your songs to follow [seedIds] (the newest last), none of [inQueue]. */
    override suspend fun picks(seedIds: List<String>, inQueue: Set<String>, count: Int): List<LocalRadio.Pick> {
        val s = snapshot()
        val seeds = seedIds.mapNotNull { id -> s.songs[id] ?: withContext(Dispatchers.IO) { database.read { it.songs().get(id) } }?.toSong() }
        if (seeds.isEmpty()) return emptyList()
        val now = now()
        val dislikes = disliked()
        val recent = s.events.filter { now - it.timestamp < 2 * HOUR }.map { it.songId }.toSet()
        val seedGenres = seeds.filter { it.id !in s.genres }.takeIf { it.isNotEmpty() }
            ?.let { runCatching { genres.cachedGenres(it) }.getOrNull() }.orEmpty()
        val pool = LocalRadio.Pool(
            // Not clips under a minute (an album's intro, a skit): they'd break the run of songs.
            songs = s.songs.values.filter { ok(it, dislikes) && !it.isVideo && (it.durationSec == 0 || it.durationSec >= 60) },
            coListen = s.coListen,
            affinity = { song ->
                s.model.score(song) * Variety.rest(s.lately[song.id] ?: 0, s.last[song.id]?.let { (now - it) / 3_600_000.0 }, recFeedback.servedDaysAgo(song.id))
            },
            genreOf = { s.genres[it] ?: seedGenres[it] },
        )
        val day = LocalDate.now().toString()
        return LocalRadio.pick(seeds, pool, inQueue + recent, count) { id -> 0.9 + 0.2 * (((id + day + seedIds.last()).hashCode().toLong() and 0xffff) / 65535.0) }
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val DAY = 86_400_000L
        const val YEAR = 365 * DAY
    }
}

/** The Playback and Recommendations settings Autoplay follows (the phone's defaults unless given). */
data class RadioPrefs(
    /** Autoplay from: your music, YouTube Music's radio, or both. */
    val source: AutoplaySource = AutoplaySource.MIXED,
    /** No repeats this session. */
    val noRepeats: Boolean = false,
    /** Skip long songs in Autoplay (0: no limit). */
    val maxMinutes: Int = 0,
    /** With both: about two in five of your songs, or one in five. */
    val ownInMix: OwnInMix = OwnInMix.SOME,
    val explicit: ExplicitContent = ExplicitContent.SHOW,
    /** Newness, depth and energy (Settings → Recommendations & history, "Tune the radio"). */
    val tune: RadioTune = RadioTune(),
) {
    companion object {
        fun of(s: AppSettings) = RadioPrefs(
            s.autoplaySource, s.behavior.autoplayNoRepeats, s.behavior.autoplayMaxMinutes, s.behavior.ownInMix,
            s.behavior.explicitContent, s.behavior.radioTune,
        )
    }
}

/**
 * What goes on the end of the queue when it nears its end (the phone's PlaybackService.maybeAutoplay): where the songs
 * come from ([RadioPrefs.source]: your own music, YouTube's radio, or both, with your music "a little" or "some"),
 * YouTube's radio of the seed leading and your own songs that belong with it in between ([LocalRadio.besideYouTube]);
 * [RadioTopUp]'s rests and refusals, the explicit filter, the longest song, the radio's tuning and "No repeats this
 * session". A song's radio is YouTube's (tuned towards the familiar, your music too), and its songs may be any length.
 */
class RadioFeeder(
    private val radio: RadioSource,
    private val own: OwnPicks?,
    private val database: DesktopDatabase?,
    private val recFeedback: RecFeedback,
    private val exclusions: Exclusions,
    private val disliked: () -> Set<String> = { emptySet() },
    private val now: () -> Long = System::currentTimeMillis,
    private val prefs: () -> RadioPrefs = { RadioPrefs() },
    /** The songs heard this session, for "No repeats this session". */
    private val heard: SessionHeard? = null,
    /** What's known of songs for a tuned radio (heard before, on their artist's top list, energy). */
    private val signals: suspend (List<Song>, RadioTune) -> RadioSignals = { _, _ -> RadioSignals() },
) {
    /** The songs to add after [queue], from [seed]'s radio (at [continuation]); null when YouTube and your music had nothing. */
    suspend fun more(queue: List<Song>, seed: String, continuation: String?, songRadio: Boolean): RadioTopUp.Answer? {
        val p = prefs()
        val noRepeats = p.noRepeats && heard != null
        val existing = queue.map { it.id }.toSet()
        val seeds = queue.takeLast(3).map { it.id }.filter { it.isNotBlank() }
        val mode = p.source
        val tune = p.tune
        // Tuned towards the familiar, a song's radio takes in your own music too.
        val useYours = (!songRadio && mode != AutoplaySource.YOUTUBE) || tune.newness < 0f
        val useYouTube = songRadio || mode != AutoplaySource.YOURS
        val ownRadio = own
        // With no repeats on, a wider draw: most of Prism's best picks for a song may well have played by now.
        suspend fun ownPicks(): List<LocalRadio.Pick> {
            if (ownRadio == null) return emptyList()
            val picks = runCatching { ownRadio.picks(seeds, existing, if (noRepeats) 60 else 15) }
                .onFailure { rethrowCancel(it); System.err.println("radio: Prism's own radio failed: $it") }.getOrDefault(emptyList())
            return if (noRepeats) picks.filter { !heard!!.has(it.song) }.take(15) else picks
        }
        val ownPicks = if (!useYours) emptyList() else ownPicks()
        // "Your music": YouTube only fills in when your own music has too little to follow with.
        val wantYouTube = useYouTube && (songRadio || mode != AutoplaySource.YOURS || ownPicks.size < 5)
        suspend fun ask(from: String, token: String?) = runCatching { radio.radio(from, "RDAMVM$from", token, false) }
            .onFailure { rethrowCancel(it); System.err.println("radio: YouTube's radio failed: $it") }.getOrNull()
        val r = if (!wantYouTube) null else ask(seed, continuation)
        val mine = LocalRadio.besideYouTube(
            ownPicks, onlyYours = !useYouTube || mode == AutoplaySource.YOURS, radio = r?.songs.orEmpty(),
        ).map { it.song }
        // With no repeats on, having nothing from either isn't the end yet: [RadioTopUp.next] looks further.
        if (!noRepeats && r == null && mine.isEmpty()) return null
        val heardLately = runCatching {
            withContext(Dispatchers.IO) { database?.read { it.plays().eventsSince(now() - RADIO_REST_MS).map { e -> e.songId }.toSet() } }
        }.onFailure(::rethrowCancel).getOrNull().orEmpty()
        val dislikes = disliked()
        val rules = RadioTopUp.Rules(
            existing, heardLately, turnedDown = { recFeedback.turnedDown(it.id, known = false) },
            allowed = {
                it.id !in dislikes && !exclusions.blocks(it) && ExplicitFilter.plays(p.explicit, it) &&
                    // #299: Autoplay's own songs only: a radio the listener started is left as it is.
                    (songRadio || AutoplayLength.fits(it, p.maxMinutes))
            },
        )
        val first = r?.let { RadioTopUp.Page(it.songs, it.continuation) }
        val tuned = if (tune.neutral) RadioSignals()
            else runCatching { signals(mine + r?.songs.orEmpty(), tune) }.onFailure(::rethrowCancel).getOrDefault(RadioSignals())
        val session = heard
        val askPage: suspend (String, String?) -> RadioTopUp.Page? = { from, token -> ask(from, token)?.let { RadioTopUp.Page(it.songs, it.continuation) } }
        val answer = RadioTopUp.next(
            first, seed, continuation, mine, songRadio, rules, tune, tuned, shuffle = seed.hashCode().toLong() + queue.size,
            noRepeats = if (!noRepeats || session == null) null else RadioTopUp.NoRepeats(
                heard = session::has,
                otherSeeds = RadioTopUp.otherSeeds(session.oldestFirst(), session.oldestFirst().lastOrNull()),
                ask = askPage.takeIf { wantYouTube },
                ownRadio = { ownPicks().map { it.song } },
                // What's been heard this session, longest ago first (what's still to come would only repeat sooner).
                again = { session.oldestFirst().filter { !it.isLive && !it.isEpisode } },
                heardAt = session::heardAt,
            ),
            littleOwn = mode == AutoplaySource.MIXED && p.ownInMix == OwnInMix.LITTLE,
        )
        if (answer.add.isNotEmpty()) recFeedback.served(answer.add.map { it.id })
        return answer
    }

    private companion object {
        /** A look that was stopped (a newer queue, Prism quitting) stops here: it isn't a failure to carry on from. */
        fun rethrowCancel(e: Throwable) { if (e is CancellationException) throw e }

        /** The phone's RADIO_REST_MS: songs heard in the last four hours stay out of a top-up. */
        const val RADIO_REST_MS = 4 * 3_600_000L
    }
}
