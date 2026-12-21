package desktop.offline

import com.prism.music.R
import com.prism.music.data.OfflineLibrary
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import com.prism.music.tr
import desktop.data.LibraryData
import desktop.data.MusicSource
import desktop.ui.chrome.LIKED_PLAYLIST_ID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException

/**
 * Offline mode (B24): Home, Library, artists, albums and playlists without a network, the phone's way. Online, pages
 * come from [inner] (YouTube Music) and the ones opened are kept ([kept], the phone's OfflineLibrary, shared); offline,
 * or when asking fails, the kept copy opens, else a page made from what's on this computer (the downloads, as the
 * phone's ArtistFromPhone and albumFromPhone make them). Everything else is [inner]'s, unchanged.
 */
class OfflineMusicSource(
    private val inner: MusicSource,
    private val kept: OfflineLibrary,
    private val songsHere: () -> List<Song>,
    private val online: () -> Boolean,
    /** Liked songs Prism knows (the library's), so Home and Library show the ones that play offline. */
    private val liked: () -> List<Song> = { emptyList() },
    /** Asking failed (the network check looks again when it was for want of a network). */
    private val failed: (Throwable) -> Unit = {},
    /** Signed out, Liked songs are the likes kept on this computer ([liked]): YouTube has none to give. */
    private val signedIn: () -> Boolean = { true },
) : MusicSource by inner {

    private fun notHere(): Nothing = throw IOException(tr(R.string.d_offline_not_here))

    /** [ask] when online, keeping what it gave; offline or failing, [fallback] (or the failure, or "not here"). */
    private suspend fun <T> orKept(ask: suspend () -> T, keep: (T) -> Unit, fallback: () -> T?): T {
        if (!online()) return fallback() ?: notHere()
        return try {
            ask().also { runCatching { keep(it) } }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            runCatching { failed(e) }
            fallback() ?: throw e
        }
    }

    override suspend fun home(forceRefresh: Boolean): List<Shelf> =
        if (online()) inner.home(forceRefresh) else offlineHome()

    /** Home offline: what plays here (Quick picks, "Ready offline"), then the liked songs that do. */
    fun offlineHome(): List<Shelf> {
        val here = songsHere()
        val ids = here.map { it.id }.toSet()
        val likedHere = liked().filter { it.id in ids }
        return listOfNotNull(
            Shelf(tr(R.string.quick_picks), tr(R.string.ready_offline), here.take(20).map(::SongItem), rows = true).takeIf { here.isNotEmpty() },
            Shelf(tr(R.string.liked_songs), null, likedHere.take(20).map(::SongItem)).takeIf { likedHere.isNotEmpty() },
        )
    }

    override suspend fun album(id: String): CollectionPage =
        orKept({ inner.album(id) }, { kept.savePage(id, it) }, { kept.page(id) ?: albumFromHere(id) })

    override suspend fun playlist(id: String): CollectionPage =
        if (!signedIn() && id.removePrefix("VL") == LIKED_PLAYLIST_ID) likedHere(id) else orKept({ inner.playlist(id) }, { kept.savePage(id, it) }, { kept.page(id) })

    /** Liked songs signed out: every like kept here; with no network, the ones that play. */
    private suspend fun likedHere(id: String): CollectionPage = withContext(Dispatchers.IO) {
        val here = if (online()) null else songsHere().map { it.id }.toSet()
        val songs = liked().filter { here == null || it.id in here }
        CollectionPage(id, CollectionKind.PLAYLIST, tr(R.string.liked_songs), "", thumbnail = songs.firstOrNull()?.thumbnail, songs = songs)
    }

    override suspend fun artist(id: String): ArtistPage =
        orKept({ inner.artist(id) }, { kept.saveArtist(it) }, { kept.artist(id) ?: artistFromHere(id) })

    override suspend fun library(): LibraryData = orKept(
        { inner.library() },
        { kept.saveLibrary(it.playlists, it.albums, it.artists) },
        {
            val ids = songsHere().map { it.id }.toSet()
            val l = kept.library()
            LibraryData(
                playlists = l?.playlists.orEmpty().filterIsInstance<PlaylistItem>(),
                albums = l?.albums.orEmpty().filterIsInstance<AlbumItem>(),
                artists = l?.artists.orEmpty().filterIsInstance<ArtistItem>(),
                likedSongs = liked().filter { it.id in ids },
            )
        },
    )

    /** An album's page from its songs here (the phone's albumFromPhone); null when none are. */
    fun albumFromHere(id: String): CollectionPage? {
        val songs = songsHere().filter { it.album?.id == id }
        val first = songs.firstOrNull() ?: return null
        return CollectionPage(
            id = id, kind = CollectionKind.ALBUM, title = first.album?.title ?: return null,
            subtitle = first.artists.joinToString(", ") { it.name }, thumbnail = songs.firstNotNullOfOrNull { it.thumbnail },
            songs = songs, artists = first.artists,
        )
    }

    /** An artist's page from their songs here (the phone's ArtistFromPhone); null when none are. */
    fun artistFromHere(id: String): ArtistPage? {
        val songs = songsHere().filter { s -> s.artists.any { it.id == id } }
        val name = songs.firstNotNullOfOrNull { s -> s.artists.firstOrNull { it.id == id }?.name } ?: return null
        val (videos, tracks) = songs.partition { it.isVideo }
        val albums = tracks.mapNotNull { s -> s.album?.id?.let { aid -> AlbumItem(aid, s.album!!.title, name, s.thumbnail) } }.distinctBy { it.id }
        return ArtistPage(
            id = id, name = name, thumbnail = songs.firstNotNullOfOrNull { it.thumbnail }, description = null, subscribers = null,
            shelves = listOfNotNull(
                Shelf(tr(R.string.songs), items = tracks.map(::SongItem)).takeIf { tracks.isNotEmpty() },
                Shelf(tr(R.string.albums), items = albums).takeIf { albums.isNotEmpty() },
                Shelf(tr(R.string.videos), items = videos.map(::SongItem)).takeIf { videos.isNotEmpty() },
            ),
            radioPlaylistId = null, shufflePlaylistId = null,
        )
    }
}
