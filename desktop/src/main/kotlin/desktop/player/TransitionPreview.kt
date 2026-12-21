package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.data.prefs.CrossfadeCurve
import com.prism.music.playback.Transition
import com.prism.music.playback.TransitionSound
import com.prism.music.playback.Transitions
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.Closeable

/**
 * Mix it yourself's Listen (milestone 5, B21; the phone's MixPreview and PreviewPlan): the transition as it will play,
 * on its own engine and two decks (never the queue's), with the very volumes and effects the player plays a saved
 * transition with ([MixPlanner.saved]): the first song from [LEAD_MS] before the overlap, the second from where it comes
 * in, until [AFTER_MS] past the overlap. Then it stops by itself. The queue's song is the caller's to pause and bring back.
 */
class TransitionPreview(
    private val opener: TrackOpener,
    /** The sound output for each Listen (the computer's; a silent one in tests). */
    private val output: () -> AudioOutput,
    /** The player's own volume, for the preview's (never the computer's). */
    private val volume: () -> Float,
    /** Each Listen's engine as it's made (tests listen to it). */
    private val onEngine: (AudioEngine) -> Unit = {},
) : Closeable {
    enum class Phase { IDLE, LOADING, PLAYING }

    private val _phase = MutableStateFlow(Phase.IDLE)
    val phase: StateFlow<Phase> = _phase

    @Volatile private var engine: AudioEngine? = null
    @Volatile private var run = 0L

    /**
     * Plays [t] from [from] into [to] (songs [fromMs] and [toMs] long; [beatMs] the first song's beat, 0 for none clear;
     * [curve] the listener's crossfade curve). [onFailed] if a song can't be opened.
     */
    fun play(from: Song, to: Song, t: Transition, fromMs: Long, toMs: Long?, beatMs: Double, curve: CrossfadeCurve, onFailed: () -> Unit = {}) {
        stop()
        val my = ++run
        _phase.value = Phase.LOADING
        Thread({
            val plan = MixPlanner.saved(t, fromMs, toMs, beatMs)
            val startAt = (plan.startMs - LEAD_MS).coerceAtLeast(0)
            val untilUs = (plan.inMs + plan.lengthMs + AFTER_MS) * 1000.0
            val e = AudioEngine(output()).apply { this.volume = this@TransitionPreview.volume() }
            runCatching { onEngine(e) }
            try {
                val a = opener.open(from, startAt, 1)
                // The second song ends right at the stop point, so Listen stops on that frame, not when the clock is next read.
                val b = runCatching { opener.open(to, plan.inMs, 2) }.getOrElse { a.close(); throw it }.let { t2 ->
                    Track(t2.key, EndAt(t2.decoder, (untilUs * t2.decoder.sampleRate / 1_000_000).toLong()), t2.format) { t2.close() }
                }
                if (my != run) { a.close(); b.close(); e.close(); return@Thread }
                engine = e
                e.flush(1, startAt * 1000.0)
                e.decks[0].load(a)
                e.decks[1].load(b)
                plan.fx?.let { (out, inn) -> e.deckFx[0].arm(out); e.deckFx[1].arm(inn) }
                e.armBlend(BlendPlan(1, 2, plan.startMs * 1000.0, (plan.lengthMs * e.rate / 1000).coerceAtLeast(1),
                    BlendLaws.style(plan.style ?: t.style, plan.pivot, curve)))
                e.play()
                _phase.value = Phase.PLAYING
                // Until the second song reaches its end point (or everything has played), then it stops by itself.
                while (my == run) {
                    val p = e.position()
                    if (p != null && p.first == 2L && p.second >= untilUs) break
                    if (e.allPlayed()) break
                    Thread.sleep(20)
                }
            } catch (_: InterruptedException) {
            } catch (ex: Exception) {
                if (my == run) runCatching { onFailed() }
            } finally {
                e.close()
                if (engine === e) engine = null
                if (my == run) _phase.value = Phase.IDLE
            }
        }, "prism-transition-preview").apply { isDaemon = true; start() }
    }

    /** Stops a Listen under way (nothing to do otherwise). */
    fun stop() {
        run++
        engine?.let { runCatching { it.pause() } }
        _phase.value = Phase.IDLE
    }

    override fun close() = stop()

    /** [d] cut off at content frame [end]; closing is left to the track it came in. */
    private class EndAt(private val d: Decoder, private val end: Long) : Decoder by d {
        override fun read(): PcmChunk? {
            val c = d.read() ?: return null
            if (c.startFrame >= end) return null
            if (c.startFrame + c.frames <= end) return c
            val n = (end - c.startFrame).toInt()
            return PcmChunk(c.data.copyOf(n * 2), n, c.startFrame)
        }
        override fun close() {}
    }

    companion object {
        const val LEAD_MS = 6_000L
        const val AFTER_MS = 6_000L

        /** How the volumes go across [t]'s overlap (incoming, outgoing) at [p]: for the editor's drawing. */
        fun gains(t: Transition, p: Float, pivot: Float, curve: CrossfadeCurve) = TransitionSound.gains(t.style, p, pivot, curve)

        /** [t] fitted to songs this long (the editor shows when it had to be shorter). */
        fun fit(t: Transition, fromMs: Long, toMs: Long?) = Transitions.fit(t, fromMs, toMs)
    }
}
