package desktop.data.imports

import android.content.SharedPreferences
import com.prism.music.data.db.ImportMatchEntity
import com.prism.music.data.db.ImportSummary
import com.prism.music.data.db.ReviewRow
import com.prism.music.data.db.StatusCount
import com.prism.music.data.imports.FileKind
import com.prism.music.data.imports.HistoryImporter
import com.prism.music.data.imports.ImportKeys
import com.prism.music.data.imports.ImportPreview
import com.prism.music.data.imports.ImportSource
import com.prism.music.data.imports.LastFmHistory
import com.prism.music.data.imports.LastFmPeek
import com.prism.music.data.imports.LibraryNews
import com.prism.music.data.imports.MatchStatus
import com.prism.music.data.imports.ParsedLibrary
import com.prism.music.data.imports.ParsedPlay
import com.prism.music.data.imports.SpotifyExport
import com.prism.music.data.imports.TakeoutHistory
import com.prism.music.data.imports.TrackMatcher
import com.prism.music.data.imports.TrackToMatch
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.zip.ZipFile

/**
 * Bring your history on the desktop (milestone 4, B8): the phone's HistoryImports for Spotify's data download and Google
 * Takeout, on this computer's database. The same readers ([SpotifyExport], [TakeoutHistory]), the same storing and
 * repeat rules ([HistoryImporter]), the same matcher ([TrackMatcher] on YouTube Music's song search, three at a time with
 * the phone's pause), the same "Needs a look", and the same preferences under the phone's names ("imports": teach,
 * last_import_<source>, count_<source>), so a backup carries them both ways.
 *
 * Last.fm's scrobbles come through the connected account ([lastFm], the phone's [LastFmHistory] and [LastFmPeek]); the
 * sources Replay counts besides Prism's own plays ("Count history from") are the phone's `count_<source>` switches
 * ([counted]). Not here yet, as on the phone: a download's library (Liked Songs, playlists, albums, artists: the desktop
 * has no Prism playlists yet and its likes follow the account), YouTube Music (live), and the reminders to bring a
 * fresh download. The phone's workers are one job in [scope] here: matching runs
 * after each import and when Prism starts with songs still waiting, and tries again later when YouTube doesn't answer.
 */
