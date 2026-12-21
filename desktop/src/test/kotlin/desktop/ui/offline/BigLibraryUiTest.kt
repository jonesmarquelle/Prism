package desktop.ui.offline

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import com.prism.music.data.model.ArtistRef
import com.prism.music.data.model.Song
import desktop.offline.DesktopDownloads
import desktop.offline.DownloadEntry
import desktop.offline.DownloadIndex
import desktop.offline.DownloadState
import desktop.offline.FileFetcher
import desktop.offline.LocalLibrary
import desktop.offline.LocalTrack
import desktop.ui.theme.PrismDesktopTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Libraries of 50,000 songs (desktop/offline review, finding 5): Local files and Downloads open at once and scroll to
 * the last song, making only the rows on screen. Made-up songs; nothing plays; no network.
 */
@OptIn(ExperimentalTestApi::class)
class BigLibraryUiTest {
    @get:Rule val rule = createComposeRule()
    @get:Rule val tmp = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @After fun tearDown() = scope.cancel()

    private val n = 50_000

    /** The rows made for songs (tags starting [prefix]): a lazy list makes only those on screen. */
    private fun rowsMade(prefix: String) = rule.onAllNodes(
        SemanticsMatcher("a song row") { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true },
        useUnmergedTree = true,
    ).fetchSemanticsNodes().size

    @Test fun fiftyThousandOwnSongsOpenAndScroll() {
        val data = tmp.newFolder("data")
        val tracks = (0 until n).map { i ->
            LocalTrack("C:\\Music\\Made-up\\song$i.mp3", 1000, 0, "Made-up Song $i", artist = "Nobody Real", album = "Album ${i / 12}", mime = "audio/mpeg", durationMs = 180_000)
        }
        File(data, "local_files.json").writeText(Json.encodeToString(ListSerializer(LocalTrack.serializer()), tracks))
        val lib = LocalLibrary(data, scope, watch = false)
        lib.trackOf("local:none") // reads the kept list
        assertTrue(lib.tracks.value.size == n)
        val started = System.currentTimeMillis()
        rule.setContent { PrismDesktopTheme { LocalFilesScreen(lib, onPlaySongs = { _, _ -> }, rescan = {}) } }
        rule.waitForIdle()
        val made = rowsMade("local_song_")
        assertTrue("only the rows on screen are made: $made", made in 1..200)
        rule.onNodeWithTag(LocalFilesTags.LIST).performScrollToIndex(n - 1)
        rule.onNodeWithTag(LocalFilesTags.song(tracks.last().id)).assertIsDisplayed()
        val took = System.currentTimeMillis() - started
        assertTrue("opened and scrolled in ${took} ms", took < 20_000)
        lib.close()
    }

    @Test fun fiftyThousandDownloadsOpenAndScroll() {
        val data = tmp.newFolder("data")
        val folder = File(data, "downloads").apply { mkdirs() }
        // Every entry names one real file (a finished name only needs to be there for the list to keep it).
        val file = File(folder, "shared.m4a").apply { writeBytes(ByteArray(10)) }
        val entries = (0 until n).map { i ->
            val song = Song("ytMadeUp$i", "Made-up Song $i", listOf(ArtistRef("Nobody Real", null)), durationSec = 180)
            DownloadEntry(song.id, song, DownloadState.DONE, file = file.path, mime = "audio/mp4", length = 10, bytes = 10, addedAt = i.toLong())
        }
        DownloadIndex(File(data, "downloads.json")).putAll(entries)
        val downloads = DesktopDownloads(data, FileFetcher(OkHttpClient(), { _, _ -> error("no network in this test") }), scope, background = true)
        assertTrue(downloads.awaitReady())
        assertTrue(downloads.downloads.value.size == n)
        val started = System.currentTimeMillis()
        rule.setContent { PrismDesktopTheme { DownloadsScreen(downloads, onPlaySongs = { _, _ -> }, onNavigate = {}) } }
        rule.waitForIdle()
        val made = rowsMade("downloads_song_")
        assertTrue("only the rows on screen are made: $made", made in 1..200)
        rule.onNodeWithTag(DownloadsTags.LIST).performScrollToIndex(n - 1)
        // Newest first: the first one added is the last row.
        rule.onNodeWithTag(DownloadsTags.song("ytMadeUp0")).assertIsDisplayed()
        val took = System.currentTimeMillis() - started
        assertTrue("opened and scrolled in ${took} ms", took < 20_000)
        downloads.close()
    }
}
