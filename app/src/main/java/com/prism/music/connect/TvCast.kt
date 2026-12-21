package com.prism.music.connect

import com.prism.music.R
import com.prism.music.tr
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.prism.music.AppContainer
import com.prism.music.playback.QueueKind
import com.prism.music.playback.QueueSource
import com.prism.music.playback.toSong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.Executors

/**
 * Playing on a Prism TV (1.8.0), the phone's side, as casting is: the phone's own player carries on, muted, so the
 * queue, the notification, lyrics and play counts all go on as ever, and it leads what plays. Whenever that changes
 * (a song, play or pause, a seek, the queue, shuffle, repeat) the TV is sent the songs around the one playing
 * ([FollowState], [TvSync.window]); the TV leads where, so the phone's playhead follows the TV's ([TvSync.follow]).
 * What's done on the TV (its remote, its queue) comes back as [TvAct]s and is done here too. Runs on the main thread;
 * the connection's reading on a thread of its own, its writing on another.
 */
internal class TvCast(
    private val c: AppContainer,
    val renderer: Renderer,
    private val link: HLink,
    private val scope: CoroutineScope,
    private val player: () -> ExoPlayer?,
    /** The TV went (the connection was lost, or it stopped playing along): why. */
    private val lost: (String) -> Unit,
    /** Its volume, or whether the phone plays the song itself, changed. */
    private val changed: () -> Unit,
) {
    /** The TV's volume, 0–100, once it has said. */
    @Volatile var volume: Int? = null
        private set
    /** The song playing can't go to the TV (a file on the phone): the phone plays it itself, the TV waits. */
    @Volatile var local = false
        private set
    /** 1.8.9.5 I250: the TV's place, smooth between its reports: the lyrics' time while it plays ([lyricPlace]). */
    internal val clock = CastClock()

    private var seq = 0L
    /** The last state that moved the TV (another song, a seek): its place isn't followed until the TV has it. */
    private var syncSeq = 0L
    private var sentSong: String? = null
    private var sent: List<Int> = emptyList()
    private var sentIds: List<String> = emptyList()
    private var lastSeekAt = 0L
    private var lastFollowAt = 0L
    private var lastCommandAt = 0L
    /** A place the phone went to itself, to stay with the TV (or because the TV went there): not sent back. */
    private var followTarget: Long? = null
    private var lastWhere: TvWhere? = null
    private var lastWhereAt = 0L
    /** The last of the TV's own acts taken in here, said back with every state ([FollowState.acts]). */
    private var actsTaken = 0L
    /** When the volume was last set here: the TV's word on it, sent before that reached it, is old for a moment. */
    private var volumeSetAt = 0L
    @Volatile private var closed = false
    /**
     * 1.8.9.5 C4 (I171): the phone's muted player held at the end of a song whose video plays on, longer, on the TV
     * (its speed all but stopped, so it still plays), till the TV is done with it and moves on by itself.
     */
    private var holding = false
    /** The song the hold was let go for (the TV done with it): it runs out, not held again till another song or a seek. */
    private var letGo: String? = null
    private var holdJob: Job? = null
    private var soon: Job? = null
    private var keepalive: Job? = null
    private val out = Executors.newSingleThreadExecutor { r -> Thread(r, "tv-cast-out").apply { isDaemon = true } }

    /** The first state sent (with the connection), so what comes next counts on from it. */
    fun took(first: Built) {
        seq = first.state.seq
        syncSeq = seq
        sent = first.indices
        sentIds = first.state.songs.map { it.id }
        sentSong = sentIds.getOrNull(first.state.index)
        local = first.state.index < 0
    }

    fun start() {
        Thread({
            while (true) {
                val m = link.read() ?: break
                scope.launch { onMessage(m) }
            }
            scope.launch { if (!closed) lost(tr(R.string.lost_the_connection_to, renderer.name)) }
        }, "tv-cast-in").apply { isDaemon = true; start() }
        // A word every few seconds, so a quiet connection still shows it's there (and the TV's catches a lost one).
        keepalive = scope.launch { while (isActive && !closed) { delay(KEEPALIVE_MS); send() } }
    }

    /** Playing along is over ([back]: the music comes back to the phone). */
    fun end(back: Boolean) {
        if (closed) return
        closed = true
        soon?.cancel(); keepalive?.cancel(); holdJob?.cancel()
        // The music may come back to the phone: at its own speed again.
        if (holding) { holding = false; player()?.let { if (it.playbackParameters.speed != 1f) it.setPlaybackSpeed(1f) } }
        if (clockMoving) { clockMoving = false; c.player.castClockMoved() }
        runCatching { out.execute { link.send(HMsg.FollowEnd(back)); link.close() } }
        out.shutdown()
    }

    fun setVolume(level: Int) {
        volume = level.coerceIn(0, 100)
        volumeSetAt = SystemClock.elapsedRealtime()
        post(HMsg.Volume(volume!!))
    }

    /**
     * Sends what plays now and where (the connection is up): the first state was made before it, which can be minutes
     * when the phone had to pair first (the review: the TV started the song and place from then).
     */
    fun resync() {
        val p = player() ?: return
        // The lyrics wait for the TV to start it there.
        clock.set(p.currentMediaItem?.mediaId, p.currentPosition, moving = false, now = SystemClock.elapsedRealtime())
        clockChanged()
        send(seekTo = p.currentPosition)
    }

    /**
     * 1.8.9.5 I250: where the music is on the TV in [songId] (the song playing here), for the lyrics: smooth between the
     * TV's reports. Null when it isn't known (another song, a file playing here, not heard of lately): the phone's own
     * playhead is used then.
     */
    fun lyricPlace(songId: String?): CastClock.Reading? =
        if (closed || local) null else clock.read(songId, SystemClock.elapsedRealtime())

    private var clockMoving = false

    /**
     * The TV's clock started or stopped (I250): the player's "playing" is shown again, as it counts the TV playing on
     * while the phone's own muted player is loading ([com.prism.music.playback.PlayerConnection.castClockMoved]).
     */
    private fun clockChanged() {
        val m = clock.isMoving
        if (m == clockMoving) return
        clockMoving = m
        c.player.castClockMoved()
    }

    /** Where the TV was last heard to be in the song playing here, as of now (null: not known lately). */
    fun tvPlace(): Long? {
        val w = lastWhere ?: return null
        val p = player() ?: return null
        if (w.songId != p.currentMediaItem?.mediaId || SystemClock.elapsedRealtime() - lastWhereAt > 3_000) return null
        return w.positionMs + if (TvSync.moves(w)) SystemClock.elapsedRealtime() - lastWhereAt else 0
    }

    // ------------------------------------------------------------ The phone's player changing

    fun onMediaItemTransition(reason: Int) {
        val p = player() ?: return
        // Same song swapped in place (e.g. cover fill or video → audio): update queue metadata if needed, don't seek the TV.
        if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && p.currentMediaItem?.mediaId == sentSong) {
            sendSoon()
            return
        }
        // Another song (or the same one again): no longer held, at its own speed.
        if (holding) { holding = false; if (p.playbackParameters.speed != 1f) p.setPlaybackSpeed(1f) }
        holdJob?.cancel()
        letGo = null
        lastCommandAt = SystemClock.elapsedRealtime()
        val natural = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
        // The lyrics (I250): a song played into goes on with the TV when it's said it's there already; otherwise (still
        // finishing the last one, or loading this one, or a song picked here) they wait for the TV's word that it plays it.
        val now = SystemClock.elapsedRealtime()
        val heard = if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) tvPlace() else null
        val w = lastWhere
        val from = if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) 0 else p.currentPosition
        if (heard != null && w != null) clock.set(p.currentMediaItem?.mediaId, heard, TvSync.moves(w), now)
        else clock.set(p.currentMediaItem?.mediaId, from, moving = false, now = now)
        clockChanged()
        // A song picked here starts where the phone starts it (a queue resumed mid-song); one played into, from the top.
        sendSoon(if (!natural && p.currentPosition > 1_500) p.currentPosition else if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) 0 else -1)
    }

    fun onPlayWhenReadyChanged() {
        lastCommandAt = SystemClock.elapsedRealtime()
        player()?.let { clock.setMoving(it.playWhenReady, lastCommandAt) }
        clockChanged()
        sendSoon()
        checkHold()
    }

    fun onSeek(sameSong: Boolean, positionMs: Long) {
        if (!sameSong) return
        // A seek in a song held at its end (on the TV or here): let go, and held again if it gets there.
        if (holding) letGoHold(moveOn = false)
        val target = followTarget
        followTarget = null
        // The phone going to where the TV is: nothing to send back.
        if (target != null && kotlin.math.abs(positionMs - target) < 400) { checkHold(); return }
        letGo = null
        lastSeekAt = SystemClock.elapsedRealtime()
        // The lyrics wait there for the TV to get there too (I250).
        clock.set(player()?.currentMediaItem?.mediaId, positionMs, moving = false, now = lastSeekAt)
        clockChanged()
        send(seekTo = positionMs)
        checkHold()
    }

    // ------------------------------------------------------------ A longer video on the TV (1.8.9.5 C4, I171)

    /**
     * The TV plays a song as its music video, often longer than the song (an intro, an outro): the phone's muted player,
     * which leads what plays, would reach its end first and move the TV on with the video still going (Ege: videos
     * skipped at 3:28). So the TV's own end decides: the phone's player is held just before its end ([TvSync.holdAt])
     * till the TV has moved on by itself ([TvSync.tvDone]), then runs out into the next song as ever.
     */
    private fun checkHold() {
        if (closed || holding) return
        holdJob?.cancel()
        holdJob = null
        val p = player() ?: return
        val id = p.currentMediaItem?.mediaId ?: return
        val w = lastWhere?.takeIf { SystemClock.elapsedRealtime() - lastWhereAt <= TvSync.HOLD_STALE_MS }
        if (local || id == letGo || !p.playWhenReady || !TvSync.longerOnTv(id, p.duration, w)) return
        // At 1x while casting: the wait in the song is the wait.
        val wait = TvSync.holdAt(p.duration) - p.currentPosition
        if (wait > 0) { holdJob = scope.launch { delay(wait); checkHold() }; return }
        holding = true
        p.setPlaybackSpeed(TvSync.HOLD_SPEED)
        Log.i(TAG, "${renderer.name}: its video runs ${w!!.durationMs - p.duration} ms past the song: the phone waits for it")
        // The TV gone quiet meanwhile: not waited for any more.
        // Held no longer than the TV's extra time and a margin: a TV that stops a little short of its video's end (and
        // keeps reporting) doesn't hold the phone for good (second read).
        // Only the time the TV's video plays counts: a pause (here or on the TV) doesn't use it up, or a long pause would
        // send the phone to its song's end the moment Play is pressed, skipping the rest of the video.
        val maxHold = TvSync.maxHoldMs(w!!.durationMs, p.duration)
        var heldMs = 0L
        var tickAt = SystemClock.elapsedRealtime()
        holdJob = scope.launch {
            while (isActive && holding) {
                delay(1_000)
                val now = SystemClock.elapsedRealtime()
                val dt = now - tickAt
                tickAt = now
                if (now - lastWhereAt > TvSync.HOLD_STALE_MS) { letGoHold(moveOn = false); continue }
                if (player()?.playWhenReady == true && lastWhere?.let { TvSync.moves(it) } == true) heldMs += dt
                if (heldMs > maxHold) letGoHold(moveOn = true)
            }
        }
    }

    /** No longer held: at its own speed again; [moveOn] (the TV is done with the song) to just before its end, to run out. */
    private fun letGoHold(moveOn: Boolean) {
        if (!holding) return
        holding = false
        holdJob?.cancel()
        holdJob = null
        val p = player() ?: return
        if (p.playbackParameters.speed != 1f) p.setPlaybackSpeed(1f)
        if (!moveOn) return
        letGo = p.currentMediaItem?.mediaId
        val at = p.duration - TvSync.RUN_OUT_MS
        if (p.duration > 0 && p.currentPosition < at) { followTarget = at; p.seekTo(at) }
        Log.i(TAG, "${renderer.name}: its video is done: the phone moves on")
    }

    /** The queue, shuffle or repeat changed: what plays next is sent. */
    fun onQueueChanged() = sendSoon()

    private fun sendSoon(seekTo: Long = -1) {
        soon?.cancel()
        // A seek or a song going at once; the rest gathered (a queue edit is often several changes in a row).
        if (seekTo >= 0) { send(seekTo); return }
        soon = scope.launch { delay(100); send() }
    }

    private fun send(seekTo: Long = -1) {
        if (closed) return
        val p = player() ?: return
        val b = build(p, ++seq, seekTo, c.queue.source.value.title, actsTaken)
        sent = b.indices
        sentIds = b.state.songs.map { it.id }
        val song = sentIds.getOrNull(b.state.index)
        if (seekTo >= 0 || song != sentSong) syncSeq = seq
        sentSong = song
        if (local != (b.state.index < 0)) { local = b.state.index < 0; changed() }
        post(HMsg.FollowNow(b.state))
    }

    private fun post(m: HMsg) {
        if (closed && m !is HMsg.FollowEnd) return
        runCatching { out.execute { link.send(m) } }
    }

    // ------------------------------------------------------------ What the TV says

    /** What the TV said (main thread; the tests say it here directly). */
    internal fun onMessage(m: HMsg) {
        if (closed) return
        when (m) {
            is HMsg.Where -> onWhere(m.at)
            is HMsg.Act -> onAct(m.act)
            is HMsg.FollowEnd -> lost(tr(R.string.lost_the_connection_to, renderer.name))
            else -> Unit
        }
    }

    private fun onWhere(w: TvWhere) {
        val now = SystemClock.elapsedRealtime()
        lastWhere = w
        lastWhereAt = now
        // Its volume, unless it's just been set here (a report sent before then would undo it while it's dragged).
        if (volume != w.volume && TvSync.takesVolume(now, volumeSetAt)) { volume = w.volume; changed() }
        val p = player() ?: return
        val id = p.currentMediaItem?.mediaId
        // The lyrics go by what the TV says (I250), once it has the phone's last seek or song, and its play or pause (a
        // report sent before the TV had that would start or stop them again for a moment).
        val playedHere = now - lastCommandAt < 1_500 && w.playing != p.playWhenReady
        if (!local && w.songId == id && w.seq >= syncSeq && !playedHere) { clock.report(id, w.positionMs, TvSync.moves(w), now); clockChanged() }
        val longer = TvSync.longerOnTv(id, p.duration, w)
        // A report from before the phone's last seek or pick says nothing about the TV being done (second read).
        if (holding && w.seq >= syncSeq) {
            when {
                TvSync.tvDone(id, p.currentPosition, w) -> letGoHold(moveOn = true)
                // Still in its video: the phone waits at its end, not following the TV past it.
                longer -> return
                // The TV went back to the song itself (its video turned off): followed as ever.
                else -> letGoHold(moveOn = false)
            }
        }
        checkHold()
        if (local || w.songId != id || w.seq < syncSeq) return
        if (!p.playWhenReady || p.playbackState != Player.STATE_READY) return
        if (now - lastSeekAt < 2_500 || now - lastFollowAt < 3_000 || now - lastCommandAt < 1_500) return
        // Never past where the phone waits for a longer video: past its own end, the phone would move the TV on.
        val cap = if (longer && id != letGo) TvSync.holdAt(p.duration) else Long.MAX_VALUE
        val target = TvSync.follow(p.currentPosition, w, 0, cap) ?: return
        lastFollowAt = now
        followTarget = target
        p.seekTo(target)
    }

    private fun onAct(a: TvAct) {
        // Taken in (whatever comes of it), and said back at once: the TV doesn't take states from before it.
        actsTaken = maxOf(actsTaken, a.n)
        sendSoon()
        val p = player() ?: return
        lastCommandAt = SystemClock.elapsedRealtime()
        when (a.kind) {
            TvAct.PLAY -> if (!p.playWhenReady) c.player.setPlaying(true)
            TvAct.PAUSE -> if (p.playWhenReady) c.player.setPlaying(false)
            TvAct.SEEK -> {
                // Into a longer video's outro: the phone goes no further than where it waits for it (I171).
                val id = p.currentMediaItem?.mediaId
                val cap = if (id != letGo && TvSync.longerOnTv(id, p.duration, lastWhere)) TvSync.holdAt(p.duration) else Long.MAX_VALUE
                val to = minOf(a.positionMs.coerceAtLeast(0), cap)
                followTarget = to
                // The lyrics there at once, waiting for the TV's word that it plays on (I250).
                clock.set(id, a.positionMs.coerceAtLeast(0), moving = false, now = lastCommandAt)
                clockChanged()
                p.seekTo(to)
            }
            TvAct.PICK -> TvSync.pickIndex(a, sent, sentIds, { i -> p.getMediaItemAt(i).mediaId }, p.mediaItemCount, p.currentMediaItemIndex)
                ?.takeIf { it != p.currentMediaItemIndex }?.let { p.seekToDefaultPosition(it) }
            TvAct.REPLACE -> {
                val songs = a.songs.take(TvSync.MAX_SONGS).mapNotNull(TvSync::goes)
                val at = songs.indexOfFirst { it.id == a.songId }.takeIf { it >= 0 } ?: a.index.coerceIn(0, (songs.size - 1).coerceAtLeast(0))
                if (songs.isEmpty()) return
                c.player.playQueue(songs, at, QueueSource(QueueKind.OTHER, tr(R.string.from, renderer.name)))
                if (a.positionMs > 1_500) c.player.afterPending { followTarget = a.positionMs; c.player.seekTo(a.positionMs) }
            }
        }
        Log.i(TAG, "${renderer.name}: ${a.kind}")
    }

    /** A [FollowState] and the phone's queue indices its songs are. */
    class Built(val state: FollowState, val indices: List<Int>)

    companion object {
        private const val TAG = "PrismTvCast"
        private const val KEEPALIVE_MS = 3_000L

        /**
         * What's playing on [p] as the TV is sent it ([TvSync.window]): only what can play there (YouTube songs); a
         * song playing that can't is index -1.
         */
        fun build(p: Player, seq: Long, seekTo: Long, title: String = "", acts: Long = 0): Built {
            val shuffle = p.shuffleModeEnabled
            // Repeat one plays the same song again: the window is the queue's order, the TV repeating it itself.
            val repeat = if (p.repeatMode == Player.REPEAT_MODE_ONE) Player.REPEAT_MODE_OFF else p.repeatMode
            val tl = p.currentTimeline
            val cur = p.currentMediaItemIndex
            val (window, _) = if (tl.isEmpty || cur == C.INDEX_UNSET) emptyList<Int>() to 0 else TvSync.window(
                cur,
                previous = { i -> tl.getPreviousWindowIndex(i, repeat, shuffle).takeIf { it != C.INDEX_UNSET } },
                next = { i -> tl.getNextWindowIndex(i, repeat, shuffle).takeIf { it != C.INDEX_UNSET } },
            )
            val kept = window.mapNotNull { i -> p.getMediaItemAt(i).toSong()?.let(TvSync::goes)?.let { i to it } }
            val index = kept.indexOfFirst { it.first == cur }
            return Built(
                FollowState(
                    songs = kept.map { it.second }, index = index, playing = p.playWhenReady, seekTo = seekTo, seq = seq,
                    repeatOne = p.repeatMode == Player.REPEAT_MODE_ONE, title = title, acts = acts,
                ),
                kept.map { it.first },
            )
        }
    }
}
