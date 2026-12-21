package com.prism.music.playback

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.StreamKey
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Limits how many [MediaPeriod]s ExoPlayer may prepare at once while the phone's own sound is off (casting, I84).
 *
 * With `TRACK_TYPE_AUDIO` disabled, Media3 treats every prepared period as fully buffered immediately
 * (`MediaPeriodHolder.isFullyBuffered()`), so `MediaPeriodQueue.shouldLoadNextMediaPeriod()` runs through the entire
 * queue up to 100 songs after every seek or skip — resolving streams and reading each song's header for nothing.
 *
 * When [isGated] is true, at most [maxActive] (2: current and next in play order) periods may create and prepare
 * their underlying [MediaPeriod] at a time. Any further period holds back `prepare()` without creating a child period
 * or opening its data source until an active period is released (advancing to the next song, skipping, seeking, or
 * queue edits) or [setGated] turns the gate back off (local playback restored).
 */
@OptIn(UnstableApi::class)
class PrepareGate(private val maxActive: Int = 2) {
    private val lock = Any()
    private var gated = false
    private val active = LinkedHashSet<GatedMediaPeriod>()
    private val held = ArrayDeque<GatedMediaPeriod>()
    private val drainScheduled = HashSet<Looper>()

    /** Whether new periods beyond [maxActive] are held back from preparing. Thread-safe. */
    val isGated: Boolean get() = synchronized(lock) { gated }

    /** Number of currently preparing/prepared periods tracked by this gate (for diagnostics and tests). */
    internal val activeCount: Int get() = synchronized(lock) { active.size }

    /** Number of periods currently held back by this gate (for diagnostics and tests). */
    internal val heldCount: Int get() = synchronized(lock) { held.size }

    fun setGated(on: Boolean) {
        val handlers: List<Handler>
        synchronized(lock) {
            if (gated == on) return
            gated = on
            if (on || held.isEmpty()) return
            handlers = held.mapNotNull { it.playbackHandler }.distinctBy { it.looper }
        }
        handlers.forEach { scheduleDrain(it) }
    }

    /** Wraps [source] so its periods pass through this gate. */
    fun wrap(source: MediaSource): MediaSource = GatedMediaSource(source, this)

    internal fun requestPrepare(period: GatedMediaPeriod): Boolean = synchronized(lock) {
        if (period.isReleased) return false
        if (!gated || active.size < maxActive) {
            active.add(period)
            true
        } else {
            if (period !in held) held.addLast(period)
            false
        }
    }

    internal fun onReleased(period: GatedMediaPeriod) {
        val handlers: List<Handler>
        synchronized(lock) {
            val wasActive = active.remove(period)
            held.remove(period)
            handlers = if (wasActive && held.isNotEmpty() && (!gated || active.size < maxActive)) {
                held.mapNotNull { it.playbackHandler }.distinctBy { it.looper }
            } else emptyList()
        }
        // Post rather than admitting synchronously: MediaPeriodQueue.removeAfter() releases P1 then P2 in one pass,
        // so deferring prevents P2 from starting prepare a microsecond before it is itself released.
        handlers.forEach { scheduleDrain(it) }
    }

    private fun scheduleDrain(handler: Handler) {
        val post = synchronized(lock) { drainScheduled.add(handler.looper) }
        if (post) handler.post { drainOnPlaybackThread(handler.looper) }
    }

    private fun drainOnPlaybackThread(looper: Looper) {
        val toStart = ArrayList<GatedMediaPeriod>()
        synchronized(lock) {
            drainScheduled.remove(looper)
            val it = held.iterator()
            while (it.hasNext() && (!gated || active.size < maxActive)) {
                val p = it.next()
                if (p.isReleased) {
                    it.remove()
                } else if (p.playbackHandler?.looper === looper) {
                    it.remove()
                    active.add(p)
                    toStart.add(p)
                }
            }
        }
        for (p in toStart) p.admitPrepare()
    }
}

