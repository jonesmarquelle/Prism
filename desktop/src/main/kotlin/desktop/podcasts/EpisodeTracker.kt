package desktop.podcasts

import com.prism.music.data.EpisodeProgress
import com.prism.music.data.model.Song
import desktop.player.PlayerState

/**
 * Keeps [progress] up to date from the player's state, as the phone's service does: while an episode plays its place
 * is saved every [everyMs] and when it pauses, and the last place is saved when something else comes up (near its end,
 * that marks it played). Fed each state by Main; [now] is the clock (tests give their own).
 */
class EpisodeTracker(
    private val progress: EpisodeProgress,
    private val everyMs: Long = 5_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private var song: Song? = null
    private var positionMs = 0L
    private var durationMs = 0L
    private var playing = false
    private var savedAt = 0L

    @Synchronized
    fun onState(s: PlayerState) {
        val current = s.current
        val was = song
        if (was != null && (current == null || current.id != was.id)) {
            save(was)
            song = null
        }
        if (current == null || !current.isEpisode || s.skipping) return
        val fresh = song == null
        if (fresh) { positionMs = 0; durationMs = 0; playing = false }
        song = current
        // A state from before the player moved to where the episode was left (it starts at 0 for a moment): kept only
        // once it's under way, so a resume never saves the start over the place it's going to.
        if (s.buffering && s.positionMs == 0L) return
        positionMs = s.positionMs
        durationMs = s.durationMs.takeIf { it > 0 } ?: current.durationSec * 1000L
        val paused = playing && !s.playing
        playing = s.playing
        if (fresh) { savedAt = now(); return }
        if (paused || now() - savedAt >= everyMs) { save(current); savedAt = now() }
    }

    /** Saves where the episode playing is (at exit). */
    @Synchronized
    fun flush() { song?.let(::save) }

    private fun save(s: Song) { if (positionMs > 0) progress.save(s, positionMs, durationMs) }
}
