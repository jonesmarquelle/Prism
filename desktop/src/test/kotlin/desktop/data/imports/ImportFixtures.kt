package desktop.data.imports

import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import java.io.File
import java.time.Instant
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Made-up data downloads in each format Bring your history reads: Spotify's extended streaming history, its account data
 * (a year of plays, the library, a playlist), a Google Takeout watch history and one Last.fm page. Every song, artist,
 * id and time here is invented; nothing comes from a real account.
 */
object ImportFixtures {
    fun at(iso: String): Long = Instant.parse(iso).toEpochMilli()

    /**
     * Two plays of "Paper Lanterns" (3:20, to the end), "Copper Rain" skipped and then played to its end (3:25), and a
     * podcast episode (not music).
     */
    fun spotifyExtended(dir: File, name: String = "Streaming_History_Audio_2025.json"): File = File(dir, name).apply {
        writeText(
            """[
              {"ts":"2025-03-01T10:03:20Z","ms_played":200000,"master_metadata_track_name":"Paper Lanterns","master_metadata_album_artist_name":"The Velvet Orchard","master_metadata_album_album_name":"Night Garden","spotify_track_uri":"spotify:track:madeup0001","reason_end":"trackdone","skipped":false},
              {"ts":"2025-03-01T10:07:00Z","ms_played":15000,"master_metadata_track_name":"Copper Rain","master_metadata_album_artist_name":"Mira Holt","master_metadata_album_album_name":"Weathervane","spotify_track_uri":"spotify:track:madeup0002","reason_end":"fwdbtn","skipped":true},
              {"ts":"2025-03-01T10:40:00Z","ms_played":1800000,"master_metadata_track_name":null,"master_metadata_album_artist_name":null,"episode_name":"A Made-up Show","spotify_episode_uri":"spotify:episode:madeup0003","reason_end":"trackdone"},
              {"ts":"2025-03-02T08:00:00Z","ms_played":200000,"master_metadata_track_name":"Paper Lanterns","master_metadata_album_artist_name":"The Velvet Orchard","master_metadata_album_album_name":"Night Garden","spotify_track_uri":"spotify:track:madeup0001","reason_end":"trackdone"},
              {"ts":"2025-03-03T09:00:00Z","ms_played":205000,"master_metadata_track_name":"Copper Rain","master_metadata_album_artist_name":"Mira Holt","master_metadata_album_album_name":"Weathervane","spotify_track_uri":"spotify:track:madeup0002","reason_end":"trackdone"}
            ]""",
        )
    }

    /** The account data's plays: "Glass Harbor", and a file Spotify knew nothing about ("Unknown Track"). */
    fun spotifyAccount(dir: File, name: String = "StreamingHistory_music_0.json"): File = File(dir, name).apply {
        writeText(
            """[
              {"endTime":"2025-02-10 21:15","artistName":"Mira Holt","trackName":"Glass Harbor","msPlayed":180000},
              {"endTime":"2025-02-10 21:20","artistName":"Unknown Artist","trackName":"Unknown Track","msPlayed":100000}
            ]""",
        )
    }

    /** The account data's "Paper Lanterns" play of [spotifyExtended]'s first, to the minute (as account data has it). */
    fun spotifyAccountTwin(dir: File, name: String = "StreamingHistory_music_1.json"): File = File(dir, name).apply {
        writeText("""[{"endTime":"2025-03-01 10:03","artistName":"The Velvet Orchard","trackName":"Paper Lanterns","msPlayed":200000}]""")
    }

    fun spotifyLibrary(dir: File): File = File(dir, "YourLibrary.json").apply {
        writeText(
            """{"tracks":[{"artist":"Mira Holt","album":"Weathervane","track":"Copper Rain","uri":"spotify:track:madeup0002"}],
               "albums":[{"artist":"Mira Holt","album":"Weathervane"}],"artists":[{"name":"The Velvet Orchard"}]}""",
        )
    }

    fun spotifyPlaylist(dir: File): File = File(dir, "Playlist1.json").apply {
        writeText(
            """{"playlists":[{"name":"Rainy Mornings","items":[
                 {"track":{"trackName":"Copper Rain","artistName":"Mira Holt","albumName":"Weathervane","trackUri":"spotify:track:madeup0002"}},
                 {"episode":{"episodeName":"A Made-up Show"}}]}]}""",
        )
    }

    /** [files] in one zip as Spotify sends it (in a folder). */
    fun zip(dir: File, name: String, files: List<File>, folder: String = "Spotify Extended Streaming History/"): File = File(dir, name).apply {
        ZipOutputStream(outputStream()).use { z ->
            files.forEach { f -> z.putNextEntry(ZipEntry(folder + f.name)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
        }
    }

    /**
     * A Takeout history, newest first: two YouTube Music plays by "Lumen Fields", a YouTube video (not music) and an ad
     * YouTube Music played (not a song).
     */
    fun takeout(dir: File, name: String = "watch-history.json"): File = File(dir, name).apply {
        writeText(
            """[
              {"header":"YouTube Music","title":"Watched Lantern Song","titleUrl":"https://music.youtube.com/watch?v=madeUpId001","subtitles":[{"name":"Lumen Fields - Topic"}],"time":"2025-04-02T12:10:00.000Z"},
              {"header":"YouTube","title":"Watched How to fold a paper crane","titleUrl":"https://www.youtube.com/watch?v=madeUpId002","subtitles":[{"name":"Craft Corner"}],"time":"2025-04-02T12:05:00.000Z"},
              {"header":"YouTube Music","title":"Watched Promo","titleUrl":"https://music.youtube.com/watch?v=madeUpId003","details":[{"name":"From Google Ads"}],"time":"2025-04-02T12:03:00.000Z"},
              {"header":"YouTube Music","title":"Watched Slow River","titleUrl":"https://music.youtube.com/watch?v=madeUpId004","subtitles":[{"name":"Lumen Fields - Topic"}],"time":"2025-04-02T12:00:00.000Z"}
            ]""",
        )
    }

    /** One page of Last.fm's recent tracks: what's playing now (not a scrobble yet) and two scrobbles. */
    const val LASTFM_PAGE = """{"recenttracks":{"track":[
        {"artist":{"#text":"Mira Holt"},"name":"Glass Harbor","album":{"#text":"Weathervane"},"@attr":{"nowplaying":"true"}},
        {"artist":{"#text":"Mira Holt"},"name":"Glass Harbor","album":{"#text":"Weathervane"},"date":{"uts":"1740000000"}},
        {"artist":{"#text":"The Velvet Orchard"},"name":"Paper Lanterns","date":{"uts":"1739999700"}}],
        "@attr":{"page":"1","totalPages":"3","total":"250"}}}"""

    fun song(id: String, title: String, artist: String, sec: Int) = Song(id, title, listOf(ArtistRef(artist)), durationSec = sec)

    /**
     * A made-up YouTube Music search: "Paper Lanterns" is found at its exact length (sure), "Copper Rain" only shorter
     * than a play of it or 9 s off (needs a look), "Glass Harbor" not at all.
     */
    val search: suspend (String) -> List<Song> = { q ->
        when {
            q.contains("Paper Lanterns", ignoreCase = true) -> listOf(song("ytPaper0001", "Paper Lanterns", "The Velvet Orchard", 200))
            q.contains("Copper Rain", ignoreCase = true) -> listOf(
                song("ytCopper001", "Copper Rain", "Mira Holt", 197), song("ytCopper002", "Copper Rain", "Mira Holt", 214),
            )
            else -> emptyList()
        }
    }
}
