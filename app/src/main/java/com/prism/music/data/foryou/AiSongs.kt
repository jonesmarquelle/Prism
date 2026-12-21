package com.prism.music.data.foryou

import com.prism.music.data.innertube.AiArtistList
import com.prism.music.data.model.Song
import java.util.concurrent.ConcurrentHashMap

/**
 * I335 (1.9.0): "Skip AI-made songs" (Settings → Recommendations & history, off by default). Two signals, both only while
 * the switch is on:
 * - **The list**: songs whose artist's channel is on the bundled community list ([AiArtistList]) count as blocked, in
 *   the very same places "Don't play this artist" does ([Exclusions.blocks]): radios, autoplay, mixes, Home picks.
 * - **YouTube's label**: when a song Prism picked starts, YouTube's own "AI" label is asked for once ([labelled]),
 *   remembered for the song, and the song is passed over if it has it. Never asked for a song the listener chose.
 * An artist put back with "Allow this artist" ([allowed]) is neither blocked by the list nor by the label.
 */
class AiSongs(
    private val enabled: () -> Boolean,
    private val list: () -> AiArtistList,
    private val allowed: () -> Collection<Excluded>,
    /** Asks YouTube (WEB `next`) about one video: its label, or null when it couldn't be asked. */
    private val ask: suspend (videoId: String) -> Boolean?,
) {
    private val asked = ConcurrentHashMap<String, Boolean>()

    val on: Boolean get() = enabled()

    fun isAllowed(artistId: String?, name: String? = null): Boolean = allowed().any { (artistId != null && it.id == artistId) || (name != null && it.name.equals(name.trim(), true)) }

    /** The artist is on the list and not put back by the listener. */
    fun flagsArtist(artistId: String?): Boolean = artistId != null && artistId in list() && !isAllowed(artistId)

    /** Whether the page for [artistId] should offer "Allow this artist": the switch is on and the artist is on the list. */
    fun offersAllow(artistId: String?): Boolean = on && artistId != null && artistId in list()

    /** The list's say on a song: one of its artists is on it. */
    fun listed(song: Song): Boolean = on && song.artists.any { flagsArtist(it.id) }

    /**
     * YouTube's label on [song], asked once per song (a failed ask counts as asked: no second request). False without
     * asking when the switch is off or one of its artists was put back.
     */
    suspend fun labelled(song: Song): Boolean {
        if (!on || song.isLocal || song.isEpisode || song.artists.any { isAllowed(it.id, it.name) }) return false
        asked[song.id]?.let { return it }
        if (asked.size > 4000) asked.clear()
        // Mark it before asking so two starts of the same song at once make one request.
        asked.putIfAbsent(song.id, false)?.let { return it }
        val answer = ask(song.id) ?: false
        asked[song.id] = answer
        return answer
    }

    /** What was already found for [songId], without asking. */
    fun knownLabel(songId: String): Boolean = asked[songId] == true
}
