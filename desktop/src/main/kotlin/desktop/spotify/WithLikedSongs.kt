package desktop.spotify

import com.prism.music.data.spotify.SpotifyLibrary
import com.prism.music.data.spotify.SpotifyPlaylist
import com.prism.music.data.spotify.SpotifyTrack
import com.prism.music.data.spotify.WebLibrary

/**
 * The sign-in's library ([WebLibrary], read only) as the desktop's playlists' mirror reads it (B7): the listener's Liked
 * Songs come first, as one more of their own playlists ([LIKED_ID]), so the shared mirror matches them to YouTube Music,
 * keeps them in step and shows them in Library beside the playlists, with nothing built twice. On the phone Spotify's
 * likes become Prism likes; on this computer likes follow the YouTube Music account (a sync takes away likes the account
 * doesn't have), so Spotify's stay in a list of their own and nothing on either account changes.
 *
 * [likesOn] and [playlistsOn] are the two switches: with one off, its part isn't read (and leaves Library).
 */
class WithLikedSongs(
    private val inner: SpotifyLibrary,
    private val likesOn: () -> Boolean,
    private val playlistsOn: () -> Boolean,
    private val owner: () -> String,
    private val ownerName: () -> String,
    private val title: () -> String,
    /** How many liked songs there are (one small read). */
    private val likedCount: suspend () -> Int,
) : SpotifyLibrary by inner {
    override suspend fun playlists(maxPages: Int): List<SpotifyPlaylist> {
        val lists = if (playlistsOn()) inner.playlists(maxPages) else emptyList()
        if (!likesOn()) return lists
        val n = likedCount()
        val liked = SpotifyPlaylist(
            id = LIKED_ID, name = title(), ownerId = owner(), snapshot = WebLibrary.snapshotOf(n), total = n, ownerName = ownerName(),
        )
        return listOf(liked) + lists.filter { it.id != LIKED_ID }
    }

    override suspend fun playlistItems(id: String, maxPages: Int): List<SpotifyTrack> =
        if (id == LIKED_ID) inner.savedTracks(maxPages * WebLibrary.PAGE).map { it.track } else inner.playlistItems(id, maxPages)

    override suspend fun playlistSnapshot(id: String): Pair<String, String?>? =
        if (id == LIKED_ID) WebLibrary.snapshotOf(likedCount()) to title() else inner.playlistSnapshot(id)

    companion object {
        /** Never a Spotify playlist id (those are 22 letters and digits). */
        const val LIKED_ID = "prism-liked-songs"
    }
}
