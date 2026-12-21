package com.prism.music.playback.karaoke

/**
 * 1.9.0 Karaoke: what decides whether the microphone listens. It listens only while every one of these holds; the
 * moment one doesn't, it's let go (the session checks this every 20 ms of sound, besides the screen's own checks).
 */
object KaraokeGate {
    /** Sing's lead voice at or under this is "none" (as Sing's own word for it, "Voice none"). */
    const val VOICE_OFF = 0.005f

    data class Inputs(
        /** Settings → Lyrics & Sing → "Score my singing (preview)". */
        val scoreOn: Boolean,
        /** Sing is on. */
        val singOn: Boolean,
        /** Sing's lead voice, 0..1: scored only with the voice out (the original vocals leaking in fool the tracker). */
        val voice: Float,
        /** The song is playing (the backing is what's heard). */
        val playing: Boolean,
        /** The song playing, null for none. */
        val songId: String?,
        /** Sing's score is on screen and Prism is in the foreground. */
        val visible: Boolean,
        /** RECORD_AUDIO is granted. */
        val granted: Boolean,
        /** The song has a reference that's scored for pitch. */
        val scored: Boolean,
    )

    fun listens(i: Inputs): Boolean =
        i.scoreOn && i.singOn && i.voice <= VOICE_OFF && i.playing && i.songId != null && i.visible && i.granted && i.scored
}

/** Where the song is, as last read from the player on its own thread, for the microphone's thread to run on from. */
data class PlayClock(val songId: String?, val positionMs: Long, val atNanos: Long, val playing: Boolean) {
    /** Where the song is at [nanos] (System.nanoTime). */
    fun at(nanos: Long): Double = if (playing) positionMs + (nanos - atNanos) / 1e6 else positionMs.toDouble()
}

/**
 * The microphone, 16 kHz mono. [read] blocks for up to a piece of sound and gives how many samples it put in [out]
 * (negative: the microphone failed); [nanosAt] is when the first of them was captured (System.nanoTime), as well as
 * the platform says.
 */
interface KaraokeMic : AutoCloseable {
    fun read(out: FloatArray): Int
    val nanosAt: Long
}

/**
 * One stretch of listening for one song: reads the microphone on its own thread, tracks the pitch, places each frame in
 * the song by the player's clock and adds it to [score]. It ends, and the microphone is closed, as soon as [wanted] says
 * no (checked every read, 20 ms), [stop] is called or the microphone fails. Nothing heard is kept: each 20 ms piece is
 * reduced to one pitch and dropped.
 */
class KaraokeSession(
    val songId: String,
    private val score: KaraokeScore,
    private val openMic: () -> KaraokeMic?,
    private val clock: () -> PlayClock,
    private val wanted: () -> Boolean,
    /** About ten times a second, on the session's thread: the score so far and the last frame heard. */
    private val onUpdate: (score: Double, index: Int, sung: Float) -> Unit = { _, _, _ -> },
    /** The microphone couldn't be opened, or failed. */
    private val onMicFailed: () -> Unit = {},
    private val priority: (() -> Unit)? = null,
) {
    @Volatile private var stopped = false
    @Volatile var running = false
        private set
    private var thread: Thread? = null

    fun start() {
        if (thread != null) return
        running = true
        thread = Thread({ priority?.invoke(); run() }, "PrismKaraoke").apply { isDaemon = true; start() }
    }

    /** Stops listening and waits (briefly) until the microphone is closed. */
    fun stop() {
        stopped = true
        val t = thread ?: return
        if (t !== Thread.currentThread()) t.join(1_000)
    }

    private fun run() {
        val mic = try { openMic() } catch (_: Throwable) { null }
        if (mic == null) { running = false; onMicFailed(); return }
        try {
            mic.use { listen(it) }
        } finally {
            running = false
        }
    }

    private fun listen(mic: KaraokeMic) {
        val pitch = KaraokePitch()
        val piece = FloatArray(KaraokePitch.HOP)
        var sample = 0L
        // The song position at a mic sample, smoothed (the player's position is read every 100 ms and wobbles).
        var offsetMs = Double.NaN
        var frames = 0
        var lastIndex = -1
        var lastSung = Float.NaN
        while (!stopped && wanted()) {
            val n = mic.read(piece)
            if (n < 0) { onMicFailed(); return }
            if (n == 0) continue
            val base = sample
            val baseNanos = mic.nanosAt
            for (k in 0 until n) {
                if (!pitch.push(piece[k])) continue
                val hz = pitch.analyse()
                // The frame's centre: LEN/2 samples after its start, which is the newest sample less LEN - 1.
                val centre = base + k - (KaraokePitch.LEN - 1) + KaraokePitch.LEN / 2
                val micMs = centre / 16.0
                val c = clock()
                if (c.songId != songId || !c.playing) continue
                val raw = c.at(baseNanos + ((centre - base) * 1_000_000_000L) / KaraokePitch.RATE)
                if (offsetMs.isNaN() || kotlin.math.abs(raw - (micMs + offsetMs)) > SEEK_MS) offsetMs = raw - micMs
                else offsetMs += 0.05 * (raw - (micMs + offsetMs))
                val songMs = micMs + offsetMs
                val index = kotlin.math.round((songMs * 16 - KaraokePitch.LEN / 2.0) / KaraokePitch.HOP).toInt()
                if (index == lastIndex) continue
                lastSung = KaraokePitch.midi(hz)
                score.add(index, lastSung)
                lastIndex = index
                if (++frames % 5 == 0) onUpdate(score.score(), index, lastSung)
            }
            sample += n
        }
    }

    companion object {
        /** A jump in the song bigger than this is a seek: the clock's taken as it is, not smoothed. */
        const val SEEK_MS = 300.0
    }
}

/**
 * 1.9.0 Karaoke: the switch "Score my singing" and the microphone permission. Turned on with the permission there, it's
 * on; without it, Android is asked first, and only a yes turns it on (a no leaves it off and says why plainly). Turned
 * off, it's off at once (and the microphone with it).
 */
object KaraokeSwitch {
    enum class Step { ON, OFF, ASK, REFUSED }

    fun toggle(want: Boolean, granted: Boolean): Step = when {
        !want -> Step.OFF
        granted -> Step.ON
        else -> Step.ASK
    }

    fun answered(granted: Boolean): Step = if (granted) Step.ON else Step.REFUSED
}
