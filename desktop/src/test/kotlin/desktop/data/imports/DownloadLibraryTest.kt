package desktop.data.imports

import android.content.FilePrefs
import com.prism.music.data.imports.ImportKeys
import com.prism.music.data.imports.ImportSource
import com.prism.music.data.imports.MatchStatus
import desktop.data.DesktopDatabase
import desktop.spotify.SpotifyShelf
import desktop.ui.settings.pages.libraryLine
import desktop.ui.settings.pages.pickedMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A Spotify data download's Liked Songs and playlists on the desktop (desktop/spotify-web): lined up with the history,
 * matched by the import matcher, and put on their own lists in Library through the phone's LibraryJob. Made-up songs.
 */
class DownloadLibraryTest {
    @get:Rule val tmp = TemporaryFolder()

    private lateinit var db: DesktopDatabase
    private lateinit var shelf: SpotifyShelf
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Before fun open() {
        db = DesktopDatabase.open(File(tmp.root, "prism.db"))
        shelf = SpotifyShelf(File(tmp.root, "imports/spotify-library.json"))
    }

    @After fun close() {
        scope.cancel()
        db.close()
    }

    private fun library() = DownloadLibrary(db, File(tmp.root, "imports/library.json"), shelf) { "Liked Songs" }

    private fun imports(lib: DownloadLibrary? = library()) =
        DesktopImports(db, FilePrefs(File(tmp.root, "prefs/imports.json")), ImportFixtures.search, scope, pause = {}, autoMatch = false, library = lib)

    private fun download() = listOf(ImportFixtures.spotifyExtended(tmp.root), ImportFixtures.spotifyLibrary(tmp.root), ImportFixtures.spotifyPlaylist(tmp.root))
    private val copper = ImportKeys.songKey("Copper Rain", "Mira Holt")

    @Test fun thePreviewSaysWhatComesIntoLibrary() = runBlocking<Unit> {
        val p = imports().preview(ImportSource.SPOTIFY, download())
        assertEquals(1, p.libraryNews.liked)
        assertEquals(1, p.libraryNews.playlists)
        assertTrue(libraryLine(p)!!.contains("Library"))
        // A download with only its library is still something to bring (the phone-only message is gone).
        val only = imports().preview(ImportSource.SPOTIFY, listOf(ImportFixtures.spotifyLibrary(tmp.root)))
        assertNull(pickedMessage(only))
        assertNotNull(libraryLine(only))
    }

    @Test fun likedSongsAndPlaylistsComeIntoTheirListsAsTheyreMatched() = runBlocking<Unit> {
        val i = imports()
        val files = download()
        i.bring(ImportSource.SPOTIFY, files, i.preview(ImportSource.SPOTIFY, files))
        // Lined up for the import matcher with the history's songs.
        assertEquals(MatchStatus.PENDING.name, db.read { it.imports().match(copper) }!!.status)
        i.matchSome(Long.MAX_VALUE) { false }
        // Every song looked up: the playlist is made, with what was found (Copper Rain waits in Needs a look).
        val rainy = shelf.lists.value.single { it.title == "Rainy Mornings" }
        assertTrue(SpotifyShelf.isShelf(rainy.id))
        assertEquals(emptyList(), rainy.songs)
        assertNull(shelf.get(DownloadLibrary.LIKED_ID))
        // Picked in Needs a look: it goes into Liked Songs and the playlist at once.
        i.fix(copper, ImportFixtures.song("ytCopper001", "Copper Rain", "Mira Holt", 197))
        assertEquals(listOf("ytCopper001"), shelf.get(DownloadLibrary.LIKED_ID)!!.songs.map { it.id })
        assertEquals("Liked Songs", shelf.get(DownloadLibrary.LIKED_ID)!!.title)
        assertEquals(listOf("ytCopper001"), shelf.get(rainy.id)!!.songs.map { it.id })
    }

    @Test fun theSameDownloadAgainMakesNothingTwiceAndRemovingItKeepsTheLists() = runBlocking<Unit> {
        val i = imports()
        val files = download()
        i.bring(ImportSource.SPOTIFY, files, i.preview(ImportSource.SPOTIFY, files))
        i.matchSome(Long.MAX_VALUE) { false }
        i.fix(copper, ImportFixtures.song("ytCopper001", "Copper Rain", "Mira Holt", 197))
        val again = i.preview(ImportSource.SPOTIFY, files)
        assertEquals(0, again.libraryNews.liked)
        assertEquals(0, again.libraryNews.playlists)
        i.bring(ImportSource.SPOTIFY, files, again)
        i.matchSome(Long.MAX_VALUE) { false }
        assertEquals(2, shelf.lists.value.size)
        i.remove(ImportSource.SPOTIFY)
        assertEquals(2, shelf.lists.value.size, "what the download put in Library stays")
        assertNotEquals(emptyList(), shelf.get(DownloadLibrary.LIKED_ID)!!.songs)
    }

    @Test fun withoutALibraryTargetNothingOfItIsBrought() = runBlocking<Unit> {
        val i = imports(lib = null)
        // Only the library (no plays naming its songs).
        val files = listOf(ImportFixtures.spotifyLibrary(tmp.root), ImportFixtures.spotifyPlaylist(tmp.root))
        val p = i.preview(ImportSource.SPOTIFY, files)
        assertEquals(0, p.libraryNews.liked)
        i.bring(ImportSource.SPOTIFY, files, p)
        assertNull(db.read { it.imports().match(copper) })
        assertEquals(emptyList(), shelf.lists.value)
    }
}
