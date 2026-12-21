package desktop.ui.debug

import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.player.PlayerController
import desktop.player.PlayerState
import desktop.player.RepeatMode
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Silent in-memory [PlayerController] used while the real audio engine is being wired in, and in UI tests.
 * Makes no sound and never blocks.
 */
class FakePlayer(initialState: PlayerState = PlayerState()) : PlayerController {
    private val _state = MutableStateFlow(initialState.counted())
    override val state: StateFlow<PlayerState> = _state.asStateFlow()

    val playQueueCalls = mutableListOf<Pair<List<Song>, Int>>()
    /** Silenced for casting ([setCastSilent]). */
    @Volatile var castSilent = false
        private set

    override fun setCastSilent(on: Boolean) { castSilent = on }

    override fun playQueue(songs: List<Song>, startIndex: Int, startMs: Long) {
        playQueueCalls += songs to startIndex
        if (songs.isEmpty()) {
            edit { it.copy(queue = emptyList(), index = -1, playing = false, positionMs = 0, durationMs = 0) }
            return
        }
        val idx = startIndex.coerceIn(0, songs.lastIndex)
        val song = songs[idx]
        val duration = (song.durationSec.takeIf { it > 0 } ?: 221) * 1000L
        edit {
            it.copy(
                queue = songs.toList(),
                index = idx,
                playing = true,
                buffering = false,
                positionMs = startMs.coerceIn(0L, duration),
                durationMs = duration,
                error = null,
            )
        }
    }

    override fun playNext(songs: List<Song>) {
        if (songs.isEmpty()) return
        edit { s ->
            if (s.queue.isEmpty() || s.index < 0) {
                val first = songs.first()
                s.copy(
                    queue = songs.toList(),
                    index = 0,
                    durationMs = (first.durationSec.takeIf { it > 0 } ?: 221) * 1000L,
                )
            } else {
                val insertAt = (s.index + 1).coerceAtMost(s.queue.size)
                val updated = s.queue.toMutableList().apply { addAll(insertAt, songs) }
                s.copy(queue = updated)
            }
        }
    }

    override fun addToQueue(songs: List<Song>) {
        if (songs.isEmpty()) return
        edit { s ->
            val updated = s.queue + songs
            if (s.index < 0 && updated.isNotEmpty()) {
                val first = updated.first()
                s.copy(
                    queue = updated,
                    index = 0,
                    durationMs = (first.durationSec.takeIf { it > 0 } ?: 221) * 1000L,
                )
            } else {
                s.copy(queue = updated)
            }
        }
    }

    override fun removeAt(index: Int) {
        edit { s ->
            if (index !in s.queue.indices) return@edit s
            val updated = s.queue.toMutableList().apply { removeAt(index) }
            if (updated.isEmpty()) {
                return@edit s.copy(queue = emptyList(), index = -1, playing = false, positionMs = 0, durationMs = 0)
            }
            val newIndex = when {
                index < s.index -> s.index - 1
                index == s.index -> index.coerceAtMost(updated.lastIndex)
                else -> s.index
            }
            val current = updated.getOrNull(newIndex)
            val duration = if (index == s.index && current != null) {
                (current.durationSec.takeIf { it > 0 } ?: 221) * 1000L
            } else s.durationMs
            val pos = if (index == s.index) 0L else s.positionMs
            s.copy(queue = updated, index = newIndex, durationMs = duration, positionMs = pos)
        }
    }

    override fun move(from: Int, to: Int) {
        edit { s ->
            if (from !in s.queue.indices || to !in s.queue.indices || from == to) return@edit s
            val updated = s.queue.toMutableList()
            val moved = updated.removeAt(from)
            updated.add(to, moved)
            val newIndex = when {
                s.index == from -> to
                from < s.index && to >= s.index -> s.index - 1
                from > s.index && to <= s.index -> s.index + 1
                else -> s.index
            }
            s.copy(queue = updated, index = newIndex)
        }
    }

    override fun skipTo(index: Int) {
        edit { s ->
            if (index !in s.queue.indices) return@edit s
            val song = s.queue[index]
            s.copy(
                index = index,
                playing = true,
                positionMs = 0,
                durationMs = (song.durationSec.takeIf { it > 0 } ?: 221) * 1000L,
                error = null,
            )
        }
    }

