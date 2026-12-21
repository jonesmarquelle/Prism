package desktop.data

import com.prism.music.data.HistoryPause
import com.prism.music.data.db.PlayEventEntity
import com.prism.music.data.db.PrismDatabase
import com.prism.music.data.db.toEntity
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.BehaviorPrefs
import desktop.player.PlayerController
import desktop.player.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Keeps the play history the way the phone does (PlaybackService.flushPlayTime), from the player's state alone:
 * - a song's time is counted while it is heard (playing, not waiting for data, not a failed song waiting to be
 *   skipped), by the clock, as on the phone;
 * - when a new listen starts ([PlayerState.playKey]: another song, or the same one again by Repeat one, picked again
 *   or played again after the end; not a seek or Previous back to its start, which the phone counts as the same
 *   listen too), and when Prism closes, the song that was on is written to `play_events` if the phone's rule keeps it
 *   ([HistoryPause.keepsPlay]: heard at least the "counts as played" time, 10 s unless changed, history not paused,
 *   not a podcast episode), with the time it ended and how long it was heard;
 * - as each song starts (history not paused) it is saved in `songs` with its "last played" time, as the phone's
 *   LibraryRepository.recordPlayed does, so History can show it.
 * Not yet on the desktop: the queue kind as the play's `source` (null here) and taste exclusions (`excluded` false).
 *
 * Writes go one at a time on a thread of their own, each one transaction ([DesktopDatabase.write]); while a phone's
 * library is being swapped in they wait and then go to the new database. [close] writes the song still on and waits
 * for every write.
 */
class PlayHistory(
    private val database: DesktopDatabase,
    private val prefs: () -> BehaviorPrefs = { BehaviorPrefs() },
    /** A clock that only goes forward, in ms (heard time). */
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
    /** The wall clock (when a play happened). */
    private val now: () -> Long = System::currentTimeMillis,
    /** A play was written (with its song's row): sync records it for the other devices (desktop.sync.DesktopSync). */
    private val onPlay: (PlayEventEntity, com.prism.music.data.db.SongEntity?) -> Unit = { _, _ -> },
) : AutoCloseable {
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "prism-history").apply { isDaemon = true } }

    private var tracked: Song? = null
    private var trackedKey = 0L
    private var heardMs = 0L
    /** When the song started being heard (elapsed clock), or -1 while it isn't. */
    private var heardSince = -1L
    private var closed = false

    /** Follows [player]'s state in [scope] until the scope ends, off the UI thread. */
    fun watch(player: PlayerController, scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) { player.state.collect { onState(it) } }

    /** One state of the player. */
    @Synchronized
    fun onState(s: PlayerState) {
        if (closed) return
        val t = elapsedMs()
        // Time heard up to this state belongs to the song that was on.
        if (heardSince >= 0) heardMs += t - heardSince
        heardSince = -1
        val song = s.current
        if (song?.id != tracked?.id || (song != null && s.playKey != trackedKey)) {
            flush()
            tracked = song
            trackedKey = s.playKey
            if (song != null) started(song)
        }
        if (song != null && s.playing && !s.buffering && !s.skipping) heardSince = t
    }

    /** Writes the song that was on, if the phone's rule keeps it, and starts counting from nothing. */
    private fun flush() {
        val song = tracked ?: return
        val ms = heardMs
        heardMs = 0
        if (!HistoryPause.keepsPlay(prefs(), ms, song.isEpisode, now())) return
        val event = PlayEventEntity(songId = song.id, timestamp = now(), playedMs = ms, source = null, excluded = false)
        write("play of ${song.id}") { db ->
            // The song's row first, so History's join finds it even if the start's write was missed.
            if (db.songs().get(song.id) == null) db.songs().upsert(song.toEntity())
            db.plays().insert(event)
            val row = db.songs().get(song.id)
            runCatching { onPlay(event, row) }.onFailure { System.err.println("history: sync didn't note the play: $it") }
        }
    }

    /** A song started: "last played" (Recently played), unless history is paused. */
    private fun started(song: Song) {
        if (song.isRss || HistoryPause.paused(prefs(), now())) return
        val at = now()
        write("start of ${song.id}") { db -> db.songs().upsert(song.toEntity(db.songs().get(song.id)).copy(lastPlayed = at)) }
    }

    private fun write(what: String, block: suspend (PrismDatabase) -> Unit) {
        writer.execute {
            runCatching { database.write(block) }
                .onFailure { System.err.println("history: couldn't save the $what: $it") }
        }
    }

    /** Waits for the writes so far (tests). */
    fun awaitWrites() {
        writer.submit {}.get(10, TimeUnit.SECONDS)
    }

    /** Writes the song still on (as the phone does when it closes) and waits for every write. */
    override fun close() {
        synchronized(this) {
            if (closed) return
            if (heardSince >= 0) heardMs += elapsedMs() - heardSince
            heardSince = -1
            flush()
            tracked = null
            closed = true
        }
        writer.shutdown()
        writer.awaitTermination(10, TimeUnit.SECONDS)
    }
}
