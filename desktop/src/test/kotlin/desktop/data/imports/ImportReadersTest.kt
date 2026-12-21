package desktop.data.imports

import com.prism.music.data.imports.FileKind
import com.prism.music.data.imports.LastFmHistory
import com.prism.music.data.imports.ParsedPlay
import com.prism.music.data.imports.SpotifyExport
import com.prism.music.data.imports.TakeoutHistory
import desktop.data.imports.ImportFixtures.at
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Each format Bring your history reads, on the desktop's build of the phone's readers, from made-up files. */
class ImportReadersTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun spotify(f: File, options: SpotifyExport.Options = SpotifyExport.Options()): Pair<List<ParsedPlay>, SpotifyExport.Result> {
        val plays = ArrayList<ParsedPlay>()
        val r = f.inputStream().buffered().use { SpotifyExport.read(f.name, it, options) { p -> plays += p } }
        return plays to r
    }

    @Test fun spotifysExtendedHistoryReadsItsSongsOnly() {
        val (plays, r) = spotify(ImportFixtures.spotifyExtended(tmp.root))
        assertEquals(setOf(FileKind.SPOTIFY_EXTENDED), r.kinds)
        // The podcast episode isn't music.
        assertEquals(listOf("Paper Lanterns", "Copper Rain", "Paper Lanterns", "Copper Rain"), plays.map { it.title })
        val first = plays[0]
        assertEquals(at("2025-03-01T10:03:20Z"), first.timestamp)
        assertEquals(200_000L, first.playedMs)
        assertEquals("The Velvet Orchard", first.artist)
        assertEquals("Night Garden", first.album)
        assertEquals("spotify:track:madeup0001", first.sourceId)
        assertTrue(first.fullPlay)
        assertTrue(plays[1].skipped)
        assertFalse(plays[1].fullPlay)
    }

    @Test fun spotifysAccountDataReadsToTheMinuteAndDropsUnknownFiles() {
        val (plays, r) = spotify(ImportFixtures.spotifyAccount(tmp.root))
        assertEquals(setOf(FileKind.SPOTIFY_ACCOUNT), r.kinds)
        assertEquals(1, plays.size)
        assertEquals("Glass Harbor", plays[0].title)
        assertEquals(at("2025-02-10T21:15:00Z"), plays[0].timestamp)
        assertEquals(180_000L, plays[0].playedMs)
    }

    @Test fun spotifysLibraryAndPlaylistsAreRead() {
        val (_, lib) = spotify(ImportFixtures.spotifyLibrary(tmp.root))
        assertEquals(listOf("Copper Rain"), lib.library.liked.map { it.title })
        assertEquals(listOf("Weathervane"), lib.library.albums.map { it.title })
        assertEquals(listOf("The Velvet Orchard"), lib.library.artists)
        val (_, lists) = spotify(ImportFixtures.spotifyPlaylist(tmp.root))
        val list = lists.library.playlists.single()
        assertEquals("Rainy Mornings", list.name)
        // The episode in it isn't a song to find.
        assertEquals(listOf("Copper Rain"), list.tracks.map { it.title })
    }

    @Test fun aSpotifyZipIsReadFileByFile() {
        val dir = tmp.newFolder("files")
        val zip = ImportFixtures.zip(tmp.root, "my_spotify_data.zip", listOf(
            ImportFixtures.spotifyExtended(dir), ImportFixtures.spotifyAccount(dir), ImportFixtures.spotifyLibrary(dir),
        ))
        // As the desktop brings it: the extended history alone (the account data repeats it), no library.
        val (plays, r) = spotify(zip, SpotifyExport.Options(accountHistory = false, library = false))
        assertEquals(setOf(FileKind.SPOTIFY_EXTENDED, FileKind.SPOTIFY_ACCOUNT, FileKind.SPOTIFY_LIBRARY), r.kinds)
        assertEquals(4, plays.size)
        assertTrue(r.library.isEmpty)
    }

    @Test fun takeoutReadsYouTubeMusicPlaysOnly() {
        val plays = ArrayList<ParsedPlay>()
        var entries = 0
        val f = ImportFixtures.takeout(tmp.root)
        val found = f.inputStream().buffered().use { TakeoutHistory.read(f.name, it, onEntry = { entries++ }) { p -> plays += p } }
        assertTrue(found)
        assertEquals(4, entries)
        // The video and the ad aren't songs; "Watched " is taken off; " - Topic" too.
        assertEquals(listOf("Lantern Song", "Slow River"), plays.map { it.title })
        assertEquals(listOf("Lumen Fields", "Lumen Fields"), plays.map { it.artist })
        assertEquals(listOf("madeUpId001", "madeUpId004"), plays.map { it.youtubeId })
        // No listen length in Takeout: estimated, capped by the gap to the next play (10 minutes).
        val older = plays[1]
        assertTrue(older.estimated)
        assertEquals(10 * 60_000L, older.playedMs)
    }

    @Test fun aLastFmPageReadsItsScrobbles() {
        val page = LastFmHistory.page(ImportFixtures.LASTFM_PAGE)!!
        // What's playing now isn't a scrobble yet.
        assertEquals(listOf("Glass Harbor", "Paper Lanterns"), page.plays.map { it.title })
        assertEquals(1_740_000_000_000L, page.plays[0].timestamp)
        assertEquals("Weathervane", page.plays[0].album)
        assertEquals(3, page.totalPages)
        assertEquals(250, page.total)
        // Its length is the gap to the scrobble after it (five minutes).
        assertEquals(5 * 60_000L, page.plays[1].playedMs)
    }
}