    override fun play() {
        edit { s ->
            if (s.queue.isEmpty()) s else s.copy(playing = true)
        }
    }

    override fun pause() {
        edit { it.copy(playing = false) }
    }

    override fun next() {
        edit { s ->
            if (s.queue.isEmpty()) return@edit s
            val nextIdx = when {
                s.repeat == RepeatMode.ONE -> s.index.coerceAtLeast(0)
                s.index + 1 < s.queue.size -> s.index + 1
                s.repeat == RepeatMode.ALL -> 0
                else -> return@edit s.copy(playing = false)
            }
            val song = s.queue[nextIdx]
            s.copy(
                index = nextIdx,
                playing = true,
                positionMs = 0,
                durationMs = (song.durationSec.takeIf { it > 0 } ?: 221) * 1000L,
            )
        }
    }

    override fun previous() {
        edit { s ->
            if (s.queue.isEmpty()) return@edit s
            if (s.positionMs > 3_000L) {
                return@edit s.copy(positionMs = 0)
            }
            val prevIdx = when {
                s.index > 0 -> s.index - 1
                s.repeat == RepeatMode.ALL -> s.queue.lastIndex
                else -> 0
            }
            val song = s.queue[prevIdx]
            s.copy(
                index = prevIdx,
                positionMs = 0,
                durationMs = (song.durationSec.takeIf { it > 0 } ?: 221) * 1000L,
            )
        }
    }

    override fun seekTo(ms: Long) {
        edit { s ->
            val target = ms.coerceIn(0L, s.durationMs.coerceAtLeast(0L))
            s.copy(positionMs = target)
        }
    }

    override fun setVolume(volume: Float) {
        edit { it.copy(volume = volume.coerceIn(0f, 1f)) }
    }

    override fun setShuffle(on: Boolean) {
        edit { it.copy(shuffle = on) }
    }

    override fun setRepeat(mode: RepeatMode) {
        edit { it.copy(repeat = mode) }
    }

    override fun positionNow(): Long = _state.value.positionMs

    /** The sleep timer as the player keeps it: when it pauses ([clock] is the wall clock), or at the song's end. */
    var clock: () -> Long = System::currentTimeMillis

    override fun setSleepTimer(minutes: Int) {
        edit { it.copy(sleepAtMs = if (minutes <= 0) 0 else clock() + minutes * 60_000L, sleepEndOfSong = false) }
    }

    override fun setSleepEndOfSong(on: Boolean) {
        edit { it.copy(sleepEndOfSong = on, sleepAtMs = if (on) 0 else it.sleepAtMs) }
    }

    /** Every change, with [PlayerState.remaining] counted as the player does (no shuffled order here: the queue's). */
    private inline fun edit(change: (PlayerState) -> PlayerState) = _state.update { change(it).counted() }

    private fun PlayerState.counted() = copy(remaining = if (index < 0) 0 else (queue.size - index).coerceAtLeast(0))

    companion object {
        /** Placeholder tracks matching the desktop mockups (no real songs or lyrics). */
        val DemoSongs: List<Song> = listOf(
            Song("demo-1", "Neon Harbor", listOf(ArtistRef("Lumen Bay")), AlbumRef("Glass Hours"), 221),
            Song("demo-2", "Paper Moons", listOf(ArtistRef("Rue Laurel")), AlbumRef("Late Drive"), 198),
            Song("demo-3", "Slow Static", listOf(ArtistRef("Night Static")), AlbumRef("Afterglow"), 244),
            Song("demo-4", "Halcyon Days", listOf(ArtistRef("Ivory Coastline")), AlbumRef("Tidewater"), 210),
            Song("demo-5", "Blue Hour", listOf(ArtistRef("Glass Hours")), AlbumRef("Glass Hours"), 236),
            Song("demo-6", "Tidewater", listOf(ArtistRef("Lumen Bay")), AlbumRef("Tidewater"), 205),
        )

        fun withDemoQueue(): FakePlayer = FakePlayer(
            PlayerState(
                queue = DemoSongs,
                index = 0,
                playing = false,
                positionMs = 84_000L,
                durationMs = 221_000L,
                volume = 0.65f,
            )
        )
    }
}
