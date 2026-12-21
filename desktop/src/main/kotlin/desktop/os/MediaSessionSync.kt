package desktop.os

import com.prism.music.data.model.hiRes
import desktop.player.PlayerController
import desktop.player.PlayerState

/** What the media flyout says is playing. */
data class MediaInfo(val title: String, val artist: String, val album: String, val thumbnail: String?)

/** Windows' MediaPlaybackStatus values. */
enum class MediaStatus(val winValue: Int) { CLOSED(0), CHANGING(1), STOPPED(2), PLAYING(3), PAUSED(4) }

/** Where the OS's media controls are told what plays: Windows' SMTC in the app, a recorder in tests. */
interface MediaSessionSink {
    fun setInfo(info: MediaInfo?)
    fun setStatus(status: MediaStatus)
    fun setTimeline(positionMs: Long, durationMs: Long)
}

/** The transport buttons Windows sends (SystemMediaTransportControlsButton values). */
enum class MediaButton(val winValue: Int) {
    PLAY(0), PAUSE(1), STOP(2), RECORD(3), FAST_FORWARD(4), REWIND(5), NEXT(6), PREVIOUS(7), CHANNEL_UP(8), CHANNEL_DOWN(9);

    companion object {
        fun fromWin(v: Int): MediaButton? = entries.firstOrNull { it.winValue == v }
    }
}

/** A button from the flyout, a media key or a headset: always into the player through [PlayerController]. */
fun PlayerController.onMediaButton(button: MediaButton) {
    when (button) {
        MediaButton.PLAY -> play()
        MediaButton.PAUSE -> pause()
        MediaButton.STOP -> { pause(); seekTo(0) }
        MediaButton.NEXT -> next()
        MediaButton.PREVIOUS -> previous()
        MediaButton.FAST_FORWARD -> seekTo(positionNow() + 10_000)
        MediaButton.REWIND -> seekTo((positionNow() - 10_000).coerceAtLeast(0))
        else -> {}
    }
}

/**
 * Turns the player's state into the few calls the OS needs, and only when something changed: the song's details when
 * the song changes, the status when play/pause/stop changes, and the timeline when the song or status changes, on a
 * seek, and otherwise at most every [timelineEveryMs] while playing (Windows moves the bar on its own between updates).
 * Pure: no Windows here, so it is tested anywhere.
 */
class MediaSessionSync(
    private val sink: MediaSessionSink,
    private val timelineEveryMs: Long = 5_000,
    /** A position this far from where the last update would have got to by now counts as a seek. */
    private val seekToleranceMs: Long = 1_500,
) {
    private var lastSongKey: String? = null
    private var lastStatus: MediaStatus? = null
    private var lastTimelineAt = Long.MIN_VALUE
    private var lastPosition = 0L
    private var lastDuration = -1L

    fun update(state: PlayerState, nowMs: Long) {
        val song = state.current
        val key = song?.let { "${it.id}|${it.title}|${it.artistText}|${it.album?.title}|${it.thumbnail}" }
        val songChanged = key != lastSongKey
        if (songChanged) {
            lastSongKey = key
            sink.setInfo(song?.let { MediaInfo(it.title, it.artistText, it.album?.title.orEmpty(), thumbnailFor(it.thumbnail)) })
        }

        val status = statusOf(state)
        val statusChanged = status != lastStatus
        if (statusChanged) {
            lastStatus = status
            sink.setStatus(status)
        }

        if (song == null) return
        val duration = state.durationMs.coerceAtLeast(0)
        val position = state.positionMs.coerceIn(0, if (duration > 0) duration else Long.MAX_VALUE)
        val expected = if (lastStatus == MediaStatus.PLAYING && lastTimelineAt != Long.MIN_VALUE) {
            lastPosition + (nowMs - lastTimelineAt)
        } else lastPosition
        val seeked = kotlin.math.abs(position - expected) > seekToleranceMs
        val due = status == MediaStatus.PLAYING && nowMs - lastTimelineAt >= timelineEveryMs
        if (songChanged || statusChanged || duration != lastDuration || seeked || due) {
            lastTimelineAt = nowMs
            lastPosition = position
            lastDuration = duration
            sink.setTimeline(position, duration)
        }
    }

    companion object {
        fun statusOf(state: PlayerState): MediaStatus = when {
            state.current == null -> MediaStatus.STOPPED
            // Buffering while it should play stays "Playing" (as Spotify and browsers do): "Changing" would flip the
            // flyout's button, and a media key would then send Play instead of Pause.
            state.playing -> MediaStatus.PLAYING
            else -> MediaStatus.PAUSED
        }

        /** A sharp square cover for the flyout and lock screen (YouTube's small list thumbnails are 60-120 px). */
        fun thumbnailFor(url: String?): String? = hiRes(url, 544)?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
    }
}
