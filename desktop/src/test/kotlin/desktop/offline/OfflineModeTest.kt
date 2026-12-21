package desktop.offline

import com.prism.music.data.OfflineLibrary
import com.prism.music.data.model.AlbumRef
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.CollectionKind
import com.prism.music.data.model.CollectionPage
import com.prism.music.data.model.Song
import com.prism.music.data.model.SongItem
import desktop.data.EmptyMusicSource
import desktop.data.MusicSource
import desktop.player.Track
import desktop.player.TrackOpener
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

/** B24: pages, Home and Library without a network, from kept copies and the downloads. Made-up songs; no network. */
class OfflineModeTest {
    @get:Rule val tmp = TemporaryFolder()

    private val artist = ArtistRef("Nobody Real", "UCnobody")
    private fun song(id: String, album: String? = "MPREb_made") =
        Song(id, "Made-up $id", listOf(artist), album = album?.let { AlbumRef("Made-up Album", it) }, durationSec = 180, thumbnail = "https://example.invalid/$id.jpg")

    private var online = true
    private var signedIn = true
    private var asked = 0
    private val list = CollectionPage("PLmade", CollectionKind.PLAYLIST, "Made-up list", "Someone", thumbnail = null, songs = listOf(song("a"), song("b")))

    private val youtube = object : MusicSource by EmptyMusicSource {
        override suspend fun playlist(id: String): CollectionPage { asked++; if (!online) throw IOException("no network"); return list }
    }

    private fun source(here: List<Song>, liked: List<Song> = emptyList()) =
        OfflineMusicSource(youtube, OfflineLibrary(android.content.Context(tmp.root)), { here }, { online }, { liked })

    @Test fun aPlaylistOpenedOnlineOpensOfflineFromItsKeptCopy() = runBlocking {
        val src = source(emptyList())
        assertEquals(list.songs, src.playlist("PLmade").songs)
        online = false
        val before = asked
        assertEquals(listOf("a", "b"), src.playlist("PLmade").songs.map { it.id })
        assertEquals("nothing is asked with no network", before, asked)
    }

    /** W5 (1.9.0 check): likes made signed out are kept here, and Liked songs opened an empty "Playlist" page instead of them. */
    @Test fun signedOutLikedSongsAreTheOnesKeptHere() = runBlocking {
        val src = OfflineMusicSource(
            youtube, OfflineLibrary(android.content.Context(tmp.root)), { listOf(song("l2")) }, { online }, { listOf(song("l1"), song("l2")) }, signedIn = { signedIn },
        )
        signedIn = false
        for (id in listOf("LM", "VLLM")) {
            val page = src.playlist(id)
            assertEquals(listOf("l1", "l2"), page.songs.map { it.id })
            assertEquals(com.prism.music.tr(com.prism.music.R.string.liked_songs), page.title)
        }
        assertEquals("YouTube has no likes to give without an account", 0, asked)
        assertEquals("any other playlist is still asked for", list.songs, src.playlist("PLmade").songs)
        online = false
        assertEquals("with no network, the ones that play here", listOf("l2"), src.playlist("LM").songs.map { it.id })
        online = true; signedIn = true; asked = 0
        src.playlist("LM")
        assertEquals("signed in, the account's own", 1, asked)
    }

    @Test fun aPageNeverOpenedSaysItIsNotHere() = runBlocking {
        online = false
        try {
            source(emptyList()).playlist("PLnever")
            fail("expected the offline words")
        } catch (e: IOException) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test fun anAlbumAndAnArtistAreMadeFromTheDownloads() = runBlocking {
        online = false
        val src = source(listOf(song("x"), song("y"), song("z", album = null)))
        val album = src.album("MPREb_made")
        assertEquals(listOf("x", "y"), album.songs.map { it.id })
        assertEquals("Made-up Album", album.title)
        val page = src.artist("UCnobody")
        assertEquals("Nobody Real", page.name)
        assertEquals(listOf("x", "y", "z"), page.shelves.first().items.map { it.id })
    }

    @Test fun homeOfflineShowsWhatPlaysHereAndTheLikedSongsThatDo() = runBlocking {
        online = false
        val here = listOf(song("d1"), song("d2"))
        val shelves = source(here, liked = listOf(song("d2"), song("notHere"))).home()
        assertEquals(listOf("d1", "d2"), shelves[0].items.map { it.id })
        assertEquals(listOf("d2"), shelves[1].items.map { (it as SongItem).id })
    }

    @Test fun aFileWhoseDecoderFailsHardIsLeftClosed() {
        val f = tmp.newFile("broken.flac").apply { writeBytes(ByteArray(64) { it.toByte() }) }
        val was = OfflineTrackOpener.decoderFor
        OfflineTrackOpener.decoderFor = { _, _ -> throw OutOfMemoryError("made up for the test") }
        try {
            OfflineTrackOpener.openFile(PlayFile(f, null, "test"), 0, 1)
            fail("it opened")
        } catch (e: OutOfMemoryError) {
            // expected
        } finally {
            OfflineTrackOpener.decoderFor = was
        }
        // On Windows a file still held open can't be deleted.
        assertTrue("the file was let go", f.delete())
    }

    @Test fun offlineASongWithNoFileFailsInWords() {
        var streamed = 0
        val stream = object : TrackOpener {
            override fun open(song: Song, startMs: Long, key: Long): Track { streamed++; throw IOException("network") }
        }
        val opener = OfflineTrackOpener(stream, { null }, offline = { true })
        try {
            opener.open(song("s"), 0, 1)
            fail()
        } catch (e: IOException) {
            assertTrue(e.message!!.isNotBlank())
        }
        // The stream is still tried (the network check could be wrong); its failure is told in words.
        assertEquals(1, streamed)
    }

    @Test fun anArtistsShelvesAndSizesAreInTheListenersLanguage() {
        val video = song("v").copy(isVideo = true)
        com.prism.music.Strings.withLanguage("fr") {
            val page = source(listOf(song("a"), video)).artistFromHere(artist.id!!)!!
            assertEquals(listOf("Titres", "Albums", "Vidéos"), page.shelves.map { it.title })
            assertEquals("1,5 GB", desktop.ui.offline.sizeText(3L shl 29))
            assertEquals("48 MB", desktop.ui.offline.sizeText(48L shl 20))
        }
        com.prism.music.Strings.withLanguage("en") {
            assertEquals(listOf("Songs", "Albums", "Videos"), source(listOf(song("a"), video)).artistFromHere(artist.id!!)!!.shelves.map { it.title })
            assertEquals("1.5 GB", desktop.ui.offline.sizeText(3L shl 29))
        }
    }
}
