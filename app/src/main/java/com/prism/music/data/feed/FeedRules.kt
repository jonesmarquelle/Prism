package com.prism.music.data.feed

import com.prism.music.data.BestPart
import com.prism.music.data.ExplicitFilter
import com.prism.music.data.foryou.LocalRadio
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.ExplicitContent

/**
 * 1.9.0 swipe feed (preview): where each card's snippet starts. The trial (`.claude/trials-1.9.0/feed.md`) found a start
 * for 30 of 30 songs this way: the listener's own best part, then YouTube's "Most replayed" heat, then the chorus from
 * time-synced lyrics, then 30% into the song. Nothing from the heat or the chorus in the song's opening 20 s
 * ([BestPart.FEED_SKIP_HEAD_MS]): the opening is hot only because everyone starts there.
 */
object FeedStart {
    /** How long each card plays: the snippet is a clip of the song, so nothing past it loads. */
    const val CLIP_MS = 25_000L
    /** Where a song with no heat and no chorus starts: about where a first chorus usually is. */
    const val FALLBACK_SHARE = 0.3

    enum class From { MINE, HEAT, CHORUS, DEFAULT }

    data class Start(val ms: Long, val from: From)

    /**
     * The snippet's start for a song [durationMs] long (0: not known): [mineMs] the listener's own best part, [heatMs]
     * and [chorusMs] the heat's and the chorus' picks (already worked out without the opening, may be null). A pick that
     * leaves less than a whole clip of the song is passed over; the listener's own is always taken when it fits.
     */
    fun choose(durationMs: Long, mineMs: Long?, heatMs: Long?, chorusMs: Long?): Start {
        val last = if (durationMs > 0) (durationMs - CLIP_MS).coerceAtLeast(0) else Long.MAX_VALUE
        fun fits(ms: Long?) = ms != null && ms in 0..last
        fun pastOpening(ms: Long?) = fits(ms) && ms!! >= BestPart.FEED_SKIP_HEAD_MS
        return when {
            fits(mineMs) -> Start(mineMs!!, From.MINE)
            pastOpening(heatMs) -> Start(heatMs!!, From.HEAT)
            pastOpening(chorusMs) -> Start(chorusMs!!, From.CHORUS)
            durationMs > 0 -> Start((durationMs * FALLBACK_SHARE).toLong().coerceAtMost(last), From.DEFAULT)
            else -> Start(0, From.DEFAULT)
        }
    }

    /**
     * A heat or chorus start pulled back to a lyric line or bar ([BestPart.snap]) stays out of the opening: if the pull
     * took it under 20 s, the unsnapped start is kept.
     */
    fun keepPastOpening(raw: Long, snapped: Long): Long = if (snapped >= BestPart.FEED_SKIP_HEAD_MS) snapped else raw
}

/**
 * Which songs make the feed: "new to you" picks from what Prism already finds (New to you, the new songs in the
 * Daily Mixes, radios of the listener's liked songs), without songs they have heard or keep (history, likes,
 * downloads, files: [heard]), disliked songs, artists not to play, excluded or turned-down songs ([refused]), and
 * explicit songs when the explicit filter says they don't play.
 */
object FeedPicks {
    /** Interludes and skits have no best part to play. */
    const val MIN_SONG_SEC = 60
    /** At most this many cards by one artist in a batch. */
    const val PER_ARTIST = 2

    class Rules(
        val heard: (Song) -> Boolean,
        val refused: (Song) -> Boolean,
        val explicit: ExplicitContent,
    )

    /** Whether [song] may be a card at all. */
    fun fits(song: Song, rules: Rules): Boolean =
        !song.isLocal && !song.isEpisode && !song.isLive && !song.isUpload && !song.isRss && !song.unavailable &&
            (song.durationSec == 0 || song.durationSec >= MIN_SONG_SEC) &&
            ExplicitFilter.plays(rules.explicit, song) && !rules.refused(song) && !rules.heard(song)

    /** The key two copies of one song share (another upload, a remaster). */
    fun key(song: Song): String = LocalRadio.sameSong(song)

    /**
     * Up to [limit] cards from [sources] (each a list, best first), taking from each source in turn so no one source
     * fills the feed; songs whose key is in [seen] (already in the feed) are left out, as are repeats. Each artist at
     * most [PER_ARTIST] times, and never twice running when anything else is left.
     */
    fun pick(sources: List<List<Song>>, rules: Rules, seen: Set<String>, limit: Int): List<Song> {
        val keys = HashSet(seen)
        val pool = ArrayList<Song>()
        val its = sources.map { it.iterator() }
        var any = true
        while (any) {
            any = false
            for (it in its) {
                while (it.hasNext()) {
                    val s = it.next()
                    if (!fits(s, rules) || !keys.add(key(s))) continue
                    pool += s
                    any = true
                    break
                }
            }
        }
        val out = ArrayList<Song>()
        val perArtist = HashMap<String, Int>()
        fun artist(s: Song) = s.primaryArtist.lowercase()
        while (out.size < limit) {
            val allowed = pool.filter { (perArtist[artist(it)] ?: 0) < PER_ARTIST }
            if (allowed.isEmpty()) break
            val last = out.lastOrNull()?.let(::artist)
            val next = allowed.firstOrNull { artist(it) != last } ?: allowed.first()
            pool.remove(next)
            out += next
            perArtist[artist(next)] = (perArtist[artist(next)] ?: 0) + 1
        }
        return out
    }
}

/**
 * Which cards have a player ready and which only their stream looked up. The trial: one card preloaded ahead is enough
 * (about 0.12 s to sound, even swiping every 4 s); a second adds memory and gains nothing. The stream lookup two ahead
 * is cheap (no audio bytes), so a quick double swipe still finds a link. On mobile data with Data saver on, nothing's
 * audio is fetched ahead: only the lookups (Prism's data rule for streaming).
 */
object FeedPreload {
    data class Window(val players: List<Int>, val lookups: List<Int>)

    fun window(current: Int, size: Int, dataSaving: Boolean): Window {
        if (size <= 0 || current !in 0 until size) return Window(emptyList(), emptyList())
        val players = if (dataSaving) listOf(current) else listOfNotNull(current, (current + 1).takeIf { it < size })
        val lookups = (current + 1..current + 2).filter { it < size && it !in players }
        return Window(players, lookups)
    }

    /** More cards are fetched once the listener is this close to the end. */
    const val MORE_WHEN_LEFT = 3

    fun wantsMore(current: Int, size: Int): Boolean = size - 1 - current < MORE_WHEN_LEFT
}
