package desktop.foryou

import com.prism.music.data.foryou.RadioTopUp
import com.prism.music.data.model.Song
import desktop.player.PlayerController
import desktop.player.PlayerState
import desktop.player.RepeatMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch

/**
 * Radio when the queue ends (the phone's PlaybackService.maybeAutoplay), from outside the player: it watches the
 * player's state and, when the queue is down to its last few songs in play order (three, as on the phone; Shuffle
 * counts the shuffled order, [PlayerState.songsLeft]), asks for more and adds them with [PlayerController.addToQueue].
 * Not with Repeat on (the queue comes round again), not after a podcast episode, and only with Autoplay on, except for a
 * song's radio ([startSongRadio]), which keeps going whatever Autoplay says, as on the phone. One look per queue: while
 * it looks, and after a look that found nothing, the same queue isn't asked about again; a queue replaced meanwhile
 * doesn't get the songs. A queue stays the radio's while most of the radio's songs are still in it, so the listener
 * taking songs out, moving them or adding a song next doesn't end it; playing something else does.
 */
class QueueEndRadio(
    private val player: PlayerController,
    /** The phone's radio rules ([RadioFeeder.more]); null or empty: nothing to add. */
    private val more: suspend (queue: List<Song>, seed: String, continuation: String?, songRadio: Boolean) -> RadioTopUp.Answer?,
    private val clock: () -> Long = System::currentTimeMillis,
    /** The phone's Autoplay setting (on by default there). */
    private val autoplay: () -> Boolean = { true },
) {
    /**
     * The radio a queue carries on with: the songs it put there ([songs]), the song it follows and where YouTube's list
     * is. A song's radio just started is [pendingSince] until the player shows its queue (the player starts it a moment
     * later, and the states in between still show the last queue).
     */
    private class Run(
        val songs: Set<String>,
        val seed: String,
        val continuation: String?,
        val songRadio: Boolean,
        var pendingSince: Long? = null,
    )

    private var run: Run? = null
    private var job: Job? = null
    /** The queue a look was made for (in progress, or found nothing). */
    private var triedFor: List<String>? = null

    /** Follows the player in [scope] until the scope ends. */
    fun watch(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) { player.state.collect { onState(it, this) } }

    /** [songs] start as a song's radio (the first is the song): when they near their end, the radio carries on. */
    @Synchronized
    fun startSongRadio(songs: List<Song>, continuation: String?) {
        if (songs.isEmpty()) return
        job?.cancel()
        job = null
        triedFor = null
        run = Run(songs.mapTo(LinkedHashSet()) { it.id }, songs.first().id, continuation, songRadio = true, pendingSince = clock())
        player.playList(songs, 0, desktop.player.QueueSource(desktop.player.QueueSource.Kind.RADIO, songs.first().id))
    }

    /** One state of the player; a look for more starts in [scope] when it's due. */
    @Synchronized
    fun onState(s: PlayerState, scope: CoroutineScope) {
        val queue = s.queue
        val ids = queue.map { it.id }
        val r = run
        if (r?.pendingSince != null) {
            if (isRadios(ids, r.songs)) r.pendingSince = null
            // Not there yet: the last queue's states don't end it (nor are they looked at). One that never came is let go.
            else if (clock() - r.pendingSince!! < PENDING_MS) return
        }
        if (queue.isEmpty() || s.index < 0) return
        // A queue that isn't the radio's any more (another played instead) starts afresh.
        val current = run?.takeIf { it.pendingSince == null && isRadios(ids, it.songs) }
        if (current == null) run = null
        val songRadio = current?.songRadio == true
        if (!autoplay() && !songRadio) return
        if (s.current?.isEpisode == true) return
        if (!songRadio && s.repeat != RepeatMode.OFF) return
        if (s.songsLeft > LEFT) return
        if (job?.isActive == true || triedFor == ids) return
        triedFor = ids
        val seed = current?.seed ?: queue.last().id.takeIf { it.isNotBlank() } ?: return
        val asked = ids.toSet()
        job = scope.launch(Dispatchers.Default) {
            val me = coroutineContext[Job]
            val answer = try {
                more(queue, seed, current?.continuation, songRadio)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                System.err.println("radio: couldn't add more: $e")
                null
            }
            synchronized(this@QueueEndRadio) {
                // A newer look (or a song's radio started) took over, or this one was stopped.
                if (job !== me || !isActive) return@launch
                // Replaced, or Autoplay switched off, while it looked.
                if (!isRadios(player.state.value.queue.map { it.id }, asked)) return@launch
                if (!autoplay() && !songRadio) return@launch
                if (answer == null || answer.add.isEmpty()) return@launch
                run = Run((current?.songs ?: asked) + answer.add.map { it.id }, answer.seed, answer.continuation, songRadio)
                player.addAutoplay(answer.add)
            }
        }
    }

    /** Whether the queue [ids] is still the one of [songs]: at least half of them are in it. */
    private fun isRadios(ids: List<String>, songs: Set<String>): Boolean {
        if (songs.isEmpty() || ids.isEmpty()) return false
        val present = ids.toSet().count { it in songs }
        return present * 2 >= songs.size
    }

    companion object {
        /** Songs left in the queue (the playing one included) when more are looked for: the phone's. */
        const val LEFT = 3
        /** How long a song's radio waits for the player to show its queue before it's let go. */
        const val PENDING_MS = 10_000L
    }
}
