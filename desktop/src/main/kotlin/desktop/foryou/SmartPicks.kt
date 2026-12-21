package desktop.foryou

import com.prism.music.data.foryou.Exclusions
import com.prism.music.data.foryou.RecFeedback
import com.prism.music.data.model.Song
import desktop.data.DesktopDatabase
import desktop.player.SmartSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * Smart Shuffle's recommendations (the phone's PlaybackService.fillSmartPool): YouTube Music's radios of two of the
 * queue's own songs, less what's in the queue or played lately, disliked, excluded, turned down, or offered in the last
 * day or two and not taken up; six from each radio, shuffled. What it offers is noted as served (RecFeedback), so the
 * same songs aren't offered again straight away.
 */
class SmartPicks(
    private val radio: RadioSource,
    private val recFeedback: RecFeedback,
    private val exclusions: Exclusions,
    private val disliked: () -> Set<String> = { emptySet() },
    /** The songs played most lately (the phone's last 50). */
    private val recent: suspend () -> Set<String> = { emptySet() },
) : SmartSource {
    suspend fun picks(own: List<Song>, exclude: Set<String>): List<Song> {
        val seeds = own.filter { !it.isLocal && !it.isEpisode && !it.isLive && it.id.isNotBlank() }
        if (seeds.isEmpty()) return emptyList()
        val lately = runCatching { recent() }.onFailure(::rethrow).getOrDefault(emptySet())
        val dislikes = disliked()
        val out = ArrayList<Song>()
        for (seed in seeds.shuffled().take(2)) {
            val r = runCatching { radio.radio(seed.id, "RDAMVM${seed.id}", null, false) }
                .onFailure { rethrow(it); System.err.println("smart shuffle: YouTube's radio failed: $it") }.getOrNull() ?: continue
            r.songs.filter { s ->
                s.id !in exclude && s.id !in lately && !s.isVideo && !s.isLive && s.id !in dislikes && !exclusions.blocks(s) &&
                    out.none { it.id == s.id } && !recFeedback.turnedDown(s.id, known = false) &&
                    // One offered in the last day or two (and not taken up) waits its turn.
                    (recFeedback.servedDaysAgo(s.id) ?: 99) > 1
            }.shuffled().take(PER_RADIO).forEach { out += it }
        }
        if (out.isNotEmpty()) recFeedback.served(out.map { it.id })
        return out
    }

    /** The player asks from its own Smart Shuffle thread, which may wait. */
    override fun more(own: List<Song>, exclude: Set<String>): List<Song> = runBlocking { picks(own, exclude) }

    private fun rethrow(e: Throwable) { if (e is CancellationException) throw e }

    companion object {
        const val PER_RADIO = 6

        /** The songs played lately, newest first, as the phone's library.recent (the last [count] different ones). */
        fun recentFrom(database: DesktopDatabase, count: Int = 50, now: () -> Long = System::currentTimeMillis): suspend () -> Set<String> = {
            withContext(Dispatchers.IO) {
                database.read { db -> db.plays().eventsSince(now() - RECENT_MS) }
                    .sortedByDescending { it.timestamp }.map { it.songId }.distinct().take(count).toSet()
            }
        }

        private const val RECENT_MS = 90L * 24 * 60 * 60 * 1000
    }
}
