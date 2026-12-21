package desktop.video

/**
 * Which decoded frame shows at a clock's time (pure; [VideoStream] keeps the frames, a picture's view asks it each
 * screen frame). The picture never sets the time: the player's position does (a music video) or the loop's own
 * clock (Canvas). Frames arrive in order; those whose time has passed are dropped, the newest one due shows, and a
 * clock that jumped (a seek, a song moved on, the decoder far behind) asks the decoder to seek instead of racing.
 */
object FramePicker {
    /** A jump this big (ms) is a seek, not a late frame. */
    const val SEEK_GAP_MS = 1_500L

    /** A frame this early (ms) still counts as due: the screen's own frame is about this long. */
    const val EARLY_MS = 8L

    /**
     * [drop]: frames to throw away from the head of the queue; [show]: then show the head (true) or keep the picture as
     * it is; [seekTo]: ask the decoder to start again from this time.
     */
    data class Pick(val drop: Int = 0, val show: Boolean = false, val seekTo: Long? = null)

    /**
     * [queued]: the waiting frames' times, oldest first; [clockMs]: where the picture should be; [shownMs]: the time of
     * the frame on screen (null: none yet); [seeking]: a seek is already under way (don't ask again); [ended]: the
     * video's end was reached (a clock past it holds the last frame; one that went back before it starts it again).
     */
    fun pick(queued: List<Long>, clockMs: Long, shownMs: Long?, seeking: Boolean, ended: Boolean = false): Pick {
        if (queued.isEmpty()) {
            // Nothing decoded: if the clock left the picture far behind (or before it), start the decoder over there.
            val ahead = shownMs != null && clockMs - shownMs > SEEK_GAP_MS
            val behind = shownMs != null && shownMs - clockMs > SEEK_GAP_MS
            // Past the end there is nothing to seek to: asking again would only find the end again.
            val far = behind || (ahead && !ended)
            return if (far && !seeking) Pick(seekTo = clockMs) else Pick()
        }
        val head = queued.first()
        // Everything waiting is well in the future: the clock went back (or a new song started earlier).
        if (head - clockMs > SEEK_GAP_MS) return if (seeking) Pick() else Pick(drop = queued.size, seekTo = clockMs)
        var due = -1
        for (i in queued.indices) if (queued[i] <= clockMs + EARLY_MS) due = i else break
        if (due < 0) return Pick()
        // The decoder is far behind the clock even at its newest frame: seek ahead rather than decode the gap.
        if (due == queued.lastIndex && clockMs - queued[due] > SEEK_GAP_MS && !seeking) return Pick(drop = queued.size, seekTo = clockMs)
        return Pick(drop = due, show = true)
    }
}

/**
 * A loop's own clock (Canvas): it runs only while the picture can be seen and isn't held, so a hidden window or a
 * paused song picks up the loop where it stopped. Time in ms; [now] is a monotonic clock in ns (tests give their own).
 */
class LoopClock(private val now: () -> Long = System::nanoTime) {
    private var base = 0L
    private var since: Long? = null

    val running: Boolean get() = since != null

    /** Starts (or carries on) counting. */
    fun run() { if (since == null) since = now() }

    /** Stops counting; the time stays where it is. */
    fun hold() {
        since?.let { base += (now() - it) / 1_000_000 }
        since = null
    }

    /** Back to 0 (a new loop), counting if it was. */
    fun reset() {
        base = 0
        if (since != null) since = now()
    }

    fun timeMs(): Long = base + (since?.let { (now() - it) / 1_000_000 } ?: 0)
}
