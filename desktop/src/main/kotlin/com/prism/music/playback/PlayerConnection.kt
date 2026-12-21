package com.prism.music.playback

import com.prism.music.data.model.Song
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Desktop stand-in for the parts of the phone's PlayerConnection the shared drawing reads: the playing song, whether it
 * plays, its exact place for the lyric clock (rememberLyricClock), a lyric line's seek, and the count of jumps (a seek
 * restarts the clock). The desktop's player is desktop.player.PlayerController; desktop.ui.shared.SharedDrawing keeps
 * this in step with it every frame it composes.
 */
class PlayerConnection {
    /** Plays a list (the shared Finish the lyric game's songs); desktop.replay wires it to the desktop's player. */
    var queuePlayer: ((songs: List<Song>, index: Int, source: QueueSource, shuffle: Boolean) -> Unit)? = null

    fun playQueue(songs: List<Song>, index: Int, source: QueueSource, shuffle: Boolean = false) {
        queuePlayer?.invoke(songs, index, source, shuffle)
    }

    internal val _current = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _current
    internal val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying
    private val _lyricShift = MutableStateFlow(0L)
    /**
     * Added to the playhead to get the lyrics' time: Settings → Lyrics & Sing → timing, for every song (the phone's
     * `lyricShiftOf` with no per-song offset or video lag on the desktop). Set by desktop.ui.shared.SharedDrawing.
     */
    val lyricShift: StateFlow<Long> = _lyricShift
    internal val _jumps = MutableStateFlow(0)
    /** Bumped on every seek, so a paused song's lyric clock moves with it. */
    val jumps: StateFlow<Int> = _jumps

    /** The player's exact place now (read every frame while lyrics move). */
    @Volatile var positionNow: () -> Long = { 0L }
    /** Where a lyric line's tap sends the player. */
    @Volatile var onSeek: (Long) -> Unit = {}
    /** The song's speed (PlayerState.speed: Settings → Playback's default speed, 1 for episodes and live). */
    @Volatile var speed: Float = 1f

    val lyricPosition: Long get() = positionNow() + lyricShift.value
    /** Whether the lyric clock moves (the phone's also follows a Prism TV; the desktop casts nothing). */
    val lyricMoving: Boolean get() = _isPlaying.value
    /** How fast the lyric clock moves: the song's speed. */
    val lyricSpeed: Float get() = speed

    fun seekToLyric(ms: Long) {
        onSeek((ms - lyricShift.value).coerceAtLeast(0))
        _jumps.value++
    }

    /** The phone's ExoPlayer, as far as the lyric clock asks it. */
    class Engine(private val conn: PlayerConnection) {
        val isPlaying: Boolean get() = conn._isPlaying.value
        val playbackParameters: Params get() = Params(conn.speed)
    }
    class Params(val speed: Float)

    val player: Engine = Engine(this)

    /** Keeps this in step with the desktop's player: [song], [playing] and a [seeked] place (bumps [jumps]). */
    fun update(song: Song?, playing: Boolean) {
        if (_current.value != song) _current.value = song
        if (_isPlaying.value != playing) _isPlaying.value = playing
    }

    fun jumped() { _jumps.value++ }

    /** Settings → Lyrics & Sing → timing ([ms] ahead, negative behind); a change applies at once, while the song plays. */
    fun setLyricShift(ms: Long) { if (_lyricShift.value != ms) _lyricShift.value = ms }
}
