package desktop.ui.state

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.prism.music.data.innertube.SearchFilter
import com.prism.music.data.innertube.YouTubeMusic
import com.prism.music.data.model.AlbumItem
import com.prism.music.data.model.ArtistItem
import com.prism.music.data.model.PlaylistItem
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

sealed interface Route {
    data object Home : Route
    data object Explore : Route
    data object Library : Route
    data object Replay : Route
    /** Library → Uploads: the music the listener uploaded to YouTube Music (B9). */
    data object Uploads : Route
    data class Search(val query: String = "") : Route
    data class Album(val id: String, val title: String = "") : Route
    data class Artist(val id: String, val title: String = "") : Route
    /** A playlist's page; [genre]: opened on that genre's songs only (a genre card on Home opens Liked songs so). */
    data class PlaylistPage(val id: String, val title: String = "", val genre: String? = null) : Route
    data class Mood(val browseId: String, val params: String? = null, val title: String = "") : Route
    /** One of Prism's own mixes (Made for you, New to you, Deep cuts), by its id ("daily:1", "time"). */
    data class Mix(val id: String, val title: String = "") : Route
    data object Podcasts : Route
    data class Podcast(val id: String, val title: String = "") : Route
    /** A playlist Prism keeps itself (`prism:…`): a smart one, or one made in Prism here or on a paired phone. */
    data class SmartPlaylist(val id: String, val title: String = "") : Route
    data class TagPage(val tag: String) : Route
    data object About : Route
    /** Sign in (from the phone or a backup file), or the account and Sign out once signed in. */
    data object SignIn : Route
    /** Settings, on one of its pages (the phone's page key, such as "theme_colors"); null opens the first page. */
    data class Settings(val page: String? = null) : Route
    // desktop/finish-m9 (B42): Blend hub and saved Blend detail.
    data object Blend : Route
    data class BlendDetail(val who: String) : Route
    // desktop/finish-m9 (B46): Desktop Guide.
    data object Guide : Route
    // desktop/offline: Library → Downloads (B22) and Library → Local files, your music folders (B25).
    data object Downloads : Route
    data object LocalFiles : Route
}

enum class FullPlayerTab(private val labelId: Int) {
    UP_NEXT(com.prism.music.R.string.up_next),
    RELATED(com.prism.music.R.string.d_related),
    ABOUT(com.prism.music.R.string.about_3);

    val label: String get() = com.prism.music.tr(labelId)
}

@Immutable
data class SearchSections(
    val songs: List<Song> = emptyList(),
    val albums: List<AlbumItem> = emptyList(),
    val artists: List<ArtistItem> = emptyList(),
    val playlists: List<PlaylistItem> = emptyList(),
) {
    val isEmpty: Boolean
        get() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty() && playlists.isEmpty()
}

fun interface SearchSource {
    suspend fun search(query: String): SearchSections
}

/** Live search backed by Prism's own [YouTubeMusic.search]. */
class YouTubeMusicSearchSource(private val ytm: YouTubeMusic) : SearchSource {
    override suspend fun search(query: String): SearchSections = coroutineScope {
        val songsJob = async {
            runCatching { ytm.search(query, SearchFilter.SONGS).items.filterIsInstance<SongItem>().map { it.song } }
        }
        val albumsJob = async {
            runCatching { ytm.search(query, SearchFilter.ALBUMS).items.filterIsInstance<AlbumItem>() }
        }
        val artistsJob = async {
            runCatching { ytm.search(query, SearchFilter.ARTISTS).items.filterIsInstance<ArtistItem>() }
        }
        val playlistsJob = async {
            runCatching { ytm.search(query, SearchFilter.PLAYLISTS).items.filterIsInstance<PlaylistItem>() }
        }

        val songsRes = songsJob.await()
        val albumsRes = albumsJob.await()
        val artistsRes = artistsJob.await()
        val playlistsRes = playlistsJob.await()

        val allFailed = listOf(songsRes, albumsRes, artistsRes, playlistsRes).all { it.isFailure }
        if (allFailed) {
            throw songsRes.exceptionOrNull() ?: IllegalStateException("Search failed")
        }

        SearchSections(
            songs = songsRes.getOrDefault(emptyList()),
            albums = albumsRes.getOrDefault(emptyList()),
            artists = artistsRes.getOrDefault(emptyList()),
            playlists = playlistsRes.getOrDefault(emptyList()),
        )
    }
}

/** Simple page navigator with back/forward history (for mouse back/forward and Alt+Left/Right). */
@Stable
class DesktopNavigator(initial: Route = Route.Home) {
    private val backStack = mutableStateListOf<Route>()
    private val forwardStack = mutableStateListOf<Route>()
    var current: Route by mutableStateOf(initial)
        private set

    val canGoBack: Boolean get() = backStack.isNotEmpty()
    val canGoForward: Boolean get() = forwardStack.isNotEmpty()

    /** Counts every [navigate] call, the page already shown included, so the shell can bring the page to the front. */
    var navigations: Int by mutableStateOf(0)
        private set

    fun navigate(route: Route) {
        navigations++
        if (route == current) return
        backStack.add(current)
        forwardStack.clear()
        current = route
    }

    fun back(): Boolean {
        if (backStack.isEmpty()) return false
        forwardStack.add(current)
        current = backStack.removeAt(backStack.lastIndex)
        return true
    }

    fun forward(): Boolean {
        if (forwardStack.isEmpty()) return false
        backStack.add(current)
        current = forwardStack.removeAt(forwardStack.lastIndex)
        return true
    }
}