@OptIn(UnstableApi::class)
private class GatedMediaSource(
    inner: MediaSource,
    private val gate: PrepareGate,
) : WrappingMediaSource(inner) {
    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long,
    ): MediaPeriod = GatedMediaPeriod(mediaSource, id, allocator, startPositionUs, gate)

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        (mediaPeriod as GatedMediaPeriod).release()
    }
}

@OptIn(UnstableApi::class)
internal class GatedMediaPeriod(
    private val mediaSource: MediaSource,
    private val id: MediaSource.MediaPeriodId,
    private val allocator: Allocator,
    private val startPositionUs: Long,
    private val gate: PrepareGate,
) : MediaPeriod, MediaPeriod.Callback {
    private var inner: MediaPeriod? = null
    private var callback: MediaPeriod.Callback? = null
    private var preparePositionUs: Long = startPositionUs
    private var usesStreamPrerollFlags = false
    private var pendingEndPositionUs: Long? = null

    @Volatile var isReleased = false
        private set

    @Volatile var playbackHandler: Handler? = null
        private set

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        if (isReleased) return
        this.callback = callback
        this.preparePositionUs = positionUs
        this.playbackHandler = Looper.myLooper()?.let { Handler(it) }
        if (gate.requestPrepare(this)) {
            admitPrepare()
        }
    }

    internal fun admitPrepare() {
        if (isReleased || inner != null) return
        val p = mediaSource.createPeriod(id, allocator, startPositionUs)
        if (usesStreamPrerollFlags) p.setUsesStreamPrerollFlags()
        pendingEndPositionUs?.let { p.setEndPositionUs(it) }
        inner = p
        p.prepare(this, preparePositionUs)
    }

    internal fun release() {
        if (isReleased) return
        isReleased = true
        val p = inner
        inner = null
        callback = null
        if (p != null) mediaSource.releasePeriod(p)
        gate.onReleased(this)
    }

    override fun onPrepared(mediaPeriod: MediaPeriod) {
        if (isReleased || mediaPeriod !== inner) return
        callback?.onPrepared(this)
    }

    override fun onContinueLoadingRequested(source: MediaPeriod) {
        if (isReleased || source !== inner) return
        callback?.onContinueLoadingRequested(this)
    }

    override fun maybeThrowPrepareError() {
        inner?.maybeThrowPrepareError()
    }

    override fun getTrackGroups(): TrackGroupArray = inner?.trackGroups ?: TrackGroupArray.EMPTY

    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> =
        inner?.getStreamKeys(trackSelections) ?: emptyList()

    override fun selectTracks(
        selections: Array<ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long,
    ): Long = inner?.selectTracks(selections, mayRetainStreamFlags, streams, streamResetFlags, positionUs) ?: positionUs

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) {
        inner?.discardBuffer(positionUs, toKeyframe)
    }

    override fun readDiscontinuity(): Long = inner?.readDiscontinuity() ?: C.TIME_UNSET

    override fun setUsesStreamPrerollFlags() {
        usesStreamPrerollFlags = true
        inner?.setUsesStreamPrerollFlags()
    }

    override fun seekToUs(positionUs: Long): Long = inner?.seekToUs(positionUs) ?: positionUs

    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
        inner?.getAdjustedSeekPositionUs(positionUs, seekParameters) ?: positionUs

    override fun getBufferedPositionUs(): Long = inner?.bufferedPositionUs ?: 0L

    override fun getNextLoadPositionUs(): Long = inner?.nextLoadPositionUs ?: 0L

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean = inner?.continueLoading(loadingInfo) ?: false

    override fun isLoading(): Boolean = inner?.isLoading ?: false

    override fun reevaluateBuffer(positionUs: Long) {
        inner?.reevaluateBuffer(positionUs)
    }

    override fun setEndPositionUs(endPositionUs: Long): Long {
        pendingEndPositionUs = endPositionUs
        return inner?.setEndPositionUs(endPositionUs) ?: C.TIME_END_OF_SOURCE
    }
}
