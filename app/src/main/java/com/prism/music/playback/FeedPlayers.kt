package com.prism.music.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.prism.music.data.feed.FeedStart
import com.prism.music.data.model.Song

/**
 * The swipe feed's players (1.9.0 preview): one small ExoPlayer per card that has one ([com.prism.music.data.feed.FeedPreload]:
 * the card on screen and the next), each playing its song as a clip, [FeedStart.CLIP_MS] from the card's start, looped.
 * A card leaving the window has its player released at once, so there are never more than two.
 *
 * They're not Prism's player: no media session, no notification, no history. Each takes audio focus when it plays (the
 * main player, paused by the feed, stays paused; a call or another app pauses the card). Main thread only.
 */
@OptIn(UnstableApi::class)
class FeedPlayers(
    private val context: Context,
    private val source: DataSource.Factory,
    /** A card's song couldn't be played, after one retry with a fresh link. */
    private val onFailed: (String) -> Unit,
    /** Whether the card on screen is sounding. */
    private val onPlaying: (Boolean) -> Unit,
) {
    /** A card the window wants a player for. */
    data class Want(val song: Song, val startMs: Long)

    private inner class Slot(val want: Want) {
        var retried = false
        val player: ExoPlayer = ExoPlayer.Builder(context)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    // A clip's worth, not a song's: start after a second is in.
                    .setBufferDurationsMs(BUFFER_MS, BUFFER_MS, START_MS, START_MS)
                    .build(),
            )
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .also { p ->
                p.repeatMode = Player.REPEAT_MODE_ONE
                p.addListener(object : Player.Listener {
                    override fun onPlayerError(error: PlaybackException) = failed()
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (want.song.id == currentId) onPlaying(isPlaying)
                    }
                })
                p.setMediaSource(clip())
                p.playWhenReady = false
                p.prepare()
            }

        /** The song as a clip: the player loads nothing past the clip's end (ProgressiveMediaSource ignores a MediaItem's own clipping). */
        fun clip(): MediaSource {
            val item = MediaItem.Builder().setUri("prism://audio/${want.song.id}").setMediaId(want.song.id).build()
            val whole = ProgressiveMediaSource.Factory(source).setContinueLoadingCheckIntervalBytes(CHECK_BYTES).createMediaSource(item)
            return ClippingMediaSource.Builder(whole)
                .setStartPositionMs(want.startMs)
                .setEndPositionMs(want.startMs + FeedStart.CLIP_MS)
                .build()
        }

        /** A refused or dead link was forgotten by the source: one more try, which looks it up again; then the card gives up. */
        fun failed() {
            if (!retried) {
                retried = true
                player.setMediaSource(clip())
                player.prepare()
            } else {
                onFailed(want.song.id)
                if (want.song.id == currentId) onPlaying(false)
            }
        }
    }

    private val slots = LinkedHashMap<String, Slot>()
    private var currentId: String? = null

    /** Songs with a player now (for the tests and the check that there are never more than two). */
    val held: Set<String> get() = slots.keys.toSet()

    /**
     * The window moved or changed: [wanted] are the cards that should have a player (the first the one on screen),
     * [play] whether the one on screen plays. Players of other cards are released; the others wait, paused at their
     * clip's start.
     */
    fun show(wanted: List<Want>, play: Boolean) {
        val now = wanted.firstOrNull()?.song?.id
        val keep = wanted.map { it.song.id }.toSet()
        slots.keys.filter { it !in keep }.forEach { id -> slots.remove(id)?.player?.release() }
        for (w in wanted) {
            val had = slots[w.song.id]
            if (had != null && had.want.startMs != w.startMs) slots.remove(w.song.id)?.player?.release()
            if (!slots.containsKey(w.song.id)) slots[w.song.id] = Slot(w)
        }
        if (currentId != now) {
            // The card that was on screen and is still held (swiped back) starts from its clip's start next time.
            slots[currentId]?.player?.let { it.playWhenReady = false; it.seekTo(0) }
            currentId = now
        }
        for ((id, slot) in slots) slot.player.playWhenReady = play && id == now
        onPlaying(play && slots[now]?.player?.isPlaying == true)
    }

    /** Releases every player (leaving the feed, or handing a song to Prism's player). */
    fun release() {
        slots.values.forEach { it.player.release() }
        slots.clear()
        currentId = null
        onPlaying(false)
    }

    companion object {
        /** About a clip's length of buffer: the clip ends loading anyway. */
        const val BUFFER_MS = 30_000
        const val START_MS = 1_000
        /** Media3 asks whether to keep loading every this many bytes (1 MB by default): smaller reads past what's needed. */
        const val CHECK_BYTES = 128 * 1024
    }
}
