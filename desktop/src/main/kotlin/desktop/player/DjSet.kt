package desktop.player

import com.prism.music.data.model.Song
import com.prism.music.playback.DjFlow
import com.prism.music.playback.DjSequencer
import com.prism.music.playback.DjTrack
import com.prism.music.playback.MusicKey
import com.prism.music.playback.Tempo

/** What the song scans know, as the player reads them ([SongScanner] in the app). */
interface SongScans {
    /** Tempo and edges, or null (not scanned, or no clear music). */
    fun cached(id: String): Tempo?
    fun key(id: String): MusicKey?
    fun loudness(id: String): Float?
    /** Scanned (whatever it found). */
    fun scanned(id: String): Boolean
    /** Asks for [songs] to be scanned; [urgent]: a song's end waits for them. */
    fun want(songs: List<Song>, urgent: Boolean = false)
    /** Whether song [id] is waiting for its scan or being scanned now (false once it's done, or given up on). */
    fun pending(id: String): Boolean = true
}

/**
 * DJ mode's order of the queue (milestone 5, B20), as the phone's PlaybackService.resequence and djNewSet do it on its
 * player: the playing song and the next stay (the next is being got ready, and may be blending in), as do songs the
 * listener queued themselves; up to [WINDOW] after those are put in the order that follows on from the song before them
 * ([DjSequencer.order]): keys that blend, tempos that match, the energy curve of the set's [DjFlow]. Songs not scanned
 * yet keep their places after the scanned ones and join as their scans land. Within the queue's own songs, or within
 * autoplay's.
 */
object DjSet {
    /** Songs ahead DJ mode looks at and orders (the phone's DJ_WINDOW). */
    const val WINDOW = 40

    /** A song as DJ mode sees it ([id] its place in the window), or null for what stays put: live streams, podcasts. */
    fun track(song: Song, id: String, scans: SongScans): DjTrack? {
        if (song.isLive || song.isEpisode) return null
        val t = scans.cached(song.id)
        return DjTrack(id, scans.key(song.id), t?.takeIf { it.steady }?.bpm, scans.loudness(song.id), song.artists.firstOrNull()?.name)
    }

    /** Scanned with a key read (the phone's keyed): such a song can be ordered. */
    fun keyed(song: Song, scans: SongScans): Boolean = !song.isLive && !song.isEpisode && scans.scanned(song.id)

    /** Where the window starts and ends for the queue [entries] playing [index]; [firstAfter]: skip at least this many after the playing song. */
    private fun window(entries: List<QueueEntry>, index: Int, firstAfter: Int, lead: Long?): IntRange? {
        var base = index + firstAfter
        while (base < entries.size && entries[base].queued) base++
        if (lead != null && base < entries.size && entries[base].uid == lead) base++
        val autoplay = entries.indexOfFirst { it.auto }.takeIf { it > 0 } ?: Int.MAX_VALUE
        val limit = if (base < autoplay) minOf(autoplay, entries.size) else entries.size
        val end = minOf(limit, base + WINDOW)
        return if (end - base < 2) null else base until end
    }

    /**
     * The new order for the songs ahead: (the window's first queue index, the window's songs as indices into it in
     * their new order), or null when nothing moves. [lead]: a new set's first song ([newSet]), which keeps its place.
     */
    fun resequence(entries: List<QueueEntry>, index: Int, scans: SongScans, flow: DjFlow, lead: Long? = null): Pair<Int, List<Int>>? {
        if (index < 0 || index + 1 >= entries.size) return null
        val w = window(entries, index, 2, lead) ?: return null
        val anchor = track(entries[w.first - 1].song, "anchor", scans) ?: return null
        val items = w.map { entries[it].song }
        val tracks = items.mapIndexed { i, s -> if (keyed(s, scans)) track(s, i.toString(), scans) else null }
        val known = tracks.filterNotNull()
        if (known.size < 2) return null
        val ordered = DjSequencer.order(anchor, known, flow).map { it.id.toInt() }
        val desired = ordered + items.indices.filter { tracks[it] == null }
        return if (desired == items.indices.toList()) null else w.first to desired
    }

    /**
     * Shuffle with DJ mode on (#374): another song next, among those that blend well, and the rest the set that follows
     * on from it ([DjSequencer.newSet]). The same as [resequence] but from the song right after the playing one.
     */
    fun newSet(entries: List<QueueEntry>, index: Int, scans: SongScans, flow: DjFlow, random: java.util.Random): Pair<Int, List<Int>>? {
        if (index < 0) return null
        var w = window(entries, index, 1, null) ?: return null
        if (w.last + 1 < entries.size && w.count() == WINDOW) w = w.first..w.last + 1
        val start = track(entries[w.first - 1].song, "start", scans)
        val window = w.mapIndexed { i, q -> entries[q].song.let { s -> if (keyed(s, scans)) track(s, i.toString(), scans) else null } }
        val desired = DjSequencer.newSet(start, window, flow, random) ?: return null
        return if (desired == window.indices.toList()) null else w.first to desired
    }
}
