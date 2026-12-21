package com.prism.music.data

import com.prism.music.R
import com.prism.music.tr
import com.prism.music.data.db.mergeUploads
import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.prism.music.AppContainer
import com.prism.music.BuildConfig
import com.prism.music.container
import com.prism.music.data.db.SongPlays
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * Rewind: the year in music, for every year Prism has history for. The current year's opens on 1 December; a finished
 * year is worked out once and kept ([RewindStore]), so it opens at once and stays the way it was.
 */
class Rewinds(private val c: AppContainer) {
    /** Kept Rewinds, and the rule for when a year is kept or worked out again ([RewindKeeper]). */
    private val keeper = RewindKeeper(RewindStore(File(c.app.filesDir, "rewind")))
    val store: RewindStore get() = keeper.store

    /** Debug builds open the current year's Rewind early, for trying it out. Release builds: 1 December only. */
    val early: Boolean get() = BuildConfig.DEBUG

    fun isOpen(year: Int, now: Long = System.currentTimeMillis()) = RewindCalendar.isOpen(year, now, early = early)

    /** Years with listening, newest first. */
    suspend fun years(): List<Int> = RewindCalendar.years(c.imports.replay().firstEvent(), System.currentTimeMillis())

    /** [year]'s Rewind: as kept, or worked out now (and kept, once the year's over). */
    suspend fun snapshot(year: Int): RewindSnapshot = withContext(Dispatchers.IO) {
        keeper.snapshot(year, c.imports.replay()) { y, stats -> build(y, stats) }
    }

    /** The year that's just ended, kept on the first launch after it (in the background, after start-up settles). */
    suspend fun freezeLastYear() {
        val last = RewindCalendar.yearOf(System.currentTimeMillis()) - 1
        if (store.load(last) != null) return
        val (from, to) = RewindCalendar.bounds(last)
        if (c.db.plays().count(from, to) == 0) return
        runCatching { snapshot(last) }.onFailure { Log.w(TAG, "couldn't freeze Rewind $last", it) }
    }

    private fun SongPlays.song() = Song(
        id = songId, title = title,
        artists = artistName.split(", ").mapIndexed { i, n -> ArtistRef(n, if (i == 0) artistId else null) },
        album = albumTitle?.let { AlbumRef(it) }, durationSec = durationSec, thumbnail = thumbnail,
    )

    /**
     * The year's lyric line still on its way, for a Rewind that opened without waiting for it (I83: the network lookup
     * took 2-3 s of the A16's 3 s first open, and the line is only on the #1 song's slide, a minute in).
     */
    class LaterLyric(val year: Int, val frozenAt: Long, val songId: String, val line: kotlinx.coroutines.Deferred<String?>) {
        /** The line, for [year]'s story whose #1 song is [forSong]; null for any other song (or none). */
        fun lineFor(year: Int, forSong: String?): kotlinx.coroutines.Deferred<String?>? =
            line.takeIf { this.year == year && forSong != null && forSong == songId }
    }

    @Volatile private var laterLyric: LaterLyric? = null

    /** [year]'s lyric line for its #1 song [songId], for a Rewind that opened without it ([LaterLyric]); null when none is coming for that song. */
    fun lyricLater(year: Int, songId: String?): kotlinx.coroutines.Deferred<String?>? = laterLyric?.lineFor(year, songId)

    /**
     * The top artist's page, looked up once for both the Rewind's photo and its story's typeface (I83: it was fetched
     * twice, one after the other, half a second each on the A16). A failed lookup is tried again next time.
     */
    private val artistPages = ArtistPageCache(c.scope) { id -> c.ytm.artist(id) }

    suspend fun artistPage(id: String): com.prism.music.data.model.ArtistPage? = artistPages.get(id)

    suspend fun build(year: Int, dao: com.prism.music.data.imports.PlayStats = c.imports.replay()): RewindSnapshot = withContext(Dispatchers.IO) {
        // The slow, network-bound pieces (a lyric line, the top artist's photo) go first, alongside the counting.
        val zone = ZoneId.systemDefault()
        val now = System.currentTimeMillis()
        val (from0, end0) = RewindCalendar.bounds(year, zone)
        val topNow = dao.topSongs(from0, minOf(end0, now), 20).mergeUploads().firstOrNull()
        // A Rewind that's kept waits for its line and photo; the year under way opens without the line and gives the
        // photo [ARTIST_WAIT_MS], taking either when it comes (I83: the story shows them a slide or more in).
        val waits = keeper.keeps(year, dao)
        val lyricJob = (if (waits) this else c.scope).async(Dispatchers.IO) { topNow?.let { lyricLine(it) } }
        val imageJob = async {
            dao.topArtists(from0, minOf(end0, now), 1).firstOrNull()?.let { lead ->
                lead.artistId?.let { id -> artistPage(id) }
                    // Never another artist's photo, from a song that linked the name to the wrong page (1.8.8); a page
                    // whose title didn't read ("Artist") isn't judged, as in Replay.
                    ?.takeIf { ArtistPhotos.couldBe(it.name, lead.artistName) }?.thumbnail
            }
        }
        val t0 = android.os.SystemClock.elapsedRealtime()
        fun lap(what: String) = Log.i(TAG, "$year build: $what at ${android.os.SystemClock.elapsedRealtime() - t0} ms")
        val s = RewindBuild.build(
            year, dao, now, zone,
            genresOf = { songs -> c.meta.cachedGenres(songs.map { it.song() }) },
            lyric = { top ->
                lap("counted")
                when {
                    top?.songId != topNow?.songId -> top?.let { lyricLine(it) }
                    waits -> lyricJob.await()
                    else -> if (lyricJob.isCompleted) runCatching { lyricJob.await() }.getOrNull() else null
                }
            },
            image = {
                (if (waits) imageJob.await() else withTimeoutOrNull(ARTIST_WAIT_MS) { imageJob.await() }.also { if (!imageJob.isCompleted) imageJob.cancel() })
                    .also { lap("image") }
            },
        )
        if (!waits && s.topLyric == null && topNow != null && s.songs.firstOrNull()?.songId == topNow.songId) {
            laterLyric = LaterLyric(year, s.frozenAt, topNow.songId, lyricJob)
            c.scope.launch { runCatching { lyricJob.await() }.getOrNull()?.let { keeper.fillLyric(year, s.frozenAt, it) } }
        } else if (!waits && !lyricJob.isCompleted) lyricJob.cancel()
        s
    }

