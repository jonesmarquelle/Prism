package desktop.offline

import com.prism.music.data.model.Song

/**
 * The song cache's space, by the phone's SmartCacheEvictor rules: songs loaded ahead stay in whatever of Smart
 * Downloads' space ([total], Settings → Downloads & data → Space to use) its picks leave ([left]). When that's full, the
 * songs least likely to come back go first: the longest unplayed, with liked songs held as if played
 * [FAVOURED_BONUS_MS] later than they were.
 */
object CacheRoom {
    /** However full Smart Downloads' picks are, songs loaded ahead always have this much room. */
    const val MIN_BYTES = 256L * 1024 * 1024
    /** Liked songs are kept as if they'd been played this much more recently. */
    const val FAVOURED_BONUS_MS = 30L * 86_400_000
    /** The share of the space Smart Downloads' picks may fill; the song cache keeps the rest. */
    const val PICK_SHARE = 0.75

    const val GB = 1_073_741_824.0

    data class Item(val id: String, val bytes: Long, val lastPlayed: Long)

    /** The phone's limit: what the picks leave, never under [MIN_BYTES] (or a quarter of a space under 1 GB). */
    fun limit(left: Long, total: Long): Long = left.coerceAtLeast(minOf(MIN_BYTES, (total * (1 - PICK_SHARE)).toLong()))

    /**
     * The entries to take out, first to go first, so the rest fit the limit; [keep] (playing now, loading ahead) stay
     * whatever happens.
     */
    fun toEvict(items: List<Item>, left: Long, total: Long, liked: (String) -> Boolean, keep: Set<String> = emptySet()): List<String> {
        val max = limit(left, total)
        var size = items.sumOf { it.bytes }
        val out = ArrayList<String>()
        val order = items.filter { it.id !in keep }
            .sortedWith(compareBy<Item>({ it.lastPlayed + if (liked(it.id)) FAVOURED_BONUS_MS else 0L }, { it.id }))
        for (it in order) {
            if (size <= max) break
            out += it.id
            size -= it.bytes
        }
        return out
    }
}

/**
 * Load ahead (Settings → Downloads & data) and the song cache on this computer: with "Next song" or "Next 3 songs"
 * picked, the songs coming up are fetched whole into the cache, so they play from this computer, and the cache keeps
 * to its space ([CacheRoom]).
 */
class SongCache(
    private val downloads: DesktopDownloads,
    /** How many songs to load ahead (Preload.songs; 0 is the next song's start only, the stream's own buffering). */
    private val aheadCount: () -> Int,
    /** Smart Downloads' space in bytes (offline_gb). */
    private val spaceBytes: () -> Long,
    private val liked: () -> Set<String>,
    private val mayFetch: () -> Boolean,
) {
    @Volatile private var wanted: Set<String> = emptySet()
    @Volatile private var playing: String? = null

    init {
        downloads.onCached = { trim() }
    }

    /**
     * The player moved on: the next [aheadCount] songs of [upNext] are loaded into the cache, and loads no longer
     * wanted stop. [current] is never taken out while it plays.
     */
    fun follow(current: Song?, upNext: List<Song>) {
        playing = current?.id
        val n = aheadCount()
        val next = if (n <= 0) emptyList() else upNext.filter { DesktopDownloads.canDownload(it) }.take(n)
        val ids = next.map { it.id }.toSet()
        // Loads on their way for songs no longer coming up stop (a finished one stays, for the space rules).
        val stale = downloads.cacheItems().map { it.id }.filter { it !in ids && it != playing && !downloads.hasFile(it) }
        if (stale.isNotEmpty()) downloads.evict(stale)
        wanted = ids
        if (mayFetch()) next.forEach { downloads.cache(it) }
        trim()
    }

    /** Brings the cache within its space now (after the space shrank, or the picks grew). */
    fun trim() {
        val total = spaceBytes()
        val left = total - downloads.smartBytes()
        val likes = liked()
        val keep = wanted + listOfNotNull(playing)
        val out = CacheRoom.toEvict(downloads.cacheItems(), left, total, { it in likes }, keep)
        if (out.isNotEmpty()) downloads.evict(out)
    }
}
