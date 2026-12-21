package desktop.ui.homelib

import com.prism.music.data.ArtistBio
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistPage
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Shelf
import com.prism.music.data.model.Song
import com.prism.music.data.prefs.AppSettings
import desktop.data.EmptyMusicSource
import desktop.data.LibraryData
import desktop.data.ListeningData
import desktop.data.MusicSource
import desktop.data.Played
import java.util.Locale

/** Made-up songs, plays and sources for Home & library's settings tests (offline: nothing reaches the network). */
internal object HomeLibKit {
    const val HOUR = 3_600_000L

    fun song(n: Int, artist: String = "Made-up Band", artistId: String = "UCband", album: Int? = null, video: Boolean = false, title: String = "Made-up song $n") = Song(
        id = "s$n", title = title, artists = listOf(ArtistRef(artist, artistId)),
        album = album?.let { AlbumRef("Made-up album $it", "alb$it") }, durationSec = 200, isVideo = video,
    )

    /** [count] plays of [songs] in turn, the newest an hour ago, a few hours apart. */
    fun plays(songs: List<Song>, count: Int, now: Long = System.currentTimeMillis()): List<Played> =
        (0 until count).map { i -> Played(songs[i % songs.size], now - (count - i) * 5 * HOUR, 180_000) }

    fun settings(edit: AppSettings.() -> AppSettings = { this }): AppSettings = AppSettings().edit()
}

internal class FakeListening(
    var plays: List<Played> = emptyList(),
    var liked: List<Song> = emptyList(),
    var genres: Map<String, String> = emptyMap(),
    var bio: ArtistBio? = null,
) : ListeningData {
    override suspend fun plays(since: Long): List<Played> = plays.filter { it.at > since }
    override suspend fun liked(): List<Song> = liked
    override suspend fun genres(songs: List<Song>, onBatch: (Map<String, String>) -> Unit) { onBatch(genres.filterKeys { k -> songs.any { it.id == k } }) }
    override suspend fun bio(page: ArtistPage, locale: Locale): ArtistBio? = bio
}

internal class FakeSource(
    var shelves: List<Shelf> = emptyList(),
    var library: LibraryData = LibraryData(),
    var moods: List<Shelf> = emptyList(),
    var onPlaylist: (String) -> com.prism.music.data.model.CollectionPage = { id ->
        com.prism.music.data.model.CollectionPage(id, com.prism.music.data.model.CollectionKind.PLAYLIST, "", "", thumbnail = null, songs = emptyList())
    },
    var onAlbum: (String) -> com.prism.music.data.model.CollectionPage = { id ->
        com.prism.music.data.model.CollectionPage(id, com.prism.music.data.model.CollectionKind.ALBUM, "", "", thumbnail = null, songs = emptyList())
    },
    var onArtist: (String) -> ArtistPage = { id -> ArtistPage(id, "", null, null, null, emptyList(), null, null) },
) : MusicSource by EmptyMusicSource {
    override suspend fun home(forceRefresh: Boolean): List<Shelf> = shelves
    override suspend fun library(): LibraryData = library
    override suspend fun moodsAndGenres(): List<Shelf> = moods
    override suspend fun playlist(id: String) = onPlaylist(id)
    override suspend fun album(id: String) = onAlbum(id)
    override suspend fun artist(id: String) = onArtist(id)
}