    /** A line from [t], where its best part starts (its chorus, most likely); null without both. */
    private suspend fun lyricLine(t: SongPlays): String? = coroutineScope {
        val song = t.song()
        val start = async { withTimeoutOrNull(5_000) { runCatching { c.bestParts.startMs(song) }.getOrNull() } }
        val lyrics = async { withTimeoutOrNull(8_000) { runCatching { c.lyrics.auto(song) }.getOrNull() }?.takeIf { it.synced } }
        val s = start.await() ?: return@coroutineScope null
        val l = lyrics.await() ?: return@coroutineScope null
        l.lines.filter { !it.isGap && it.text.isNotBlank() }.firstOrNull { it.timeMs >= s - 1_500 }?.text?.trim()?.take(120)
    }

    companion object {
        private const val TAG = "PrismRewind"

        /** How long the year under way's story waits at the open for its top artist's page (photo, typeface; I83). */
        const val ARTIST_WAIT_MS = 1_500L

        /** The "Your Rewind is ready" notification, 1 December at 10:00 this year (or next, once that's passed). */
        fun schedule(context: Context) {
            val now = System.currentTimeMillis()
            val (target, at) = RewindCalendar.nextNotice(now)
            WorkManager.getInstance(context).enqueueUniqueWork(
                "rewind_$target", ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<RewindWorker>().setInitialDelay(at - now, TimeUnit.MILLISECONDS).build(),
            )
        }

        /**
         * Whether [year]'s notice goes out: switched on, not told about [year] already ([toldYear], the last year told:
         * a clock or time zone moved back after the notice lines the same year up again), and a year that's more than a
         * light one in what Replay counts ([yearMs], imported history included when it's counted).
         */
        fun tells(year: Int, on: Boolean, toldYear: Int, yearMs: Long): Boolean = on && toldYear < year && yearMs > StoryParts.LIGHT_MS
    }
}

/** 1 December: tells the listener their Rewind is ready (if they listened this year), then lines up next year's. */
class RewindWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        val year = RewindCalendar.yearOf(System.currentTimeMillis())
        val (from, to) = RewindCalendar.bounds(year)
        val prefs = applicationContext.getSharedPreferences("rewind", Context.MODE_PRIVATE)
        // What the story counts: Prism's plays and any imported history counted (an imported-only year has a Rewind too).
        val yearMs = runCatching { c.imports.replay().totalMs(from, to) }.getOrElse { c.db.plays().totalMs(from, to) }
        if (Rewinds.tells(year, c.settings.current.rewindNotification, prefs.getInt(TOLD, 0), yearMs)) {
            prefs.edit().putInt(TOLD, year).apply()
            Notifications.post(
                applicationContext, Notifications.REWIND, 4800 + year % 100, tr(R.string.your_rewind_is_ready_2, year),
                tr(R.string.your_year_in_music_your_top), "prism://rewind/$year",
            )
        }
        Rewinds.schedule(applicationContext)
        return Result.success()
    }

    private companion object { const val TOLD = "told_year" }
}

/**
 * Looks each id up once, sharing the answer between callers (I83). An answer that is null or failed is dropped as soon as
 * the lookup itself ends, whoever is still waiting (every caller may have given up: the entry must not stay).
 */
internal class ArtistPageCache(
    private val scope: kotlinx.coroutines.CoroutineScope,
    private val timeoutMs: Long = 5_000,
    private val lookup: suspend (String) -> com.prism.music.data.model.ArtistPage?,
) {
    private val pages = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Deferred<com.prism.music.data.model.ArtistPage?>>()
    val size: Int get() = pages.size

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    suspend fun get(id: String): com.prism.music.data.model.ArtistPage? {
        val d = pages[id] ?: run {
            val fresh = scope.async(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
                withTimeoutOrNull(timeoutMs) { runCatching { lookup(id) }.getOrNull() }
            }
            val prev = pages.putIfAbsent(id, fresh)
            if (prev != null) { fresh.cancel(); prev } else {
                fresh.invokeOnCompletion { cause -> if (cause != null || fresh.getCompleted() == null) pages.remove(id, fresh) }
                fresh.start()
                fresh
            }
        }
        return d.await()
    }
}