class DesktopImports(
    private val db: DesktopDatabase,
    private val prefs: SharedPreferences,
    private val search: suspend (String) -> List<Song>,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val pause: suspend (Long) -> Unit = { delay(it) },
    private val now: () -> Long = System::currentTimeMillis,
    /** Matching starts by itself after an import (tests turn it off to run it themselves). */
    private val autoMatch: Boolean = true,
    /** The connected Last.fm account (desktop.services.DesktopLastFm); null: Last.fm isn't offered. */
    val lastFm: LastFmAccount? = null,
    /** A Spotify download's Liked Songs and playlists (desktop/spotify-web); null: its library isn't brought. */
    val library: DownloadLibrary? = null,
) {
    /** What reading Last.fm's scrobbles needs: who is connected, and one page of `user.getRecentTracks` (JSON). */
    class LastFmAccount(val user: () -> String?, val page: suspend (page: Int, perPage: Int, from: Long?) -> String)

    val importer = HistoryImporter(db)

    val summaries: Flow<List<ImportSummary>> = db.live { it.imports().summariesFlow() }
    val statuses: Flow<List<StatusCount>> = db.live { it.imports().statusFlow() }
    val review: Flow<List<ReviewRow>> = db.live { it.imports().reviewRowsFlow() }
    val reviewWithCandidates: Flow<Int> = db.live { it.imports().reviewWithCandidatesFlow() }

    /** Reading files now: what's read so far (null when nothing is). */
    val reading = MutableStateFlow<Reading?>(null)
    data class Reading(val source: ImportSource, val plays: Int, val pages: Pair<Int, Int>? = null)

    private val _counted = MutableStateFlow(ImportSource.entries.filter { prefs.getBoolean(countKey(it), false) }.toSet())
    /** The imported sources Replay and Rewind count besides Prism's own plays ("Count history from"; none at first). */
    val counted: StateFlow<Set<ImportSource>> = _counted.asStateFlow()

    /** Counts [source]'s plays in Replay, or stops ([on] false); kept under the phone's name, `count_<source>`. */
    fun setCounted(source: ImportSource, on: Boolean) {
        prefs.edit().putBoolean(countKey(source), on).apply()
        _counted.value = if (on) _counted.value + source else _counted.value - source
    }

    private val _lastImports = MutableStateFlow(lastImportsNow())
    /** When each source was last brought in (a repeat import adds only what's new since). */
    val lastImports: StateFlow<Map<ImportSource, Long>> = _lastImports.asStateFlow()

    private val _matching = MutableStateFlow<Pair<Int, Int>?>(null)
    /** Matching now: songs done and how many were waiting (null when it isn't running). */
    val matching: StateFlow<Pair<Int, Int>?> = _matching.asStateFlow()

    private val lock = Mutex()
    /** One matching run at a time. */
    private val matchLock = Mutex()
    @Volatile private var job: Job? = null

    private fun lastImportsNow(): Map<ImportSource, Long> =
        ImportSource.entries.mapNotNull { s -> lastImport(s)?.let { s to it } }.toMap()

    private fun lastImport(s: ImportSource): Long? = prefs.getString(lastKey(s), null)?.toLongOrNull()?.takeIf { it > 0 }

    private fun noteImport(source: ImportSource) {
        prefs.edit().putString(lastKey(source), now().toString()).remove(remindedKey(source)).apply()
        _lastImports.value = lastImportsNow()
    }

    /** One waiting song's candidates (read when its row shows, not with the list). */
    suspend fun candidatesFor(key: String): List<Song> = withContext(io) {
        HistoryImporter.candidatesOf(db.read { it.imports().candidatesOf(key) })
    }

    /**
     * What [files] hold, counted without bringing anything in. After an earlier import of [source], also what of it is
     * new: plays an earlier import brought (the same song at about the same time) aren't. A download's library is read
     * and counted, so the page can say it stays on the phone for now.
     */
    suspend fun preview(source: ImportSource, files: List<File>): ImportPreview = withContext(io) {
        val keys = HashSet<String>()
        var plays = 0
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        var library = ParsedLibrary()
        val kinds = mutableSetOf<FileKind>()
        var skipped = 0
        var entries = 0
        val novelty = importer.novelty(source)
        val count: (ParsedPlay) -> Unit = { p ->
            plays++; keys += ImportKeys.songKey(p.title, p.artist)
            if (p.timestamp < first) first = p.timestamp
            if (p.timestamp > last) last = p.timestamp
            novelty.add(p)
        }
        // Both histories in one download: the extended one alone (the account data's repeats it).
        val extended = source == ImportSource.SPOTIFY && files.any { hasExtended(it) }
        for (f in files) {
            if (!f.isFile) continue
            f.inputStream().buffered().use { s ->
                when (source) {
                    ImportSource.SPOTIFY -> SpotifyExport.read(f.name, s, SpotifyExport.Options(accountHistory = !extended), count).let { r ->
                        library += r.library; kinds += r.kinds; skipped += r.skippedFiles
                    }
                    ImportSource.TAKEOUT -> if (TakeoutHistory.read(f.name, s, onEntry = { entries++ }, onPlay = count)) kinds += FileKind.TAKEOUT_HISTORY else skipped++
                    ImportSource.LASTFM, ImportSource.SPOTIFY_LIVE, ImportSource.YOUTUBE_LIVE -> Unit
                }
            }
        }
        val fresh = novelty.result()
        ImportPreview(
            source, plays, keys.size, first.takeIf { plays > 0 }, last.takeIf { plays > 0 }, library, kinds, skipped,
            newPlays = fresh.plays, newFirstAt = fresh.firstAt, newLastAt = fresh.lastAt,
            lastImportAt = lastImport(source),
            // Liked Songs and playlists come into Library (albums and artists don't yet): what of them is new.
            libraryNews = this@DesktopImports.library?.takeIf { !library.isEmpty }?.news(library) ?: LibraryNews(),
            entries = entries,
        )
    }

    /** Whether [f] is (or, as a zip, holds) Spotify's extended streaming history. */
    private fun hasExtended(f: File): Boolean = SpotifyExport.kindOf(f.name) == FileKind.SPOTIFY_EXTENDED || runCatching {
        f.name.lowercase().endsWith(".zip") && ZipFile(f).use { z -> z.entries().asSequence().any { SpotifyExport.kindOf(it.name) == FileKind.SPOTIFY_EXTENDED } }
    }.getOrDefault(false)

    /** Brings [files]' history in: stored, then matching started. Null when nothing could be read. */
    suspend fun bring(source: ImportSource, files: List<File>, preview: ImportPreview): HistoryImporter.Stats? = lock.withLock {
        withContext(io) {
            val session = importer.session(source)
            val extended = FileKind.SPOTIFY_EXTENDED in preview.kinds
            reading.value = Reading(source, 0)
            try {
                for (f in files) {
                    if (!f.isFile) continue
                    val plays = ArrayList<ParsedPlay>(HistoryImporter.BATCH)
                    suspend fun drain() { plays.forEach { session.add(it) }; plays.clear() }
                    // The readers call back plainly; plays are stored a batch at a time between them.
                    val sink: (ParsedPlay) -> Unit = { p ->
                        plays += p
                        if (plays.size >= HistoryImporter.BATCH) {
                            runBlocking { drain() }
                            reading.value = reading.value?.let { it.copy(plays = it.plays + HistoryImporter.BATCH) }
                        }
                    }
                    f.inputStream().buffered().use { s ->
                        when (source) {
                            // Read file by file so a long history is stored as it's read, not held whole.
                            ImportSource.SPOTIFY -> SpotifyExport.read(f.name, s, SpotifyExport.Options(accountHistory = !extended, library = false), sink)
                            ImportSource.TAKEOUT -> TakeoutHistory.read(f.name, s, onPlay = sink)
                            ImportSource.LASTFM, ImportSource.SPOTIFY_LIVE, ImportSource.YOUTUBE_LIVE -> Unit
                        }
                    }
                    drain()
                }
                val stats = session.finish()
                // The download's Liked Songs and playlists, read with the preview: lined up for matching with the plays.
                if (source == ImportSource.SPOTIFY) library?.add(preview.library, importer)
                // YouTube Music (live)'s plays that a Takeout has count once (Takeout is the complete history).
                if (source == ImportSource.TAKEOUT) runCatching { db.write { it.imports().dropYouTubeLiveTwins(YOUTUBE_LIVE_TWIN_MS) } }
                noteImport(source)
                afterImport()
                stats
            } finally {
                reading.value = null
            }
        }
    }

    // ---- Last.fm

    /** Result of [previewLastFm]: either [peek] with the scrobble count, or [error] in plain words. */
    data class LastFmPreview(val peek: LastFmPeek.Peek? = null, val error: String? = null)

    private fun lastFmFinished() = !prefs.getBoolean(LASTFM_UNFINISHED, false)

    private suspend fun lastFmFrom(): Long? =
        LastFmHistory.fromSeconds(db.read { it.imports().newest(ImportSource.LASTFM.key) }, lastFmFinished())

    /**
     * What [bringLastFm] would bring, from two small requests ([LastFmPeek], the phone's): how many scrobbles (only the
     * new ones after an earlier import) and their dates; on failure the reason in plain words.
     */
    suspend fun previewLastFm(): LastFmPreview = withContext(io) {
        val account = lastFm
        if (account?.user?.invoke() == null) return@withContext LastFmPreview(error = com.prism.music.tr(com.prism.music.R.string.imp_lastfm_err_user))
        val from = lastFmFrom()
        try {
            val peek = LastFmPeek.peek(fetch = { page, per -> account.page(page, per, from) }, fromSec = from)
            if (peek == null) LastFmPreview(error = com.prism.music.tr(com.prism.music.R.string.imp_lastfm_err_unreadable)) else LastFmPreview(peek = peek)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            com.prism.music.playback.AudioDiagnostics.log("imports", "lastfm peek failed: ${e::class.java.simpleName}")
            LastFmPreview(error = lastFmPreviewError(e))
        }
    }

    /**
     * The connected Last.fm account's scrobbles, page by page, stored as each page comes (the phone's bringLastFm).
     * Again later: only what was scrobbled since the newest one here, unless the last reading stopped short.
     */
    suspend fun bringLastFm(): HistoryImporter.Stats? = lock.withLock {
        withContext(io) {
            val account = lastFm ?: return@withContext null
            if (account.user() == null) return@withContext null
            val session = importer.session(ImportSource.LASTFM)
            val page = ArrayList<ParsedPlay>()
            val from = lastFmFrom()
            // Mark unfinished before reading so a cancellation after flushing page 1 doesn't skip older scrobbles next time.
            prefs.edit().putBoolean(LASTFM_UNFINISHED, true).apply()
            reading.value = Reading(ImportSource.LASTFM, 0, 0 to 1)
            try {
                var n = 0
                val read = LastFmHistory.readAll(
                    fetch = { p -> account.page(p, LastFmHistory.PER_PAGE, from) },
                    onPlay = { page += it },
                    onProgress = { done, all ->
                        n += page.size
                        runBlocking { page.forEach { session.add(it) } }
                        page.clear()
                        reading.value = Reading(ImportSource.LASTFM, n, done to all)
                    },
                    pause = lastFmPause,
                )
                page.forEach { session.add(it) }
                val stats = session.finish()
                prefs.edit().putBoolean(LASTFM_UNFINISHED, !read.finished).apply()
                noteImport(ImportSource.LASTFM)
                afterImport()
                stats
            } finally {
                reading.value = null
            }
        }
    }

    /** Between Last.fm's pages (the phone's pause; tests set none). */
    internal var lastFmPause: Long = LastFmHistory.PAUSE_MS

    /** The first import turns "shape your mixes" on (the owner's choice on the phone); after that it's the listener's. */
    private fun afterImport() {
        if (!prefs.getBoolean(TEACH_SET, false)) prefs.edit().putBoolean(TEACH, true).putBoolean(TEACH_SET, true).apply()
        if (autoMatch) startMatching()
    }

    /**
     * Takes [source]'s plays away (Replay stops counting it); songs matched for it go too, except the listener's own picks.
     */
    suspend fun remove(source: ImportSource) = lock.withLock {
        withContext(io) {
            importer.remove(source, emptySet())
            // What the download's library already put in Library stays, and a newer download tops it up.
            if (source == ImportSource.SPOTIFY) library?.forgetWaiting()
            prefs.edit().remove(countKey(source)).remove(lastKey(source)).remove(remindedKey(source)).apply()
            if (source == ImportSource.LASTFM) prefs.edit().remove(LASTFM_UNFINISHED).apply()
            _counted.value = _counted.value - source
            _lastImports.value = lastImportsNow()
        }
    }

    /**
     * "Take the best match for all" in Needs a look. Returns how many were taken. It doesn't wait for a matching run:
     * matching only takes songs not tried yet (or not found), never one waiting here.
     */
    suspend fun takeBestForAll(): Int = importer.takeBestPaged().also { library?.apply() }

    /** The listener's pick in "Needs a look" ([song] null: none of these). */
    suspend fun fix(key: String, song: Song?) = withContext(io) {
        val m = db.read { it.imports().match(key) } ?: return@withContext
        importer.fix(m, song)
        // A song picked for a download's playlist or Liked Songs goes in now.
        library?.apply()
    }

    // ---- Matching

    private val matcher = TrackMatcher(search)

    /**
     * Starts matching in the background unless it runs already: songs never tried, and those not found a week ago.
     * When YouTube doesn't answer it tries again after [RETRY_MS].
     */
    fun startMatching() {
        if (job?.isActive == true) return
        job = scope.launch(io) {
            while (true) {
                val finished = runCatching { matchSome(Long.MAX_VALUE) { false } }.getOrDefault(false)
                if (finished) break
                pause(RETRY_MS)
            }
        }
    }

    /** Stops a matching run (Prism closing). What was matched stays. */
    fun stopMatching() { job?.cancel(); job = null }

    /**
     * Matches songs until none are left or [until] (a time), a few searches at a time with a pause between, so YouTube
     * sees about what a person searching would send. True when nothing is left to match.
     */
    suspend fun matchSome(until: Long, stopped: () -> Boolean): Boolean = matchLock.withLock { withContext(io) {
        val week = now() - WEEK_MS
        val total = db.read { it.imports().toMatchCount(week) }
        var done = 0
        var failures = 0
        try {
            if (total > 0) _matching.value = 0 to total
            while (now() < until && !stopped()) {
                val batch = db.read { it.imports().toMatch(week, 30) }
                if (batch.isEmpty()) break
                for (group in batch.chunked(AT_ONCE)) {
                    val answers = coroutineScope {
                        group.map { m -> async { m to runCatching { matcher.match(m.toTrack()) } } }.awaitAll()
                    }
                    for ((m, r) in answers) {
                        val result = r.getOrNull()
                        if (result == null) { failures++; continue }
                        failures = 0
                        importer.applyMatch(m, result, now())
                        done++
                    }
                    // Offline or refused a few times running: stop for now, tried again later.
                    if (failures >= AT_ONCE * 3) return@withContext false
                    _matching.value = done to total
                    if (done % LIBRARY_EVERY < AT_ONCE) library?.let { l -> runCatching { l.apply() } }
                    pause(PAUSE_MS)
                    if (now() >= until || stopped()) break
                }
            }
            db.read { it.imports().toMatchCount(week) } == 0
        } finally {
            _matching.value = null
            // Songs matched for a download's Liked Songs and playlists go into their lists.
            library?.let { l -> withContext(NonCancellable) { runCatching { l.apply() } } }
        }
    } }

    private fun ImportMatchEntity.toTrack() = TrackToMatch(title, artist, album, durationMs, atLeastMs, isrc, youtubeId)

    companion object {
        /** A download's lists are brought up to date about every this many songs matched (and when a run ends). */
        private const val LIBRARY_EVERY = 30
        /** The phone's preferences file for imports (its keys too), here prefs/imports.json. */
        const val PREFS = "imports"
        const val TEACH = "teach"
        const val TEACH_SET = "teach_set"
        fun countKey(s: ImportSource) = "count_${s.key}"
        fun lastKey(s: ImportSource) = "last_import_${s.key}"
        fun remindedKey(s: ImportSource) = "reminded_${s.key}"
        /** The last Last.fm reading stopped before its oldest page: the next asks for everything again (the phone's key). */
        const val LASTFM_UNFINISHED = "lastfm_unfinished"

        /** Plain-words reason a Last.fm preview failed (the phone's HistoryImports.lastFmPreviewError). */
        internal fun lastFmPreviewError(e: Throwable): String = when (e) {
            is com.prism.music.data.lastfm.LastFm.LastFmError -> when (e.code) {
                17 -> com.prism.music.tr(com.prism.music.R.string.imp_lastfm_err_private)
                6 -> com.prism.music.tr(com.prism.music.R.string.imp_lastfm_err_user)
                8, 11, 16, 29 -> com.prism.music.tr(com.prism.music.R.string.imp_lastfm_err_busy)
                else -> com.prism.music.tr(com.prism.music.R.string.imp_lastfm_err_api, e.code, e.apiMessage)
            }
            is java.io.IOException -> com.prism.music.tr(com.prism.music.R.string.imp_lastfm_err_network)
            else -> com.prism.music.tr(com.prism.music.R.string.imp_lastfm_err_unreadable)
        }

        /** Searches at once, and the pause after each few (the phone's). */
        const val AT_ONCE = 3
        const val PAUSE_MS = 1_200L
        const val WEEK_MS = 7 * 86_400_000L
        /** After YouTube didn't answer: the next try. */
        const val RETRY_MS = 30 * 60_000L
        /** The phone's YouTubeLive.TWIN_MS. */
        const val YOUTUBE_LIVE_TWIN_MS = 6 * 3_600_000L
    }
}
